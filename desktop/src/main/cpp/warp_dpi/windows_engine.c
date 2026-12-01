#include <winsock2.h>
#include <ws2tcpip.h>
#include <windows.h>
#include <process.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <stddef.h>
#include "byedpi/proxy.h"
#include "warp_dpi_arguments.h"
#include "windows_engine.h"

int byedpi_configure(int argc, char **argv, bool runtime, char *error);
void clear_params(void);
void byedpi_windows_drain(void);
int byedpi_windows_pending(void);
static volatile LONG owner;
static volatile LONG trace_stage, trace_code, target_family, dns_ipv4, dns_ipv6;
/* Counts encrypted stream bytes, not packet sizes or data delivered by the peer. */
static volatile LONG64 local_rx, upstream_rx, local_tx, upstream_tx;
static volatile LONG rx_calls[2], tx_calls[2], partial_calls[2], idle_polls, idle_events[2];
static volatile LONG64 idle_pending[2], idle_available[2], last_rx_tick[2], last_tx_tick[2];
/* TCP_INFO_v0 wire layout, documented by Microsoft. Use a private type
   because the build targets older Windows headers; query at runtime.
   This is a read-only diagnostic, not a change to TCP settings. */
#ifndef SIO_TCP_INFO
#define SIO_TCP_INFO _WSAIORW(IOC_VENDOR, 39)
#endif
struct nf_tcp_info_v0 {
    ULONG state, mss;
    ULONG64 connection_ms;
    BOOLEAN timestamps;
    ULONG rtt_us, min_rtt_us, in_flight, cwnd, snd_wnd, rcv_wnd, rcv_buf;
    ULONG64 bytes_out, bytes_in;
    ULONG reordered, retrans, fast_retrans, dup_acks, timeout_episodes;
    UCHAR syn_retrans;
};
_Static_assert(offsetof(struct nf_tcp_info_v0, bytes_out) == 48, "TCP_INFO layout");
_Static_assert(offsetof(struct nf_tcp_info_v0, retrans) == 68, "TCP_INFO layout");
_Static_assert(sizeof(struct nf_tcp_info_v0) == 88, "TCP_INFO size");
enum { TI_STATE, TI_MSS, TI_RTT, TI_FLIGHT, TI_CWND, TI_SNDWND,
    TI_RCVWND, TI_RCVBUF, TI_OUT, TI_IN, TI_RETRANS, TI_REORDER,
    TI_DUPACK, TI_TIMEOUT, TI_COUNT };
