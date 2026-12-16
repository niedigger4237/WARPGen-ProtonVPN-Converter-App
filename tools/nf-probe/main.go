// SPDX-License-Identifier: GPL-3.0-or-later
// Built inside the pinned NF Core Go module; never a general-purpose VPN launcher.
package main

import (
    "context"
    "encoding/json"
    "errors"
    "fmt"
    "io"
    "net/http"
    "os"
    "time"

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

func probe(raw []byte) (int64, error) {
    if err := validate(raw); err != nil { return 0, err }
    ctx, cancel := context.WithTimeout(include.Context(context.Background()), 25*time.Second)
    defer cancel()
    var options option.Options
    if err := options.UnmarshalJSONContext(ctx, raw); err != nil { return 0, err }
    instance, err := box.New(box.Options{Context: ctx, Options: options})
    if err != nil { return 0, err }
    defer instance.Close()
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

func main() {
    if len(os.Args) == 2 && os.Args[1] == "--self-test" {
        fmt.Println("WP_NF_PROBE_V1")
        return
    }
    if len(os.Args) != 1 { os.Exit(2) }
    raw, err := io.ReadAll(io.LimitReader(os.Stdin, maxConfig+1))
    if err != nil { os.Exit(2) }
    defer clear(raw)
    ms, err := probe(raw)
    if err != nil { os.Exit(1) } // Never print credential-bearing native errors.
    fmt.Printf("WP_NF_PROBE_V1 %d\n", ms)
}
