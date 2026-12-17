# S11C.4 — WP Toolkit AWG integration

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
