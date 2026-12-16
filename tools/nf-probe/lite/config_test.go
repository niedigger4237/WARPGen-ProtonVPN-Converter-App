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

func TestLiteRejectsAmbiguousJSON(t *testing.T) {
 for _, v := range []string{
  strings.Replace(fixture, `"final":"proxy"`, `"final":"direct","final":"proxy"`, 1),
  strings.Replace(fixture, `"tag":"proxy"`, `"tag":"proxy","tag":"proxy"`, 1),
  strings.Replace(fixture, `"tag":"proxy"`, `"tag":"proxy","TAG":"proxy"`, 1),
  strings.Replace(fixture, `"tag":"proxy"`, `"TAG":"proxy"`, 1),
  strings.Replace(fixture, `"port":51820`, `"port":51820,"po\u0072t":51820`, 1),
  strings.Replace(fixture, `"public_key":"fixture"`, `"public_key":"fixture","unexpected":false`, 1),
  strings.Replace(fixture, `"private_key":"fixture"`, `"private_key":null`, 1),
  strings.Replace(fixture, `"192.0.2.1"`, `"fe80::1%eth0"`, 1),
  strings.Replace(fixture, `"192.0.2.1"`, `"::ffff:192.0.2.1"`, 1),
  fixture + "{}",
 } {
  if _,err:=parseProbe([]byte(v));err!=errConfig { t.Fatal("ambiguous configuration accepted") }
 }
 if _,err:=parseProbe([]byte(strings.Replace(fixture,"192.0.2.1","2001:db8::1",1)));err!=nil {t.Fatal("numeric IPv6 rejected")}
}
func TestLiteWireGuardOptionsParity(t *testing.T) {
 raw:=strings.Replace(fixture,`"private_key":"fixture"`,`"private_key":"fixture","mtu":1280,"amnezia":{"jc":3,"jmin":10,"jmax":20,"s1":16,"s2":12,"s3":4,"s4":8,"i1":"<b 0x01>","random_trailers":true,"disable_cookies":true}`,1)
 raw=strings.Replace(raw,`"allowed_ips":["0.0.0.0/0"]`,`"allowed_ips":["0.0.0.0/0","::/0"],"persistent_keepalive_interval":25,"pre_shared_key":"test-only"`,1)
 p,err:=parseProbe([]byte(raw));if err!=nil{t.Fatal(err)}
 o:=p.inner.options(nil,nil)
 peer:=o.Peers[0]
 if o.MTU!=1280||len(o.Address)!=1||peer.PersistentKeepaliveInterval!=25||peer.PreSharedKey!="test-only"||len(peer.AllowedIPs)!=2||o.Amnezia==nil{t.Fatal("WireGuard fields lost")}
 a:=o.Amnezia
 if a.JC!=3||a.JMin!=10||a.JMax!=20||a.S1!=16||a.S2!=12||a.S3!=4||a.S4!=8||a.I1!="<b 0x01>"||!a.RandomTrailers||!a.DisableCookies{t.Fatal("AWG fields lost")}
 raw=strings.Replace(fixture,`"allowed_ips":["0.0.0.0/0"]`,`"allowed_ips":["0.0.0.0/0"],"reserved":[1,2,3]`,1)
 p,err=parseProbe([]byte(raw));if err!=nil{t.Fatal(err)}
 peer=p.inner.options(nil,nil).Peers[0]
 if len(peer.Reserved)!=3||peer.Reserved[0]!=1||peer.Reserved[1]!=2||peer.Reserved[2]!=3{t.Fatal("reserved lost")}
}
