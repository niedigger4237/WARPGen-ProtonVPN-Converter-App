// SPDX-License-Identifier: GPL-3.0-or-later
// Same duration clock as NF Core S71 cf646ed9 (transport/masque).
package nfprobelite

import (
	"time"
	"unsafe"

	"golang.org/x/sys/windows"
)

// Go's Windows monotonic clock can give identical values for successive
// loopback phases. Only duration measurements use QPC. Deadlines, public
// timestamps and retry scheduling keep using the regular Go clock.
var (
	counterDLL   = windows.NewLazySystemDLL("kernel32.dll")
	queryCounter = counterDLL.NewProc("QueryPerformanceCounter")
	tickRate     = func() int64 {
		var hz int64
		ok, _, _ := counterDLL.NewProc("QueryPerformanceFrequency").Call(uintptr(unsafe.Pointer(&hz)))
		if ok == 0 || hz <= 0 || hz > 1<<32 {
			return 0
		}
		return hz
	}()
)

type probeStamp struct {
	wall time.Time
	tick int64
}

func probeNow() probeStamp {
	s := probeStamp{wall: time.Now()}
	if tickRate != 0 {
		ok, _, _ := queryCounter.Call(uintptr(unsafe.Pointer(&s.tick)))
		if ok == 0 {
			s.tick = 0
		}
	}
	return s
}

func (s probeStamp) Sub(start probeStamp) time.Duration {
	if tickRate == 0 || start.tick <= 0 || s.tick < start.tick {
		return s.wall.Sub(start.wall)
	}
	delta := s.tick - start.tick
	return time.Duration(delta/tickRate)*time.Second + time.Duration(delta%tickRate)*time.Second/time.Duration(tickRate)
}
