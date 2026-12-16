//go:build nf_probe_lite

// SPDX-License-Identifier: GPL-3.0-or-later
package wireguard

import (
    "errors"
    "net"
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
    if e.device == nil {
        return net.ErrClosed
    }
    if err := e.options.Context.Err(); err != nil {
        return err
    }
    return e.device.Up()
}
