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

func TestLiteStandaloneJunkAndRanges(t *testing.T) {
	raw := strings.Replace(fixture, `"tag":"proxy"`, `"tag":"proxy","amnezia":{"ip":"quic","id":"example.org","jc":4,"jmin":10,"jmax":20,"i2":"<r 32>","i5":"<r 128>","rekey_timeout":"6-9","max_handshake_attempts":"18"}`, 1)
	parsed, err := parseProbe([]byte(raw))
	if err != nil {
		t.Fatal(err)
	}
	a := parsed.inner.options(nil, nil).Amnezia
	if a == nil || a.JC != 4 || a.JMin != 10 || a.JMax != 20 || a.I2 != "<r 32>" || a.I5 != "<r 128>" || a.I1 != "" || a.RekeyTimeout == nil || a.MaxHandshakeAttempts == nil {
		t.Fatal("standalone AWG options lost")
	}
}
