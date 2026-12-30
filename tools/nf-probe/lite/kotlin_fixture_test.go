// SPDX-License-Identifier: GPL-3.0-or-later
package nfprobelite

import (
 "os"
 "strconv"
 "path/filepath"
 "testing"
 "github.com/sagernet/sing-box/log"
)

// No network, no credentials in output. The inputs are emitted by Kotlin
// exporters and the exact probe-envelope function used in the application.
func TestKotlinProbeFixtures(t *testing.T) {
 dir:=os.Getenv("WPTOOLKIT_LITE_FIXTURES")
 if dir=="" {t.Skip("Kotlin fixture directory not supplied")}
 t.Run("generated WARP",func(t *testing.T){ checkAdaptiveExports(t,dir) })
 logger:=log.NewNOPFactory().Logger()
 t.Run("adaptive standalone MASQUE",func(t *testing.T){
  for i:=0;i<15;i++{
   raw,err:=os.ReadFile(filepath.Join(dir,"candidate-"+strconv.Itoa(i)+".json"))
   if err!=nil{t.Fatal("candidate missing")}
   p,err:=parseProbe(raw)
   clear(raw)
   if err!=nil||p.outerMASQUE==nil||p.inner!=nil||p.outerWG!=nil||p.dns.Addr.String()!="1.1.1.1"{
    t.Fatalf("invalid graph for candidate %d",i)
   }
   if _,err:=p.outerMASQUE.options(t.Context(),logger,numericUnderlay{});err!=nil{
    t.Fatalf("rejected MASQUE candidate %d",i)
   }
  }
 })
 for _,kind:=range []string{"awg","awg-QUIC","awg-CHROME","awg-FIREFOX","awg-DNS","awg-STUN","awg-SIP","masque-h2","masque-h3","masque-auto"}{
  for _,stage:=range []string{"outer","chain"}{
   t.Run(kind+"/"+stage,func(t *testing.T){
    raw,err:=os.ReadFile(filepath.Join(dir,kind+"-"+stage+".json"));if err!=nil{t.Fatal("fixture missing")}
    defer clear(raw)
    p,err:=parseProbe(raw);if err!=nil{t.Fatal("Kotlin probe configuration rejected")}
    if stage=="chain"{
     if p.inner==nil||p.inner.Amnezia!=nil||p.inner.MTU!=1408||p.inner.Peers[0].PersistentKeepaliveInterval!=25||p.inner.Peers[0].PreSharedKey==""||p.dns.Addr.String()!="10.2.0.1"{t.Fatal("inner options lost")}
    }
    if kind[:3]=="awg" {
     n:=p.outerWG;if stage=="outer"{n=p.inner}
     if n==nil||n.Amnezia==nil||n.options(logger,numericUnderlay{}).Amnezia==nil{t.Fatal("AWG options missing")}
    }else{
     n:=p.outerMASQUE
     if n==nil||n.H2!=(kind=="masque-h2")||n.Auto!=(kind=="masque-auto"){t.Fatal("MASQUE mode mismatch")}
     if _,err:=n.options(t.Context(),logger,numericUnderlay{});err!=nil{t.Fatal("MASQUE credentials rejected")}
    }
   })
  }
 }
 for _, tc := range []struct{ name, protocol, browser string }{
  {"QUIC", "quic", ""}, {"CHROME", "quic", "chrome"}, {"FIREFOX", "quic", "firefox"},
  {"DNS", "dns", ""}, {"STUN", "stun", ""}, {"SIP", "sip", ""},
 } {
  t.Run("standalone/"+tc.name, func(t *testing.T) {
   raw, err := os.ReadFile(filepath.Join(dir, "standalone-"+tc.name+".json"))
   if err != nil { t.Fatal("standalone fixture missing") }
   defer clear(raw)
   p, err := parseProbe(raw)
   if err != nil || p.inner == nil || p.outerWG != nil || p.outerMASQUE != nil {
    t.Fatal("invalid standalone graph")
   }
   n := p.inner
   peer := n.Peers[0]
   if n.MTU != 1340 || peer.Port != 1224 || peer.PersistentKeepaliveInterval != 17 ||
    peer.PreSharedKey == "" || peer.Address != "192.0.2.10" || p.dns.Addr.String() != "10.2.0.1" {
    t.Fatal("standalone peer options lost")
   }
   a := n.options(logger, numericUnderlay{}).Amnezia
   domain := "example.org"
   if tc.name == "STUN" { domain = "" }
   if a == nil || a.IP != tc.protocol || a.IB != tc.browser || a.ID != domain || a.I1 != "" ||
    a.I2 != "<r 2>" || a.I3 != "<r 3>" || a.I4 != "<r 4>" || a.I5 != "<r 5>" {
    t.Fatal("standalone masking options lost")
   }
  })
 }
}
