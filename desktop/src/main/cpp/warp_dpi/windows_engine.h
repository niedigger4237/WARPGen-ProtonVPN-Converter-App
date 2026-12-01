#ifndef WARP_WINDOWS_ENGINE_H
#define WARP_WINDOWS_ENGINE_H
#include <stddef.h>
int win_dpi_validate(int count, char **tokens, char *error);
void *win_dpi_start(int count, char **tokens, char *error);
void win_dpi_status(char *out, size_t length);
#ifdef WARP_DPI_SELFTEST
void win_dpi_test_target(unsigned short port, int family);
#endif
int win_dpi_prepare(void *handle);
int win_dpi_connect(void *handle, int client_port);
void win_dpi_stop(void *handle);
#endif
