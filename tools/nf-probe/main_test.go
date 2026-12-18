// SPDX-License-Identifier: GPL-3.0-or-later
package main

import (
    "testing"
    "github.com/sagernet/sing-box/nfprobe"
)

func TestProtocol(t *testing.T) {
    if nfprobe.Version() != "WP_NF_PROBE_V1" { t.Fatal("protocol mismatch") }
}
