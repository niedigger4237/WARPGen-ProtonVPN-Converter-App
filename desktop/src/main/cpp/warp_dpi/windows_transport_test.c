#include <winsock2.h>
#include <ws2tcpip.h>
#include <windows.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include "windows_engine.h"
#include "warp_dpi_arguments.h"
#include "byedpi/params.h"
#define REQUIRE(x) do { if (!(x)) { char status[2048]; win_dpi_status(status, sizeof(status)); fprintf(stderr, "line %d: %s; WSA=%d; %s\n", __LINE__, #x, WSAGetLastError(), status); exit(1); } } while (0)
static void bounded(SOCKET s) {
    DWORD timeout = 4000;
    REQUIRE(setsockopt(s, SOL_SOCKET, SO_RCVTIMEO, (const char *)&timeout, sizeof(timeout)) == 0);
    REQUIRE(setsockopt(s, SOL_SOCKET, SO_SNDTIMEO, (const char *)&timeout, sizeof(timeout)) == 0);
}
static void receive(SOCKET s, const char *expected) {
    char buffer[128];
    size_t len = strlen(expected), offset = 0;
    REQUIRE(len < sizeof(buffer));
    while (offset < len) {
        int n = recv(s, buffer + offset, (int)(len - offset), 0);
        REQUIRE(n > 0);
        offset += (size_t)n;
    }
    REQUIRE(memcmp(buffer, expected, len) == 0);
}
static void *start_engine(int count, char **args) {
    char error[WARP_DPI_ERROR_SIZE];
    void *engine = win_dpi_start(count, args, error);
    if (!engine) fprintf(stderr, "%s\n", error);
    REQUIRE(engine != NULL);
    if (count) REQUIRE(params.dp && params.dp->parts_n > 0);
    return engine;
}

struct bridge { SOCKET server, client, peer; };
static struct bridge open_bridge_family(void *engine, int family) {
    SOCKET server = socket(family, SOCK_STREAM, IPPROTO_TCP);
    REQUIRE(server != INVALID_SOCKET);
    unsigned short server_port;
    if (family == AF_INET6) {
        struct sockaddr_in6 remote = {0};
        remote.sin6_family = AF_INET6;
        remote.sin6_addr.s6_addr[15] = 1;
        int size = sizeof(remote);
        REQUIRE(bind(server, (struct sockaddr *)&remote, sizeof(remote)) == 0);
        REQUIRE(getsockname(server, (struct sockaddr *)&remote, &size) == 0);
        server_port = ntohs(remote.sin6_port);
    } else {
        struct sockaddr_in remote = {0};
        remote.sin_family = AF_INET;
        remote.sin_addr.s_addr = htonl(INADDR_LOOPBACK);
        int size = sizeof(remote);
        REQUIRE(bind(server, (struct sockaddr *)&remote, sizeof(remote)) == 0);
        REQUIRE(getsockname(server, (struct sockaddr *)&remote, &size) == 0);
        server_port = ntohs(remote.sin_port);
    }
    REQUIRE(listen(server, 1) == 0);
    win_dpi_test_target(server_port, family);
    struct sockaddr_in addr = {0};
    addr.sin_family = AF_INET;
    addr.sin_addr.s_addr = htonl(INADDR_LOOPBACK);
    int len = sizeof(addr);
    int port = win_dpi_prepare(engine);
    REQUIRE(port > 0);
    SOCKET client = socket(AF_INET, SOCK_STREAM, IPPROTO_TCP);
    REQUIRE(client != INVALID_SOCKET);
    bounded(client);
    addr.sin_port = htons((unsigned short)port);
    REQUIRE(connect(client, (struct sockaddr *)&addr, sizeof(addr)) == 0);
    REQUIRE(getsockname(client, (struct sockaddr *)&addr, &len) == 0);
    REQUIRE(win_dpi_connect(engine, ntohs(addr.sin_port)) == 0);
    fd_set ready;
    FD_ZERO(&ready); FD_SET(server, &ready);
    struct timeval wait = {4, 0};
    REQUIRE(select(0, &ready, NULL, NULL, &wait) == 1);
    SOCKET peer = accept(server, NULL, NULL);
    REQUIRE(peer != INVALID_SOCKET);
    bounded(peer);
    return (struct bridge){ server, client, peer };
}

