// SPDX-License-Identifier: GPL-3.0-or-later
package nfprobelite

import (
    "context"
    "crypto/ecdsa"
    "crypto/elliptic"
    "crypto/rand"
    "crypto/tls"
    "errors"
    "io"
    "net"
    "net/http"
    "net/http/httptest"
    "net/netip"
    "testing"
    "time"

    connectip "github.com/Diniboy1123/connect-ip-go"
    "github.com/miekg/dns"
    "github.com/sagernet/quic-go/http3"
    "github.com/sagernet/quic-go/quicvarint"
    boxTLS "github.com/sagernet/sing-box/common/tls"
    "github.com/sagernet/sing-box/log"
    "github.com/sagernet/sing-box/option"
    "github.com/sagernet/sing-box/transport/masque"
    M "github.com/sagernet/sing/common/metadata"
)

// All physical connections in this fixture are numeric loopback only.
type masqueLoopbackDialer struct{}

func (masqueLoopbackDialer) DialContext(ctx context.Context, network string, destination M.Socksaddr) (net.Conn,error) {
    if !destination.Addr.IsLoopback() { return nil,errors.New("unexpected physical destination") }
    return (&net.Dialer{}).DialContext(ctx,network,destination.String())
}

func (masqueLoopbackDialer) ListenPacket(context.Context,M.Socksaddr)(net.PacketConn,error){
    return nil,errors.New("unexpected physical listener")
}

func testMasqueRelay(ctx context.Context, dev masque.Device, read func()([]byte,error), write func([]byte)error){
    // The receive loop closes the virtual device when the CONNECT ends.
    // The request and test contexts also unblock the device reader.
    stop:=context.AfterFunc(ctx,func(){_ = dev.Close()})
    defer stop()
    defer dev.Close()
    go func(){
        defer dev.Close()
        for ctx.Err()==nil {
            packet,err:=read()
            if err!=nil{return}
            if _,err=dev.Write([][]byte{packet},0);err!=nil{return}
        }
    }()
    bufs:=[][]byte{make([]byte,1280)}
    sizes:=make([]int,1)
    for ctx.Err()==nil {
        n,err:=dev.Read(bufs,sizes,0)
        if err!=nil{return}
        if n!=1||sizes[0]<1||sizes[0]>len(bufs[0]){return}
        if write(bufs[0][:sizes[0]])!=nil{return}
    }
}

func testMasqueTLS(t *testing.T)(boxTLS.Config,tls.Certificate){
    t.Helper()
    client,err:=ecdsa.GenerateKey(elliptic.P256(),rand.Reader)
    if err!=nil{t.Fatal(err)}
    server,err:=ecdsa.GenerateKey(elliptic.P256(),rand.Reader)
    if err!=nil{t.Fatal(err)}
    clientCert,err:=masque.GenerateCert(client,&client.PublicKey)
    if err!=nil{t.Fatal(err)}
    serverCert,err:=masque.GenerateCert(server,&server.PublicKey)
    if err!=nil{t.Fatal(err)}
    config,err:=boxTLS.NewMASQUEClient(t.Context(),nil,"localhost",clientCert,client,&server.PublicKey,option.MASQUEOutboundTLSOptions{})
    if err!=nil{t.Fatal(err)}
    return config,tls.Certificate{Certificate:serverCert,PrivateKey:server}
}

