#include <winsock2.h>
#include <ws2tcpip.h>
#include <windows.h>
#include <process.h>
#include <limits.h>
#include <errno.h>
#include <getopt.h>
#include <stdlib.h>
#include "embedded.h"
#include "warp_dpi_arguments.h"
#include "fake_lifecycle.h"
/* Keep the original accept callback, SOCKS parsing, connection handlers
   and forwarding logic. The only additional pool event is a stop socket. */
#include "proxy.c"
int parse_args(int argc, char **argv);
int init(void);
void clear_params(char *line, char **argv);

static struct params defaults;
static int defaults_saved;
static HANDLE worker;
static SOCKET wake_writer = INVALID_SOCKET;
static SRWLOCK lifecycle_lock = SRWLOCK_INIT;
static struct warp_arguments arguments;

/* Restricted strategy options only. TCP Fake uses the DLL-owned
   completion slots; UDP remains disabled unconditionally. */
static int allowed(const char *arg) {
    static const char *names[] = {"split", "disorder", "oob", "disoob",
        "tlsrec", "tlsminor", "ttl", "def-ttl", "oob-data", "mod-http",
        "auto", "auto-mode", "cache-ttl", "proto", "pf", "round", "udp-fake",
        "fake", "fake-offset", "fake-tls-mod", "fake-sni"};
    for (size_t i = 0; i < sizeof(names)/sizeof(names[0]); ++i) {
        size_t len = strlen(names[i]);
        if (!strncmp(arg, "--", 2) && !strncmp(arg + 2, names[i], len)
                && arg[2 + len] == '=') return 1;
    }
    return 0;
}

/* Bound repeated edits and offsets before the original parser sees them.
   The pinned catalog fits within these limits. */
static int bounded_offset(const char *value) {
    char *end;
    errno = 0;
    long pos = strtol(value, &end, 0);
    if (errno || end == value || pos < -16384 || pos > 16384) return 0;
    if (*end == ':') {
        const char *start = end + 1;
        errno = 0;
        long repeats = strtol(start, &end, 0);
        if (errno || end == start || repeats < 1 || repeats > 64) return 0;
        if (*end == ':') {
            start = end + 1;
            errno = 0;
            long step = strtol(start, &end, 0);
            if (errno || end == start || step < 0 || step > 16384) return 0;
        }
    }
    if (*end == '+') {
        ++end;
        if (!*end || !strchr("shn", *end++)) return 0;
        if (*end && !strchr("emrs", *end++)) return 0;
    }
    return !*end;
}

static int bounded_option(const char *arg) {
    static const char *offsets[] = {"split", "disorder", "oob", "disoob",
        "tlsrec", "fake", "fake-offset"};
    for (size_t i = 0; i < sizeof(offsets)/sizeof(offsets[0]); ++i) {
        size_t len = strlen(offsets[i]);
        if (!strncmp(arg + 2, offsets[i], len) && arg[len + 2] == '=')
            return bounded_offset(arg + len + 3);
    }
    /* Restrict the parser's floating-point priority and Fake size modifier
       until their value ranges have been separately audited. */
    if (!strncmp(arg, "--auto=", 7) && strchr(arg + 7, 'p')) return 0;
    if (!strncmp(arg, "--fake-tls-mod=", 15) && strchr(arg + 15, 'm')) return 0;
    return 1;
}

static int prepare_catalog(int count, char **tokens, struct warp_arguments *out) {
    char error[WARP_DPI_ERROR_SIZE] = {0};
    if (warp_arguments_prepare(count, tokens, out, error)) return -1;
    for (int i = 2; i < out->count; ++i) {
        if (!allowed(out->argv[i]) || !bounded_option(out->argv[i])) {
            warp_arguments_free(out);
            return -1;
        }
    }
    return 0;
}

int ciadpi_supports(int count, char **tokens) {
    struct warp_arguments candidate = {0};
    if (prepare_catalog(count, tokens, &candidate)) return 0;
    warp_arguments_free(&candidate);
    return 1;
}

static int usable(SOCKET fd) {
    return fd != INVALID_SOCKET && fd > 0 && fd <= INT_MAX;
}

static void close_if_valid(SOCKET fd) {
    if (fd != INVALID_SOCKET) closesocket(fd);
}

