# S11C.4–5 — WP Toolkit AWG integration

## S11C.4a — manual generator parity

Based on the verified WP Toolkit Proton transport branch 51bcc3a and Hub S11C.3b.
Add the same six NF Core declarative profiles to the shared Android/Windows WARP generator. Legacy generation remains the default; the new .conf dialect is for compatible NF Core clients only and is not a verification result. Retain manual I2–I5; reject an explicit I1 conflict, preserve a selected domain in editor settings, and omit Id for STUN. Preserve exported private key redaction and existing account/seed ownership. The Proton parser recognizes Ip/Id/Ib instead of silently stripping them; legacy conversion refuses such input until an explicit compatible exporter exists.

## S11C.4b — Lite transport

Android and Windows use NF Core ba0bcd879216713fc9a2859a554411c8cadd3a67.
The one-shot V1 session, JNI API and Windows stdin protocol are unchanged.
No Box instance or S10 runtime recovery is needed. Probe-only DNS stays
inside the selected exit. A successful check requires HTTPS 204 from
www.gstatic.com. A 25 s native deadline bounds one check. Registration is
a separate operation with its own selected connection. Windows terminates
a stalled process at 35 s. The core and MASQUE export parser share this pin.

## S11C.4c — explicit verification

WARP Generator → AmneziaWG → AWG selection. Manual is the initial selection.
Use random endpoint, automatic signatures, full IPv4 and IPv6 routes, no
split exclusions, AWG 3 timing ranges or active AWG 3.1 flags. Legacy INI
retains on, native INI retains true. Enabled DisableCookies is now detected
and rejected by legacy conversion, like RandomTrailers. Avoid changing an
imported native profile through a legacy converter.

Proton → Settings → Connectivity and AWG selection → enable verification
and automatic selection. New preferences default to manual, saved values
are honored. Use one Proton UDP source and WARP AmneziaWG. Both outer and
end-to-end tests must pass. The selected output is retained verbatim.

The shared pool has ten native tuples spanning six profiles and six legacy
presets. Adaptive compares the first successful tier, First verified stops
on success and Lowest latency compares all 16. Session hints are separate
for WARP and Proton, limited to eight network/registration contexts each
and expire after 30 minutes. A hint always needs a new probe. Android uses
the current non-VPN Network handle. Windows queries Network List Manager
via system PowerShell on an IO dispatcher, with a four-second limit and
a single physical adapter requirement. Restricted environments, VPN or
ambiguous networks can disable reuse. The identity is never written to
preferences or logs. A known network change at publication aborts output.

The Hub S11D.1 recovery experiment requires a separate opt-in in the Hub
JSON endpoint. It is not a property of the verified file. Follow the
[device matrix](https://github.com/niedigger4237/VladBox/blob/feature/awg-adaptive/docs/s11-device-checks.md).
No operator outcome or release readiness is implied by host tests.

## S11C.5a — standalone Proton NF Core AWG

On Android and Windows, open ProtonVPN Converter, leave Native Proton export
(the catalog and chain path) off, import a single-peer WireGuard file and
select **Config Format → NF Core AWG (.conf)**. This format targets NF Core
with native I1 support. Existing formats and the WARP chain use their
own settings. No WARP registration, catalog or proxy is needed.

Manual is the default. It supports batch conversion without a network
test. Use From file or QUIC to retain imported IP, ID and IB. Without
an imported profile, plain QUIC is used. A manual choice selects QUIC,
Chrome QUIC, Firefox QUIC, DNS, STUN or SIP. A blank domain uses the
source ID or apteka.ru. Selecting STUN explicitly omits ID and IB.
A source STUN ID survives a manual round trip with From file or QUIC.

The editor keeps legacy overrides separate. Standalone preserves the
Proton peer, port, keys including PSK, routes, interface addresses, DNS,
MTU (1420 when absent), keepalive, junk parameters, padding, headers and
I2–I5. The strict importer refuses unknown extensions, Table, ListenPort,
explicit I1, incompatible native combinations and unsupported AWG 3.1
fields. Check conversion errors before sharing. Preview hides private
keys and PSKs. Copied and saved files contain credentials.

## S11C.5b — standalone verification and candidate diagnostics

Use one file with a numeric endpoint, DNS and a default route matching
an interface address. Each candidate is exported, parsed back into a
single WireGuard exit and tested by NF Probe Lite with DNS through that
exit. The first DNS server is used. A successful HTTPS check only covers
this path at test time. Client import policies such as global DNS can
change runtime behavior.

* **First verified** stops after the first successful check.
* **Adaptive** compares Chrome, Firefox and plain QUIC first. If none
  succeeds it compares DNS, STUN and SIP. A verified cached hint wins
  immediately in this mode.
* **Lowest latency** tests all six, including a cached hint once.

All modes reuse the exact winning export. Cancellation, exhaustion or a
detected change of a known network discards the result. The session cache
holds at most eight profile hints for 30 minutes, scoped by physical
network and a digest of the server, public key, port and domain context.
It is separate from WARP and Proton over WARP. The reuse preference
applies, unknown networks bypass caching and every hit requires a new test.

### Device checks

1. On Android ARM64 and Windows x64, compare a synthetic manual export
   with its reimport for each profile. Verify I2–I5 and the original peer.
   Switch back to legacy formats and check the editor values.
2. On an authorized device use a working Proton UDP profile. Run all
   three automatic modes on Wi-Fi and LTE. Repeat on the same network,
   change networks during selection and cancel after one success.
   Confirm that a cancelled run never offers a partial result.
3. Check Proton and WARP logs for ATTEMPT and VERIFIED or REJECTED,
   attempt number, preset, cache status, elapsed_ms, measured ms or
   error code. A cancelled operation may end with CANCELLED. Keep
   only sanitized event lines, build ID, platform and network type.
   Never attach source files, keys, probe JSON or network identifiers.
4. Recheck WARP automatic selection (up to 16 attempts), Proton over
   MASQUE and Proton over AWG. Validate the resulting file in the
   intended client. Record device outcomes separately from host tests.

## S11C.5c — standalone Proton options

NF Core AWG now exposes opt-in junk overrides and AWG 3.0 range overrides in the shared editor. Without overrides, source fields are preserved. All selected fields are reparsed from the exact exported file before verification; the hint cache includes the effective AWG context. The original peer and padding/header fields are preserved. AWG 3.1 remains unsupported in standalone NF AWG. Device compatibility of AWG 3.0 is experimental.

## S11C.5d — standalone Proton attempt budget

Standalone Proton automatic modes now admit up to 20 attempts, with the original six profiles in the first round. If no domain is specified or imported, subsequent rounds use up to three valid additional domains from the existing bundled catalog. With a locked domain or insufficient catalog, remaining attempts repeat the same profiles using fresh probe instances; no endpoint, port or junk/range settings are randomized. Adaptive compares within the first successful round/tier; First Verified stops immediately, Lowest Latency compares all 20. The cache remembers the exact profile/domain and re-verifies it. WARP pools stay at their previous limits. At 10 seconds per timeout, 20 unsuccessful probes can take roughly 200 seconds plus overhead. Device effectiveness remains unverified.

## S11G.1 — shared experimental core pin

The Android and Windows Lite probe and the host format-validation build
now use NF Core 0977990a113b854732d2562ef1329461d5f1ca09. The previous generator-only snapshot remains
recorded above for history. No full Box, S10 runtime recovery, account
authentication, WARP Generator behavior or profile defaults are added
to Probe Lite. The one-shot JNI and CLI contract is unchanged.
Require the new Android and Windows Preview and Lite regression results
before distributing experimental packages. Real device results remain separate.
