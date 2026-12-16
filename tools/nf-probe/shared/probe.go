// SPDX-License-Identifier: GPL-3.0-or-later
// Built inside the pinned NF Core Go module; never a general-purpose VPN launcher.
package nfprobe

import (
    "context"
    "encoding/json"
    "errors"
    "net/http"
    "time"
    "sync"

    box "github.com/sagernet/sing-box"
    "github.com/sagernet/sing-box/boxapi"
    "github.com/sagernet/sing-box/include"
    "github.com/sagernet/sing-box/option"
)

const maxConfig = 262144
const testURL = "https://www.gstatic.com/generate_204"

type node struct {
    Type string `json:"type"`
    Tag string `json:"tag"`
    Detour string `json:"detour"`
    System bool `json:"system"`
}

func validate(raw []byte) error {
    var root map[string]json.RawMessage
    if len(raw) == 0 || len(raw) > maxConfig || json.Unmarshal(raw, &root) != nil {
        return errors.New("invalid config")
    }
    for key := range root {
        switch key {
        case "endpoints", "outbounds", "route", "dns", "log":
        default: return errors.New("unsupported config")
        }
    }
    var route map[string]string
    if json.Unmarshal(root["route"], &route) != nil || len(route) != 1 || route["final"] != "proxy" {
        return errors.New("invalid route")
    }
    nodes := make(map[string]node)
    for _, key := range []string{"endpoints", "outbounds"} {
        if root[key] == nil { continue }
        var items []node
        if json.Unmarshal(root[key], &items) != nil { return errors.New("invalid nodes") }
        for _, n := range items {
            if n.System || (n.Type != "wireguard" && n.Type != "masque") || (n.Tag != "proxy" && n.Tag != "warp-outer") {
                return errors.New("invalid node")
            }
            if _, ok := nodes[n.Tag]; ok { return errors.New("duplicate node") }
            nodes[n.Tag] = n
        }
    }
    exit, ok := nodes["proxy"]
    if !ok { return errors.New("missing exit") }
    if len(nodes) == 1 {
        if exit.Detour != "" { return errors.New("invalid outer") }
    } else if len(nodes) != 2 || exit.Type != "wireguard" || exit.Detour != "warp-outer" || nodes["warp-outer"].Detour != "" {
        return errors.New("invalid chain")
    }
    var dns struct { Servers []node `json:"servers"`; Final string `json:"final"` }
    if json.Unmarshal(root["dns"], &dns) != nil || len(dns.Servers) == 0 { return errors.New("missing dns") }
    final := false
    for _, s := range dns.Servers {
        if s.Type != "udp" || s.Detour != "proxy" { return errors.New("invalid dns") }
        final = final || s.Tag == dns.Final
    }
    if !final || dns.Final == "" { return errors.New("invalid dns final") }
    var log map[string]bool
    if json.Unmarshal(root["log"], &log) != nil || !log["disabled"] { return errors.New("logging must be disabled") }
    return nil
}

func probe(parent context.Context, raw []byte) (int64, error) {
    if err := validate(raw); err != nil { return 0, err }
    ctx, cancel := context.WithTimeout(include.Context(parent), 25*time.Second)
    defer cancel()
    var options option.Options
    if err := options.UnmarshalJSONContext(ctx, raw); err != nil { return 0, err }
    instance, err := box.New(box.Options{Context: ctx, Options: options})
    if err != nil { return 0, err }
    defer func() { cancel(); _ = instance.Close() }()
    if err = instance.Start(); err != nil { return 0, err }
    if instance.Outbound().Default() == nil || instance.Outbound().Default().Tag() != "proxy" {
        return 0, errors.New("unexpected exit")
    }
    client := boxapi.CreateProxyHttpClient(instance, nil)
    defer client.CloseIdleConnections()
    client.Timeout = 10*time.Second
    client.CheckRedirect = func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse }
    req, err := http.NewRequestWithContext(ctx, http.MethodGet, testURL, nil)
    if err != nil { return 0, err }
    started := time.Now()
    response, err := client.Do(req)
    if err != nil { return 0, err }
    response.Body.Close()
    if response.StatusCode != http.StatusNoContent { return 0, errors.New("unexpected status") }
    return max(1, time.Since(started).Milliseconds()), nil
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
        if recover() != nil { latency = 0; err = errors.New("native probe failed") }
    }()
    s.mu.Lock()
    if s.used { s.mu.Unlock(); return 0, errors.New("session already used") }
    s.used = true
    s.mu.Unlock()
    defer s.Cancel()
    if s.ctx.Err() != nil { return 0, errors.New("native probe cancelled") }
    if len(config) == 0 || len(config) > maxConfig { return 0, errors.New("invalid config") }
    raw := []byte(config)
    defer clear(raw)
    ms, e := probe(s.ctx, raw)
    if e != nil || s.ctx.Err() != nil { return 0, errors.New("native probe failed") }
    return ms, nil
}
