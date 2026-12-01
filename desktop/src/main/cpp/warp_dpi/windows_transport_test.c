#include <winsock2.h>
#include <ws2tcpip.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include "windows_engine.h"
#include "warp_dpi_arguments.h"
#include "byedpi/params.h"
#define REQUIRE(x) do { if (!(x)) { char status[128]; win_dpi_status(status, sizeof(status)); fprintf(stderr, "line %d: %s; WSA=%d; %s\n", __LINE__, #x, WSAGetLastError(), status); exit(1); } } while (0)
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
static void run(int count, char **args) {
    char error[WARP_DPI_ERROR_SIZE];
    void *engine = win_dpi_start(count, args, error);
    if (!engine) fprintf(stderr, "%s\n", error);
    REQUIRE(engine != NULL);
    if (count) REQUIRE(params.dp && params.dp->parts_n > 0);
    SOCKET server = socket(AF_INET, SOCK_STREAM, IPPROTO_TCP);
    REQUIRE(server != INVALID_SOCKET);
    struct sockaddr_in addr = {0};
    addr.sin_family = AF_INET;
    addr.sin_addr.s_addr = htonl(INADDR_LOOPBACK);
    int len = sizeof(addr);
    REQUIRE(bind(server, (struct sockaddr *)&addr, sizeof(addr)) == 0);
    REQUIRE(listen(server, 1) == 0);
    REQUIRE(getsockname(server, (struct sockaddr *)&addr, &len) == 0);
    win_dpi_test_target(ntohs(addr.sin_port));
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
    const char *request = "GET / HTTP/1.1\r\nHost: localhost\r\n\r\n";
    const char *response = "HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\nOK";
    /* Exercise later application-data rounds on the same connection. */
    for (int round = 0; round < 5; ++round) {
        REQUIRE(send(client, request, (int)strlen(request), 0) == (int)strlen(request));
        receive(peer, request);
        REQUIRE(send(peer, response, (int)strlen(response), 0) == (int)strlen(response));
        receive(client, response);
    }
    char status[256], expected[80];
    win_dpi_status(status, sizeof(status));
    snprintf(expected, sizeof(expected), "local_rx=%zu", strlen(request) * 5);
    REQUIRE(strstr(status, expected) != NULL);
    snprintf(expected, sizeof(expected), "upstream_rx=%zu", strlen(response) * 5);
    REQUIRE(strstr(status, expected) != NULL);
    puts(status);
    closesocket(client); closesocket(peer); closesocket(server);
    win_dpi_stop(engine);
}
int main(void) {
    char *split[] = {"--split", "1"};
    run(0, NULL);
    run(2, split);
    run(0, NULL);
    puts("Windows private bridge round trips passed");
    return 0;
}
