# Native ByeDPI sources

Android compiles the vendored C sources and shared argument parser here using its own JNI/POSIX adapter and lifecycle tests. Windows uses the shared argument normalization code, but builds the pinned original hufrea/byedpi sources from a separate checkout via desktop/src/main/cpp/ciadpi. The Windows wrapper owns the SOCKS5 listener, worker lifecycle, parser reset and DLL-specific TransmitFile overlay. The standalone EXE and retired private-stream Windows engine are not built or shipped.

The Windows DLL uses a restricted argument policy, loopback binding and disabled UDP. Its native tests cover start/stop, local SOCKS forwarding, overlapped I/O and repeated resource cycles. Android retains its own native engine. See the platform CMake targets and packages.yml for build details.
