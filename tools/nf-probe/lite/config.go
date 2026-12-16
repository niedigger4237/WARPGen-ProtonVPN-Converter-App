// SPDX-License-Identifier: GPL-3.0-or-later
package nfprobelite

import (
 "bytes"
 "context"
 "crypto/ecdsa"
 "crypto/x509"
 "encoding/base64"
 "encoding/json"
 "errors"
 "io"
 "net"
 "net/netip"
 "time"
 "unicode/utf8"

 boxTLS "github.com/sagernet/sing-box/common/tls"
 "github.com/sagernet/sing-box/log"
 "github.com/sagernet/sing-box/option"
 "github.com/sagernet/sing-box/transport/masque"
 wg "github.com/sagernet/sing-box/transport/wireguard"
 "github.com/sagernet/sing/common/logger"
 M "github.com/sagernet/sing/common/metadata"
 N "github.com/sagernet/sing/common/network"
)

type configEnvelope struct {
 Endpoints []json.RawMessage `json:"endpoints"`
 Outbounds []json.RawMessage `json:"outbounds"`
 Route struct { Final string `json:"final"` } `json:"route"`
 Log struct { Disabled bool `json:"disabled"` } `json:"log"`
 DNS struct {
  Final string `json:"final"`
  Servers []struct {
   Type string `json:"type"`
   Tag string `json:"tag"`
   Detour string `json:"detour"`
   Server string `json:"server"`
   Port uint16 `json:"server_port"`
  } `json:"servers"`
 } `json:"dns"`
}
type nodeHeader struct {
 Type string `json:"type"`
 Tag string `json:"tag"`
 Detour string `json:"detour"`
 System bool `json:"system"`
}
type wgNode struct {
 nodeHeader
 Address []netip.Prefix `json:"address"`
 PrivateKey string `json:"private_key"`
 MTU uint32 `json:"mtu"`
 Transport string `json:"transport"`
 ListenPort uint16 `json:"listen_port"`
 Peers []option.WireGuardPeer `json:"peers"`
 Amnezia *option.WireGuardAmnezia `json:"amnezia"`
}
type masqueNode struct {
 nodeHeader
 Address string `json:"address"`
 Port uint16 `json:"port"`
 H2 bool `json:"use_http2"`
 Auto bool `json:"auto_http2"`
 H2Address string `json:"http2_address"`
 H2Port uint16 `json:"http2_port"`
 Credentials *option.MASQUEStaticCredentials `json:"credentials"`
 TLS struct {
  ServerName string `json:"server_name"`
  Insecure bool `json:"insecure"`
 } `json:"tls"`
}
type parsedProbe struct {
 inner *wgNode
 outerWG *wgNode
 outerMASQUE *masqueNode
 dns M.Socksaddr
}
var errConfig=errors.New("INVALID_CONFIG")

// encoding/json accepts duplicate keys and case-insensitive struct field names.
 // Probe exports use canonical ASCII snake_case keys and omit absent fields.
 // Reject ambiguous objects (including objects inside RawMessage) before decoding.
func validateJSONValue(d *json.Decoder, depth int) error {
 if depth > 32 { return errConfig }
 token, err := d.Token()
 if err != nil || token == nil { return errConfig }
 switch token {
 case json.Delim('{'):
  seen := make(map[string]bool)
  for d.More() {
   key, err := d.Token()
   name, ok := key.(string)
   if err != nil || !ok || name == "" || seen[name] { return errConfig }
   for _, c := range name {
    if !(c >= 'a' && c <= 'z' || c >= '0' && c <= '9' || c == '_') { return errConfig }
   }
   seen[name] = true
   if err := validateJSONValue(d, depth+1); err != nil { return err }
  }
  end, err := d.Token()
  if err != nil || end != json.Delim('}') { return errConfig }
 case json.Delim('['):
  for d.More() {
   if err := validateJSONValue(d, depth+1); err != nil { return err }
  }
  end, err := d.Token()
  if err != nil || end != json.Delim(']') { return errConfig }
 case json.Delim('}'), json.Delim(']'):
  return errConfig
 }
 return nil
}

