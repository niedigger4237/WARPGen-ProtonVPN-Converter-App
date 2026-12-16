# WP Toolkit NF Core probe (experimental)

The helper is compiled inside NF Core commit b5fbf514501e57c60630858fe4d883eae0b7fc9b:
https://github.com/niedigger4237/NieFigger-Core/tree/b5fbf514501e57c60630858fe4d883eae0b7fc9b/source/sing-box

The source of the helper is in this directory. The Windows preview uses the
pinned source, Go 1.26.4 and the existing NF Core feature tags. The corresponding
core license is included in the package. Build commands are in packages.yml.
This is a one-shot HTTPS connectivity probe, not a VPN service. It reads one
bounded JSON document from stdin and writes one latency line on success.
No config file, listening socket or proxy fallback is used.
The Android build currently exports unverified configurations; it has not
yet integrated the helper. Live network tests are not performed in CI.
