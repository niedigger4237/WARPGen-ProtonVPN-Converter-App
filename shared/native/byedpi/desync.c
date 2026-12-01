
#include "desync.h"

#include <stdio.h>
#include <string.h>

#ifndef _WIN32
    #include <unistd.h>
    #include <time.h>
    #include <sys/time.h>
    #include <sys/socket.h>
    #include <sys/mman.h>
    #include <arpa/inet.h>
    #include <fcntl.h>

    #ifndef __linux__
    #include <netinet/tcp.h>
    #else
    #include <linux/tcp.h>
    #include <linux/filter.h>
    #endif
#else
    #include <winsock2.h>
    #include <ws2tcpip.h>
    #include <mswsock.h>
#endif

#include "packets.h"
#include "error.h"

#define DEFAULT_TTL 8
#define ERR_WAIT -12


int setttl(warp_socket_t fd, int ttl)
{
    int ret6 = setsockopt(fd, IPPROTO_IPV6,
        IPV6_UNICAST_HOPS, (char *)&ttl, sizeof(ttl));
    int ret4 = setsockopt(fd, IPPROTO_IP,
        IP_TTL, (char *)&ttl, sizeof(ttl));

    if (ret4 && ret6) {
        uniperror("setttl");
        return -1;
    }
    return 0;
}


#ifdef __linux__
static int drop_sack(warp_socket_t fd)
{
    struct sock_filter code[] = {
        { 0x30, 0, 0, 0x0000000c },
        { 0x74, 0, 0, 0x00000004 },
        { 0x35, 0, 3, 0x0000000b },
        { 0x30, 0, 0, 0x00000022 },
        { 0x15, 0, 1, 0x00000005 },
        { 0x6,  0, 0, 0x00000000 },
        { 0x6,  0, 0, 0x00040000 },
    };
    struct sock_fprog bpf = {
        .len = sizeof(code)/sizeof(*code),
        .filter = code
    };
    if (setsockopt(fd, SOL_SOCKET,
            SO_ATTACH_FILTER, (char *)&bpf, sizeof(bpf)) == -1) {
        uniperror("setsockopt SO_ATTACH_FILTER");
        return -1;
    }
    return 0;
}


static bool sock_has_notsent(warp_socket_t sfd)
{
    struct tcp_info tcpi;
    socklen_t ts = sizeof(tcpi);

    if (getsockopt(sfd, IPPROTO_TCP,
            TCP_INFO, (char *)&tcpi, &ts) < 0) {
        perror("getsockopt TCP_INFO");
        return 0;
    }
    if (tcpi.tcpi_state != 1) {
        LOG(LOG_E, "state: %d\n", tcpi.tcpi_state);
        return 0;
    }
    if (ts <= offsetof(struct tcp_info, tcpi_notsent_bytes)) {
        LOG(LOG_E, "tcpi_notsent_bytes not provided\n");
        return 0;
    }
    return tcpi.tcpi_notsent_bytes != 0;
}


static char *alloc_pktd(size_t n)
{
    char *p = mmap(0, n, PROT_WRITE | PROT_READ, MAP_PRIVATE | MAP_ANONYMOUS, 0, 0);
    return p == MAP_FAILED ? 0 : p;
}
#else
#define sock_has_notsent(sfd) 0

#ifdef _WIN32
/* Match anonymous mmap zero initialization: the fake template may be
   shorter than the allocated buffer. Never send uninitialized heap bytes. */
#define alloc_pktd(n) calloc(1, (n))
#else
#define alloc_pktd(n) malloc(n)
#endif
#endif


static struct packet get_tcp_fake(const char *buffer, ssize_t n,
        struct proto_info *info, const struct desync_params *opt)
{
    struct packet pkt = { 0 };
    if (opt->fake_data.data) {
        pkt = opt->fake_data;
    }
    else {
        if (!info->type) {
            if (is_tls_chello(buffer, n)) info->type = IS_HTTPS;
            else if (is_http(buffer, n)) info->type = IS_HTTP;
        }
        pkt = info->type == IS_HTTP ? fake_http : fake_tls;
    }
    ssize_t ps = n > pkt.size ? n : pkt.size;

