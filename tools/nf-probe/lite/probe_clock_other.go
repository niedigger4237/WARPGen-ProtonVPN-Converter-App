//go:build !windows

// SPDX-License-Identifier: GPL-3.0-or-later
// Same duration clock as NF Core S71 cf646ed9 (transport/masque).
package nfprobelite

import "time"

type probeStamp = time.Time

func probeNow() probeStamp { return time.Now() }