static volatile LONG64 tcp_info[TI_COUNT];
static volatile LONG tcp_samples, tcp_error;
void win_dpi_sample_tcp(warp_socket_t fd) {
    int saved = WSAGetLastError();
    ULONG version = 0;
    DWORD returned = 0;
    struct nf_tcp_info_v0 info = {0};
    int result = WSAIoctl((SOCKET)fd, SIO_TCP_INFO, &version, sizeof(version),
        &info, sizeof(info), &returned, NULL, NULL);
    if (result == SOCKET_ERROR || returned < sizeof(info)) {
        InterlockedExchange(&tcp_error, result == SOCKET_ERROR ? WSAGetLastError() : WSAEMSGSIZE);
    } else {
        const LONG64 values[TI_COUNT] = {info.state, info.mss, info.rtt_us,
            info.in_flight, info.cwnd, info.snd_wnd, info.rcv_wnd, info.rcv_buf,
            (LONG64)info.bytes_out, (LONG64)info.bytes_in, info.retrans,
            info.reordered, info.dup_acks, info.timeout_episodes};
        for (int i = 0; i < TI_COUNT; ++i) InterlockedExchange64(&tcp_info[i], values[i]);
        InterlockedExchange(&tcp_error, 0);
        InterlockedIncrement(&tcp_samples);
    }
    WSASetLastError(saved);
}
void win_dpi_partial(int upstream, long long pending) {
    if (pending > 0) InterlockedIncrement(&partial_calls[upstream != 0]);
}
void win_dpi_poll_idle(int ue, int le, long long up, long long lp, long long ua, long long la) {
    InterlockedExchange(&idle_events[1], ue); InterlockedExchange(&idle_events[0], le);
    InterlockedExchange64(&idle_pending[1], up); InterlockedExchange64(&idle_pending[0], lp);
    InterlockedExchange64(&idle_available[1], ua); InterlockedExchange64(&idle_available[0], la);
    InterlockedIncrement(&idle_polls);
}
/* Separate diagnostics survive a later generic EOF/timeout stage. */
static volatile LONG fake_events[12], fake_error;
static volatile LONG64 fake_completed_bytes;
void win_dpi_fake_trace(int event, unsigned long code, unsigned long bytes) {
    if (event < 1 || event > 11) return;
    InterlockedIncrement(&fake_events[event]);
    if (code) InterlockedExchange(&fake_error, (LONG)code);
    if (event == 3) InterlockedAdd64(&fake_completed_bytes, (LONG64)bytes);
}
void win_dpi_count(int upstream, int sending, long long bytes) {
    if (bytes <= 0) return;
    volatile LONG64 *counter = upstream ? (sending ? &upstream_tx : &upstream_rx) : (sending ? &local_tx : &local_rx);
    InterlockedAdd64(counter, (LONG64)bytes);
    int i = upstream != 0;
    InterlockedIncrement(sending ? &tx_calls[i] : &rx_calls[i]);
    InterlockedExchange64(sending ? &last_tx_tick[i] : &last_rx_tick[i], (LONG64)GetTickCount64());
}
static void reset_counts(void) {
    InterlockedExchange(&idle_polls, 0);
    InterlockedExchange(&tcp_samples, 0); InterlockedExchange(&tcp_error, 0);
    for (int i = 0; i < TI_COUNT; ++i) InterlockedExchange64(&tcp_info[i], -1);
    for (int i = 0; i < 2; ++i) {
        InterlockedExchange(&rx_calls[i], 0); InterlockedExchange(&tx_calls[i], 0);
        InterlockedExchange(&partial_calls[i], 0); InterlockedExchange(&idle_events[i], -1);
        InterlockedExchange64(&idle_pending[i], 0); InterlockedExchange64(&idle_available[i], -1);
        InterlockedExchange64(&last_rx_tick[i], 0); InterlockedExchange64(&last_tx_tick[i], 0);
    }
    InterlockedExchange(&target_family, AF_UNSPEC);
    InterlockedExchange(&dns_ipv4, 0); InterlockedExchange(&dns_ipv6, 0);
    for (int i = 0; i < 12; ++i) InterlockedExchange(&fake_events[i], 0);
    InterlockedExchange(&fake_error, 0);
    InterlockedExchange64(&fake_completed_bytes, 0);
    InterlockedExchange64(&local_rx, 0); InterlockedExchange64(&upstream_rx, 0);
    InterlockedExchange64(&local_tx, 0); InterlockedExchange64(&upstream_tx, 0);
}
void win_dpi_trace(int stage, int code) {
    InterlockedExchange(&trace_code, code);
    InterlockedExchange(&trace_stage, stage);
}
void win_dpi_status(char *out, size_t length) {
    static const char *names[] = {"idle", "prepare", "bridge", "dns", "dns-failed", "remote-socket-failed", "tcp-connect", "tcp-failed", "tcp-connected", "recv-ended", "send-failed", "dns-resolved"};
    LONG stage = InterlockedCompareExchange(&trace_stage, 0, 0);
    LONG code = InterlockedCompareExchange(&trace_code, 0, 0);
    LONG family = InterlockedCompareExchange(&target_family, 0, 0);
    snprintf(out, length, "%s code=%ld upstream_family=%s dns_ipv4=%ld dns_ipv6=%ld local_rx=%lld upstream_tx=%lld upstream_rx=%lld local_tx=%lld fake_sync=%ld fake_pending=%ld fake_completed=%ld fake_failed=%ld fake_unknown=%ld fake_wait_failed=%ld fake_busy=%ld fake_file_error=%ld fake_error=%lu fake_completed_bytes=%lld fake_deferred=%ld fake_cancel_requested=%ld fake_cancel_failed=%ld",
        stage >= 0 && stage < (LONG)(sizeof(names)/sizeof(*names)) ? names[stage] : "unknown", (long)code,
        family == AF_INET6 ? "IPv6" : family == AF_INET ? "IPv4" : "none",
        (long)InterlockedCompareExchange(&dns_ipv4, 0, 0), (long)InterlockedCompareExchange(&dns_ipv6, 0, 0),
        (long long)InterlockedCompareExchange64(&local_rx, 0, 0), (long long)InterlockedCompareExchange64(&upstream_tx, 0, 0),
        (long long)InterlockedCompareExchange64(&upstream_rx, 0, 0), (long long)InterlockedCompareExchange64(&local_tx, 0, 0),
        (long)InterlockedCompareExchange(&fake_events[1], 0, 0), (long)InterlockedCompareExchange(&fake_events[2], 0, 0),
        (long)InterlockedCompareExchange(&fake_events[3], 0, 0), (long)InterlockedCompareExchange(&fake_events[4], 0, 0),
        (long)InterlockedCompareExchange(&fake_events[5], 0, 0), (long)InterlockedCompareExchange(&fake_events[6], 0, 0),
        (long)InterlockedCompareExchange(&fake_events[7], 0, 0), (long)InterlockedCompareExchange(&fake_events[8], 0, 0),
        (unsigned long)InterlockedCompareExchange(&fake_error, 0, 0), (long long)InterlockedCompareExchange64(&fake_completed_bytes, 0, 0),
        (long)InterlockedCompareExchange(&fake_events[9], 0, 0), (long)InterlockedCompareExchange(&fake_events[10], 0, 0), (long)InterlockedCompareExchange(&fake_events[11], 0, 0));
    size_t used = strlen(out);
    if (used < length) {
        LONG64 tick = (LONG64)GetTickCount64();
        LONG64 rx = InterlockedCompareExchange64(&last_rx_tick[1], 0, 0);
        LONG64 tx = InterlockedCompareExchange64(&last_tx_tick[0], 0, 0);
        snprintf(out + used, length - used, " up_reads=%ld local_writes=%ld up_partial=%ld local_partial=%ld idle_polls=%ld idle_up_events=%ld idle_local_events=%ld idle_up_pending=%lld idle_local_pending=%lld idle_up_available=%lld idle_local_available=%lld up_rx_age_ms=%lld local_tx_age_ms=%lld",
            (long)InterlockedCompareExchange(&rx_calls[1], 0, 0), (long)InterlockedCompareExchange(&tx_calls[0], 0, 0),
            (long)InterlockedCompareExchange(&partial_calls[1], 0, 0), (long)InterlockedCompareExchange(&partial_calls[0], 0, 0),
            (long)InterlockedCompareExchange(&idle_polls, 0, 0), (long)InterlockedCompareExchange(&idle_events[1], 0, 0), (long)InterlockedCompareExchange(&idle_events[0], 0, 0),
            (long long)InterlockedCompareExchange64(&idle_pending[1], 0, 0), (long long)InterlockedCompareExchange64(&idle_pending[0], 0, 0),
            (long long)InterlockedCompareExchange64(&idle_available[1], 0, 0), (long long)InterlockedCompareExchange64(&idle_available[0], 0, 0),
            (long long)(rx ? tick - rx : -1), (long long)(tx ? tick - tx : -1));
    }
    used = strlen(out);
    if (used < length) {
        snprintf(out + used, length - used, " tcp_samples=%ld tcp_error=%ld tcp_state=%lld tcp_mss=%lld tcp_rtt_us=%lld tcp_in_flight=%lld tcp_cwnd=%lld tcp_snd_wnd=%lld tcp_rcv_wnd=%lld tcp_rcv_buf=%lld tcp_bytes_out=%lld tcp_bytes_in=%lld tcp_retrans=%lld tcp_reordered=%lld tcp_dup_acks=%lld tcp_timeout_episodes=%lld",
            (long)InterlockedCompareExchange(&tcp_samples, 0, 0), (long)InterlockedCompareExchange(&tcp_error, 0, 0),
            (long long)InterlockedCompareExchange64(&tcp_info[TI_STATE], 0, 0),
            (long long)InterlockedCompareExchange64(&tcp_info[TI_MSS], 0, 0),
            (long long)InterlockedCompareExchange64(&tcp_info[TI_RTT], 0, 0),
            (long long)InterlockedCompareExchange64(&tcp_info[TI_FLIGHT], 0, 0),
            (long long)InterlockedCompareExchange64(&tcp_info[TI_CWND], 0, 0),
            (long long)InterlockedCompareExchange64(&tcp_info[TI_SNDWND], 0, 0),
            (long long)InterlockedCompareExchange64(&tcp_info[TI_RCVWND], 0, 0),
            (long long)InterlockedCompareExchange64(&tcp_info[TI_RCVBUF], 0, 0),
            (long long)InterlockedCompareExchange64(&tcp_info[TI_OUT], 0, 0),
            (long long)InterlockedCompareExchange64(&tcp_info[TI_IN], 0, 0),
            (long long)InterlockedCompareExchange64(&tcp_info[TI_RETRANS], 0, 0),
            (long long)InterlockedCompareExchange64(&tcp_info[TI_REORDER], 0, 0),
            (long long)InterlockedCompareExchange64(&tcp_info[TI_DUPACK], 0, 0),
            (long long)InterlockedCompareExchange64(&tcp_info[TI_TIMEOUT], 0, 0));
    }
}
#ifdef WARP_DPI_SELFTEST
static unsigned short test_port;
static int test_family = AF_INET;
void win_dpi_test_target(unsigned short port, int family) { test_port = port; test_family = family; }
#endif

