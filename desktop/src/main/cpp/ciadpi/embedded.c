#include <winsock2.h>
#include <ws2tcpip.h>
#include <windows.h>
#include <process.h>
#include <limits.h>
#include <getopt.h>
#include <stdlib.h>
#define CIADPI_BUILD
#include "embedded.h"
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
static char arg0[] = "ciadpi";
static char arg1[] = "--no-udp";
static char arg2[] = "--tlsrec";
static char arg3[] = "1+s";
static char *arguments[5];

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
    server_fd = -1;
}

static unsigned __stdcall embedded_worker(void *arg) {
    struct poolhd *pool = arg;
    loop_event(pool);
    destroy_pool(pool);
    /* Keep Winsock and parser state owned until the worker has joined. */
    return 0;
}

int ciadpi_start(int tlsrec) {
    int result = -1;
    SOCKET listener = INVALID_SOCKET, reader = INVALID_SOCKET;
    struct poolhd *pool = NULL;
    AcquireSRWLockExclusive(&lifecycle_lock);
    if (worker || (tlsrec != 0 && tlsrec != 1)) goto done;
    if (!defaults_saved) { defaults = params; defaults_saved = 1; }
    WSADATA wsa;
    if (WSAStartup(MAKEWORD(2, 2), &wsa)) goto done;
    params = defaults;
    optind = 0;
    opterr = 0;
    arguments[0] = arg0; arguments[1] = arg1;
    arguments[2] = tlsrec ? arg2 : NULL;
    arguments[3] = tlsrec ? arg3 : NULL;
    arguments[4] = NULL;
    if (parse_args(tlsrec ? 4 : 2, arguments) || init() < 0) goto fail;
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
    ReleaseSRWLockExclusive(&lifecycle_lock);
    return result;
}
