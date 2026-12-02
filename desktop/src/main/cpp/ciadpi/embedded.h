#ifndef CIADPI_EMBEDDED_H
#define CIADPI_EMBEDDED_H
#ifdef CIADPI_BUILD
#define CIADPI_API __declspec(dllexport)
#else
#define CIADPI_API __declspec(dllimport)
#endif
/* Experimental lifecycle API. Serialized callers only.
   Catalog Fake is experimental; process-level options remain excluded.
   start returns the loopback port, or -1; stop returns 0 or -1.
   Never unload the DLL after a failed stop. */
CIADPI_API int ciadpi_start(int tlsrec);
CIADPI_API int ciadpi_start_args(int count, char **tokens);
CIADPI_API int ciadpi_supports(int count, char **tokens);
CIADPI_API int ciadpi_validate(int count, char **tokens);
CIADPI_API int ciadpi_stop(void);
CIADPI_API int ciadpi_running(void);
CIADPI_API int ciadpi_test_fake_lifecycle(void);
CIADPI_API int ciadpi_test_fake_io(int close_early);
#endif
