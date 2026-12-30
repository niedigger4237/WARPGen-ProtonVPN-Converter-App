// SPDX-License-Identifier: GPL-3.0-or-later
package nfprobelite

import (
	"fmt"
	"net"
	"os"
	"path/filepath"
	"testing"

	"github.com/sagernet/sing-box/log"
)

// Exercise the real endpoint constructor and readiness barrier. Never send
// datagrams to the vendor addresses present in generated configurations.
type offlineSocket struct{ net.PacketConn }

func (offlineSocket) WriteTo(b []byte, _ net.Addr) (int, error) { return len(b), nil }

func checkAdaptiveExports(t *testing.T, dir string) {
	logger := log.NewNOPFactory().Logger()
	for _, group := range []struct {
		name  string
		count int
	}{{"adaptive-awg", 16}, {"fixed-h2", 6}} {
		for i := 0; i < group.count; i++ {
			t.Run(fmt.Sprintf("%s-%d", group.name, i), func(t *testing.T) {
				name := fmt.Sprintf("%s-%d.json", group.name, i)
				raw, err := os.ReadFile(filepath.Join(dir, name))
				if err != nil {
					t.Fatal("missing Kotlin export")
				}
				defer clear(raw)
				graph, err := parseProbe(raw)
				if err != nil {
					t.Fatal("probe envelope rejected")
				}
				if group.name == "fixed-h2" {
					n := graph.outerMASQUE
					if n == nil || !n.H2 || n.Auto || graph.inner != nil {
						t.Fatal("lost forced HTTP/2")
					}
					if _, err := n.options(t.Context(), logger, numericUnderlay{}); err != nil {
						t.Fatal("H2 options rejected")
					}
					return
				}
				if graph.inner == nil || graph.inner.Amnezia == nil || graph.outerWG != nil || graph.outerMASQUE != nil {
					t.Fatal("expected a single AWG endpoint")
				}
				c, err := net.ListenPacket("udp4", "127.0.0.1:0")
				if err != nil {
					t.Fatal("loopback unavailable")
				}
				defer c.Close()
				route := &loopbackUnderlay{socket: offlineSocket{c}}
				options := graph.inner.options(logger, route)
				route.peer = options.Peers[0].Endpoint
				endpoint, err := OpenWireGuard(t.Context(), options)
				if err != nil {
					t.Fatal("AWG endpoint rejected")
				}
				if err := endpoint.Close(); err != nil {
					t.Fatal("AWG shutdown failed")
				}
			})
		}
	}
}
