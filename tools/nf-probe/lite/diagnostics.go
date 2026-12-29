// SPDX-License-Identifier: GPL-3.0-or-later
package nfprobelite

import (
	"errors"
	"strconv"
	"sync"

	"github.com/sagernet/sing-box/adapter"
	"github.com/sagernet/sing-box/transport/masque"
)

type probeMetrics struct {
	tunnel      *masque.Tunnel
	mu          sync.Mutex
	start       probeStamp
	observation masque.ProbeObservation
}

func newProbeMetrics(exit ownedDialer) *probeMetrics {
	if c, ok := exit.(*Chain); ok {
		exit = c.outer
	}
	if t, ok := exit.(*masque.Tunnel); ok {
		return &probeMetrics{tunnel: t}
	}
	return nil
}

func (m *probeMetrics) afterDNS(lookup probeStamp) {
	m.mu.Lock()
	defer m.mu.Unlock()
	now := probeNow()
	m.observation = masque.ProbeObservation{SessionID: m.tunnel.SessionDiagnostics().SessionID, DNS: now.Sub(lookup), DNSPassed: true}
	m.start = now
}

// A positive latency is itself a cache admission signal in V1. A successful
// HTTP exchange must not mask a replacement tunnel or an incomplete probe.
func (m *probeMetrics) verified(status int) (string, error) {
	wire := m.finish(status)
	if wire == "" {
		return "", errors.New("NETWORK")
	}
	return wire, nil
}

func (m *probeMetrics) finish(status int) string {
	m.mu.Lock()
	defer m.mu.Unlock()
	if !m.observation.DNSPassed || m.observation.SessionID != 1 {
		return ""
	}
	obs := m.observation
	obs.HTTPS = probeNow().Sub(m.start)
	obs.HTTPSCompleted = true
	obs.HTTPStatus = status
	report := m.tunnel.ProbeDiagnostics(obs)
	if report.Outcome != "verified" {
		return ""
	}
	return sessionMetrics(report.Session, report.DNSNS, report.HTTPSNS)
}

// Numeric allowlist only. The probe and Hub use identical field order.
// Omit unavailable phases at the UI, never synthesize an observed duration.
func sessionMetrics(d adapter.NFMasqueSessionDiagnostics, dns, https int64) string {
	if d.Version != 2 || d.State != "session_published" || d.ConnectStatus != 200 || d.SessionID <= 0 || (d.HTTPMajor != 2 && d.HTTPMajor != 3) {
		return ""
	}
	t := d.Timings
	result := strconv.Itoa(int(d.HTTPMajor))
	for _, ns := range [...]int64{t.OuterNS, t.TCPNS, t.QUICNS, t.TLSNS, t.HTTPInitNS, t.ConnectIPNS, t.ReadyNS, t.AttemptNS, t.SetupNS, t.FirstWriteNS, t.FirstReadNS, dns, https} {
		if ns < 0 {
			return ""
		}
		result += "," + strconv.FormatInt(ns, 10)
	}
	return "2," + result
}