func TestStandaloneNestedMASQUEWithDNS(t *testing.T){
    for _,mode:=range []string{"h2","h3"}{
        t.Run(mode,func(t *testing.T){
            ctx,cancel:=context.WithTimeout(t.Context(),20*time.Second)
            defer cancel()
            logger:=log.NewNOPFactory().Logger()
            dev,err:=masque.NewDevice(masque.DeviceOptions{
                Context:ctx,Logger:logger,MTU:1280,
                Address:[]netip.Prefix{netip.MustParsePrefix("10.77.0.2/32")},
                AllowedAddress:[]netip.Prefix{netip.MustParsePrefix("10.77.0.1/32")},
            })
            if err!=nil{t.Fatal(err)}
            defer dev.Close()
            if err:=dev.Start();err!=nil{t.Fatal(err)}
            stop:=context.AfterFunc(ctx,func(){_ = dev.Close()})
            defer stop()
            peerSocket,err:=dev.ListenPacket(ctx,M.ParseSocksaddr("10.77.0.1:1"))
            if err!=nil{t.Fatal(err)}
            defer peerSocket.Close()
            keyA,keyB:=chainFixtureKeys(t)
            innerA:=chainFixtureOptions("10.78.0.1/32","10.78.0.2/32",keyA,keyB,M.ParseSocksaddr(peerSocket.LocalAddr().String()))
            // The client uses an ephemeral UDP source port. WireGuard learns
            // that port from the authenticated initiation (normal roaming).
            innerB:=chainFixtureOptions("10.78.0.2/32","10.78.0.1/32",keyB,keyA,M.ParseSocksaddr("10.77.0.1:1"))
            innerB.Dialer=&loopbackUnderlay{socket:peerSocket,peer:innerB.Peers[0].Endpoint}
            remote,err:=OpenWireGuard(ctx,innerB)
            if err!=nil{t.Fatal(err)}
            defer remote.Close()
            dnsSocket,err:=remote.ListenPacket(ctx,M.ParseSocksaddr("10.78.0.1:1"))
            if err!=nil{t.Fatal(err)}
            defer dnsSocket.Close()
            if err:=dnsSocket.SetDeadline(time.Now().Add(15*time.Second));err!=nil{t.Fatal(err)}
            conf,cert:=testMasqueTLS(t)
            options:=masque.TunnelOptions{
                Dialer:masqueLoopbackDialer{},
                Address:[]netip.Prefix{netip.MustParsePrefix("10.77.0.1/32")},
                AllowedAddress:[]netip.Prefix{netip.MustParsePrefix("10.77.0.2/32")},
                TLSConfig:conf,HandshakeTimeout:5*time.Second,
            }
            if mode=="h2"{
                server:=httptest.NewUnstartedServer(http.HandlerFunc(func(w http.ResponseWriter,r *http.Request){
                    if r.Method!=http.MethodConnect||r.ProtoMajor!=2||r.Header.Get("cf-connect-proto")!="cf-connect-ip"||r.TLS==nil||len(r.TLS.PeerCertificates)!=1{
                        w.WriteHeader(400);return
                    }
                    w.WriteHeader(200)
                    w.(http.Flusher).Flush()
                    reader:=quicvarint.NewReader(r.Body)
                    defer r.Body.Close()
                    testMasqueRelay(r.Context(),dev,func()([]byte,error){
                        typ,err:=quicvarint.Read(reader)
                        if err!=nil{return nil,err}
                        size,err:=quicvarint.Read(reader)
                        if err!=nil{return nil,err}
                        if typ!=0||size>1280{return nil,errors.New("invalid test capsule")}
                        packet:=make([]byte,int(size))
                        _,err=io.ReadFull(reader,packet)
                        return packet,err
                    },func(packet []byte)error{
                        frame:=quicvarint.Append(nil,0)
                        frame=quicvarint.Append(frame,uint64(len(packet)))
                        frame=append(frame,packet...)
                        _,err:=w.Write(frame)
                        if err==nil{w.(http.Flusher).Flush()}
                        return err
                    })
                }))
                server.EnableHTTP2=true
                server.TLS=&tls.Config{Certificates:[]tls.Certificate{cert},ClientAuth:tls.RequireAnyClientCert}
                server.StartTLS()
                defer server.Close()
                options.UseHTTP2=true
                options.Endpoint=server.Listener.Addr()
            }else{
                udp,err:=net.ListenUDP("udp4",&net.UDPAddr{IP:net.IPv4(127,0,0,1)})
                if err!=nil{t.Fatal(err)}
                defer udp.Close()
                server:=http3.Server{
                    TLSConfig:&tls.Config{Certificates:[]tls.Certificate{cert},ClientAuth:tls.RequireAnyClientCert},
                    EnableDatagrams:true,
                    Handler:http.HandlerFunc(func(w http.ResponseWriter,r *http.Request){
                        if r.Method!=http.MethodConnect||r.Proto!="cf-connect-ip"||r.TLS==nil||len(r.TLS.PeerCertificates)!=1{
                            w.WriteHeader(400);return
                        }
                        proxy:=connectip.Proxy{}
                        conn,err:=proxy.Proxy(w,&connectip.Request{})
                        if err!=nil{return}
                        defer conn.Close()
                        testMasqueRelay(r.Context(),dev,func()([]byte,error){
                            packet:=make([]byte,1280)
                            n,err:=conn.ReadPacket(packet,true)
                            return packet[:n],err
                        },func(packet []byte)error{
                            _,err:=conn.WritePacket(packet)
                            return err
                        })
                    }),
                }
                defer server.Close()
                go func(){_ = server.Serve(udp)}()
                options.Endpoint=udp.LocalAddr()
            }
            chain,err:=OpenMASQUEChain(ctx,logger,options,innerA,M.ParseSocksaddr(dnsSocket.LocalAddr().String()))
            if err!=nil{t.Fatal(err)}
            defer chain.Close()
            result:=make(chan error,1)
            go func(){
                buf:=make([]byte,2048)
                n,from,err:=dnsSocket.ReadFrom(buf)
                if err!=nil{result<-err;return}
                q:=new(dns.Msg)
                if err=q.Unpack(buf[:n]);err!=nil{result<-err;return}
                if len(q.Question)!=1||q.Question[0].Name!="masque.example."{result<-errors.New("unexpected query");return}
                r:=new(dns.Msg).SetReply(q)
                rr,err:=dns.NewRR("masque.example. 60 IN A 192.0.2.43")
                if err!=nil{result<-err;return}
                r.Answer=[]dns.RR{rr}
                packet,err:=r.Pack()
                if err!=nil{result<-err;return}
                _,err=dnsSocket.WriteTo(packet,from)
                result<-err
            }()
            dnsStarted:=time.Now()
    ips,err:=chain.Resolver().LookupIP(ctx,"masque.example",dns.TypeA)
    t.Logf("nested DNS duration=%s success=%t",time.Since(dnsStarted).Round(time.Millisecond),err==nil)
            if err!=nil||len(ips)!=1||ips[0]!=netip.MustParseAddr("192.0.2.43"){t.Fatalf("nested MASQUE DNS failed: %v %v",ips,err)}
            if err:=<-result;err!=nil{t.Fatal(err)}
    assertNestedHTTPS(t,ctx,chain,remote,dnsSocket,netip.MustParseAddr("10.78.0.2"))
            if err:=chain.Close();err!=nil{t.Fatal(err)}
        })
    }
}