    char *p = alloc_pktd(ps);
    if (!p) {
        uniperror("malloc/mmap");
        pkt.data = 0; return pkt;
    }
    const char *sni = 0;
    if (opt->fake_sni_count) {
        sni = opt->fake_sni_list[rand() % opt->fake_sni_count];
    }
    do {
        ssize_t f_size = opt->fake_tls_size;
        if (f_size < 0) {
            f_size = n + f_size;
        }
        if (f_size > n || f_size <= 0) {
            f_size = n;
        }
        if ((opt->fake_mod & FM_ORIG) && info->type == IS_HTTPS) {
            memcpy(p, buffer, n);

            if (!sni || !change_tls_sni(sni, p, n, f_size)) {
                break;
            }
            LOG(LOG_E, "change sni error\n");
        }
        memcpy(p, pkt.data, pkt.size);
        if (sni && change_tls_sni(sni, p, pkt.size, f_size) < 0) {
            break;
        }
    } while(0);

    if (opt->fake_mod & FM_RAND) {
        randomize_tls(p, ps);
    }
    pkt.data = p;
    pkt.size = ps;

    if (opt->fake_offset.m) {
        pkt.off = gen_offset(opt->fake_offset.pos,
            opt->fake_offset.flag, buffer, n, 0, info);
        if (pkt.off > 0 && pkt.off < pkt.size) {
            size_t remaining = pkt.size - pkt.off;
            memmove(p, p + pkt.off, remaining);
            memset(p + remaining, 0, pkt.off);
        }
        pkt.off = 0;
    }
    return pkt;
}


#ifdef __linux__
static int set_md5sig(warp_socket_t sfd, unsigned short key_len)
{
    struct tcp_md5sig md5 = {
        .tcpm_keylen = key_len
    };
    socklen_t addr_size = sizeof(md5.tcpm_addr);

    if (getpeername(sfd,
            (struct sockaddr *)&md5.tcpm_addr, &addr_size) < 0) {
        uniperror("getpeername");
        return -1;
    }
    if (setsockopt(sfd, IPPROTO_TCP,
            TCP_MD5SIG, (char *)&md5, sizeof(md5)) < 0) {
        uniperror("setsockopt TCP_MD5SIG");
        return -1;
    }
    return 0;
}


static ssize_t send_fake(struct eval *val, const char *buffer,
        long pos, const struct desync_params *opt, struct packet pkt)
{
    int fds[2];
    if (pipe2(fds, O_CLOEXEC | O_NONBLOCK) < 0) {
        uniperror("pipe");
        munmap(pkt.data, pkt.size);
        return -1;
    }
    ssize_t ret = -1;

    val->restore_orig = buffer;
    val->restore_orig_len = 0;

    while (1) {
        char *p = pkt.data + pkt.off;
        val->restore_fake = p;
        val->restore_fake_len = pkt.size;

        if (setttl(val->fd, opt->ttl ? opt->ttl : DEFAULT_TTL) < 0) {
            break;
        }
        val->restore_ttl = 1;
        if (opt->md5sig && set_md5sig(val->fd, 5)) {
            break;
        }
        val->restore_md5 = opt->md5sig;

        struct iovec vec = { .iov_base = p, .iov_len = pos };

        ssize_t len = vmsplice(fds[1], &vec, 1, SPLICE_F_GIFT | SPLICE_F_NONBLOCK);
        if (len < 0) {
            uniperror("vmsplice");
            break;
        }
        len = splice(fds[0], 0, val->fd, 0, len, SPLICE_F_NONBLOCK);
        if (len < 0) {
            uniperror("splice");
            break;
        }
        val->restore_orig_len = len;
        ret = len;
        break;
    }
    close(fds[0]);
    close(fds[1]);
    return ret;
}
#endif

#ifdef _WIN32
#define MAX_TF 2
/* Diagnostic events: no payload, host, or file path is recorded. */
void win_dpi_fake_trace(int event, unsigned long code, unsigned long bytes);

struct tf_s {
    HANDLE tfile;
    OVERLAPPED ov;
    SOCKET socket;
    bool socket_open;
    bool result_recorded;
    bool winsock_ref;
};

static struct tf_s tf_exems[MAX_TF] = { 0 };

/* Query completion only while the original socket is still valid.
   A signaled event after close establishes completion, not success. */