static struct bridge open_bridge(void *engine) {
    return open_bridge_family(engine, AF_INET);
}

static void exchange(void *engine, int family) {
    struct bridge bridge = open_bridge_family(engine, family);
    SOCKET client = bridge.client, peer = bridge.peer, server = bridge.server;
    const char *request = "GET / HTTP/1.1\r\nHost: localhost\r\n\r\n";
    const char *response = "HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\nOK";
    /* Exercise later application-data rounds on the same connection. */
    for (int round = 0; round < 5; ++round) {
        REQUIRE(send(client, request, (int)strlen(request), 0) == (int)strlen(request));
        receive(peer, request);
        REQUIRE(send(peer, response, (int)strlen(response), 0) == (int)strlen(response));
        receive(client, response);
    }
    char status[2048], expected[80];
    win_dpi_status(status, sizeof(status));
    snprintf(expected, sizeof(expected), "local_rx=%zu", strlen(request) * 5);
    REQUIRE(strstr(status, expected) != NULL);
    snprintf(expected, sizeof(expected), "upstream_rx=%zu", strlen(response) * 5);
    REQUIRE(strstr(status, expected) != NULL);
    /* A response fragmented at the observed 300/1148 byte boundary must
       pass intact even after an idle poll. */
    const char *req = "GET /fragmented HTTP/1.1\r\nHost: localhost\r\n\r\n";
    REQUIRE(send(client, req, (int)strlen(req), 0) == (int)strlen(req));
    receive(peer, req);
    char first[300], rest[1148], got[1148];
    memset(first, 'A', sizeof(first)); memset(rest, 'B', sizeof(rest));
    REQUIRE(send(peer, first, sizeof(first), 0) == sizeof(first));
    size_t pos = 0;
    while (pos < sizeof(first)) { int n = recv(client, got + pos, sizeof(first) - pos, 0); REQUIRE(n > 0); pos += n; }
    REQUIRE(memcmp(got, first, sizeof(first)) == 0);
    Sleep(1150);
    REQUIRE(send(peer, rest, sizeof(rest), 0) == sizeof(rest));
    pos = 0;
    while (pos < sizeof(rest)) { int n = recv(client, got + pos, sizeof(rest) - pos, 0); REQUIRE(n > 0); pos += n; }
    REQUIRE(memcmp(got, rest, sizeof(rest)) == 0);
    win_dpi_status(status, sizeof(status));
    REQUIRE(strstr(status, family == AF_INET6 ? "upstream_family=IPv6" : "upstream_family=IPv4") != NULL);
    puts(status);
    closesocket(client); closesocket(peer); closesocket(server);
}

static void run(int count, char **args) {
    void *engine = start_engine(count, args);
    exchange(engine, AF_INET);
    win_dpi_stop(engine);
}
/* Real TransmitFile submission, then close through three different paths.
   A loopback peer may see fake bytes: this is a resource-lifecycle test,
   not a test of desynchronization effectiveness or retransmission semantics. */
int byedpi_windows_pending(void);
int byedpi_windows_test_deferred_cleanup(void);

static unsigned long counter(const char *status, const char *key) {
    const char *field = strstr(status, key);
    REQUIRE(field != NULL);
    return strtoul(field + strlen(key), NULL, 10);
}

static void wait_reaped(void) {
    ULONGLONG deadline = GetTickCount64() + 2000;
    while (byedpi_windows_pending() && GetTickCount64() < deadline) Sleep(10);
    REQUIRE(byedpi_windows_pending() == 0);
}

