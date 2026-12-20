# WP Toolkit NF Core probe (experimental)

The helper is compiled inside NF Core commit 9eb032cc63125a0affbd937f269d2e1ef2ad78d5:
https://github.com/niedigger4237/NieFigger-Core/tree/9eb032cc63125a0affbd937f269d2e1ef2ad78d5/source/sing-box

The source of the helper is in this directory. The Windows preview uses the
pinned source, Go 1.26.12 and the existing NF Core feature tags. The corresponding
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

## Probe feature tags (S9.2)
The Android and Windows probe builds omit with_dhcp and with_clash_api.
The full NF Core CLI used to validate exported configurations retains its original
feature tags. Keep gVisor, QUIC, WireGuard, MASQUE and uTLS; the latter also
preserves the existing Proton Stealth implementation. CI reports full versus
reduced dependency counts and actual artifact sizes. A smaller tag set does not
necessarily reduce linked binary size, because the minimal registry already
excludes unrelated protocols. No live performance or size improvement is assumed.
Baseline run 49780063376: unsigned APK 29.04 MiB, Windows ZIP 69.78 MiB;
probe bytes arm64 26078832, armv7 24529456, amd64 27905136, Windows 24465920.

## S9.3: explicit exit HTTP client
The probe no longer imports BoxAPI, including its connection tracker. Its HTTP
transport uses the explicit proxy detour, with unchanged HTTP/TLS timeouts,
redirect policy and DNS resolution by the exit. The Box still owns the DNS,
network manager, certificate store and lifecycle. CI rejects a BoxAPI dependency
and measures the transport-only dependency graph as a lower bound for a future
standalone host. That graph is not an independent runnable implementation.
S9.2 run 49869084025: 571 Linux/567 Windows dependencies with either tag set;
APK 29.04 MiB and Windows ZIP 69.78 MiB. No material saving from tags alone.

## S9.4a: transport-only experiment
The separate nfprobelite package opens the real userspace WireGuard endpoint
with a numeric peer and explicit underlay, without Box or Router. Integration
tests use two generated keys, two loopback UDP sockets, two gVisor stacks and
bidirectional encrypted UDP. Tests are run on the Linux and Windows hosts.
The experiment is not imported by the production probe or packaged into the
AAR/EXE. MASQUE, DNS, AWG parity and Android-device tests are future gates.
No live server is used; this does not validate remote provider compatibility.

## S9.4b: AmneziaWG transport parity
The isolated loopback fixture now also exercises Amnezia options with synthetic
nonzero padding. Both peers use the real NF Core endpoint, and the test checks
bidirectional UDP as well as observed handshake datagram lengths. No payloads
or credentials are logged. The production probe is still unchanged. This is
not an interoperability test with WARP or a mobile-network benchmark.

## S9.4c: standalone MASQUE lifecycle
OpenMASQUE wraps the existing NF Core Tunnel with a caller-supplied TLS config
and explicit numeric underlay. Local lifecycle tests verify H2 and H3 dispatch,
a simulated H3 timeout followed by H2, cancellation and rejection of system
interfaces. The existing core local H2/H3 CONNECT-IP integration and fallback
policy tests also run on both CI hosts. The standalone wrapper tests do not
establish a successful CONNECT session themselves. Credentials decoding, DNS,
full chain integration and live provider testing remain separate gates.

## S9.4d: isolated DNS resolver
The resolver uses the existing miekg/dns dependency with an explicit exit and
numeric DNS server. It performs A or AAAA queries, validates reply IDs and
questions, bounds CNAME walks and retries truncated UDP replies through TCP
on the same exit. No system resolver or direct fallback is used. Local pipe
fixtures test success, truncation, invalid replies and cancellation. The caller
still owns address-family selection; the production Box probe is unchanged.

## S9.4e.1: composed transport ownership
Chain opens an explicit WireGuard/AWG or MASQUE outer, then a plain WireGuard
inner using only that outer as its dialer. DNS uses the inner endpoint. The
inner closes before the outer; partial startup closes acquired resources.
The nested AWG fixture prebinds both inner UDP sockets inside the outer
virtual stacks and sends a DNS query through both encrypted layers. The
MASQUE composition constructor is present but an end-to-end nested MASQUE
fixture, config decoding, HTTPS probing and device tests remain to be done.
No production probe changes.

## S9.4e.2: nested MASQUE integration fixture
A local CONNECT-IP peer for H2 and H3 relays packets into its own gVisor stack.
The remote WireGuard endpoint is bound inside that stack, while the client
uses OpenMASQUEChain. A real DNS query traverses both encrypted layers.
The fixture uses loopback physical sockets, generated keys and a pinned TLS
peer. This tests local composition, not WARP provider compatibility. The
shipping probe remains unchanged.