struct engine {
    struct warp_arguments args;
    SOCKET listener, wake, worker_wake, stream;
    HANDLE worker;
    volatile LONG stopping;
    bool allow_ipv6;
};

static void close_socket(SOCKET *s) {
    if (*s != INVALID_SOCKET) { closesocket(*s); *s = INVALID_SOCKET; }
}

static int configure(struct warp_arguments *args, bool runtime, char *error) {
    /* These switches rely on Linux TCP internals. Never silently apply a
       different strategy than the one selected by the user. */
    for (int i = 2; i < args->count; ++i) {
        const char *arg = args->argv[i];
        if (!strcmp(arg, "--md5sig") || !strcmp(arg, "--drop-sack") ||
                !strcmp(arg, "--wait-send")) {
            snprintf(error, WARP_DPI_ERROR_SIZE, "%s is not supported on Windows.", arg);
            return -1;
        }
    }
    if (InterlockedCompareExchange(&owner, 1, 0) != 0) {
        snprintf(error, WARP_DPI_ERROR_SIZE, "The ByeDPI engine is already running.");
        return -1;
    }
    if (runtime && byedpi_windows_pending()) {
        snprintf(error, WARP_DPI_ERROR_SIZE, "Previous Windows Fake I/O is still completing; retry after it finishes.");
        InterlockedExchange(&owner, 0);
        return -1;
    }
    int rc = byedpi_configure(args->count, args->argv, runtime, error);
    if (rc || !runtime) {
        clear_params();
        InterlockedExchange(&owner, 0);
    }
    return rc;
}

