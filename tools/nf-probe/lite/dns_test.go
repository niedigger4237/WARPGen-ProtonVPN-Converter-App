// SPDX-License-Identifier: GPL-3.0-or-later
package nfprobelite

import (
    "context"
    "errors"
    "net"
    "net/netip"
    "sync"
    "testing"
    "time"

    "github.com/miekg/dns"
    M "github.com/sagernet/sing/common/metadata"
    N "github.com/sagernet/sing/common/network"
)

type dnsTestExit struct {
    N.Dialer
    mu sync.Mutex
    calls []string
    server M.Socksaddr
    respond func(string,*dns.Msg)*dns.Msg
}

func (d *dnsTestExit) DialContext(ctx context.Context, network string, dest M.Socksaddr) (net.Conn,error) {
    if dest != d.server { return nil,errors.New("unexpected DNS destination") }
    d.mu.Lock()
    d.calls = append(d.calls,network)
    d.mu.Unlock()
    client,peer := net.Pipe()
    go func(){
        defer peer.Close()
        var query *dns.Msg
        if network == "udp" {
            buf := make([]byte,65535)
            n,err := peer.Read(buf)
            if err != nil { return }
            query = new(dns.Msg)
            if query.Unpack(buf[:n]) != nil { return }
        } else {
            var err error
            query,err = (&dns.Conn{Conn:peer}).ReadMsg()
            if err != nil { return }
        }
        response := d.respond(network,query)
        if response == nil {
            var b [1]byte
            _,_ = peer.Read(b[:])
            return
        }
        if network == "udp" {
            raw,err := response.Pack()
            if err == nil { _,_ = peer.Write(raw) }
        } else {
            _ = (&dns.Conn{Conn:peer}).WriteMsg(response)
        }
    }()
    return client,nil
}

func TestStandaloneDNSResolution(t *testing.T) {
    server := M.ParseSocksaddr("192.0.2.53:53")
    for _, tc := range []struct{
        name string
        qtype uint16
        want string
        truncate bool
    }{
        {"ipv4",dns.TypeA,"192.0.2.20",false},
        {"ipv6",dns.TypeAAAA,"2001:db8::20",false},
        {"tcp-retry",dns.TypeA,"192.0.2.20",true},
    }{
        t.Run(tc.name,func(t *testing.T){
            exit := &dnsTestExit{server:server,respond:func(network string,q *dns.Msg)*dns.Msg{
                r := new(dns.Msg).SetReply(q)
                if tc.truncate && network=="udp" { r.Truncated=true; return r }
                rr,_ := dns.NewRR("alias.example. 60 IN CNAME target.example.")
                address,_ := dns.NewRR("target.example. 60 IN "+dns.TypeToString[tc.qtype]+" "+tc.want)
                unrelated,_ := dns.NewRR("unrelated.example. 60 IN A 192.0.2.99")
                r.Answer=[]dns.RR{rr,address,unrelated}
                return r
            }}
            r,err := NewResolver(exit,server)
            if err != nil { t.Fatal(err) }
            ips,err := r.LookupIP(t.Context(),"alias.example",tc.qtype)
            if err != nil || len(ips)!=1 || ips[0]!=netip.MustParseAddr(tc.want) {
                t.Fatalf("unexpected DNS result: %v %v",ips,err)
            }
            exit.mu.Lock()
            defer exit.mu.Unlock()
            want := 1
            if tc.truncate { want=2 }
            if len(exit.calls)!=want || exit.calls[0]!="udp" || (tc.truncate && exit.calls[1]!="tcp") {
                t.Fatal("unexpected DNS path",exit.calls)
            }
        })
    }
}

func TestStandaloneDNSRejectsInvalidResponses(t *testing.T) {
    for _, mode := range []string{"id","question","unrelated","cname-loop","nxdomain","tcp-truncated"} {
        t.Run(mode,func(t *testing.T){
            server := M.ParseSocksaddr("192.0.2.53:53")
            exit := &dnsTestExit{server:server,respond:func(network string,q *dns.Msg)*dns.Msg{
                r := new(dns.Msg).SetReply(q)
                rr,_ := dns.NewRR("other.example. 60 IN A 192.0.2.2")
                r.Answer=[]dns.RR{rr}
                switch mode {
                case "id": r.Id++
                case "question": r.Question[0].Name="wrong.example."
                case "cname-loop":
                    rr,_=dns.NewRR("alias.example. 60 IN CNAME alias.example.")
                    r.Answer=[]dns.RR{rr}
                case "nxdomain": r.Rcode=dns.RcodeNameError
                case "tcp-truncated": r.Truncated=true
                }
                return r
            }}
            r,err := NewResolver(exit,server)
            if err != nil { t.Fatal(err) }
            if ips,err := r.LookupIP(t.Context(),"alias.example",dns.TypeA); err==nil || len(ips)!=0 {
                t.Fatal("invalid DNS response accepted")
            }
        })
    }
}

func TestStandaloneDNSCancellation(t *testing.T) {
    server := M.ParseSocksaddr("192.0.2.53:53")
    entered := make(chan struct{})
    exit := &dnsTestExit{server:server,respond:func(string,*dns.Msg)*dns.Msg{
        close(entered)
        return nil
    }}
    r,err := NewResolver(exit,server)
    if err != nil { t.Fatal(err) }
    ctx,cancel := context.WithCancel(t.Context())
    defer cancel()
    done := make(chan error,1)
    go func(){ _,err := r.LookupIP(ctx,"alias.example",dns.TypeA); done<-err }()
    select {
    case <-entered:
    case <-time.After(time.Second): t.Fatal("DNS query not sent")
    }
    cancel()
    select {
    case err := <-done:
        if !errors.Is(err,context.Canceled) { t.Fatal("cancellation lost",err) }
    case <-time.After(time.Second): t.Fatal("DNS cancellation blocked")
    }
    if _,err := NewResolver(exit,M.ParseSocksaddr("resolver.example:53")); err==nil {
        t.Fatal("domain DNS server accepted")
    }
}