static void record_tf_result(struct tf_s *s)
{
    if (!s->socket_open || s->result_recorded || !s->ov.hEvent)
        return;
    DWORD bytes = 0, flags = 0;
    if (WSAGetOverlappedResult(s->socket, &s->ov, &bytes, FALSE, &flags)) {
        win_dpi_fake_trace(3, 0, bytes);
        s->result_recorded = true;
    } else {
        int error = WSAGetLastError();
        if (error != WSA_IO_INCOMPLETE) {
            win_dpi_fake_trace(4, (unsigned long)error, bytes);
            s->result_recorded = true;
        }
    }
}

void byedpi_windows_before_socket_close(warp_socket_t fd)
{
    int saved = WSAGetLastError();
    for (int i = 0; i < MAX_TF; ++i) {
        struct tf_s *s = &tf_exems[i];
        if (s->socket_open && s->socket == (SOCKET)fd) {
            record_tf_result(s);
            if (!s->result_recorded) {
                /* Target only this operation; closesocket also requests cancellation. */
                if (CancelIoEx((HANDLE)(uintptr_t)fd, &s->ov))
                    win_dpi_fake_trace(10, 0, 0);
                else {
                    DWORD error = GetLastError();
                    if (error != ERROR_NOT_FOUND) win_dpi_fake_trace(11, error, 0);
                }
            }
            s->socket_open = false;
        }
    }
    WSASetLastError(saved);
}

/* The slots are static so OVERLAPPED storage remains valid even after a
   session ends. A slot owns a Winsock reference until completion; final
   WSACleanup must not suppress a pending completion notification. */
static void release_tf(struct tf_s *s)
{
    if (s->ov.hEvent) CloseHandle(s->ov.hEvent);
    if (s->tfile) CloseHandle(s->tfile);
    bool winsock_ref = s->winsock_ref;
    memset(s, 0, sizeof(*s));
    if (winsock_ref) WSACleanup();
}

static bool reap_tf(struct tf_s *s, DWORD timeout)
{
    if (!s->tfile) return true;
    if (!s->ov.hEvent) return false;
    DWORD wait = WaitForSingleObject(s->ov.hEvent, timeout);
    if (wait != WAIT_OBJECT_0) {
        if (wait == WAIT_FAILED)
            win_dpi_fake_trace(6, GetLastError(), 0);
        return false;
    }
    record_tf_result(s);
    if (!s->result_recorded) win_dpi_fake_trace(5, 0, 0);
    release_tf(s);
    return true;
}

/* Called by the worker after closing its sockets. No unbounded wait on
   TransmitFile: unreaped operations retain their file, event and storage. */
void byedpi_windows_drain(void)
{
    ULONGLONG deadline = GetTickCount64() + 1000;
    for (int i = 0; i < MAX_TF; ++i) {
        ULONGLONG now = GetTickCount64();
        DWORD remaining = now < deadline ? (DWORD)(deadline - now) : 0;
        if (!reap_tf(&tf_exems[i], remaining))
            win_dpi_fake_trace(9, WAIT_TIMEOUT, 0);
    }
}

/* Do not allow a later strategy/session to overwrite a quarantined slot.
   Called while the engine owner lock is held, before runtime setup. */
int byedpi_windows_pending(void)
{
    int pending = 0;
    for (int i = 0; i < MAX_TF; ++i)
        if (!reap_tf(&tf_exems[i], 0)) ++pending;
    return pending;
}

static struct tf_s *getTFE(void)
{
    for (int i = 0; i < MAX_TF; ++i) {
        if (reap_tf(&tf_exems[i], 0)) return &tf_exems[i];
    }
    return NULL;
}


static HANDLE openTempFile(void)
{
    char path[MAX_PATH], temp[MAX_PATH + 1];
    DWORD path_len = GetTempPath(sizeof(temp), temp);
    if (!path_len || path_len >= sizeof(temp)) {
        uniperror("GetTempPath");
        return 0;
    }
    if (!GetTempFileName(temp, "t", 0, path)) {
        uniperror("GetTempFileName");
        return 0;
    }
    LOG(LOG_L, "temp file: %s\n", path);

    HANDLE hfile = CreateFileA(path, GENERIC_READ | GENERIC_WRITE,
        FILE_SHARE_READ | FILE_SHARE_WRITE, NULL, CREATE_ALWAYS,
            FILE_ATTRIBUTE_TEMPORARY | FILE_FLAG_DELETE_ON_CLOSE, NULL);
    if (hfile == INVALID_HANDLE_VALUE) {
        DWORD error = GetLastError();
        DeleteFileA(path);
        SetLastError(error);
        uniperror("CreateFileA");
        return 0;
    }
    return hfile;
}