static int wake_pair(SOCKET *reader, SOCKET *writer) {
    SOCKET listener = socket(AF_INET, SOCK_STREAM, IPPROTO_TCP);
    *reader = *writer = INVALID_SOCKET;
    if (!usable(listener)) goto fail;
    struct sockaddr_in address = {0};
    address.sin_family = AF_INET;
    address.sin_addr.s_addr = htonl(INADDR_LOOPBACK);
    int length = sizeof(address);
    if (bind(listener, (struct sockaddr *)&address, sizeof(address)) ||
        listen(listener, 1) || getsockname(listener, (struct sockaddr *)&address, &length)) goto fail;
    *writer = socket(AF_INET, SOCK_STREAM, IPPROTO_TCP);
    if (!usable(*writer) || connect(*writer, (struct sockaddr *)&address, length)) goto fail;
    *reader = accept(listener, NULL, NULL);
    if (!usable(*reader)) goto fail;
    closesocket(listener);
    return 0;
fail:
    close_if_valid(listener); close_if_valid(*reader); close_if_valid(*writer);
    *reader = *writer = INVALID_SOCKET;
    return -1;
}

/* The DLL owns its listener. Unlike the CLI, do not permit a second
   local process to bind the same listening address via SO_REUSEADDR. */
static SOCKET exclusive_listener(void) {
    SOCKET fd = socket(AF_INET, SOCK_STREAM, IPPROTO_TCP);
    if (!usable(fd)) { close_if_valid(fd); return INVALID_SOCKET; }
    int yes = 1;
    unsigned long nonblocking = 1;
    if (setsockopt(fd, SOL_SOCKET, SO_EXCLUSIVEADDRUSE, (const char *)&yes, sizeof(yes)) ||
        ioctlsocket(fd, FIONBIO, &nonblocking) ||
        bind(fd, &params.laddr.sa, sizeof(struct sockaddr_in)) ||
        listen(fd, 10)) {
        closesocket(fd);
        return INVALID_SOCKET;
    }
    return fd;
}

static int on_embedded_stop(struct poolhd *pool, struct eval *val, int events) {
    (void)val; (void)events;
    pool->brk = true;
    return 0;
}

static void reset_upstream(void) {
    char **owned = params.need_free;
    clear_params(NULL, NULL);
    free(owned);
    params = defaults;
    warp_arguments_free(&arguments);
    server_fd = -1;
}

/* Validate with the actual upstream parser, not the legacy JNI parser.
   No socket listener or worker is created. Serialized with runtime state. */
int ciadpi_validate(int count, char **tokens) {
    int result = -1;
    AcquireSRWLockExclusive(&lifecycle_lock);
    if (worker || ciadpi_fake_pending()) { result = -2; goto done; }
    if (prepare_catalog(count, tokens, &arguments)) goto done;
    if (!defaults_saved) { defaults = params; defaults_saved = 1; }
    WSADATA wsa;
    if (WSAStartup(MAKEWORD(2, 2), &wsa)) {
        warp_arguments_free(&arguments);
        goto done;
    }
    params = defaults;
    optind = 0;
    opterr = 0;
    result = parse_args(arguments.count, arguments.argv) ? -1 : 0;
    reset_upstream();
done:
    ReleaseSRWLockExclusive(&lifecycle_lock);
    return result;
}

static unsigned __stdcall embedded_worker(void *arg) {
    struct poolhd *pool = arg;
    loop_event(pool);
    destroy_pool(pool);
    ciadpi_fake_drain();
    /* Keep Winsock and parser state owned until the worker has joined. */
    return 0;
}

