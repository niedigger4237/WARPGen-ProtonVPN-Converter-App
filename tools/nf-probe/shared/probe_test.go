// SPDX-License-Identifier: GPL-3.0-or-later
package nfprobe

import (
    "encoding/json"
    "context"
    "errors"
    "net"
    "crypto/x509"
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

func TestSessionIsOneShotAndCancellationIsRedacted(t *testing.T) {
    s := NewSession()
    s.Cancel()
    if _, err := s.Run("private fixture"); err == nil || err.Error() != "CANCELLED" {
        t.Fatal("cancelled session accepted")
    }
    if _, err := s.Run("private fixture"); err == nil || err.Error() != "INVALID_CONFIG" {
        t.Fatal("session accepted second run")
    }
    fresh := NewSession()
    if _, err := fresh.Run("private fixture"); err == nil || err.Error() != "INVALID_CONFIG" {
        t.Fatal("unsafe error returned")
    }
    if Version() != "WP_NF_PROBE_V1" { t.Fatal("wrong version") }
}

func TestNetworkCodesDoNotExposeErrorText(t *testing.T) {
    for _, item := range []struct { err error; want string }{
        {context.DeadlineExceeded, "TIMEOUT"},
        {context.Canceled, "CANCELLED"},
        {&net.DNSError{Err:"secret", Name:"private.example"}, "DNS"},
        {x509.UnknownAuthorityError{}, "TLS"},
        {errors.New("secret"), "NETWORK"},
    } {
        if got := networkCode(item.err); got != item.want { t.Fatal("unexpected error code", got) }
    }
}
