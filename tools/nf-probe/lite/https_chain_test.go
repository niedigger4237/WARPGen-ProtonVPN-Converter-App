// SPDX-License-Identifier: GPL-3.0-or-later
package nfprobelite

import (
 "context"
 "crypto/ecdsa"
 "crypto/elliptic"
 "crypto/rand"
 "crypto/tls"
 "crypto/x509"
 "crypto/x509/pkix"
 "errors"
 "math/big"
 "net"
 "net/http"
 "net/http/httptrace"
 "sync/atomic"
 "net/netip"
 "strconv"
 "testing"
 "time"

 "github.com/miekg/dns"
 wg "github.com/sagernet/sing-box/transport/wireguard"
)

// The HTTPS peer listens only on the remote inner gVisor address. Neither the
// DNS name nor the TCP socket exists on the physical network.
func assertNestedHTTPS(t *testing.T,ctx context.Context,chain *Chain,remote *wg.Endpoint,dnsSocket net.PacketConn,ip netip.Addr) {
 t.Helper()
 const name="probe-https.example"
 key,err:=ecdsa.GenerateKey(elliptic.P256(),rand.Reader);if err!=nil{t.Fatal(err)}
 template:=&x509.Certificate{SerialNumber:big.NewInt(1),Subject:pkix.Name{CommonName:name},DNSNames:[]string{name},NotBefore:time.Now().Add(-time.Hour),NotAfter:time.Now().Add(time.Hour),KeyUsage:x509.KeyUsageDigitalSignature|x509.KeyUsageCertSign,ExtKeyUsage:[]x509.ExtKeyUsage{x509.ExtKeyUsageServerAuth},IsCA:true,BasicConstraintsValid:true}
 der,err:=x509.CreateCertificate(rand.Reader,template,template,&key.PublicKey,key);if err!=nil{t.Fatal(err)}
 cert,err:=x509.ParseCertificate(der);if err!=nil{t.Fatal(err)}
 pool:=x509.NewCertPool();pool.AddCert(cert)
 listener,err:=remote.ListenProbeTestTCP(netip.AddrPortFrom(ip,18443));if err!=nil{t.Fatal(err)}
 defer listener.Close()
 server:=&http.Server{Handler:http.HandlerFunc(func(w http.ResponseWriter,r *http.Request){
  if r.URL.Path!="/generate_204"||r.TLS==nil||r.Host!=name+":18443"{w.WriteHeader(400);return}
  w.WriteHeader(204)
 })}
 defer server.Close()
 go func(){_ = server.Serve(tls.NewListener(listener,&tls.Config{Certificates:[]tls.Certificate{{Certificate:[][]byte{der},PrivateKey:key}},MinVersion:tls.VersionTLS12}))}()
 reply:=make(chan error,1)
 go func(){
  buf:=make([]byte,2048)
  n,from,err:=dnsSocket.ReadFrom(buf);if err!=nil{reply<-err;return}
  q:=new(dns.Msg)
  if err=q.Unpack(buf[:n]);err!=nil{reply<-err;return}
  if len(q.Question)!=1||q.Question[0].Name!=name+"."||q.Question[0].Qtype!=dns.TypeA{reply<-errors.New("unexpected HTTPS DNS query");return}
  r:=new(dns.Msg).SetReply(q)
  rr,err:=dns.NewRR(name+". 60 IN A "+ip.String());if err!=nil{reply<-err;return}
  r.Answer=[]dns.RR{rr}
  data,err:=r.Pack();if err!=nil{reply<-err;return}
  _,err=dnsSocket.WriteTo(data,from);reply<-err
 }()
 metrics:=newProbeMetrics(chain)
 client:=observedClient(chain,chain.Resolver(),metrics)
 defer client.CloseIdleConnections()
 transport:=client.Transport.(*http.Transport)
 transport.TLSClientConfig=&tls.Config{RootCAs:pool}
 req,err:=http.NewRequestWithContext(ctx,http.MethodGet,"https://"+name+":18443/generate_204",nil);if err!=nil{t.Fatal(err)}
 // Record stage completion without emitting certificate, URL or packet data.
 var tcpDone,tlsStarted,tlsDone atomic.Bool
 trace:=&httptrace.ClientTrace{
  TLSHandshakeStart:func(){tlsStarted.Store(true)},
  TLSHandshakeDone:func(_ tls.ConnectionState,e error){tlsDone.Store(e==nil)},
 }
 originalDial:=transport.DialContext
 transport.DialContext=func(ctx context.Context,network,address string)(net.Conn,error){
  c,e:=originalDial(ctx,network,address);tcpDone.Store(e==nil);return c,e
 }
 req=req.WithContext(httptrace.WithClientTrace(req.Context(),trace))
 started:=time.Now()
 res,err:=client.Do(req)
 t.Logf("nested HTTPS duration=%s tcp_ready=%t tls_started=%t tls_ready=%t",time.Since(started).Round(time.Millisecond),tcpDone.Load(),tlsStarted.Load(),tlsDone.Load())
 if err!=nil{t.Fatal("nested HTTPS request failed:",err)}
 _=res.Body.Close()
 if res.StatusCode!=204{t.Fatal("nested HTTPS status mismatch")}
 if err:=<-reply;err!=nil{t.Fatal(err)}
 if metrics!=nil {
  wire,err:=metrics.verified(res.StatusCode)
  // The same fixture is shared with AWG, which has no MASQUE metrics.
  expected:="2,"+strconv.Itoa(int(metrics.tunnel.SessionDiagnostics().HTTPMajor))+","
  if err!=nil || len(wire)<4 || wire[:4]!=expected{t.Fatal("missing session attribution")}
  if _,err=metrics.verified(200);err==nil {t.Fatal("CONNECT status accepted as HTTPS 204")}
  metrics.mu.Lock()
  metrics.observation.SessionID++
  metrics.mu.Unlock()
  if _,err=metrics.verified(204);err==nil{t.Fatal("replacement session admitted to cache")}
 }
 // A numeric destination must not bypass normal HTTPS hostname verification.
 wrong:=httpsClient(chain,chain.Resolver())
 defer wrong.CloseIdleConnections()
 wrong.Transport.(*http.Transport).TLSClientConfig=&tls.Config{RootCAs:pool}
 req,err=http.NewRequestWithContext(ctx,http.MethodGet,"https://"+net.JoinHostPort(ip.String(),strconv.Itoa(18443))+"/generate_204",nil);if err!=nil{t.Fatal(err)}
 res,err=wrong.Do(req)
 if res!=nil{_ = res.Body.Close()}
 var verification *tls.CertificateVerificationError
 if !errors.As(err,&verification){t.Fatal("TLS hostname verification not observed")}
 canceled,cancel:=context.WithCancel(ctx);cancel()
 req,err=http.NewRequestWithContext(canceled,http.MethodGet,"https://"+name+":18443/generate_204",nil);if err!=nil{t.Fatal(err)}
 res,err=client.Do(req)
 if res!=nil{_ = res.Body.Close()}
 if !errors.Is(err,context.Canceled){t.Fatal("HTTPS cancellation not propagated")}
}
