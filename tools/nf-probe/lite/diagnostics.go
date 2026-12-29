// SPDX-License-Identifier: GPL-3.0-or-later
package nfprobelite

import (
	"strconv"
	"sync"
	"time"

	"github.com/sagernet/sing-box/adapter"
	"github.com/sagernet/sing-box/transport/masque"
)

type probeMetrics struct {
	tunnel      *masque.Tunnel
	mu          sync.Mutex
	start       time.Time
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

func (m *probeMetrics) afterDNS(lookup time.Time) {
	m.mu.Lock()
	defer m.mu.Unlock()
	now := time.Now()
	m.observation = masque.ProbeObservation{SessionID: m.tunnel.SessionDiagnostics().SessionID, DNS: now.Sub(lookup), DNSPassed: true}
	m.start = now
}

func (m *probeMetrics) finish(status int) string {
	m.mu.Lock()
	defer m.mu.Unlock()
	if m.start.IsZero() {
		return ""
	}
	obs := m.observation
	obs.HTTPS = time.Since(m.start)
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
