// SPDX-License-Identifier: GPL-3.0-or-later
package nfprobeliteapi

import (
 "context"
 "errors"
 "net"
 "crypto/tls"
 "crypto/x509"
 "sync"
 "github.com/sagernet/sing-box/nfprobelite"
)
const maxConfig=262144
// Only classify typed errors; never print or retain their text.
func networkCode(err error) string {
    if errors.Is(err, context.Canceled) { return "CANCELLED" }
    if errors.Is(err, context.DeadlineExceeded) { return "TIMEOUT" }
    var dnsErr *net.DNSError
    if errors.As(err, &dnsErr) { return "DNS" }
    var netErr net.Error
    if errors.As(err, &netErr) && netErr.Timeout() { return "TIMEOUT" }
    var tlsErr *tls.CertificateVerificationError
    var unknownCA x509.UnknownAuthorityError
    var recordErr tls.RecordHeaderError
    if errors.As(err, &tlsErr) || errors.As(err, &unknownCA) || errors.As(err, &recordErr) { return "TLS" }
    return "NETWORK"
}

// Version is a non-network ABI smoke test.
func Version() string { return "WP_NF_PROBE_V1" }

// Session owns one cancelable native instance; it cannot be reused.
type Session struct {
    mu sync.Mutex
    ctx context.Context
    cancel context.CancelFunc
    used bool
}

func NewSession() *Session {
    ctx, cancel := context.WithCancel(context.Background())
    return &Session{ctx: ctx, cancel: cancel}
}

func (s *Session) Cancel() { s.cancel() }

func (s *Session) Run(config string) (latency int64, err error) {
    defer func() {
        if recover() != nil { latency = 0; err = errors.New("NATIVE_FAILURE") }
    }()
    s.mu.Lock()
    if s.used { s.mu.Unlock(); return 0, errors.New("INVALID_CONFIG") }
    s.used = true
    s.mu.Unlock()
    defer s.Cancel()
    if s.ctx.Err() != nil { return 0, errors.New("CANCELLED") }
    if len(config) == 0 || len(config) > maxConfig { return 0, errors.New("INVALID_CONFIG") }
    raw := []byte(config)
    defer clear(raw)
    ms, e := nfprobelite.Probe(s.ctx, raw)
    if s.ctx.Err() != nil { return 0, errors.New("CANCELLED") }
    if e != nil {
        switch e.Error() {
        case "INVALID_CONFIG","CORE_CREATE","HTTP_STATUS": return 0,errors.New(e.Error())
        default: return 0,errors.New(networkCode(e))
        }
    }
    return ms, nil
}
