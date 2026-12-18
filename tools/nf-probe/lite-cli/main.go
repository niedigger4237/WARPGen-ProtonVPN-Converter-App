// SPDX-License-Identifier: GPL-3.0-or-later
package main

import (
    "fmt"
    "io"
    "os"
    nfprobe "github.com/sagernet/sing-box/nfprobeliteapi"
)

func main() {
    if len(os.Args) == 2 && os.Args[1] == "--self-test" {
        fmt.Println(nfprobe.Version())
        return
    }
    if len(os.Args) != 1 { os.Exit(2) }
    raw, err := io.ReadAll(io.LimitReader(os.Stdin, 262145))
    if err != nil || len(raw) > 262144 { os.Exit(2) }
    defer clear(raw)
    ms, err := nfprobe.NewSession().Run(string(raw))
    if err != nil { fmt.Printf("WP_NF_PROBE_V1 ERR %s\n", err.Error()); os.Exit(1) }
    fmt.Printf("WP_NF_PROBE_V1 %d\n", ms)
}