## S9.4e.2a: local startup barrier and stress gate
Run 49900560110 failed on Linux in nested AWG, H2 and H3 (one failure each),
while Windows passed. The pinned core's EventUp handler runs asynchronously;
Start can return before the device/peer becomes locally active. This is a
plausible first-packet race, not yet a proven explanation of every timeout.
The Lite-only build-tag overlay adds a synchronous, idempotent Up barrier after
IPC setup. A delayed EventUp regression exercises actual UDP before the event
is released. Both CI hosts repeat nested and delayed-event tests 20 times,
in addition to the usual suite; nested DNS latency is recorded without keys
or packet contents. DNS timeout is unchanged. The shipping probe builds without
the nf_probe_lite tag; no change to production Box or pinned NF Core source.

## S9.4e.3 / S9.4f: standalone candidate build
Run 49905975795 passed 23 repetitions per nested mode and delayed EventUp on each host. The candidate reads a strict numeric-endpoint subset of the current probe JSON (one WARP or two-hop plain WireGuard exit), maps existing AWG options, decodes static MASQUE keys, and performs HTTPS 204 through the selected exit and tunnel DNS. Unknown fields and unsupported profiles are rejected. Separate experimental AAR and EXE are built and measured; neither replaces the production probe. No live provider, Android trust-store parity, hostname peer resolution or actual application integration is claimed. The candidate uses numeric OS sockets for the outer hop and IPv4-first DNS rather than full Box network strategy. CI verifies build and dependency exclusion; further config and HTTPS integration tests are required before switching.

## S9.4f: strict parser and local HTTPS gate
Reject duplicate, noncanonical and null JSON keys/values before typed decoding;
reject scoped and mapped endpoint addresses. Verify AWG/peer field mapping,
AAR class/method names, API cancellation/redaction and dependency counts.
The existing nested AWG/H2/H3 fixtures also serve TLS on the remote inner
userspace stack and verify HTTPS 204, hostname validation and cancellation.
The test-only CA is installed only in the fixture. Shipping trust policy,
production probe selection and pinned core are unchanged. AARs share the
libgojni.so name and cannot simply be merged into one APK. Live provider and
platform trust-store parity remain gates before integration.

## S9.4f.1: H3 fixture parity and packet diagnostics
Run 49914639605 failed one nested HTTPS H3 repetition on each host (Linux
22/23, Windows 2/3); DNS was successful, H2 and AWG were green. The pinned
QUIC default starts at 1280 bytes while NF Core CONNECT-IP uses a derived
1331-byte initial QUIC packet budget (1280 inner MTU + 51, PMTUD enabled).
The test server previously used the generic default and discarded returned
ICMP Packet Too Big feedback. The local H3 fixture now matches the existing
client initial budget, copies packets before codec mutation, and injects
returned ICMP into the sending virtual device just like the core send path.
Aggregate packet sizes, fragmentation, feedback and TCP/TLS stages are
reported, without packet contents or credentials. The regression checks
feedback delivery and error propagation. This is a fixture correction and
a hypothesis for the observed intermittent failure, not a proven production
transport fix. Inner MTU, all timeouts, pinned core and shipping probe are
unchanged. Keep the full existing stress gate.

## S9.5–S9.6: isolated application previews
Run 49915993668 passed 23 nested HTTPS repetitions per mode on each host.
Lite previews use one native binding per APK and an explicitly selected EXE
per portable ZIP. The Android package ID is com.niefigger.wptoolkit.lite,
with independent settings and a distinct launcher label. Universal and three
ABI-specific APKs are built and signed only in the experimental preview.
The ordinary APK and portable ZIP remain unchanged and independently usable.
The Windows Lite ZIP uses the existing stdin/response protocol, verifies the
helper hash and executes the existing package smoke test. No runtime fallback
is introduced. Kotlin-generated synthetic probe envelopes for AWG and all
MASQUE modes are parsed by the Lite implementation without opening sockets.
Real provider and platform trust-store testing is still required.

## S9.7: Lite as primary package implementation
Run 49982526973 passed all transport repetitions and all eight Kotlin fixture
parses. Ordinary packages built; Lite ARM64 and ARMv7 passed byte identity;
APK variant enumeration failed and Windows returned the expected negative
CLI test's exit code after a successful smoke test. Use explicit NDK ABI
filters per APK rather than AGP split enumeration. The default APK and ZIP
now embed Lite in every reusable workflow (including non-audit previews).
The original Android application ID and release artifact names are preserved.
Previews also emit three single-ABI APKs. All are alternative installs of the
same application, not side-by-side apps. Diagnostic ordinary AAR/EXE and
packages require explicit diagnostic_probe=true, forbidden for releases;
the diagnostic APK has its own application ID. No runtime fallback. Local
Gradle without an AAR remains a no-probe developer build; supplying an AAR
selects Lite unless explicit diagnostic mode is set. All transport tests and
Kotlin parser fixtures remain gates. Device/provider and trust-store parity
are still unverified. No main merge or stable release performed.

