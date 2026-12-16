// SPDX-License-Identifier: GPL-3.0-or-later
package nfprobelite

import (
    "context"
    "crypto/ecdh"
    "crypto/rand"
    "encoding/base64"
    "errors"
    "net"
    "net/netip"
    "testing"
    "time"

    "github.com/sagernet/sing-box/log"
    wg "github.com/sagernet/sing-box/transport/wireguard"
    M "github.com/sagernet/sing/common/metadata"
    N "github.com/sagernet/sing/common/network"
)

// The only underlay is a prebound loopback UDP socket. Never dial a network
// service or resolve a name during this integration test.
type loopbackUnderlay struct {
    N.Dialer
    socket net.PacketConn
    peer M.Socksaddr
}

func (d *loopbackUnderlay) ListenPacket(ctx context.Context, destination M.Socksaddr) (net.PacketConn, error) {
    if err := ctx.Err(); err != nil { return nil, err }
    if destination != d.peer { return nil, errors.New("unexpected underlay destination") }
    return d.socket, nil
}

func (d *loopbackUnderlay) DialContext(context.Context, string, M.Socksaddr) (net.Conn, error) {
    return nil, errors.New("unexpected stream underlay")
}

func TestStandaloneWireGuardLoopback(t *testing.T) {
    ctx, cancel := context.WithTimeout(t.Context(), 15*time.Second)
    defer cancel()
    a, err := net.ListenPacket("udp4", "127.0.0.1:0")
    if err != nil { t.Fatal(err) }
    defer a.Close()
    b, err := net.ListenPacket("udp4", "127.0.0.1:0")
    if err != nil { t.Fatal(err) }
    defer b.Close()
    keyA, err := ecdh.X25519().GenerateKey(rand.Reader)
    if err != nil { t.Fatal(err) }
    keyB, err := ecdh.X25519().GenerateKey(rand.Reader)
    if err != nil { t.Fatal(err) }
    makeOptions := func(local, remote string, private, peer *ecdh.PrivateKey, socket net.PacketConn, remoteSocket net.Addr) wg.EndpointOptions {
        dst := M.ParseSocksaddr(remoteSocket.String())
        return wg.EndpointOptions{
            Logger: log.NewNOPFactory().Logger(),
            Address: []netip.Prefix{netip.MustParsePrefix(local)},
            MTU: 1280, Workers: 1, DisablePauses: true,
            PrivateKey: base64.StdEncoding.EncodeToString(private.Bytes()),
            Dialer: &loopbackUnderlay{socket:socket, peer:dst},
            Peers: []wg.PeerOptions{{
                Endpoint: dst,
                PublicKey: base64.StdEncoding.EncodeToString(peer.PublicKey().Bytes()),
                AllowedIPs: []netip.Prefix{netip.MustParsePrefix(remote)},
            }},
        }
    }
    left, err := OpenWireGuard(ctx, makeOptions("10.73.0.1/32", "10.73.0.2/32", keyA, keyB, a, b.LocalAddr()))
    if err != nil { t.Fatal(err) }
    defer left.Close()
    right, err := OpenWireGuard(ctx, makeOptions("10.73.0.2/32", "10.73.0.1/32", keyB, keyA, b, a.LocalAddr()))
    if err != nil { t.Fatal(err) }
    defer right.Close()
    sender, err := left.ListenPacket(ctx, M.ParseSocksaddr("10.73.0.2:1"))
    if err != nil { t.Fatal(err) }
    defer sender.Close()
    receiver, err := right.ListenPacket(ctx, M.ParseSocksaddr("10.73.0.1:1"))
    if err != nil { t.Fatal(err) }
    defer receiver.Close()
    deadline := time.Now().Add(10*time.Second)
    if err := sender.SetDeadline(deadline); err != nil { t.Fatal(err) }
    if err := receiver.SetDeadline(deadline); err != nil { t.Fatal(err) }
    // Data crosses real WireGuard crypto and two userspace IP stacks.
    if _, err := sender.WriteTo([]byte("nf-lite-request"), receiver.LocalAddr()); err != nil { t.Fatal(err) }
    buf := make([]byte, 128)
    n, from, err := receiver.ReadFrom(buf)
    if err != nil || string(buf[:n]) != "nf-lite-request" { t.Fatalf("request not received: %v", err) }
    if _, err := receiver.WriteTo([]byte("nf-lite-response"), from); err != nil { t.Fatal(err) }
    n, _, err = sender.ReadFrom(buf)
    if err != nil || string(buf[:n]) != "nf-lite-response" { t.Fatalf("response not received: %v", err) }
}

func TestStandaloneRejectsUnsafeOrCanceledOptions(t *testing.T) {
    ctx, cancel := context.WithCancel(t.Context())
    cancel()
    if ep, err := OpenWireGuard(ctx, wg.EndpointOptions{}); ep != nil || !errors.Is(err, context.Canceled) {
        t.Fatal("canceled startup accepted")
    }
    if ep, err := OpenWireGuard(t.Context(), wg.EndpointOptions{System:true}); ep != nil || err == nil {
        t.Fatal("system endpoint accepted")
    }
    if ep, err := OpenWireGuard(t.Context(), wg.EndpointOptions{}); ep != nil || err == nil {
        t.Fatal("implicit underlay accepted")
    }
}
