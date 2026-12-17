// SPDX-License-Identifier: GPL-3.0-or-later
package nfprobelite

import (
 "os"
 "path/filepath"
 "testing"
 "github.com/sagernet/sing-box/log"
)

// No network, no credentials in output. The inputs are emitted by Kotlin
// exporters and the exact probe-envelope function used in the application.
func TestKotlinProbeFixtures(t *testing.T) {
 dir:=os.Getenv("WPTOOLKIT_LITE_FIXTURES")
 if dir=="" {t.Skip("Kotlin fixture directory not supplied")}
 logger:=log.NewNOPFactory().Logger()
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
}
