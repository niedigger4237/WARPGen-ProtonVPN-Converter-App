// SPDX-License-Identifier: GPL-3.0-or-later
package nfprobe

import (
    "context"
    "testing"

    "github.com/sagernet/sing-box/option"
)

func TestMinimalRegistryDecodesSupportedProbeTypes(t *testing.T) {
    ctx := probeContext(context.Background())
    for _, fixture := range []string{
        `{"endpoints":[{"type":"wireguard","tag":"proxy"}],"route":{"final":"proxy"},"dns":{"servers":[{"type":"udp","tag":"d","server":"1.1.1.1","detour":"proxy"}],"final":"d"},"log":{"disabled":true}}`,
        `{"outbounds":[{"type":"masque","tag":"warp-outer"}],"endpoints":[{"type":"wireguard","tag":"proxy","detour":"warp-outer"}],"route":{"final":"proxy"},"dns":{"servers":[{"type":"udp","tag":"d","server":"1.1.1.1","detour":"proxy"}],"final":"d"},"log":{"disabled":true}}`,
        `{"endpoints":[{"type":"wireguard","tag":"warp-outer","amnezia":{"jc":4,"jmin":40,"jmax":70}},{"type":"wireguard","tag":"proxy","detour":"warp-outer"}],"route":{"final":"proxy"},"dns":{"servers":[{"type":"udp","tag":"d","server":"1.1.1.1","detour":"proxy"}],"final":"d"},"log":{"disabled":true}}`,
        `{"outbounds":[{"type":"masque","tag":"proxy"}],"route":{"final":"proxy"},"dns":{"servers":[{"type":"udp","tag":"d","server":"1.1.1.1","detour":"proxy"}],"final":"d"},"log":{"disabled":true}}`,
    } {
        if err := validate([]byte(fixture)); err != nil { t.Fatal(err) }
        var opts option.Options
        if err := opts.UnmarshalJSONContext(ctx, []byte(fixture)); err != nil { t.Fatal(err) }
    }
}

func TestMinimalRegistryDoesNotDecodeUnrelatedProtocols(t *testing.T) {
    for _, fixture := range []string{
        `{"outbounds":[{"type":"vless","tag":"other"}]}`,
        `{"inbounds":[{"type":"mixed","tag":"listener"}]}`,
    } {
        var opts option.Options
        if opts.UnmarshalJSONContext(probeContext(context.Background()), []byte(fixture)) == nil {
            t.Fatal("unrelated protocol registered")
        }
    }
}