int win_dpi_validate(int count, char **tokens, char *error) {
    struct warp_arguments args;
    if (warp_arguments_prepare(count, tokens, &args, error)) return -1;
    int rc = configure(&args, false, error);
    warp_arguments_free(&args);
    return rc;
}

void *win_dpi_start(int count, char **tokens, char *error) {
    struct engine *e = calloc(1, sizeof(*e));
    if (!e) { snprintf(error, WARP_DPI_ERROR_SIZE, "Unable to allocate engine"); return NULL; }
    e->listener = e->wake = e->worker_wake = e->stream = INVALID_SOCKET;
    if (warp_arguments_prepare(count, tokens, &e->args, error) ||
            configure(&e->args, true, error)) {
        warp_arguments_free(&e->args);
        free(e);
        return NULL;
    }
    /* Preserve the configured IPv6 capability across sequential streams. */
    e->allow_ipv6 = params.ipv6;
    reset_counts();
    win_dpi_trace(0, 0);
    return e;
}

static SOCKET local_listener(int *port) {
    SOCKET s = socket(AF_INET, SOCK_STREAM, IPPROTO_TCP);
    if (s == INVALID_SOCKET) return s;
    BOOL exclusive = TRUE;
    struct sockaddr_in addr = {0};
    addr.sin_family = AF_INET;
    addr.sin_addr.s_addr = htonl(INADDR_LOOPBACK);
    int length = sizeof(addr);
    if (setsockopt(s, SOL_SOCKET, SO_EXCLUSIVEADDRUSE, (char *)&exclusive, sizeof(exclusive)) ||
        bind(s, (struct sockaddr *)&addr, sizeof(addr)) || listen(s, 1) ||
        getsockname(s, (struct sockaddr *)&addr, &length)) {
        closesocket(s);
        return INVALID_SOCKET;
    }
    *port = ntohs(addr.sin_port);
    return s;
}