#ifdef WARP_DPI_SELFTEST
/* Deterministic simulation of delayed completion: no I/O is submitted.
   Exercise the same drain/reap functions and prove that an unsignaled
   event prevents slot reuse until the completion signal arrives. */
int byedpi_windows_test_deferred_cleanup(void)
{
    if (byedpi_windows_pending()) return 1;
    struct tf_s *s = &tf_exems[0];
    s->tfile = openTempFile();
    if (!s->tfile) return 2;
    s->ov.hEvent = CreateEvent(NULL, TRUE, FALSE, NULL);
    if (!s->ov.hEvent) { release_tf(s); return 3; }
    HANDLE event = s->ov.hEvent, file = s->tfile;
    WSADATA wsa;
    if (WSAStartup(MAKEWORD(2, 2), &wsa)) { release_tf(s); return 4; }
    s->winsock_ref = true;
    ULONGLONG start = GetTickCount64();
    byedpi_windows_drain();
    ULONGLONG elapsed = GetTickCount64() - start;
    DWORD flags = 0;
    bool retained = elapsed >= 900 && elapsed < 4000 &&
        s->ov.hEvent == event && s->tfile == file && s->winsock_ref &&
        GetHandleInformation(event, &flags) &&
        GetHandleInformation(file, &flags) &&
        byedpi_windows_pending() == 1 && getTFE() != s;
    /* Also exercise the actual runtime admission guard. */
    char error[256];
    extern void *win_dpi_start(int count, char **tokens, char *error);
    extern void win_dpi_stop(void *handle);
    void *blocked = win_dpi_start(0, NULL, error);
    if (blocked) { win_dpi_stop(blocked); retained = false; }
    if (!SetEvent(event)) return 5;
    if (byedpi_windows_pending() != 0 || s->tfile || s->ov.hEvent ||
        s->winsock_ref) return 6;
    if (GetHandleInformation(event, &flags) || GetHandleInformation(file, &flags))
        return 7;
    return retained ? 0 : 8;
}
#endif

static ssize_t send_fake(struct eval *val, const char *buffer,
        long pos, const struct desync_params *opt, struct packet pkt)
{
    struct tf_s *s = getTFE();
    if (!s) {
        win_dpi_fake_trace(7, 0, 0);
        return ERR_WAIT;
    }
    HANDLE hfile = openTempFile();
    if (!hfile) {
        win_dpi_fake_trace(8, GetLastError(), 0);
        return -1;
    }
    s->tfile = hfile;
    s->socket = (SOCKET)val->fd;
    WSADATA wsa;
    int startup = WSAStartup(MAKEWORD(2, 2), &wsa);
    if (startup) {
        win_dpi_fake_trace(4, (unsigned long)startup, 0);
        release_tf(s);
        return -1;
    }
    s->winsock_ref = true;
    ssize_t len = -1, ps = pkt.size - pkt.off;
    bool queued = false;

    while (1) {
        DWORD wrtcnt = 0;
        DWORD expected = (DWORD)(ps < pos ? ps : pos);
        BOOL wrote = WriteFile(hfile, pkt.data + pkt.off, expected, &wrtcnt, 0);
        if (!wrote || wrtcnt != expected) {
            win_dpi_fake_trace(8, wrote ? ERROR_WRITE_FAULT : GetLastError(), wrtcnt);
            uniperror("WriteFile");
            break;
        }
        if (ps < pos) {
            if (SetFilePointer(hfile, pos, 0, FILE_BEGIN) == INVALID_SET_FILE_POINTER) {
                uniperror("SetFilePointer");
                break;
            }
            if (!SetEndOfFile(hfile)) {
                uniperror("SetFileEnd");
                break;
            }
        }
        if (SetFilePointer(hfile, 0, 0, FILE_BEGIN) == INVALID_SET_FILE_POINTER) {
            uniperror("SetFilePointer");
            break;
        }
        if (setttl(val->fd, opt->ttl ? opt->ttl : DEFAULT_TTL) < 0) {
            break;
        }
        s->ov.hEvent = CreateEvent(NULL, TRUE, FALSE, NULL);
        if (!s->ov.hEvent) {
            uniperror("CreateEvent");
            break;
        }
        BOOL immediate = TransmitFile(val->fd, s->tfile, pos, pos, &s->ov,
                NULL, TF_USE_KERNEL_APC | TF_WRITE_BEHIND);
        if (!immediate) {
            int error = WSAGetLastError();
            if (error != WSA_IO_PENDING) {
                win_dpi_fake_trace(4, (unsigned long)error, 0);
                WSASetLastError(error);
                uniperror("TransmitFile");
                break;
            }
        }
        queued = true;
        s->socket_open = true;
        win_dpi_fake_trace(immediate ? 1 : 2, 0, (unsigned long)pos);
        if (SetFilePointer(hfile, 0, 0, FILE_BEGIN) == INVALID_SET_FILE_POINTER) {
            uniperror("SetFilePointer");
            break;
        }
        wrote = WriteFile(hfile, buffer, (DWORD)pos, &wrtcnt, 0);
        if (!wrote || wrtcnt != (DWORD)pos) {
            win_dpi_fake_trace(8, wrote ? ERROR_WRITE_FAULT : GetLastError(), wrtcnt);
            uniperror("WriteFile");
            break;
        }
        if (setttl(val->fd, params.def_ttl) < 0) {
            break;
        }
        record_tf_result(s);
        len = pos;
        break;
    }
    if (len < 0 && !queued) release_tf(s);
    return len;
}
#endif

