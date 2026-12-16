# WP Toolkit NF Core probe (experimental)

The helper is compiled inside NF Core commit b5fbf514501e57c60630858fe4d883eae0b7fc9b:
https://github.com/niedigger4237/NieFigger-Core/tree/b5fbf514501e57c60630858fe4d883eae0b7fc9b/source/sing-box

The source of the helper is in this directory. The Windows preview uses the
pinned source, Go 1.26.4 and the existing NF Core feature tags. The corresponding
core license is included in the package. Build commands are in packages.yml.
This is a one-shot HTTPS connectivity probe, not a VPN service. It reads one
bounded JSON document from stdin and writes one latency line on success.
No config file, listening socket or proxy fallback is used.
The Android preview builds the same shared Go package as a GoMobile AAR for
arm64-v8a, armeabi-v7a and x86_64. The app calls it directly through a
cancelable session, without starting a VPN or writing credential files.
Non-preview/local builds without the AAR explicitly export unverified configs.
Live network tests are not performed in CI.

## Lightweight build (S9.1)
The shared probe registers only WireGuard, MASQUE, UDP DNS and the internal
core defaults. It still uses the existing NF Core Box and network stack.
Release probe binaries omit DWARF/debug symbols; the pinned source and feature
tags remain unchanged. No new protocol implementation or VPN service is used.
CI reports individual native library sizes and checks the minimal registry.
Baseline from run 49769222471: universal unsigned APK 56.24 MiB; Windows
portable ZIP 94.73 MiB. Compare actual new artifacts before claiming savings.
