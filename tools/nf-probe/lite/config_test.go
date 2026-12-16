// SPDX-License-Identifier: GPL-3.0-or-later
package nfprobelite
import (
 "testing"
 "strings"
)
const fixture=`{"endpoints":[{"type":"wireguard","tag":"proxy","address":["10.0.0.2/32"],"private_key":"fixture","peers":[{"address":"192.0.2.1","port":51820,"public_key":"fixture","allowed_ips":["0.0.0.0/0"]}]}],"route":{"final":"proxy"},"dns":{"servers":[{"type":"udp","tag":"dns","server":"192.0.2.53","detour":"proxy"}],"final":"dns"},"log":{"disabled":true}}`
func TestLiteConfigContract(t *testing.T){
 if _,err:=parseProbe([]byte(fixture));err!=nil{t.Fatal(err)}
 for _,v:=range []string{
  strings.Replace(fixture,"192.0.2.1","peer.example",1),
  strings.Replace(fixture,"192.0.2.53","dns.example",1),
  strings.Replace(fixture,`"detour":"proxy"`,`"detour":"direct"`,1),
  strings.Replace(fixture,`"tag":"proxy"`,`"tag":"proxy","system":true`,1),
  strings.Replace(fixture,`"tag":"proxy"`,`"tag":"proxy","unknown":true`,1),
 }{if _,err:=parseProbe([]byte(v));err==nil{t.Fatal("unsafe configuration accepted")}}
}