/* Accept only the endpoint whose source port is known to our process. */
static SOCKET accept_local(SOCKET listener, int expected_port) {
    fd_set readable;
    FD_ZERO(&readable);
    FD_SET(listener, &readable);
    struct timeval timeout = {1, 0};
    if (select(0, &readable, NULL, NULL, &timeout) != 1) return INVALID_SOCKET;
    struct sockaddr_in peer = {0};
    int size = sizeof(peer);
    SOCKET s = accept(listener, (struct sockaddr *)&peer, &size);
    if (s != INVALID_SOCKET && (peer.sin_addr.s_addr != htonl(INADDR_LOOPBACK) ||
            ntohs(peer.sin_port) != expected_port)) {
        closesocket(s);
        s = INVALID_SOCKET;
    }
    return s;
}

static int wake_pair(SOCKET *writer, SOCKET *reader) {
    int port = 0;
    SOCKET listener = local_listener(&port);
    if (listener == INVALID_SOCKET) return -1;
    *writer = socket(AF_INET, SOCK_STREAM, IPPROTO_TCP);
    *reader = INVALID_SOCKET;
    if (*writer != INVALID_SOCKET) {
        struct sockaddr_in addr = {0};
        addr.sin_family = AF_INET;
        addr.sin_addr.s_addr = htonl(INADDR_LOOPBACK);
        addr.sin_port = htons(port);
        if (!connect(*writer, (struct sockaddr *)&addr, sizeof(addr))) {
            int len = sizeof(addr);
            if (!getsockname(*writer, (struct sockaddr *)&addr, &len))
                *reader = accept_local(listener, ntohs(addr.sin_port));
        }
    }
    closesocket(listener);
    if (*reader == INVALID_SOCKET) {
        close_socket(writer);
        return -1;
    }
    return 0;
}

/* Windows 8+ asynchronous resolver: cancellation is serviced while DNS is
   pending, and its OVERLAPPED storage stays alive until completion. */
