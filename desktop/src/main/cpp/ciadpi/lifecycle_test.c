#include <winsock2.h>
#include <ws2tcpip.h>
#include <windows.h>
#include <tlhelp32.h>
#include <psapi.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include "embedded.h"
/* Public upstream TLS fixture, compiled only into the native test. */
#include "packets.h"

#define CHECK(x) do { if (!(x)) { fprintf(stderr, "line %d: %s (WSA=%d)\n", __LINE__, #x, WSAGetLastError()); exit(1); } } while(0)

static SOCKET local_socket(void) {
    SOCKET fd = socket(AF_INET, SOCK_STREAM, IPPROTO_TCP);
    CHECK(fd != INVALID_SOCKET);
    DWORD ms = 4000;
    CHECK(!setsockopt(fd, SOL_SOCKET, SO_RCVTIMEO, (const char *)&ms, sizeof(ms)));
    CHECK(!setsockopt(fd, SOL_SOCKET, SO_SNDTIMEO, (const char *)&ms, sizeof(ms)));
    return fd;
}
static void write_all(SOCKET fd, const char *data, int n) {
    while (n) { int k = send(fd, data, n, 0); CHECK(k > 0); data += k; n -= k; }
}
static void read_all(SOCKET fd, char *data, int n) {
    while (n) { int k = recv(fd, data, n, 0); CHECK(k > 0); data += k; n -= k; }
}

static void check_tls_records(SOCKET client, SOCKET peer, int split) {
    /* Reassemble the original ClientHello from the actual record stream.
       The handshake payload must remain identical, even after splitting. */
    char payload[sizeof(tls_data) - 5];
    size_t total = 0;
    int records = 0;
    write_all(client, tls_data, sizeof(tls_data));
    while (total < sizeof(payload)) {
        unsigned char header[5];
        read_all(peer, (char *)header, 5);
        CHECK(header[0] == 0x16);
        CHECK(header[1] == (unsigned char)tls_data[1]);
        CHECK(header[2] == (unsigned char)tls_data[2]);
        size_t size = ((size_t)header[3] << 8) | header[4];
        CHECK(size > 0 && size <= sizeof(payload) - total);
        read_all(peer, payload + total, (int)size);
        total += size;
        records++;
    }
    CHECK(total == sizeof(payload));
    CHECK(!memcmp(payload, tls_data + 5, sizeof(payload)));
    CHECK(records == (split ? 2 : 1));
}

static void roundtrip(int tlsrec) {
    int port = ciadpi_start(tlsrec);
    CHECK(port > 0 && port <= 65535);
    CHECK(ciadpi_start(0) < 0);
    struct sockaddr_in address = {0};
    address.sin_family = AF_INET;
    address.sin_addr.s_addr = htonl(INADDR_LOOPBACK);
    SOCKET target = local_socket();
    CHECK(!bind(target, (struct sockaddr *)&address, sizeof(address)));
    CHECK(!listen(target, 1));
    int length = sizeof(address);
    CHECK(!getsockname(target, (struct sockaddr *)&address, &length));
    unsigned short target_port = ntohs(address.sin_port);
    SOCKET client = local_socket();
    address.sin_port = htons((unsigned short)port);
    CHECK(!connect(client, (struct sockaddr *)&address, sizeof(address)));
    char reply[10];
    write_all(client, "\x05\x01\x00", 3);
    read_all(client, reply, 2);
    CHECK(reply[0] == 5 && reply[1] == 0);
    char request[10] = {5, 1, 0, 1, 127, 0, 0, 1, (char)(target_port >> 8), (char)target_port};
    write_all(client, request, sizeof(request));
    read_all(client, reply, 10);
    CHECK(reply[0] == 5 && reply[1] == 0 && reply[3] == 1);
    fd_set ready;
    FD_ZERO(&ready); FD_SET(target, &ready);
    struct timeval timeout = {4, 0};
    CHECK(select(0, &ready, NULL, NULL, &timeout) == 1);
    SOCKET peer = accept(target, NULL, NULL);
    CHECK(peer != INVALID_SOCKET);
    DWORD ms = 4000;
    CHECK(!setsockopt(peer, SOL_SOCKET, SO_RCVTIMEO, (const char *)&ms, sizeof(ms)));
    CHECK(!setsockopt(peer, SOL_SOCKET, SO_SNDTIMEO, (const char *)&ms, sizeof(ms)));
    check_tls_records(client, peer, tlsrec);
    const char req[] = "GET / HTTP/1.1\r\nHost: localhost\r\n\r\n";
    const char resp[] = "HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\nOK";
    char buffer[128];
    for (int i = 0; i < 3; ++i) {
        write_all(client, req, sizeof(req)-1);
        read_all(peer, buffer, sizeof(req)-1);
        CHECK(!memcmp(buffer, req, sizeof(req)-1));
        write_all(peer, resp, sizeof(resp)-1);
        read_all(client, buffer, sizeof(resp)-1);
        CHECK(!memcmp(buffer, resp, sizeof(resp)-1));
    }
    /* Stop while a live SOCKS tunnel remains open. */
    CHECK(!ciadpi_stop());
    CHECK(!ciadpi_running());
    CHECK(!ciadpi_stop());
    int received = recv(client, buffer, sizeof(buffer), 0);
    CHECK(received == 0 || (received == SOCKET_ERROR && WSAGetLastError() == WSAECONNRESET));
    SOCKET rejected = local_socket();
    address.sin_port = htons((unsigned short)port);
    CHECK(connect(rejected, (struct sockaddr *)&address, sizeof(address)) == SOCKET_ERROR);
    closesocket(rejected);
    closesocket(client); closesocket(peer); closesocket(target);
    printf("Original ciadpi DLL mode %d passed\n", tlsrec);
}
struct resources {
    DWORD handles;
    DWORD threads;
    SIZE_T private_bytes;
};
static struct resources measure_resources(void) {
    struct resources r = {0};
    CHECK(GetProcessHandleCount(GetCurrentProcess(), &r.handles));
    HANDLE snapshot = CreateToolhelp32Snapshot(TH32CS_SNAPTHREAD, 0);
    CHECK(snapshot != INVALID_HANDLE_VALUE);
    THREADENTRY32 entry = {0};
    entry.dwSize = sizeof(entry);
    CHECK(Thread32First(snapshot, &entry));
    do {
        if (entry.th32OwnerProcessID == GetCurrentProcessId()) r.threads++;
        entry.dwSize = sizeof(entry);
    } while (Thread32Next(snapshot, &entry));
    CloseHandle(snapshot);
    PROCESS_MEMORY_COUNTERS_EX memory = {0};
    memory.cb = sizeof(memory);
    CHECK(GetProcessMemoryInfo(GetCurrentProcess(), (PROCESS_MEMORY_COUNTERS *)&memory, sizeof(memory)));
    r.private_bytes = memory.PrivateUsage;
    return r;
}