static void restore_state(struct eval *val)
{
    #ifdef __linux__
    if (val->restore_fake) {
        memcpy(val->restore_fake,
            val->restore_orig, val->restore_orig_len);
        munmap(val->restore_fake, val->restore_fake_len);
        val->restore_fake = 0;
    }
    if (val->restore_md5) {
        set_md5sig(val->fd, 0);
        val->restore_md5 = 0;
    }
    #endif
    if (val->restore_ttl) {
        setttl(val->fd, params.def_ttl);
        val->restore_ttl = 0;
    }
}


static ssize_t send_oob(warp_socket_t sfd, char *buffer,
        ssize_t n, long pos, const char *c)
{
    if (n <= pos) {
        return -1;
    }
    char rchar = buffer[pos];
    buffer[pos] = c[1] ? c[0] : 'a';

    ssize_t len = send(sfd, buffer, pos + 1, MSG_OOB);
    buffer[pos] = rchar;

    if (len < 0) {
        uniperror("send");
        return -1;
    }

    len--;
    if (len != pos) {
        return len;
    }
    return len;
}


static void init_proto_info(
        const char *buffer, size_t n, struct proto_info *info)
{
    if (!info->init) {
        char *host = 0;

        if ((info->host_len = parse_tls(buffer, n, &host))) {
            info->type = IS_HTTPS;
        }
        else if ((info->host_len = parse_http(buffer, n, &host, 0))) {
            info->type = IS_HTTP;
        }
        info->host_pos = host ? host - buffer : 0;
        info->init = 1;
    }
}


static long gen_offset(long pos, int flag,
        const char *buffer, size_t n, long lp, struct proto_info *info)
{
    if (flag & (OFFSET_SNI | OFFSET_HOST)) {
        init_proto_info(buffer, n, info);

        if (!info->host_pos
                || ((flag & OFFSET_SNI) && info->type != IS_HTTPS)) {
            return -1;
        }
        pos += info->host_pos;

        if (flag & OFFSET_END)
            pos += info->host_len;
        else if (flag & OFFSET_MID)
            pos += (info->host_len / 2);
        else if ((flag & OFFSET_RAND) && info->host_len > 0)
            pos += (rand() % info->host_len);
    }
    else if (flag & OFFSET_RAND) {
        if (lp < 0 || (size_t)lp >= n)
            return -1;
        pos += lp + (rand() % (n - lp));
    }
    else if (flag & OFFSET_MID) {
        pos += (n / 2);
    }
    else if (pos < 0 || (flag & OFFSET_END)) {
        pos += n;
    }
    return pos;
}


