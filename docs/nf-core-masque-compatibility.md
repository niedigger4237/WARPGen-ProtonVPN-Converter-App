# NF Core MASQUE compatibility gate

Inspected NF Core Android `3625fc47a86d6f37eee7c16f02ddd81b0bbfc4b1`
and Windows `c24b3c8cb46c40670ed9a8b301a3bcfac06d9573`.

- Both platform build scripts currently omit `with_masque`.
- `option/masque.go` uses `use_http2`, `address`, `port` and an object
  `profile`, not a fork's flat key schema.
- `protocol/masque/outbound.go:createConfig` obtains a profile and always
  creates/enrolls a new EC key. Passing a profile ID/token is therefore not
  equivalent to importing WP Toolkit's registered private key and could
  invalidate another export for that device.
- NF Core export must remain unavailable until native import accepts and
  validates already-enrolled SEC1/SPKI keys, interface addresses and endpoints
  without API re-enrollment; both platforms must build with MASQUE and pass
  configuration and transport tests. HTTP auto selection is not implemented
  in the inspected NF Core options.
- WP Toolkit keeps Mihomo and Xray H2/H3 output as unverified client fragments
  until actual parser and connectivity tests. ByeDPI for MASQUE is deferred.
- Do not include device bearer tokens in ordinary node exports.
