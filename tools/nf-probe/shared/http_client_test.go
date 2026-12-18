// SPDX-License-Identifier: GPL-3.0-or-later
package nfprobe

import (
    "context"
    "errors"
    "net"
    "net/http"
    "testing"
    "time"

    M "github.com/sagernet/sing/common/metadata"
    N "github.com/sagernet/sing/common/network"
)

type probeExitRecorder struct {
    N.Dialer
    calls int
    destination M.Socksaddr
    network string
    err error
}

func (d *probeExitRecorder) DialContext(ctx context.Context, network string, dest M.Socksaddr) (net.Conn, error) {
    d.calls++
    d.destination = dest
    d.network = network
    if ctx.Err() != nil { return nil, ctx.Err() }
    return nil, d.err
}

func TestProbeHTTPClientUsesOnlyExplicitExit(t *testing.T) {
    want := errors.New("exit unavailable")
    exit := &probeExitRecorder{err:want}
    c := probeHTTPClient(exit)
    defer c.CloseIdleConnections()
    t.Setenv("HTTPS_PROXY", "http://127.0.0.1:1")
    req, err := http.NewRequestWithContext(t.Context(), http.MethodGet, "https://example.invalid/generate_204", nil)
    if err != nil { t.Fatal(err) }
    response, err := c.Do(req)
    if response != nil || !errors.Is(err, want) { t.Fatalf("unexpected result: %v", err) }
    if exit.calls != 1 || exit.network != "tcp" || exit.destination != M.ParseSocksaddr("example.invalid:443") {
        t.Fatal("exit or DNS destination changed")
    }
    transport := c.Transport.(*http.Transport)
    if transport.Proxy != nil || c.Timeout != 10*time.Second || transport.TLSHandshakeTimeout != 3*time.Second ||
        transport.ResponseHeaderTimeout != 3*time.Second || c.CheckRedirect(req, nil) != http.ErrUseLastResponse {
        t.Fatal("probe HTTP policy changed")
    }
    ctx, cancel := context.WithCancel(t.Context())
    cancel()
    if _, err := transport.DialContext(ctx, "tcp", "example.invalid:443"); !errors.Is(err, context.Canceled) {
        t.Fatal("cancellation not propagated")
    }
}
