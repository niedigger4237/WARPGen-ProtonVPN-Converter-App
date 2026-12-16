// SPDX-License-Identifier: GPL-3.0-or-later
package main

import (
    "encoding/json"
    "testing"
)

func TestValidate(t *testing.T) {
    const valid = `{"endpoints":[{"type":"wireguard","tag":"proxy"}],"route":{"final":"proxy"},"dns":{"servers":[{"type":"udp","tag":"d","detour":"proxy"}],"final":"d"},"log":{"disabled":true}}`
    if err := validate([]byte(valid)); err != nil { t.Fatal(err) }
    for _, change := range []func(map[string]any){
        func(m map[string]any) { m["inbounds"] = []any{} },
        func(m map[string]any) { m["outbounds"] = []any{map[string]any{"type":"direct","tag":"direct"}} },
        func(m map[string]any) { m["route"] = map[string]any{"final":"direct"} },
        func(m map[string]any) { m["log"] = map[string]any{"disabled":false} },
        func(m map[string]any) { m["dns"] = map[string]any{} },
    } {
        var m map[string]any
        if err := json.Unmarshal([]byte(valid), &m); err != nil { t.Fatal(err) }
        change(m)
        b, _ := json.Marshal(m)
        if validate(b) == nil { t.Fatal("accepted unsafe config") }
    }
}
