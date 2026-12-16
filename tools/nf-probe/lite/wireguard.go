// SPDX-License-Identifier: GPL-3.0-or-later
// Experimental transport-only host. Not linked into the shipping probe.
package nfprobelite

import (
    "context"
    "errors"

    wg "github.com/sagernet/sing-box/transport/wireguard"
)

// OpenWireGuard uses the actual NF Core userspace endpoint, with an explicit
// underlay and numeric peer. No Router, Box, or default outbound is created.
// The caller owns the endpoint and must close it, even after cancellation.
func OpenWireGuard(ctx context.Context, options wg.EndpointOptions) (*wg.Endpoint, error) {
    if err := ctx.Err(); err != nil { return nil, err }
    if options.System || options.Handler != nil || options.Dialer == nil ||
        options.Logger == nil || options.ListenPort != 0 || len(options.Peers) != 1 ||
        !options.Peers[0].Endpoint.Addr.IsValid() || options.Peers[0].Endpoint.Port == 0 ||
        options.NFHandshakeDetection || options.NFHandshakeRecovery || options.NFChainPeerCounter != "" {
        return nil, errors.New("unsupported standalone endpoint")
    }
    options.Context = ctx
    endpoint, err := wg.NewEndpoint(options)
    if err != nil { return nil, errors.New("endpoint create failed") }
    if err := endpoint.Start(false); err != nil {
        _ = endpoint.Close()
        return nil, errors.New("endpoint start failed")
    }
    if err := endpoint.EnsureProbeUserspaceReady(); err != nil {
        _ = endpoint.Close()
        if ctx.Err() != nil { return nil, ctx.Err() }
        return nil, errors.New("endpoint readiness failed")
    }
    if err := ctx.Err(); err != nil {
        _ = endpoint.Close()
        return nil, err
    }
    return endpoint, nil
}