int ciadpi_start_args(int count, char **tokens) {
    int result = -1;
    SOCKET listener = INVALID_SOCKET, reader = INVALID_SOCKET;
    struct poolhd *pool = NULL;
    AcquireSRWLockExclusive(&lifecycle_lock);
    if (worker || ciadpi_fake_pending() || prepare_catalog(count, tokens, &arguments)) goto done;
    if (!defaults_saved) { defaults = params; defaults_saved = 1; }
    WSADATA wsa;
    if (WSAStartup(MAKEWORD(2, 2), &wsa)) { warp_arguments_free(&arguments); goto done; }
    params = defaults;
    optind = 0;
    opterr = 0;
    if (parse_args(arguments.count, arguments.argv) || init() < 0) goto fail;
    params.laddr.in.sin_family = AF_INET;
    params.laddr.in.sin_addr.s_addr = htonl(INADDR_LOOPBACK);
    params.laddr.in.sin_port = 0;
    params.udp = false;
    listener = exclusive_listener();
    if (!usable(listener)) goto fail;
    struct sockaddr_in bound = {0};
    int length = sizeof(bound);
    if (getsockname(listener, (struct sockaddr *)&bound, &length)) goto fail;
    if (wake_pair(&reader, &wake_writer)) goto fail;
    unsigned long nonblocking = 1;
    if (ioctlsocket(wake_writer, FIONBIO, &nonblocking) ||
        ioctlsocket(reader, FIONBIO, &nonblocking)) goto fail;
    pool = init_pool(params.max_open * 2 + 2);
    if (!pool) goto fail;
    if (!add_event(pool, &on_accept, (int)listener, POLLIN)) goto fail;
    server_fd = (int)listener;
    listener = INVALID_SOCKET;
    if (!add_event(pool, &on_embedded_stop, (int)reader, POLLIN)) goto fail;
    reader = INVALID_SOCKET;
    worker = (HANDLE)_beginthreadex(NULL, 0, embedded_worker, pool, 0, NULL);
    if (!worker) goto fail;
    result = ntohs(bound.sin_port);
    goto done;
fail:
    if (pool) destroy_pool(pool);
    close_if_valid(listener); close_if_valid(reader); close_if_valid(wake_writer);
    wake_writer = INVALID_SOCKET;
    reset_upstream();
done:
    ReleaseSRWLockExclusive(&lifecycle_lock);
    return result;
}

int ciadpi_start(int tlsrec) {
    char *tokens[] = {"--tlsrec", "1+s"};
    if (tlsrec != 0 && tlsrec != 1) return -1;
    return ciadpi_start_args(tlsrec ? 2 : 0, tokens);
}

int ciadpi_running(void) {
    AcquireSRWLockShared(&lifecycle_lock);
    int running = worker && WaitForSingleObject(worker, 0) == WAIT_TIMEOUT;
    ReleaseSRWLockShared(&lifecycle_lock);
    return running;
}

int ciadpi_stop(void) {
    int result = 0;
    AcquireSRWLockExclusive(&lifecycle_lock);
    if (worker) {
        /* Closing the writer makes the stop socket readable even if send
           fails. Keep the worker handle and state on timeout; never kill it. */
        if (wake_writer != INVALID_SOCKET) {
            send(wake_writer, "x", 1, 0);
            closesocket(wake_writer);
            wake_writer = INVALID_SOCKET;
        }
        if (WaitForSingleObject(worker, 5000) != WAIT_OBJECT_0) result = -1;
        else {
            CloseHandle(worker);
            worker = NULL;
            reset_upstream();
        }
    }
    if (!worker && ciadpi_fake_pending()) result = -1;
    ReleaseSRWLockExclusive(&lifecycle_lock);
    return result;
}

int ciadpi_test_fake_lifecycle(void) {
    AcquireSRWLockExclusive(&lifecycle_lock);
    int rc = worker ? -1 : ciadpi_fake_test_deferred();
    ReleaseSRWLockExclusive(&lifecycle_lock);
    return rc;
}

/* Native CI only: submit actual overlapped I/O without enabling Fake strategies. */
int ciadpi_test_fake_io(int close_early) {
    int rc = -1;
    SOCKET reader = INVALID_SOCKET, writer = INVALID_SOCKET;
    AcquireSRWLockExclusive(&lifecycle_lock);
    if (worker || ciadpi_fake_pending()) goto done;
    WSADATA wsa;
    if (WSAStartup(MAKEWORD(2, 2), &wsa)) goto done;
    if (!wake_pair(&reader, &writer)) {
        DWORD timeout = 3000;
        if (!setsockopt(reader, SOL_SOCKET, SO_RCVTIMEO, (const char *)&timeout, sizeof(timeout))) {
            rc = ciadpi_fake_test_io((int)writer, (int)reader, close_early);
            writer = INVALID_SOCKET;
        }
    }
    close_if_valid(reader);
    close_if_valid(writer);
    WSACleanup();
done:
    ReleaseSRWLockExclusive(&lifecycle_lock);
    return rc;
}
