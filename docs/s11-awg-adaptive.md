# S11C.4 — WP Toolkit AWG integration

## S11C.4a — manual generator parity

Based on the verified WP Toolkit Proton transport branch 51bcc3a and Hub S11C.3b.
Add the same six NF Core declarative profiles to the shared Android/Windows WARP generator. Legacy generation remains the default; the new .conf dialect is for compatible NF Core clients only and is not a verification result. Retain manual I2–I5; reject an explicit I1 conflict, preserve a selected domain in editor settings, and omit Id for STUN. Preserve exported private key redaction and existing account/seed ownership. The Proton parser recognizes Ip/Id/Ib instead of silently stripping them; legacy conversion refuses such input until an explicit compatible exporter exists.

The bundled NF Probe Lite is still pinned to the pre-S11 core; do not probe or label these outputs as verified. The next stage updates and validates the probe core on both platforms before promoting native candidates to adaptive selection. No main merge or release; run branch Preview and unit tests.
