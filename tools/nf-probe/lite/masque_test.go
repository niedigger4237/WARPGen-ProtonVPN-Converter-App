// SPDX-License-Identifier: GPL-3.0-or-later
package nfprobelite

import (
    "context"
    "crypto/ecdsa"
    "crypto/elliptic"
    "crypto/rand"
    "errors"
    "net"
    "net/netip"
    "testing"
    "time"

    "github.com/sagernet/sing-box/log"
    boxTLS "github.com/sagernet/sing-box/common/tls"
    "github.com/sagernet/sing-box/option"
    "github.com/sagernet/sing-box/transport/masque"
    M "github.com/sagernet/sing/common/metadata"
)

type standaloneMASQUEDialer struct {
    calls chan string
    fallback bool
}

func (d *standaloneMASQUEDialer) DialContext(ctx context.Context, network string, destination M.Socksaddr) (net.Conn, error) {
    if !destination.Addr.IsLoopback() { return nil, errors.New("non-local test destination") }
    select {
    case d.calls <- network:
    case <-ctx.Done(): return nil, ctx.Err()
    }
    if d.fallback && network == "udp" { return nil, context.DeadlineExceeded }
    <-ctx.Done()
    return nil, ctx.Err()
}

func (d *standaloneMASQUEDialer) ListenPacket(context.Context, M.Socksaddr) (net.PacketConn, error) {
    return nil, errors.New("unexpected packet listener")
}

func standaloneMASQUEOptions(t *testing.T) masque.TunnelOptions {
    t.Helper()
    key, err := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
    if err != nil { t.Fatal(err) }
    peer, err := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
    if err != nil { t.Fatal(err) }
    cert, err := masque.GenerateCert(key, &key.PublicKey)
    if err != nil { t.Fatal(err) }
    tlsConfig, err := boxTLS.NewMASQUEClient(t.Context(), nil, "localhost", cert, key, &peer.PublicKey, option.MASQUEOutboundTLSOptions{})
    if err != nil { t.Fatal(err) }
    return masque.TunnelOptions{
        Address: []netip.Prefix{netip.MustParsePrefix("10.74.0.1/32")},
        AllowedAddress: []netip.Prefix{netip.MustParsePrefix("0.0.0.0/0")},
        TLSConfig: tlsConfig,
        HandshakeTimeout: 5*time.Second,
    }
}

func TestStandaloneMASQUELifecycle(t *testing.T) {
    for _, mode := range []string{"h2", "h3", "auto"} {
        t.Run(mode, func(t *testing.T) {
            ctx, cancel := context.WithCancel(t.Context())
            defer cancel()
            options := standaloneMASQUEOptions(t)
            d := &standaloneMASQUEDialer{calls: make(chan string, 4), fallback: mode == "auto"}
            options.Dialer = d
            tcp := &net.TCPAddr{IP:net.IPv4(127,0,0,1), Port:443}
            udp := &net.UDPAddr{IP:net.IPv4(127,0,0,1), Port:443}
            expected := []string{"udp"}
            options.Endpoint = udp
            if mode == "h2" {
                options.UseHTTP2 = true
                options.Endpoint = tcp
                expected = []string{"tcp"}
            }
            if mode == "auto" {
                options.HTTP2Fallback = tcp
                expected = []string{"udp", "tcp"}
            }
            tunnel, err := OpenMASQUE(ctx, log.NewNOPFactory().Logger(), options)
            if err != nil { t.Fatal(err) }
            defer tunnel.Close()
            for _, want := range expected {
                select {
                case got := <-d.calls:
                    if got != want { t.Fatalf("underlay %s, want %s", got, want) }
                case <-time.After(3*time.Second): t.Fatal("underlay not reached")
                }
            }
            cancel()
            done := make(chan error, 1)
            go func(){ done <- tunnel.Close() }()
            select {
            case err := <-done:
                if err != nil { t.Fatal(err) }
            case <-time.After(3*time.Second): t.Fatal("close blocked")
            }
            if !errors.Is(tunnel.Start(true), net.ErrClosed) { t.Fatal("restart after close accepted") }
            if _, err := tunnel.ListenPacket(t.Context(), M.ParseSocksaddr("10.74.0.2:1")); !errors.Is(err, net.ErrClosed) {
                t.Fatal("closed tunnel accepted UDP")
            }
        })
    }
}

func TestStandaloneMASQUERejectsInvalidOptions(t *testing.T) {
    options := standaloneMASQUEOptions(t)
    options.Dialer = &standaloneMASQUEDialer{calls: make(chan string, 1)}
    options.Endpoint = &net.UDPAddr{IP:net.IPv4(127,0,0,1), Port:443}
    logger := log.NewNOPFactory().Logger()
    options.System = true
    if tunnel, err := OpenMASQUE(t.Context(), logger, options); tunnel != nil || err == nil { t.Fatal("system accepted") }
    options.System = false
    options.UseHTTP2 = true
    if tunnel, err := OpenMASQUE(t.Context(), logger, options); tunnel != nil || err == nil { t.Fatal("H2 UDP endpoint accepted") }
    options.UseHTTP2 = false
    options.TLSConfig = nil
    if tunnel, err := OpenMASQUE(t.Context(), logger, options); tunnel != nil || err == nil { t.Fatal("missing TLS accepted") }
    ctx, cancel := context.WithCancel(t.Context())
    cancel()
    if tunnel, err := OpenMASQUE(ctx, logger, options); tunnel != nil || !errors.Is(err, context.Canceled) { t.Fatal("canceled startup accepted") }
}