static void fake_lifecycle(void) {
    char *args[] = {"--fake", "-1", "--ttl", "8"};
    for (int scenario = 0; scenario < 3; ++scenario) {
        void *engine = start_engine(4, args);
        struct bridge bridge = open_bridge(engine);
        const char *request = "GET / HTTP/1.1\r\nHost: localhost\r\n\r\n";
        REQUIRE(send(bridge.client, request, (int)strlen(request), 0) == (int)strlen(request));
        char status[2048];
        ULONGLONG deadline = GetTickCount64() + 3000;
        do {
            win_dpi_status(status, sizeof(status));
            if (counter(status, "fake_sync=") + counter(status, "fake_pending=") > 0) break;
            Sleep(10);
        } while (GetTickCount64() < deadline);
        REQUIRE(counter(status, "fake_sync=") + counter(status, "fake_pending=") > 0);
        REQUIRE(counter(status, "fake_file_error=") == 0);

        if (scenario == 0) {
            closesocket(bridge.client);
            bridge.client = INVALID_SOCKET;
        } else if (scenario == 1) {
            struct linger reset = {1, 0};
            REQUIRE(setsockopt(bridge.peer, SOL_SOCKET, SO_LINGER,
                (const char *)&reset, sizeof(reset)) == 0);
            closesocket(bridge.peer);
            bridge.peer = INVALID_SOCKET;
        }
        ULONGLONG start = GetTickCount64();
        win_dpi_stop(engine);
        REQUIRE(GetTickCount64() - start < 5000);
        win_dpi_status(status, sizeof(status));
        printf("Fake close scenario %d: %s\n", scenario, status);
        REQUIRE(counter(status, "fake_sync=") + counter(status, "fake_pending=") <=
            counter(status, "fake_completed=") + counter(status, "fake_failed=") +
            counter(status, "fake_unknown=") + counter(status, "fake_deferred="));
        if (bridge.client != INVALID_SOCKET) closesocket(bridge.client);
        if (bridge.peer != INVALID_SOCKET) closesocket(bridge.peer);
        closesocket(bridge.server);
        wait_reaped();

        /* A clean stream must work after each Fake session. */
        run(0, NULL);
    }
}

static void test_fake_sni_placeholder(void) {
    char error[WARP_DPI_ERROR_SIZE];
    struct warp_arguments args;
    char *placeholder[] = {"-n", "{sni}", "--fake", "-1"};
    REQUIRE(warp_arguments_prepare(4, placeholder, &args, error) == 0);
    REQUIRE(!strcmp(args.argv[2], "--fake-sni=google.com"));
    warp_arguments_free(&args);
    char *explicit_sni[] = {"--fake-sni=example.org"};
    REQUIRE(warp_arguments_prepare(1, explicit_sni, &args, error) == 0);
    REQUIRE(!strcmp(args.argv[2], "--fake-sni=example.org"));
    warp_arguments_free(&args);
    char *attached[] = {"-n{sni}"};
    REQUIRE(warp_arguments_prepare(1, attached, &args, error) == 0);
    REQUIRE(!strcmp(args.argv[2], "--fake-sni=google.com"));
    warp_arguments_free(&args);
}

int main(int argc, char **argv) {
    test_fake_sni_placeholder();
    /* Keep the test's own sockets valid across engine WSACleanup. */
    WSADATA wsa;
    REQUIRE(WSAStartup(MAKEWORD(2, 2), &wsa) == 0);
    if (argc == 2 && !strcmp(argv[1], "fake")) {
        fake_lifecycle();
        puts("Windows Fake lifecycle passed");
    } else if (argc == 2 && !strcmp(argv[1], "ipv6")) {
        SOCKET probe = socket(AF_INET6, SOCK_STREAM, IPPROTO_TCP);
        if (probe == INVALID_SOCKET && WSAGetLastError() == WSAEAFNOSUPPORT) {
            puts("IPv6 unavailable on test host");
            WSACleanup();
            return 77;
        }
        REQUIRE(probe != INVALID_SOCKET);
        closesocket(probe);
        char *split[] = {"--split", "1"};
        void *engine = start_engine(2, split);
        /* Verify family switching without rebuilding the strategy or racing streams. */
        exchange(engine, AF_INET);
        exchange(engine, AF_INET6);
        exchange(engine, AF_INET);
        win_dpi_stop(engine);
        engine = start_engine(0, NULL);
        exchange(engine, AF_INET6);
        win_dpi_stop(engine);
        puts("Windows IPv4/IPv6 transport passed");
    } else if (argc == 2 && !strcmp(argv[1], "deferred")) {
        REQUIRE(byedpi_windows_test_deferred_cleanup() == 0);
        run(0, NULL);
        puts("Windows deferred cleanup passed");
    } else {
    char *split[] = {"--split", "1"};
    run(0, NULL);
    run(2, split);
    run(0, NULL);
    puts("Windows private bridge round trips passed");
    }
    WSACleanup();
    return 0;
}
