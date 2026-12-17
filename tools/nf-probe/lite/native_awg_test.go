// SPDX-License-Identifier: GPL-3.0-or-later
package nfprobelite

import (
	"strings"
	"testing"
)

func TestLiteNativeProfiles(t *testing.T) {
	for _, tc := range []struct{ protocol, browser string }{
		{"quic", ""}, {"quic", "chrome"}, {"quic", "firefox"}, {"dns", ""}, {"stun", ""}, {"sip", ""},
	} {
		t.Run(tc.protocol+tc.browser, func(t *testing.T) {
			domain := "example.org"
			fields := "\"ip\":\"" + tc.protocol + "\""
			if tc.protocol == "stun" {
				domain = ""
			} else {
				fields += `,"id":"example.org"`
			}
			if tc.browser != "" {
				fields += `,"ib":"` + tc.browser + `"`
			}
			raw := strings.Replace(fixture, `"tag":"proxy"`, `"tag":"proxy","amnezia":{`+fields+`}`, 1)
			parsed, err := parseProbe([]byte(raw))
			if err != nil {
				t.Fatal(err)
			}
			a := parsed.inner.options(nil, nil).Amnezia
			if a == nil || a.IP != tc.protocol || a.IB != tc.browser || a.ID != domain || a.I1 != "" {
				t.Fatal("native fields lost")
			}
			testStandaloneLoopback(t, a, false)
		})
	}
}
