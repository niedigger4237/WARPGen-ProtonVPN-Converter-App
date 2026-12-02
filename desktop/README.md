# WP Toolkit — Compose Desktop

Windows CI builds the portable ZIP with JDK 17, MinGW and CMake. It checks out the pinned hufrea/byedpi revision and builds the embedded ciadpi DLL before running native lifecycle and resource tests, Gradle tests and packaging. See `../.github/workflows/packages.yml` for the exact build commands.

The ZIP contains WPToolkit.exe, application libraries, ciadpi.dll, its license and a bundled Java runtime. Extract the entire archive and run WPToolkit.exe. No separate Java installation or administrator privileges are normally required. Keep the folder writable; retain the data folder when updating. ByeDPI settings are stored in data/warp-dpi.json. Generated keys and configurations are not saved there automatically.

Windows supports Direct WARP, local SOCKS5 and integrated ByeDPI using an ephemeral IPv4 loopback SOCKS5 listener inside the JVM. The listener closes after each strategy. Conscrypt and Java JSSE are available. Linux-only flags are removed from bundled presets; unsupported custom options are rejected. Fake behavior depends on network conditions. No separate ciadpi.exe or retired private-stream DLL is included.

Both platforms compile shared generator and UI sources. The historical Electron code under legacy/electron is not part of CI or the portable package.
