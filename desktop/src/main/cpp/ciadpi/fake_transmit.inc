#define MAX_TF 2
/* Diagnostic events: no payload, host, or file path is recorded. */
static void win_dpi_fake_trace(int event, unsigned long code, unsigned long bytes) {
    (void)event; (void)code; (void)bytes;
}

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

void ciadpi_fake_before_socket_close(int fd)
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
void ciadpi_fake_drain(void)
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
int ciadpi_fake_pending(void)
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


/* Called only by the exported lifecycle test with no worker running.
   Simulated event completion exercises the real slot quarantine logic. */
int ciadpi_fake_test_deferred(void)
{
    if (ciadpi_fake_pending()) return 1;
    struct tf_s *s = &tf_exems[0];
    s->tfile = openTempFile();
    if (!s->tfile) return 2;
    s->ov.hEvent = CreateEvent(NULL, TRUE, FALSE, NULL);
    if (!s->ov.hEvent) { release_tf(s); return 3; }
    WSADATA wsa;
    if (WSAStartup(MAKEWORD(2, 2), &wsa)) { release_tf(s); return 4; }
    s->winsock_ref = true;
    HANDLE event = s->ov.hEvent;
    HANDLE file = s->tfile;
    ciadpi_fake_drain();
    DWORD flags;
    int retained = ciadpi_fake_pending() == 1 && getTFE() != s &&
        GetHandleInformation(event, &flags) && GetHandleInformation(file, &flags);
    if (!SetEvent(event)) return 5;
    if (ciadpi_fake_pending() || s->tfile || s->ov.hEvent || s->winsock_ref) return 6;
    if (GetHandleInformation(event, &flags) || GetHandleInformation(file, &flags)) return 7;
    return retained ? 0 : 8;
}

/* Real overlapped I/O test on a private local socket pair. Unlike the
   simulated completion test this submits a TransmitFile operation to Windows.
   The sender is owned by this function; the caller owns the receiver. */
int ciadpi_fake_test_io(int sender, int receiver, int close_early)
{
    int rc = 1;
    struct tf_s *s = getTFE();
    if (!s) goto close_sender;
    s->tfile = openTempFile();
    if (!s->tfile) goto close_sender;
    WSADATA wsa;
    if (WSAStartup(MAKEWORD(2, 2), &wsa)) goto release_unqueued;
    s->winsock_ref = true;
    s->socket = (SOCKET)sender;
    static const char sample[] = "ciadpi lifecycle test";
    DWORD written = 0;
    if (!WriteFile(s->tfile, sample, sizeof(sample), &written, NULL) ||
        written != sizeof(sample) ||
        SetFilePointer(s->tfile, 0, NULL, FILE_BEGIN) == INVALID_SET_FILE_POINTER)
        goto release_unqueued;
    s->ov.hEvent = CreateEvent(NULL, TRUE, FALSE, NULL);
    if (!s->ov.hEvent) goto release_unqueued;
    BOOL immediate = TransmitFile((SOCKET)sender, s->tfile, sizeof(sample), 0,
        &s->ov, NULL, TF_USE_KERNEL_APC | TF_WRITE_BEHIND);
    if (!immediate && WSAGetLastError() != WSA_IO_PENDING)
        goto release_unqueued;
    s->socket_open = true;

    if (!close_early) {
        char received[sizeof(sample)];
        size_t total = 0;
        while (total < sizeof(received)) {
            int n = recv((SOCKET)receiver, received + total,
                (int)(sizeof(received) - total), 0);
            if (n <= 0) goto close_sender;
            total += n;
        }
        if (memcmp(sample, received, sizeof(sample))) goto close_sender;
        if (!reap_tf(s, 2000)) goto close_sender;
    }
    rc = 0;
    goto close_sender;
release_unqueued:
    release_tf(s);
close_sender:
    ciadpi_fake_before_socket_close(sender);
    closesocket((SOCKET)sender);
    ciadpi_fake_drain();
    if (ciadpi_fake_pending()) return 2;
    return rc;
}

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
