// SPDX-License-Identifier: GPL-3.0-or-later
package nfprobe

import (
    "context"
    "net"
    "net/http"
    "time"

    M "github.com/sagernet/sing/common/metadata"
    N "github.com/sagernet/sing/common/network"
)

// No BoxAPI or stats service is necessary for a one-shot HTTPS check.
// Use only the supplied exit, preserving core DNS and detour handling.
func probeHTTPClient(exit N.Dialer) *http.Client {
    return &http.Client{
        Transport: &http.Transport{
            DialContext: func(ctx context.Context, network, address string) (net.Conn, error) {
                return exit.DialContext(ctx, network, M.ParseSocksaddr(address))
            },
            TLSHandshakeTimeout: 3*time.Second,
            ResponseHeaderTimeout: 3*time.Second,
        },
        Timeout: 10*time.Second,
        CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse },
    }
}
