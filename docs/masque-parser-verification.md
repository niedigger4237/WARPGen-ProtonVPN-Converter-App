# MASQUE parser verification

The audit Preview workflow builds Android and Windows using the existing
package workflow and enables native parser verification after Android JVM tests.
The Kotlin exporter test emits four synthetic fixtures (Mihomo and Xray,
HTTP/2 and HTTP/3) only when WPTOOLKIT_MASQUE_FIXTURES is provided.
The script downloads pinned official Linux x86-64 releases
(Mihomo v1.19.35 and Xray v26.11.9), checks SHA-256, then invokes
their config-only validation commands. No real WARP credentials are used.

This is parser compatibility, not a live Cloudflare connectivity test.
NF Core export remains gated. MASQUE ByeDPI remains deferred.
The audit workflow automatically runs when its workflow file is pushed to
the development branch; later runs can be dispatched manually.