static void resource_cycle(int i) {
    char *valid[] = {"--split", "1", "--tlsrec", "1+s"};
    char *invalid[] = {"--ttl", "256"};
    CHECK(ciadpi_validate(2, invalid) != 0);
    CHECK(ciadpi_validate(4, valid) == 0);
    int port = i % 3 == 2 ? ciadpi_start_args(4, valid) : ciadpi_start(i % 3);
    CHECK(port > 0);
    CHECK(ciadpi_running());
    CHECK(ciadpi_validate(4, valid) == -2);
    CHECK(ciadpi_start(0) < 0);
    struct sockaddr_in address = {0};
    address.sin_family = AF_INET;
    address.sin_addr.s_addr = htonl(INADDR_LOOPBACK);
    address.sin_port = htons((unsigned short)port);
    SOCKET client = local_socket();
    CHECK(!connect(client, (struct sockaddr *)&address, sizeof(address)));
    char reply[2];
    write_all(client, "\x05\x01\x00", 3);
    read_all(client, reply, 2);
    CHECK(reply[0] == 5 && reply[1] == 0);
    CHECK(!ciadpi_stop());
    closesocket(client);
    CHECK(!ciadpi_running());
    CHECK(!ciadpi_stop());
    CHECK(ciadpi_test_fake_io(i % 2) == 0);
}

static void stress_resources(void) {
    /* Warm Winsock, CRT, heap and DLL caches before taking the baseline. */
    for (int i = 0; i < 12; ++i) resource_cycle(i);
    Sleep(250);
    struct resources baseline = measure_resources();
    for (int batch = 0; batch < 4; ++batch) {
        for (int i = 0; i < 24; ++i) resource_cycle(batch * 24 + i);
        Sleep(250);
        struct resources current = measure_resources();
        printf("Resource batch %d: handles=%lu (base=%lu), threads=%lu (base=%lu), private_bytes=%llu (base=%llu)\n",
            batch + 1, (unsigned long)current.handles, (unsigned long)baseline.handles,
            (unsigned long)current.threads, (unsigned long)baseline.threads,
            (unsigned long long)current.private_bytes, (unsigned long long)baseline.private_bytes);
        /* Allow modest OS/allocator caching; detect accumulating resources. */
        CHECK(current.handles <= baseline.handles + 4);
        CHECK(current.threads <= baseline.threads + 1);
        CHECK(current.private_bytes <= baseline.private_bytes + 8 * 1024 * 1024);
    }
    puts("96 repeated start/stop, validation and TransmitFile resource cycles passed");
}

int main(int argc, char **argv) {
    WSADATA wsa;
    CHECK(!WSAStartup(MAKEWORD(2, 2), &wsa));
    if (argc == 2 && !strcmp(argv[1], "resources")) {
        stress_resources();
        WSACleanup();
        return 0;
    }
    if (argc == 2 && !strcmp(argv[1], "overlapped")) {
        for (int i = 0; i < 8; ++i) {
            CHECK(ciadpi_test_fake_io(0) == 0);
            CHECK(ciadpi_test_fake_io(1) == 0);
        }
        CHECK(ciadpi_test_fake_lifecycle() == 0);
        roundtrip(0);
        roundtrip(1);
        WSACleanup();
        puts("Real TransmitFile completion, close and restart passed");
        return 0;
    }
    CHECK(ciadpi_start(-1) < 0);
    CHECK(!ciadpi_stop());
    CHECK(ciadpi_test_fake_lifecycle() == 0);
    for (int i = 0; i < 4; ++i) roundtrip(i % 2);
    CHECK(ciadpi_test_fake_lifecycle() == 0);
    WSACleanup();
    return 0;
}
