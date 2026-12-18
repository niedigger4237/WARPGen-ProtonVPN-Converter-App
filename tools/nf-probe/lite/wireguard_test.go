// SPDX-License-Identifier: GPL-3.0-or-later
package nfprobelite

import (
    "context"
    "crypto/ecdh"
    "crypto/rand"
    "encoding/base64"
    "errors"
    "fmt"
    "sync"
    "net"
    "net/netip"
    "sync/atomic"
    "testing"
    "time"

    "github.com/sagernet/sing-box/log"
    "github.com/sagernet/sing/common/logger"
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

// Observe only datagram lengths, not key material or payloads. The
// Amnezia test must actually exercise the padded handshake on the wire.
type observedPacketConn struct {
    net.PacketConn
    expected int
    seen atomic.Bool
}

func (c *observedPacketConn) WriteTo(p []byte, addr net.Addr) (int, error) {
    n, err := c.PacketConn.WriteTo(p, addr)
    if err == nil && n == c.expected && len(p) == c.expected {
        c.seen.Store(true)
    }
    return n, err
}

// Deliberately delay the asynchronous EventUp handler. The explicit local
// readiness barrier must allow a real exchange before that event is released.
type delayedEventLogger struct {
    logger.ContextLogger
    entered chan struct{}
    release chan struct{}
    once sync.Once
}

func (l *delayedEventLogger) Debug(args ...any) {
    if fmt.Sprint(args...) == "interface up requested" {
        l.once.Do(func(){close(l.entered)})
        select {
        case <-l.release:
        case <-time.After(3*time.Second):
        }
    }
}

func TestStandaloneWireGuardLoopback(t *testing.T) {
    testStandaloneLoopback(t, nil, false)
}

func TestStandaloneWireGuardDelayedEventUp(t *testing.T) {
    testStandaloneLoopback(t, nil, true)
}

func TestStandaloneAmneziaLoopback(t *testing.T) {
    // Synthetic local fixture only, not a provider configuration.
    testStandaloneLoopback(t, &wg.AmneziaOptions{S1:16, S2:12, S4:8}, false)
}

func testStandaloneLoopback(t *testing.T, amnezia *wg.AmneziaOptions, delayEvent bool) {
    t.Helper()
    ctx, cancel := context.WithTimeout(t.Context(), 15*time.Second)
    defer cancel()
    a, err := net.ListenPacket("udp4", "127.0.0.1:0")
    if err != nil { t.Fatal(err) }
    defer a.Close()
    b, err := net.ListenPacket("udp4", "127.0.0.1:0")
    if err != nil { t.Fatal(err) }
    defer b.Close()
    initSize, responseSize := 148, 92
    if amnezia != nil {
        initSize += amnezia.S1
        responseSize += amnezia.S2
    }
    observedA := &observedPacketConn{PacketConn:a, expected:initSize}
    observedB := &observedPacketConn{PacketConn:b, expected:responseSize}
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
            Amnezia: amnezia,
            PrivateKey: base64.StdEncoding.EncodeToString(private.Bytes()),
            Dialer: &loopbackUnderlay{socket:socket, peer:dst},
            Peers: []wg.PeerOptions{{
                Endpoint: dst,
                PublicKey: base64.StdEncoding.EncodeToString(peer.PublicKey().Bytes()),
                AllowedIPs: []netip.Prefix{netip.MustParsePrefix(remote)},
            }},
        }
    }
    leftOptions := makeOptions("10.73.0.1/32", "10.73.0.2/32", keyA, keyB, observedA, b.LocalAddr())
    var gate *delayedEventLogger
    if delayEvent {
        gate = &delayedEventLogger{ContextLogger:leftOptions.Logger, entered:make(chan struct{}), release:make(chan struct{})}
        leftOptions.Logger = gate
    }
    left, err := OpenWireGuard(ctx, leftOptions)
    if err != nil { t.Fatal(err) }
    defer func(){
        if gate != nil { close(gate.release) }
        _ = left.Close()
    }()
    if gate != nil {
        select {
        case <-gate.entered:
        case <-time.After(time.Second): t.Fatal("EventUp did not reach gate")
        }
    }
    right, err := OpenWireGuard(ctx, makeOptions("10.73.0.2/32", "10.73.0.1/32", keyB, keyA, observedB, a.LocalAddr()))
    if err != nil { t.Fatal(err) }
    defer right.Close()
    sender, err := left.ListenPacket(ctx, M.ParseSocksaddr("10.73.0.2:1"))
    if err != nil { t.Fatal(err) }
    defer sender.Close()
    receiver, err := right.ListenPacket(ctx, M.ParseSocksaddr("10.73.0.1:1"))
    if err != nil { t.Fatal(err) }
    defer receiver.Close()
    budget := 10*time.Second
    if delayEvent { budget = time.Second } // complete before the gate's 3s escape
    deadline := time.Now().Add(budget)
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
    if !observedA.seen.Load() || !observedB.seen.Load() {
        t.Fatal("expected handshake datagram lengths not observed")
    }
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