static void tamp(char *buffer, size_t bfsize, ssize_t *n,
        const struct desync_params *dp, struct proto_info *info)
{
    if (dp->mod_http && is_http(buffer, *n)) {
        LOG(LOG_S, "modify HTTP: n=%zd\n", *n);
        if (mod_http(buffer, *n, dp->mod_http)) {
            LOG(LOG_E, "mod http error\n");
        }
    }
    if (dp->tlsminor_set && is_tls_chello(buffer, *n)) {
        ((uint8_t *)buffer)[2] = dp->tlsminor;
    }
    if (dp->tlsrec_n && is_tls_chello(buffer, *n)) {
        long lp = 0;
        struct part part;
        int i = 0, r = 0, rc = 0;

        for (; r > 0 || i < dp->tlsrec_n; rc++, r--) {
            if (r <= 0) {
                part = dp->tlsrec[i];
                r = part.r; i++;
            }
            long pos = rc * 5;
            pos += gen_offset(part.pos,
                part.flag, buffer, *n - pos, lp, info);

            if (part.pos < 0 || part.flag) {
                pos -= 5;
            }
            pos += (long )part.s * (part.r - r);
            if (pos < lp) {
                LOG(LOG_E, "tlsrec cancel: %ld < %ld\n", pos, lp);
                break;
            }
            if (!part_tls(buffer + lp,
                    bfsize - lp, *n - lp, pos - lp)) {
                LOG(LOG_E, "tlsrec error: pos=%ld, n=%zd\n", pos, *n);
                break;
            }
            LOG(LOG_S, "tlsrec: pos=%ld, n=%zd\n", pos, *n);
            *n += 5;
            lp = pos + 5;
        }
    }
}


ssize_t desync(struct poolhd *pool,
        struct eval *val, struct buffer *buff, ssize_t *np, bool *wait)
{
    struct desync_params dp = *val->pair->dp;
    struct proto_info info = { 0 };

    warp_socket_t sfd = val->fd;

    char *buffer = buff->data;
    size_t bfsize = buff->size;
    ssize_t offset = buff->offset;

    ssize_t skip = val->pair->round_sent;
    unsigned int part_skip = val->pair->part_sent;

    if (!skip && LOG_ENABLED) {
        init_proto_info(buffer, *np, &info);

        if (info.host_pos) {
            LOG(LOG_S, "host: %.*s (%d)\n",
                info.host_len, buffer + info.host_pos, info.host_pos);
        } else {
            INIT_HEX_STR(buffer, (*np > 16 ? 16 : *np));
            LOG(LOG_S, "bytes: %s (%zd)\n", HEX_STR, *np);
        }
    }
    if (val->restore_fake || val->restore_md5 || val->restore_ttl) {
        if (sock_has_notsent(sfd)) {
            set_timer(pool, val, params.await_int);
            *wait = true;
            return 0;
        }
        restore_state(val);
    }
    if (!skip && !buff->transformed) {
        tamp(buffer, bfsize, np, &dp, &info);
        buff->transformed = true;
    }
    ssize_t n = *np;

    long lp = offset;
    struct part part;

    int i = 0, r = 0;
    unsigned int curr_part = 0;

