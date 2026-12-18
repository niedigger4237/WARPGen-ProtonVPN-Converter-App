# NF Core MASQUE compatibility gate — M6

The previous gate was closed because legacy NF Core re-enrolled keys and
omitted with_masque. Experimental NF Core M5 now supports static credentials
and H3-to-H2 fallback without enrollment.

Pinned Android source: 39fb3334777b5b8f725b5b3c2ec86266a4acf165.
Windows source: f04b2df0934b6f912e7d772ebf90de96e8d00d53.
Both passed local MASQUE tests. The Windows full regression gate remains
red on existing DNS tests. Neither live Cloudflare connectivity nor
integration in NieFigger Hub or NF Box Desktop has been confirmed.

WP Toolkit adds NF Core node fragments for H3, H2 and Auto. H3 uses the
registered endpoint. H2 uses an editable literal IPv4 address and port,
prefilled from the pinned NF Core Cloudflare.DefaultEndpointH2V4 constant
(162.159.198.2) and 443. Auto sets independent H3 and H2 endpoints.
This default is not a live-verified service address. The server pin is
preserved; no disabling verification or auto registration. Device ID/token
are omitted. Existing Mihomo/Xray formats and default selection unchanged.

CI builds a pinned Linux NF Core CLI and runs check on the actual three
synthetic Kotlin exports alongside four existing native parser fixtures.
No start or enrollment. Experimental branch only; release remains gated.