func strictJSON(raw []byte,out any)error{
 if !utf8.Valid(raw) { return errConfig }
 scan:=json.NewDecoder(bytes.NewReader(raw))
 scan.UseNumber()
 if validateJSONValue(scan,0)!=nil { return errConfig }
 if _,err:=scan.Token();err!=io.EOF { return errConfig }
 d:=json.NewDecoder(bytes.NewReader(raw))
 d.DisallowUnknownFields()
 if err:=d.Decode(out);err!=nil{return errConfig}
 var extra any
 if d.Decode(&extra)!=io.EOF{return errConfig}
 return nil
}
func numeric(host string,port uint16)(M.Socksaddr,error){
 ip,err:=netip.ParseAddr(host)
 if err!=nil||ip.IsUnspecified()||ip.Zone()!=""||ip.Is4In6()||port==0{return M.Socksaddr{},errConfig}
 return M.Socksaddr{Addr:ip,Port:port},nil
}

func parseProbe(raw []byte)(parsedProbe,error){
 var p parsedProbe
 var e configEnvelope
 if len(raw)==0||len(raw)>262144||strictJSON(raw,&e)!=nil||e.Route.Final!="proxy"||!e.Log.Disabled{return p,errConfig}
 count:=len(e.Endpoints)+len(e.Outbounds)
 if count<1||count>2{return p,errConfig}
 seen:=map[string]bool{}
 for _,group:=range []struct{nodes []json.RawMessage; typ string}{{e.Endpoints,"wireguard"},{e.Outbounds,"masque"}}{
  for _,raw:=range group.nodes{
   var h nodeHeader
   if json.Unmarshal(raw,&h)!=nil||h.Type!=group.typ||h.System||seen[h.Tag]||(h.Tag!="proxy"&&h.Tag!="warp-outer"){return p,errConfig}
   seen[h.Tag]=true
   if h.Tag=="warp-outer"&&h.Detour!=""{return p,errConfig}
   if h.Tag=="proxy"&&((count==1&&h.Detour!="")||(count==2&&(h.Type!="wireguard"||h.Detour!="warp-outer"))){return p,errConfig}
   if h.Type=="wireguard"{
    var n wgNode
    if strictJSON(raw,&n)!=nil||n.ListenPort!=0||len(n.Address)==0||len(n.Peers)!=1||(n.Transport!=""&&n.Transport!="udp"){return p,errConfig}
    if _,err:=numeric(n.Peers[0].Address,n.Peers[0].Port);err!=nil{return p,errConfig}
    if count==2&&h.Tag=="proxy"&&n.Amnezia!=nil{return p,errConfig}
    if h.Tag=="proxy"{p.inner=&n}else{p.outerWG=&n}
   }else{
    var n masqueNode
    if strictJSON(raw,&n)!=nil||n.Credentials==nil||n.TLS.Insecure||n.TLS.ServerName==""||n.H2&&n.Auto{return p,errConfig}
    if _,err:=numeric(n.Address,n.Port);err!=nil{return p,errConfig}
    if n.Auto{if _,err:=numeric(n.H2Address,n.H2Port);err!=nil{return p,errConfig}}else if n.H2Address!=""||n.H2Port!=0{return p,errConfig}
    p.outerMASQUE=&n
   }
  }
 }
 if !seen["proxy"]||count==2&&!seen["warp-outer"]{return p,errConfig}
 tags:=map[string]bool{}
 for _,s:=range e.DNS.Servers{
  if s.Tag==""||tags[s.Tag]||s.Type!="udp"||s.Detour!="proxy"{return p,errConfig}
  tags[s.Tag]=true
  port:=s.Port;if port==0{port=53}
  addr,err:=numeric(s.Server,port);if err!=nil{return p,errConfig}
  if s.Tag==e.DNS.Final{p.dns=addr}
 }
 if !p.dns.Addr.IsValid(){return p,errConfig}
 return p,nil
}

