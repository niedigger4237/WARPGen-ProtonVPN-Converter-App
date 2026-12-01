#ifndef CIADPI_EMBEDDED_H
#define CIADPI_EMBEDDED_H
#ifdef CIADPI_BUILD
#define CIADPI_API __declspec(dllexport)
#else
#define CIADPI_API __declspec(dllimport)
#endif
/* Experimental lifecycle API. Serialized callers only.
   Only direct and tlsrec are exposed until Fake cleanup is audited.
   start returns the loopback port, or -1; stop returns 0 or -1.
   Never unload the DLL after a failed stop. */
CIADPI_API int ciadpi_start(int tlsrec);
CIADPI_API int ciadpi_stop(void);
CIADPI_API int ciadpi_running(void);
#endif
