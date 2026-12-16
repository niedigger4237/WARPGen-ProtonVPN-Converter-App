// SPDX-License-Identifier: GPL-3.0-or-later
package nfprobelite

import (
    "context"
    "errors"
    "io"
    "net"
    "net/netip"
    "strings"
    "time"

    "github.com/miekg/dns"
    M "github.com/sagernet/sing/common/metadata"
    N "github.com/sagernet/sing/common/network"
)

// Resolver is deliberately scoped to a single numeric DNS server and the
// explicitly provided exit. No OS resolver, hosts file, or direct fallback.
type Resolver struct {
    exit N.Dialer
    server M.Socksaddr
}

func NewResolver(exit N.Dialer, server M.Socksaddr) (*Resolver, error) {
    if exit == nil || !server.Addr.IsValid() || server.Addr.IsUnspecified() || server.Port == 0 {
        return nil, errors.New("invalid DNS exit or server")
    }
    return &Resolver{exit:exit, server:server}, nil
}

func (r *Resolver) exchange(ctx context.Context, network string, query *dns.Msg) (*dns.Msg, error) {
    if err := ctx.Err(); err != nil { return nil, err }
    conn, err := r.exit.DialContext(ctx, network, r.server)
    if err != nil { return nil, err }
    defer conn.Close()
    stop := context.AfterFunc(ctx, func(){ _ = conn.Close() })
    defer stop()
    if deadline, ok := ctx.Deadline(); ok {
        if err := conn.SetDeadline(deadline); err != nil { return nil, err }
    }
    var response *dns.Msg
    if network == "udp" {
        raw, err := query.Pack()
        if err != nil { return nil, err }
        n, err := conn.Write(raw)
        if err != nil { return nil, err }
        if n != len(raw) { return nil, io.ErrShortWrite }
        buf := make([]byte, 65535)
        n, err = conn.Read(buf)
        if err != nil {
            if ctx.Err() != nil { return nil, ctx.Err() }
            return nil, err
        }
        response = new(dns.Msg)
        if err := response.Unpack(buf[:n]); err != nil { return nil, errors.New("invalid DNS response") }
    } else {
        stream := &dns.Conn{Conn:conn}
        if err := stream.WriteMsg(query); err != nil { return nil, err }
        response, err = stream.ReadMsg()
        if err != nil {
            if ctx.Err() != nil { return nil, ctx.Err() }
            return nil, err
        }
    }
    if err := ctx.Err(); err != nil { return nil, err }
    if !response.Response || response.Id != query.Id || response.Opcode != query.Opcode ||
        len(response.Question) != 1 || !sameQuestion(response.Question[0], query.Question[0]) {
        return nil, errors.New("unmatched DNS response")
    }
    return response, nil
}

func sameQuestion(a, b dns.Question) bool {
    return strings.EqualFold(a.Name,b.Name) && a.Qtype == b.Qtype && a.Qclass == b.Qclass
}

// LookupIP resolves one address family. The caller chooses A or AAAA and
// owns the policy for combining families. The entire CNAME walk is bounded.
func (r *Resolver) LookupIP(ctx context.Context, domain string, qtype uint16) ([]netip.Addr, error) {
    if qtype != dns.TypeA && qtype != dns.TypeAAAA { return nil, errors.New("unsupported DNS query type") }
    if domain == "" { return nil, errors.New("invalid DNS name") }
    name := strings.ToLower(dns.Fqdn(domain))
    if _, ok := dns.IsDomainName(name); !ok { return nil, errors.New("invalid DNS name") }
    ctx, cancel := context.WithTimeout(ctx, 5*time.Second)
    defer cancel()
    fail := func() ([]netip.Addr, error) {
        if err := ctx.Err(); err != nil { return nil, err }
        return nil, &net.DNSError{Err:"tunnel DNS lookup failed"}
    }
    visited := map[string]bool{}
    for len(visited) < 8 {
        query := new(dns.Msg)
        query.SetQuestion(name, qtype)
        query.SetEdns0(1232, false)
        response, err := r.exchange(ctx, "udp", query)
        if err != nil { return fail() }
        if response.Truncated {
            response, err = r.exchange(ctx, "tcp", query)
            if err != nil || response.Truncated { return fail() }
        }
        if response.Rcode != dns.RcodeSuccess { return fail() }
        for len(visited) < 8 {
            if visited[name] { return fail() }
            visited[name] = true
            var addresses []netip.Addr
            var alias string
            for _, rr := range response.Answer {
                if rr.Header().Class != dns.ClassINET || !strings.EqualFold(rr.Header().Name,name) { continue }
                var ip netip.Addr
                switch v := rr.(type) {
                case *dns.A:
                    if qtype == dns.TypeA { ip,_ = netip.AddrFromSlice(v.A) }
                case *dns.AAAA:
                    if qtype == dns.TypeAAAA { ip,_ = netip.AddrFromSlice(v.AAAA) }
                case *dns.CNAME:
                    target := strings.ToLower(dns.Fqdn(v.Target))
                    if alias != "" && alias != target { return fail() }
                    alias = target
                }
                if ip.IsValid() {
                    ip = ip.Unmap()
                    if (qtype == dns.TypeA && ip.Is4()) || (qtype == dns.TypeAAAA && ip.Is6()) {
                        addresses = append(addresses,ip)
                    }
                }
            }
            if len(addresses)>0 {
                if alias != "" { return fail() }
                return addresses,nil
            }
            if alias == "" {
                // If this answer ended at an alias, ask the same server for
                // that alias. A response without a CNAME or address is final.
                if name != query.Question[0].Name {
                    delete(visited,name)
                    break
                }
                return fail()
            }
            name = alias
        }
    }
    return fail()
}