func (n *wgNode) options(l logger.ContextLogger,underlay N.Dialer) wg.EndpointOptions{
 peer:=n.Peers[0]
 endpoint,_:=numeric(peer.Address,peer.Port)
 var awg *wg.AmneziaOptions
 if n.Amnezia!=nil { v:=wg.AmneziaOptions(*n.Amnezia);awg=&v }
 return wg.EndpointOptions{
  Logger:l, Dialer:underlay,Address:n.Address,PrivateKey:n.PrivateKey,MTU:n.MTU,Amnezia:awg,
  Peers:[]wg.PeerOptions{{Endpoint:endpoint,PublicKey:peer.PublicKey,PreSharedKey:peer.PreSharedKey,AllowedIPs:peer.AllowedIPs,PersistentKeepaliveInterval:peer.PersistentKeepaliveInterval,Reserved:peer.Reserved}},
 }
}

func (n *masqueNode) options(ctx context.Context,l logger.ContextLogger,underlay N.Dialer)(masque.TunnelOptions,error){
 var o masque.TunnelOptions
 keyBytes,err:=base64.StdEncoding.DecodeString(n.Credentials.PrivateKey);if err!=nil{return o,errConfig}
 defer clear(keyBytes)
 key,err:=x509.ParseECPrivateKey(keyBytes);if err!=nil{return o,errConfig}
 pubBytes,err:=base64.StdEncoding.DecodeString(n.Credentials.PublicKey);if err!=nil{return o,errConfig}
 public,err:=x509.ParsePKIXPublicKey(pubBytes);if err!=nil{return o,errConfig}
 pin,ok:=public.(*ecdsa.PublicKey);if !ok{return o,errConfig}
 cert,err:=masque.GenerateCert(key,&key.PublicKey);if err!=nil{return o,errConfig}
 conf,err:=boxTLS.NewMASQUEClient(ctx,l,n.TLS.ServerName,cert,key,pin,option.MASQUEOutboundTLSOptions{ServerName:n.TLS.ServerName});if err!=nil{return o,errConfig}
 for i,s:=range []string{n.Credentials.IPv4,n.Credentials.IPv6}{
  if s==""{continue}
  prefix,err:=netip.ParsePrefix(s);if err!=nil||prefix.Addr().Is4In6()||(i==0&&!prefix.Addr().Is4())||(i==1&&!prefix.Addr().Is6()){return o,errConfig}
  o.Address=append(o.Address,prefix)
 }
 if len(o.Address)==0{return o,errConfig}
 o.Dialer=underlay;o.TLSConfig=conf;o.UseHTTP2=n.H2;o.UDPKeepalivePeriod=30*time.Second
 ip:=net.ParseIP(n.Address)
 if n.H2{o.Endpoint=&net.TCPAddr{IP:ip,Port:int(n.Port)}}else{o.Endpoint=&net.UDPAddr{IP:ip,Port:int(n.Port)}}
 if n.Auto{o.HTTP2Fallback=&net.TCPAddr{IP:net.ParseIP(n.H2Address),Port:int(n.H2Port)}}
 return o,nil
}

// Only the outer transport receives this numeric physical underlay.
type numericUnderlay struct{}
func (numericUnderlay) DialContext(ctx context.Context,network string,dest M.Socksaddr)(net.Conn,error){
 if !dest.Addr.IsValid(){return nil,errConfig}
 return (&net.Dialer{}).DialContext(ctx,network,dest.String())
}
func (numericUnderlay) ListenPacket(ctx context.Context,dest M.Socksaddr)(net.PacketConn,error){
 if !dest.Addr.IsValid(){return nil,errConfig}
 network,address:="udp4","0.0.0.0:0"
 if dest.Addr.Is6(){network,address="udp6","[::]:0"}
 return (&net.ListenConfig{}).ListenPacket(ctx,network,address)
}

func (p parsedProbe) open(ctx context.Context)(ownedDialer,error){
 l:=log.NewNOPFactory().Logger()
 underlay:=numericUnderlay{}
 if p.outerMASQUE!=nil{
  o,err:=p.outerMASQUE.options(ctx,l,underlay);if err!=nil{return nil,err}
  if p.inner!=nil{return OpenMASQUEChain(ctx,l,o,p.inner.options(l,nil),p.dns)}
  return OpenMASQUE(ctx,l,o)
 }
 if p.outerWG!=nil{return OpenWireGuardChain(ctx,p.outerWG.options(l,underlay),p.inner.options(l,nil),p.dns)}
 return OpenWireGuard(ctx,p.inner.options(l,underlay))
}
