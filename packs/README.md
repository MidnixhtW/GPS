# Map pack formats

A map pack is the set of files the phone needs to show a map, search and route with no server (spec
`docs/superpowers/specs/2026-12-14-v2-offline-first-design.md`, §7.2). The pipeline writes packs in Python
(`bundle/builder/privatenav_setup/pack/`) and the app reads them in Kotlin (`android/core/.../pack/`).

`schema/` holds the single source of truth for both. Each language tests against these files, so a change
here breaks whichever side wasn't updated:

| File | What it is | Tested by |
|---|---|---|
| `schema/data.sql` | DDL of `data.sqlite` (segments, segment tiles, places). | `bundle/tests/test_pack_schema.py`; the app's `PackData` tests |
| `schema/search.sql` | DDL of `search.sqlite` (entries, FTS5 index, abbreviations). | `test_pack_schema.py`; the app's `LocalSearch` tests |
| `schema/manifest.schema.json` | JSON Schema (draft 2020-12) for a pack manifest or a catalog. | `test_pack_schema.py`; the pipeline's manifest tests |
| `schema/examples/manifest.json`, `schema/examples/catalog.json` | The §7.2 examples with every array filled in. | `test_pack_schema.py`; copied into the core test resources by Gradle (`PackModelsTest`) |
| `schema/segment-key-vectors.json` | Stable segment keys (`pn-seg-v1`) for tricky shapes. | `test_pack_schema.py` (reference function); the app's `SegmentKey` tests; the pipeline's `segment_key` |
| `schema/signature-vector.json` | One Ed25519 public key, a message and its signature file. | `test_pack_schema.py` (`cryptography`); `SignatureVerifierTest` (BouncyCastle) |
| `schema/make_vectors.py` | Writes both vector files (`--write`) and holds `reference_key`, the reference segment key. | — |

## Keys

No private key is in this repository. `make_vectors.py --write` creates a fresh Ed25519 key in memory, signs
the message, writes only the public key and the signature, and throws the private key away. Tests that need
to sign generate their own keys at run time. The real pack signing key is made and kept offline by the owner
(`tools/pack-key.sh`, spec §9).

## Rules both sides follow

- `format` is 1. A manifest or catalog with any other format is refused.
- A file's `name` (where it is installed) and `url` (the release asset, relative to the manifest) are
  relative paths: no leading `/`, no `\`, no `.` or `..` segment.
- Entries inside `style.tar` and a `.pnpack` follow the same rules, except a path segment may hold inner
  spaces (font stack folders such as `fonts/Noto Sans Regular/0-255.pbf`). Only plain ustar files and
  folders; links, pax and GNU headers are refused.
- `sha256` and `unpacked_sha256` are 64 lowercase hex characters. `compression` is `none` or `gzip`; gzip
  files also carry `unpacked_bytes` and `unpacked_sha256`. Every release asset is under 2 GiB.
- Segment keys round each coordinate to 5 decimals half-even on the exact binary value (Python's `%.5f`;
  Kotlin `BigDecimal(v).setScale(5, HALF_EVEN)`, not `String.format`), and write `-0.00000` as `0.00000`.
- Duplicate keys within one build (rare loops) are taken in `edge_id` order: the lowest keeps the plain key,
  the n-th after it gets the key of the same text with `|n` appended (`|1`, `|2`, ...), skipping any value
  already used (`segment_index.assign_keys`).
- `data.sqlite` `places`: `s` (charging sockets) is the socket names joined by commas (`ccs,type2`), `d`
  (camera direction) is whole degrees 0-359; both are NULL when the place tile item has no such field.
- Both databases are written in rollback-journal (`DELETE`) mode and vacuumed: the phone opens them read-only,
  and a WAL database with no `-shm` file can't be opened that way. The pipeline keeps copies of `data.sql` and
  `search.sql` in `bundle/builder/privatenav_setup/pack/schema/`, which a test keeps identical to these.
- `search.sql`'s `entries` table has an `alt` column. The §7.2 DDL as first written didn't, but
  `entries_fts` is an external-content table, so every FTS column must exist in `entries`.