static int resolve_target(struct engine *e, union sockaddr_u *target) {
    win_dpi_trace(3, 0);
#ifdef WARP_DPI_SELFTEST
    if (test_port) {
        if (test_family == AF_INET6 && e->allow_ipv6) {
            target->in6.sin6_family = AF_INET6;
            target->in6.sin6_addr.s6_addr[15] = 1;
            target->in6.sin6_port = htons(test_port);
        } else if (test_family == AF_INET) {
            target->in.sin_family = AF_INET;
            target->in.sin_addr.s_addr = htonl(INADDR_LOOPBACK);
            target->in.sin_port = htons(test_port);
        } else {
            win_dpi_trace(4, WSAEAFNOSUPPORT);
            return -1;
        }
        win_dpi_trace(11, 0);
        return 0;
    }
#endif
    /* Some MinGW headers omit these Windows 8+ declarations. Resolve the
       documented Winsock exports rather than depend on SDK declarations. */
    typedef INT (WSAAPI *cancel_fn)(LPHANDLE);
    typedef INT (WSAAPI *result_fn)(LPOVERLAPPED);
    HMODULE winsock = GetModuleHandleW(L"ws2_32.dll");
    if (!winsock) { win_dpi_trace(4, (int)GetLastError()); return -1; }
    cancel_fn cancel_lookup = (cancel_fn)GetProcAddress(winsock, "GetAddrInfoExCancel");
    result_fn lookup_result = (result_fn)GetProcAddress(winsock, "GetAddrInfoExOverlappedResult");
    if (!cancel_lookup || !lookup_result) { win_dpi_trace(4, (int)GetLastError()); return -1; }
    ADDRINFOEXW hints = {0}, *addresses = NULL;
    hints.ai_family = e->allow_ipv6 ? AF_UNSPEC : AF_INET;
    hints.ai_socktype = SOCK_STREAM;
    hints.ai_protocol = IPPROTO_TCP;
    hints.ai_flags = AI_ADDRCONFIG;
    OVERLAPPED ov = {0};
    ov.hEvent = CreateEventW(NULL, TRUE, FALSE, NULL);
    if (!ov.hEvent) { win_dpi_trace(4, (int)GetLastError()); return -1; }
    HANDLE lookup = NULL;
    int rc = GetAddrInfoExW(L"api.cloudflareclient.com", L"443", NS_DNS, NULL,
        &hints, &addresses, NULL, &ov, NULL, &lookup);
    if (rc == WSA_IO_PENDING) {
        ULONGLONG deadline = GetTickCount64() + 10000;
        while (WaitForSingleObject(ov.hEvent, 100) == WAIT_TIMEOUT) {
            if (InterlockedCompareExchange(&e->stopping, 0, 0) || GetTickCount64() >= deadline) {
                cancel_lookup(&lookup);
                /* Windows owns the request until the completion notification. */
                WaitForSingleObject(ov.hEvent, INFINITE);
                break;
            }
        }
        rc = lookup_result(&ov);
    }
    /* Keep Windows' address ordering, like Android's first usable
       getaddrinfo result. Do not race streams or replay application data. */
    int ok = 0;
    if (!rc && !InterlockedCompareExchange(&e->stopping, 0, 0)) {
        for (ADDRINFOEXW *a = addresses; a; a = a->ai_next) {
            if (!a->ai_addr || a->ai_addrlen > sizeof(*target)) continue;
            if (a->ai_family == AF_INET && a->ai_addrlen >= sizeof(struct sockaddr_in))
                InterlockedIncrement(&dns_ipv4);
            else if (a->ai_family == AF_INET6 && e->allow_ipv6 &&
                    a->ai_addrlen >= sizeof(struct sockaddr_in6))
                InterlockedIncrement(&dns_ipv6);
            else continue;
            if (a->ai_addr->sa_family != a->ai_family) continue;
            if (!ok) {
                memcpy(target, a->ai_addr, a->ai_addrlen);
                ok = 1;
            }
        }
        if (!ok) rc = WSAHOST_NOT_FOUND;
    }
    if (addresses) FreeAddrInfoExW(addresses);
    CloseHandle(ov.hEvent);
    win_dpi_trace(ok ? 11 : 4, rc);
    return ok ? 0 : -1;
}

