// SPDX-License-Identifier: GPL-3.0-or-later
package nfprobelite

import (
    "context"
    "crypto/ecdh"
    "crypto/rand"
    "encoding/base64"
    "errors"
    "net"
    "net/netip"
    "sync/atomic"
    "testing"
    "time"

    "github.com/miekg/dns"
    "github.com/sagernet/sing-box/log"
    wg "github.com/sagernet/sing-box/transport/wireguard"
    M "github.com/sagernet/sing/common/metadata"
)

func chainFixtureKeys(t *testing.T)(*ecdh.PrivateKey,*ecdh.PrivateKey){
    t.Helper()
    a,err:=ecdh.X25519().GenerateKey(rand.Reader)
    if err!=nil{t.Fatal(err)}
    b,err:=ecdh.X25519().GenerateKey(rand.Reader)
    if err!=nil{t.Fatal(err)}
    return a,b
}

func chainFixtureOptions(local,remote string,key,peer *ecdh.PrivateKey,endpoint M.Socksaddr) wg.EndpointOptions {
    return wg.EndpointOptions{
        Logger:log.NewNOPFactory().Logger(),
        Address:[]netip.Prefix{netip.MustParsePrefix(local)},
        PrivateKey:base64.StdEncoding.EncodeToString(key.Bytes()),
        MTU:1280,Workers:1,DisablePauses:true,
        Peers:[]wg.PeerOptions{{
            Endpoint:endpoint,
            PublicKey:base64.StdEncoding.EncodeToString(peer.PublicKey().Bytes()),
            AllowedIPs:[]netip.Prefix{netip.MustParsePrefix(remote)},
        }},
    }
}

// Bind the inner peer's UDP ports in the outer virtual stacks before
// constructing either inner endpoint. This fixture owns the outer endpoint.
type virtualUnderlay struct {
    loopbackUnderlay
    outer *wg.Endpoint
    closes atomic.Int32
}

func (v *virtualUnderlay) Close()error{
    v.closes.Add(1)
    _=v.socket.Close()
    return v.outer.Close()
}

func TestStandaloneNestedAWGWithDNS(t *testing.T){
    ctx,cancel:=context.WithTimeout(t.Context(),20*time.Second)
    defer cancel()
    a,err:=net.ListenPacket("udp4","127.0.0.1:0")
    if err!=nil{t.Fatal(err)}
    defer a.Close()
    b,err:=net.ListenPacket("udp4","127.0.0.1:0")
    if err!=nil{t.Fatal(err)}
    defer b.Close()
    keyA,keyB:=chainFixtureKeys(t)
    oa:=chainFixtureOptions("10.75.0.1/32","10.75.0.2/32",keyA,keyB,M.ParseSocksaddr(b.LocalAddr().String()))
    ob:=chainFixtureOptions("10.75.0.2/32","10.75.0.1/32",keyB,keyA,M.ParseSocksaddr(a.LocalAddr().String()))
    oa.Dialer=&loopbackUnderlay{socket:a,peer:oa.Peers[0].Endpoint}
    ob.Dialer=&loopbackUnderlay{socket:b,peer:ob.Peers[0].Endpoint}
    oa.Amnezia=&wg.AmneziaOptions{S1:16,S2:12,S4:8}
    ob.Amnezia=&wg.AmneziaOptions{S1:16,S2:12,S4:8}
    outerA,err:=OpenWireGuard(ctx,oa)
    if err!=nil{t.Fatal(err)}
    defer outerA.Close()
    outerB,err:=OpenWireGuard(ctx,ob)
    if err!=nil{t.Fatal(err)}
    defer outerB.Close()
    va,err:=outerA.ListenPacket(ctx,M.ParseSocksaddr("10.75.0.2:1"))
    if err!=nil{t.Fatal(err)}
    defer va.Close()
    vb,err:=outerB.ListenPacket(ctx,M.ParseSocksaddr("10.75.0.1:1"))
    if err!=nil{t.Fatal(err)}
    defer vb.Close()
    innerKeyA,innerKeyB:=chainFixtureKeys(t)
    ia:=chainFixtureOptions("10.76.0.1/32","10.76.0.2/32",innerKeyA,innerKeyB,M.ParseSocksaddr(vb.LocalAddr().String()))
    ib:=chainFixtureOptions("10.76.0.2/32","10.76.0.1/32",innerKeyB,innerKeyA,M.ParseSocksaddr(va.LocalAddr().String()))
    ib.Dialer=&loopbackUnderlay{socket:vb,peer:ib.Peers[0].Endpoint}
    remote,err:=OpenWireGuard(ctx,ib)
    if err!=nil{t.Fatal(err)}
    defer remote.Close()
    dnsSocket,err:=remote.ListenPacket(ctx,M.ParseSocksaddr("10.76.0.1:1"))
    if err!=nil{t.Fatal(err)}
    defer dnsSocket.Close()
    if err:=dnsSocket.SetDeadline(time.Now().Add(15*time.Second));err!=nil{t.Fatal(err)}
    underlay:=&virtualUnderlay{loopbackUnderlay:loopbackUnderlay{socket:va,peer:ia.Peers[0].Endpoint},outer:outerA}
    chain,err:=openChain(ctx,func(context.Context)(ownedDialer,error){return underlay,nil},ia,M.ParseSocksaddr(dnsSocket.LocalAddr().String()))
    if err!=nil{t.Fatal(err)}
    defer chain.Close()
    reply:=make(chan error,1)
    go func(){
        buf:=make([]byte,2048)
        n,from,err:=dnsSocket.ReadFrom(buf)
        if err!=nil{reply<-err;return}
        q:=new(dns.Msg)
        if err=q.Unpack(buf[:n]);err!=nil{reply<-err;return}
        if len(q.Question)!=1||q.Question[0].Name!="nested.example."{reply<-errors.New("unexpected query");return}
        r:=new(dns.Msg).SetReply(q)
        rr,err:=dns.NewRR("nested.example. 60 IN A 192.0.2.42")
        if err!=nil{reply<-err;return}
        r.Answer=[]dns.RR{rr}
        data,err:=r.Pack()
        if err!=nil{reply<-err;return}
        _,err=dnsSocket.WriteTo(data,from)
        reply<-err
    }()
    dnsStarted:=time.Now()
    ips,err:=chain.Resolver().LookupIP(ctx,"nested.example",dns.TypeA)
    t.Logf("nested DNS duration=%s success=%t",time.Since(dnsStarted).Round(time.Millisecond),err==nil)
    if err!=nil||len(ips)!=1||ips[0]!=netip.MustParseAddr("192.0.2.42"){t.Fatalf("nested DNS failed: %v %v",ips,err)}
    if err:=<-reply;err!=nil{t.Fatal(err)}
    assertNestedHTTPS(t,ctx,chain,remote,dnsSocket,netip.MustParseAddr("10.76.0.2"))
    if err:=chain.Close();err!=nil{t.Fatal(err)}
    _=chain.Close()
    if underlay.closes.Load()!=1{t.Fatal("outer closed more than once")}
}

func TestStandaloneChainRejectsAlternateUnderlay(t *testing.T){
    inner:=wg.EndpointOptions{Dialer:&loopbackUnderlay{}}
    called:=false
    c,err:=openChain(t.Context(),func(context.Context)(ownedDialer,error){called=true;return nil,errors.New("unexpected open")},inner,M.ParseSocksaddr("192.0.2.53:53"))
    if c!=nil||err==nil||called{t.Fatal("invalid chain reached outer startup")}
}
