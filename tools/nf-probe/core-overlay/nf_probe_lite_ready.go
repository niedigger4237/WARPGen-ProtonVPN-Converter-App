//go:build nf_probe_lite && with_gvisor

// SPDX-License-Identifier: GPL-3.0-or-later
package wireguard

import (
	"errors"
	"net"
	"net/netip"

	"github.com/sagernet/gvisor/pkg/tcpip"
	"github.com/sagernet/gvisor/pkg/tcpip/adapters/gonet"
	"github.com/sagernet/gvisor/pkg/tcpip/header"
	tun "github.com/sagernet/sing-tun"
)

// EnsureProbeUserspaceReady is used only by the experimental standalone host.
// EventUp is asynchronous: IpcSet may return while the event worker has not
// called Up. Up serializes with the event worker and is idempotent when already
// up. Call after Start and before publishing the endpoint to a caller.
// This guarantees local readiness, not a remote authenticated handshake.
func (e *Endpoint) EnsureProbeUserspaceReady() error {
	e.stateAccess.Lock()
	defer e.stateAccess.Unlock()
	if e.options.System {
		return errors.New("probe requires userspace endpoint")
	}
	if e.closed || e.managed != nil || e.device == nil {
		return net.ErrClosed
	}
	if err := e.options.Context.Err(); err != nil {
		return err
	}
	return e.device.Up()
}

// ListenProbeTestTCP binds a listener to the userspace stack, never the OS.
// Only local integration fixtures use this; not part of the mobile API.
func (e *Endpoint) ListenProbeTestTCP(address netip.AddrPort) (net.Listener, error) {
	e.stateAccess.Lock()
	defer e.stateAccess.Unlock()
	if e.closed || e.managed != nil || e.device == nil {
		return nil, net.ErrClosed
	}
	dev, ok := e.tunDevice.(*stackDevice)
	if !ok || !address.Addr().Is4() || address.Addr() != dev.Inet4Address() {
		return nil, errors.New("invalid test listener")
	}
	return gonet.ListenTCP(dev.stack, tcpip.FullAddress{NIC: tun.DefaultNIC, Addr: tun.AddressFromAddr(address.Addr()), Port: address.Port()}, header.IPv4ProtocolNumber)
}