/* The local Java bridge stays IPv4 loopback. Choose the actual remote
   socket family independently, avoiding mapped IPv4 sockets. This runs
   only on the sole worker, after the previous worker has joined. */
static void configure_target_family(const union sockaddr_u *target) {
    int family = target->sa.sa_family;
    memset(&params.baddr, 0, sizeof(params.baddr));
    params.baddr.sa.sa_family = family;
    params.ipv6 = family == AF_INET6;
    InterlockedExchange(&target_family, family);
    if (!params.custom_ttl) {
        SOCKET s = socket(family, SOCK_STREAM, IPPROTO_TCP);
        if (s != INVALID_SOCKET) {
            int ttl = 0, length = sizeof(ttl);
            int level = family == AF_INET6 ? IPPROTO_IPV6 : IPPROTO_IP;
            int option = family == AF_INET6 ? IPV6_UNICAST_HOPS : IP_TTL;
            if (!getsockopt(s, level, option, (char *)&ttl, &length) &&
                    ttl > 0 && ttl <= 255) params.def_ttl = ttl;
            closesocket(s);
        }
    }
}

static unsigned __stdcall worker_main(void *opaque) {
    struct engine *e = opaque;
    union sockaddr_u target = {0};
    if (!InterlockedCompareExchange(&e->stopping, 0, 0) &&
        !resolve_target(e, &target) &&
        !InterlockedCompareExchange(&e->stopping, 0, 0)) {
        configure_target_family(&target);
        byedpi_private_loop((warp_socket_t)e->stream, (warp_socket_t)e->worker_wake, &target);
        byedpi_windows_drain();
        return 0;
    }
    closesocket(e->stream);
    closesocket(e->worker_wake);
    return 0;
}

static void stop_stream(struct engine *e) {
    close_socket(&e->listener);
    if (e->worker) {
        InterlockedExchange(&e->stopping, 1);
        /* EOF on the wake socket is sufficient; no blocking send. */
        shutdown(e->wake, SD_BOTH);
        close_socket(&e->wake);
        WaitForSingleObject(e->worker, INFINITE);
        CloseHandle(e->worker);
        e->worker = NULL;
        e->stream = e->worker_wake = INVALID_SOCKET;
    } else {
        close_socket(&e->wake);
        close_socket(&e->stream);
        close_socket(&e->worker_wake);
    }
}

int win_dpi_prepare(void *handle) {
    struct engine *e = handle;
    stop_stream(e);
    if (byedpi_windows_pending()) return -1;
    reset_counts();
    InterlockedExchange(&e->stopping, 0);
    int port = 0;
    e->listener = local_listener(&port);
    win_dpi_trace(1, e->listener == INVALID_SOCKET ? WSAGetLastError() : 0);
    return e->listener == INVALID_SOCKET ? -1 : port;
}

int win_dpi_connect(void *handle, int client_port) {
    struct engine *e = handle;
    if (e->listener == INVALID_SOCKET || client_port < 1 || client_port > 65535) return -1;
    e->stream = accept_local(e->listener, client_port);
    close_socket(&e->listener);
    if (e->stream == INVALID_SOCKET) { win_dpi_trace(2, WSAGetLastError()); return -1; }
    win_dpi_trace(2, 0);
    u_long nonblocking = 1;
    if (ioctlsocket(e->stream, FIONBIO, &nonblocking) ||
        wake_pair(&e->wake, &e->worker_wake) ||
        ioctlsocket(e->worker_wake, FIONBIO, &nonblocking)) {
        stop_stream(e);
        return -1;
    }
    e->worker = (HANDLE)_beginthreadex(NULL, 0, worker_main, e, 0, NULL);
    if (!e->worker) { stop_stream(e); return -1; }
    return 0;
}

void win_dpi_stop(void *handle) {
    struct engine *e = handle;
    stop_stream(e);
    clear_params();
    warp_arguments_free(&e->args);
    free(e);
    InterlockedExchange(&owner, 0);
}
