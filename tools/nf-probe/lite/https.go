// SPDX-License-Identifier: GPL-3.0-or-later
package nfprobelite

import (
	"context"
	"errors"
	"io"
	"net"
	"net/http"
	"strconv"
	"time"

	"github.com/miekg/dns"
	M "github.com/sagernet/sing/common/metadata"
	N "github.com/sagernet/sing/common/network"
)

func httpsClient(exit N.Dialer, r *Resolver) *http.Client {
	return observedClient(exit, r, nil)
}

func observedClient(exit N.Dialer, r *Resolver, metrics *probeMetrics) *http.Client {
	return &http.Client{
		Timeout:       10 * time.Second,
		CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse },
		Transport: &http.Transport{
			TLSHandshakeTimeout: 3 * time.Second, ResponseHeaderTimeout: 3 * time.Second,
			DialContext: func(ctx context.Context, network, address string) (net.Conn, error) {
				host, port, err := net.SplitHostPort(address)
				if err != nil {
					return nil, err
				}
				p, err := strconv.ParseUint(port, 10, 16)
				if err != nil {
					return nil, err
				}
				if dest, err := numeric(host, uint16(p)); err == nil {
					return exit.DialContext(ctx, network, dest)
				}
				var last error
				for _, family := range []uint16{dns.TypeA, dns.TypeAAAA} {
					lookup := probeNow()
					ips, err := r.LookupIP(ctx, host, family)
					if err != nil {
						last = err
						continue
					}
					if len(ips) > 0 && metrics != nil {
						metrics.afterDNS(lookup)
					}
					for _, ip := range ips {
						conn, err := exit.DialContext(ctx, network, M.Socksaddr{Addr: ip, Port: uint16(p)})
						if err == nil {
							return conn, nil
						}
						last = err
						if ctx.Err() != nil {
							return nil, ctx.Err()
						}
					}
				}
				if last == nil {
					last = &net.DNSError{Err: "no tunnel address"}
				}
				return nil, last
			},
		},
	}
}

// Probe is an experimental standalone implementation; no fallback to Box
// or host DNS. The public facade redacts all returned errors.
func Probe(parent context.Context, raw []byte) (int64, error) {
	return ProbeWithMetrics(parent, raw, nil)
}
func ProbeWithMetrics(parent context.Context, raw []byte, report *string) (int64, error) {
	if report != nil {
		*report = ""
	}
	p, err := parseProbe(raw)
	if err != nil {
		return 0, err
	}
	ctx, cancel := context.WithTimeout(parent, 25*time.Second)
	defer cancel()
	exit, err := p.open(ctx)
	if err != nil {
		if ctx.Err() != nil {
			return 0, ctx.Err()
		}
		return 0, errors.New("CORE_CREATE")
	}
	defer func() { cancel(); _ = exit.Close() }()
	r, err := NewResolver(exit, p.dns)
	if err != nil {
		return 0, errConfig
	}
	metrics := newProbeMetrics(exit)
	client := observedClient(exit, r, metrics)
	defer client.CloseIdleConnections()
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, "https://www.gstatic.com/generate_204", nil)
	if err != nil {
		return 0, errConfig
	}
	start := time.Now()
	response, err := client.Do(req)
	if err != nil {
		return 0, err
	}
	defer response.Body.Close()
	if response.StatusCode != 204 {
		return 0, errors.New("HTTP_STATUS")
	}
	elapsed := max(1, time.Since(start).Milliseconds())
	if metrics != nil {
		// A successful numeric V1 result also admits a cache hit. Complete
		// both the HTTP body and the session check even without a V2 reader.
		if n, readErr := io.Copy(io.Discard, io.LimitReader(response.Body, 1)); readErr != nil || n != 0 {
			return 0, errors.New("HTTP_STATUS")
		}
		wire, err := metrics.verified(response.StatusCode)
		if err != nil {
			return 0, err
		}
		if report != nil {
			*report = wire
		}
	}
	return elapsed, nil
}
