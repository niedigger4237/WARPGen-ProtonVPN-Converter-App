// SPDX-License-Identifier: GPL-3.0-or-later
package nfprobe

import (
    "context"

    box "github.com/sagernet/sing-box"
    "github.com/sagernet/sing-box/adapter/certificate"
    "github.com/sagernet/sing-box/adapter/endpoint"
    "github.com/sagernet/sing-box/adapter/inbound"
    "github.com/sagernet/sing-box/adapter/outbound"
    "github.com/sagernet/sing-box/adapter/provider"
    serviceRegistry "github.com/sagernet/sing-box/adapter/service"
    "github.com/sagernet/sing-box/dns"
    "github.com/sagernet/sing-box/dns/transport"
    "github.com/sagernet/sing-box/dns/transport/local"
    "github.com/sagernet/sing-box/protocol/direct"
    "github.com/sagernet/sing-box/protocol/masque"
    "github.com/sagernet/sing-box/protocol/wireguard"
)

// Only the registries needed by the existing probe configuration contract.
// Keep the same NF Core Box, transports and userspace stack; do not change
// network behavior or introduce a second protocol implementation.
func probeContext(ctx context.Context) context.Context {
    out := outbound.NewRegistry()
    direct.RegisterOutbound(out) // core internal default, not a permitted probe exit
    masque.RegisterOutbound(out)
    ep := endpoint.NewRegistry()
    wireguard.RegisterEndpoint(ep)
    dnsRegistry := dns.NewTransportRegistry()
    transport.RegisterUDP(dnsRegistry)
    local.RegisterTransport(dnsRegistry) // required by the Box default DNS constructor
    return box.Context(ctx, inbound.NewRegistry(), out, ep, provider.NewRegistry(),
        dnsRegistry, serviceRegistry.NewRegistry(), certificate.NewRegistry())
}
