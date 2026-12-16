// SPDX-License-Identifier: GPL-3.0-or-later
package nfprobelite

import (
    "context"
    "errors"
    "net"

    "github.com/sagernet/sing-box/transport/masque"
    "github.com/sagernet/sing/common/logger"
)

// OpenMASQUE owns no enrollment or DNS service. The caller supplies an
// authenticated TLS configuration and explicit numeric underlay endpoints.
// Start initializes the local stack; it does not promise a CONNECT session.
func OpenMASQUE(ctx context.Context, log logger.ContextLogger, options masque.TunnelOptions) (*masque.Tunnel, error) {
    if err := ctx.Err(); err != nil { return nil, err }
    if options.System || options.Dialer == nil || options.TLSConfig == nil || log == nil ||
        len(options.Address) == 0 {
        return nil, errors.New("unsupported standalone MASQUE options")
    }
    validTCP := func(a *net.TCPAddr) bool {
        return a != nil && a.IP.To16() != nil && !a.IP.IsUnspecified() && a.Port > 0 && a.Port <= 65535
    }
    if options.UseHTTP2 {
        a, ok := options.Endpoint.(*net.TCPAddr)
        if !ok || !validTCP(a) || options.HTTP2Fallback != nil {
            return nil, errors.New("invalid H2 endpoint")
        }
    } else {
        a, ok := options.Endpoint.(*net.UDPAddr)
        if !ok || a == nil || a.IP.To16() == nil || a.IP.IsUnspecified() || a.Port <= 0 || a.Port > 65535 ||
            (options.HTTP2Fallback != nil && !validTCP(options.HTTP2Fallback)) {
            return nil, errors.New("invalid H3 endpoint")
        }
    }
    tunnel, err := masque.NewTunnel(ctx, log, options)
    if err != nil { return nil, errors.New("MASQUE create failed") }
    if err := tunnel.Start(true); err != nil {
        _ = tunnel.Close()
        return nil, errors.New("MASQUE start failed")
    }
    if err := ctx.Err(); err != nil {
        _ = tunnel.Close()
        return nil, err
    }
    return tunnel, nil
}
