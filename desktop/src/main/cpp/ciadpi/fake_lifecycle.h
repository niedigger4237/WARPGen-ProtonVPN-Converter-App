#ifndef CIADPI_FAKE_LIFECYCLE_H
#define CIADPI_FAKE_LIFECYCLE_H
void ciadpi_fake_before_socket_close(int fd);
void ciadpi_fake_drain(void);
int ciadpi_fake_pending(void);
int ciadpi_fake_test_deferred(void);
int ciadpi_fake_test_io(int sender, int receiver, int close_early);
#endif