    for (; r > 0 || i < dp.parts_n; r--) {
        if (r <= 0) {
            part = dp.parts[i];
            r = part.r; i++;
        }
        curr_part++;

        long pos = gen_offset(part.pos, part.flag, buffer, n, lp, &info);
        pos += (long )part.s * (part.r - r);

        if (((skip && pos < skip)
                || curr_part < part_skip) && !(part.flag & OFFSET_START)) {
            continue;
        }
        if (offset && pos < offset) {
            continue;
        }
        if (pos < 0 || pos < lp) {
            LOG(LOG_E, "split cancel: pos=%ld-%ld, n=%zd\n", lp, pos, n);
            break;
        }
        if (pos > n) {
            LOG(LOG_E, "pos reduced: %ld -> %ld\n", pos, n);
            pos = n;
        }
        ssize_t s = 0;

        if (curr_part == part_skip) {
            s = pos - lp;
        } else
        {
        switch (part.m) {
            #ifdef FAKE_SUPPORT
            case DESYNC_FAKE:;
                struct packet pkt = get_tcp_fake(buffer, n, &info, &dp);
                if (!pkt.data) {
                    return -1;
                }
                if (pos != lp) s = send_fake(val,
                    buffer + lp, pos - lp, &dp, pkt);
                #ifdef __linux__
                else munmap(pkt.data, pkt.size);
                #else
                free(pkt.data);
                #endif
                break;
            #endif
            case DESYNC_OOB:
                s = send_oob(sfd,
                    buffer + lp, bfsize - lp, pos - lp, dp.oob_char);
                break;

            case DESYNC_DISORDER:
            case DESYNC_DISOOB:
                if (!((part.r - r) % 2)
                        && setttl(sfd, 1) < 0) {
                    s = -1;
                    break;
                }
                val->restore_ttl = 1;

                if (part.m == DESYNC_DISOOB)
                    s = send_oob(sfd,
                        buffer + lp, bfsize - lp, pos - lp, dp.oob_char);
                else
                    s = send(sfd, buffer + lp, pos - lp, 0);

                if (s < 0) {
                    uniperror("send");
                }
                break;

            case DESYNC_SPLIT:
            case DESYNC_NONE:
            default:
                s = send(sfd, buffer + lp, pos - lp, 0);
                break;
        }
        LOG(LOG_S, "split: pos=%ld-%ld (%zd), m: %s\n", lp, pos, s, demode_str[part.m]);
        }
        if (s == ERR_WAIT) {
            set_timer(pool, val, params.await_int);
            *wait = true;
            return lp - offset;
        }
        if (s < 0) {
            if (get_e() == EAGAIN) {
                return lp - offset;
            }
            return -1;
        }
        else if (s != (pos - lp)) {
            LOG(LOG_E, "%zd != %ld\n", s, pos - lp);
            return lp + s - offset;
        }

        val->pair->part_sent = curr_part;
        if (sock_has_notsent(sfd)
                || (params.wait_send
                    && curr_part > part_skip)) {
            LOG(LOG_S, "sock_has_notsent\n");
            set_timer(pool, val, params.await_int);
            *wait = true;
            return pos - offset;
        }
        restore_state(val);

        lp = pos;
    }
    // send all/rest
    if (lp < n) {
        LOG((lp ? LOG_S : LOG_L), "send: pos=%ld-%zd\n", lp, n);
        ssize_t sent = send(sfd, buffer + lp, n - lp, 0);
        if (sent < 0) {
            if (get_e() == EAGAIN) {
                return lp - offset;
            }
            uniperror("send");
            return -1;
        }
        return lp + sent - offset;
    }
    return lp - offset;
}


int pre_desync(warp_socket_t sfd, struct desync_params *dp)
{
    #ifdef __linux__
    if (dp->drop_sack && drop_sack(sfd)) {
        return -1;
    }
    #endif
    return 0;
}

int post_desync(warp_socket_t sfd, struct desync_params *dp)
{
    #ifdef __linux__
    int nop = 0;
    if (dp->drop_sack) {
        if (setsockopt(sfd, SOL_SOCKET,
                SO_DETACH_FILTER, &nop, sizeof(nop)) == -1) {
            uniperror("setsockopt SO_DETACH_FILTER");
            return -1;
        }
    }
    #endif
    return 0;
}


ssize_t desync_udp(warp_socket_t sfd, char *buffer,
        ssize_t n, const struct sockaddr *dst, struct desync_params *dp)
{
    if (LOG_ENABLED) {
        INIT_HEX_STR(buffer, (n > 16 ? 16 : n));
        LOG(LOG_S, "bytes: %s (%zd)\n", HEX_STR, n);
    }
    if (dp->udp_fake_count != 0) {
        struct packet pkt;
        if (dp->fake_data.data) {
            pkt = dp->fake_data;
        }
        else {
            pkt = fake_udp;
        }
        if (dp->fake_offset.m) {
            if (pkt.size > dp->fake_offset.pos) {
                pkt.size -= dp->fake_offset.pos;
                pkt.data += dp->fake_offset.pos;
            }
            else pkt.size = 0;
        }
        int bttl = dp->ttl ? dp->ttl : DEFAULT_TTL;
        if (setttl(sfd, bttl) < 0) {
            return -1;
        }
        for (int i = 0; i < dp->udp_fake_count; i++) {
            ssize_t len = send(sfd, pkt.data, pkt.size, 0);
            if (len < 0) {
                uniperror("send");
                return -1;
            }
        }
        if (setttl(sfd, params.def_ttl) < 0) {
            return -1;
        }
    }
    return send(sfd, buffer, n, 0);
}
