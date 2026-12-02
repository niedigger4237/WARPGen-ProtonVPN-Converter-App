# Shared JVM architecture

- `core/src/main/kotlin`: generators, parsers, exporters, registration, cryptography, HTTP and strategy selection. No Compose or Android dependencies.
- `core/src/main/resources`: canonical generator presets, packaged as Android assets and desktop JVM resources.
- `core/src/test/kotlin`: JVM regression tests compiled and run on both targets.
- `ui/src/main/kotlin`: shared Material 3 screens and coroutine-based presentation state.
- `../android/app`: Android lifecycle, SAF, clipboard, preferences and JNI adapter.
- `../desktop`: Compose Desktop window, platform file and preferences adapters, TLS providers and bundled runtime.

These are shared source sets rather than separately published libraries; keep core independent of UI/platform APIs. Android compiles the vendored native ByeDPI sources and argument parser from `native` using its platform-specific JNI/POSIX adapter. Windows compiles the pinned upstream ciadpi sources with its embedded Winsock lifecycle adapter under `../desktop/src/main/cpp/ciadpi`, reusing the argument normalization code. See `native/README.md` for native build details.