## S9.9: Adaptive AWG selection
Live user diagnostics on the primary Lite preview: one MASQUE chain passed
both probes, and AWG selected QUIC preset 3 (WARP 288 ms, Proton 524 ms).
The exhaustive AWG search took 44.942 s, including roughly 40 s in failed
probes. The first two fully verified QUIC candidates completed before the
three SIP timeouts. Default UI policy is now Adaptive: reverify a cached
candidate first; otherwise compare QUIC and use SIP only if no QUIC candidate
passes both checks. The explicit full comparison tests every candidate even
when the cache works; first-verified remains available. Reuse is session-only.
No timeout, MTU, transport, key, registration or concurrency changes.
The regression fixture reproduces the observed ranking and tests fallback,
cache handling, full scan, actual attempt counts and cancellation. The
estimated reduction for that run is about 30 seconds, not a new live result.

## S9.9.1: one universal Android package
By user request, Preview and Release now produce a single primary Android
APK containing arm64-v8a, armeabi-v7a and x86_64. Remove per-ABI rebuilds,
signing, artifact upload and the WPTOOLKIT_APK_ABI override. The verifier
requires exactly one APK, all three ABIs, matching native probe hashes and
required libraries/licenses; regression checks reject missing/extra ABIs,
wrong probe bytes and zero/multiple APKs. Keep the original application ID,
Lite default, signing and release naming. Ordinary diagnostics remain an
explicitly requested separate universal package, never a standard artifact.
Windows packaging, native transport and core pin are unchanged.

## S9.10: navigation and unified diagnostics
Android uses a shared Material 3 modal navigation drawer; Windows uses a
collapsible permanent sidebar and modal drawer at compact dimensions.
WARP, Proton, Logs, Settings and About share destinations. Existing editor
state remains in its session model; Android Proton work uses FileState's
ViewModel scope and Windows uses the window scope, not the visible screen.
Explicit cancel and session destruction still cancel work. The shared Logs
screen merges existing bounded redacted streams by epoch timestamp, filters
by source/issue and search, follows live events and copies/saves the visible
selection. Clear is confirmed and disabled while either tool is busy.
Ordinary Proton conversion now logs typed begin/result/cancel events as well.
The WARP generator logs registration/rendering only, not tunnel validation.
No new persistent logs or raw credentials. Settings opens existing ByeDPI
settings; appearance follows system. No core, transport or package pin change.
Previous universal-only CI 49989729290 succeeded; user confirmed Adaptive.

## S9.11: settings and UI cleanup
Remove the top-bar Logs shortcut and technical labels in navigation/About.
About shows the installed Android version or build-generated Windows version.
Shared Settings categories hold theme, per-protocol WARP API defaults, Proton
verification/proxy/AWG ranking preferences and log following. Non-secret
preferences use Android SharedPreferences or portable data JSON. Account
retention uses the original encrypted storage and current protocol, unchanged.
Network changes are blocked during corresponding work/reset and do not clear
completed outputs; Proton reset retains global preferences. MASQUE never
selects native ByeDPI. Protocol, format and actual export fields stay in the
editor. Existing probe, timeout, registration and package signing unchanged.

## S9.12: packaged Windows and preferences audit
CI 50000374951 passed Android and Windows after the trailing-lambda fix.
Compare packaged ciadpi DLL bytes with the build output (SHA-256), alongside
existing NF Probe EXE identity check. Exercise the actual Kotlin native
bridge in the optimized packaged JVM with invalid JSON and typed error
response, plus strict synthetic positive-response parsing. Exercise local
TLS 1.3 via Conscrypt/OkHttp using an ephemeral CI localhost certificate:
trusted hostname succeeds, IP mismatch fails. No external network access.
Verify packaged preference persistence in an isolated temporary directory
and version resource. Fix optional diagnostic Expand-Archive argument typo.
Regression tests cover WARP per-protocol defaults, preservation of completed
output/account, MASQUE ByeDPI rejection and busy Proton preference guards.
These checks do not replace real Windows provider testing; no production
network algorithms, core pin or shrink flags changed.

## S9.12.1: platform Back navigation
CI 50005635101 succeeded; user verified the updated UI. Android uses the
Activity Compose BackHandler, not custom touch interception. Open drawer
closes first, nested settings return to Settings, Logs/Settings/About return
to the last tool, Proton returns to WARP, WARP root delegates to Android.
Drawer opens via menu button (closed drawer no longer intercepts edge swipes).
Shared settings top bar uses a back arrow on both platforms. Android saves
only navigation names and leaves active operation scopes unchanged. Native
IME, dialogs and popups retain normal back handling. Unit-test navigation
policy; real gesture and predictive animation behavior require device check.
