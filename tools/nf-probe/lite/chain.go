// SPDX-License-Identifier: GPL-3.0-or-later
package nfprobelite

import (
    "context"
    "errors"
    "io"
    "net"
    "sync"

    "github.com/sagernet/sing-box/transport/masque"
    wg "github.com/sagernet/sing-box/transport/wireguard"
    "github.com/sagernet/sing/common/logger"
    M "github.com/sagernet/sing/common/metadata"
    N "github.com/sagernet/sing/common/network"
)

type ownedDialer interface {
    N.Dialer
    io.Closer
}

// Chain owns its outer transport and inner endpoint. Only the inner endpoint
// is exposed for data traffic, including DNS. No implicit direct dialer exists.
type Chain struct {
    outer ownedDialer
    inner *wg.Endpoint
    resolver *Resolver
    cancel context.CancelFunc
    once sync.Once
    closeErr error
}

func OpenWireGuardChain(ctx context.Context, outer, inner wg.EndpointOptions, dnsServer M.Socksaddr) (*Chain,error) {
    return openChain(ctx,func(ctx context.Context)(ownedDialer,error){
        endpoint,err:=OpenWireGuard(ctx,outer)
        if err!=nil{return nil,err}
        return endpoint,nil
    },inner,dnsServer)
}

func OpenMASQUEChain(ctx context.Context, log logger.ContextLogger, outer masque.TunnelOptions, inner wg.EndpointOptions, dnsServer M.Socksaddr) (*Chain,error) {
    return openChain(ctx,func(ctx context.Context)(ownedDialer,error){
        tunnel,err:=OpenMASQUE(ctx,log,outer)
        if err!=nil{return nil,err}
        return tunnel,nil
    },inner,dnsServer)
}

func openChain(parent context.Context, openOuter func(context.Context)(ownedDialer,error), inner wg.EndpointOptions, server M.Socksaddr) (*Chain,error) {
    if err:=parent.Err();err!=nil{return nil,err}
    if inner.Dialer!=nil || inner.System || inner.Transport!="" || inner.Amnezia!=nil ||
        inner.ListenPort!=0 || len(inner.Peers)!=1 || !inner.Peers[0].Endpoint.Addr.IsValid() ||
        inner.Peers[0].Endpoint.Addr.IsUnspecified() || inner.Peers[0].Endpoint.Port==0 ||
        !server.Addr.IsValid() || server.Addr.IsUnspecified() || server.Port==0 {
        return nil,errors.New("unsupported inner chain configuration")
    }
    ctx,cancel:=context.WithCancel(parent)
    outer,err:=openOuter(ctx)
    if err!=nil {cancel();return nil,err}
    if outer==nil {cancel();return nil,errors.New("missing outer transport")}
    inner.Dialer=outer
    endpoint,err:=OpenWireGuard(ctx,inner)
    if err!=nil {cancel();_ = outer.Close();return nil,err}
    resolver,err:=NewResolver(endpoint,server)
    if err!=nil {cancel();_ = endpoint.Close();_ = outer.Close();return nil,err}
    return &Chain{outer:outer,inner:endpoint,resolver:resolver,cancel:cancel},nil
}

func (c *Chain) Resolver() *Resolver {return c.resolver}

func (c *Chain) DialContext(ctx context.Context,network string,destination M.Socksaddr)(net.Conn,error){
    return c.inner.DialContext(ctx,network,destination)
}

func (c *Chain) ListenPacket(ctx context.Context,destination M.Socksaddr)(net.PacketConn,error){
    return c.inner.ListenPacket(ctx,destination)
}

func (c *Chain) Close() error {
    c.once.Do(func(){
        c.cancel()
        c.closeErr=errors.Join(c.inner.Close(),c.outer.Close())
    })
    return c.closeErr
}
