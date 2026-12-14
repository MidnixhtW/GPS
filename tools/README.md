# Pack release tools

Tools for map pack releases (spec `docs/superpowers/specs/2026-12-14-v2-offline-first-design.md`, §7.2 and §9).
CI builds packs and uploads them to **draft** releases only (`.github/workflows/packs.yml`). It never signs and never
publishes. Signing and publishing are the owner's steps, below.

| Tool | What it does |
|---|---|
| `pack-key.sh new <keydir> [letter]` | Makes the passphrase-encrypted Ed25519 signing key (owner only, offline). |
| `pack-key.sh sign <keydir> <file>` | Writes `<file>.sig`. |
| `pack-key.sh verify <pub.json> <file>` | Checks `<file>.sig` (exit 0 good, 1 bad). |
| `check-pack-release.sh <tag>` | Downloads a release's assets and re-hashes them against its manifest. |
| `update-catalog.sh <tag> [--catalog <path>] [--out <path>] [--app-snapshot] [--force]` | Writes the new `catalog.json` for a pack release. Refuses an older pack version unless `--force`. |
| `make-pnpack.sh <manifest-url> <out.pnpack>` | Builds a `.pnpack` file for offline transfer. |
| `mirror-packs.sh <catalog-url> <dest-dir>` | Copies a catalog and all its packs to a folder, checking every hash. |
| `pack_files.py` | Helper the scripts call (Python standard library only). |

## The signing key: keep it offline

- Make the key on your own computer, never in CI, never in a cloud session, never on a server:
  `tools/pack-key.sh new ~/private-nav-pack-key` (any folder outside every git repository; the script refuses a
  folder inside one).
- It asks for a passphrase. The key file `pack-signing-key.pem` is AES-256 encrypted with it and is mode 0600.
  Back up the folder and the passphrase somewhere offline. Nobody else needs them.
- Never commit, upload or paste the `.pem` file or the passphrase. The repository holds no private key, and a test
  (`bundle/tests/test_pack_tools.py::test_no_private_key_in_repo`) fails if one is ever committed.
- The script prints the public key: the line to paste into `android/core/.../pack/PackKeys.kt` and the hub's
  `[packs] public_keys` line. Only the public key goes into the repository.
- `PN_KEY_PASS` (passphrase from the environment) is for the automated tests only, which make throwaway keys.
  Don't set it for the real key: it would put the passphrase in your shell's environment and history.
- Needs OpenSSL 3 (`openssl version`). On macOS the system `openssl` is LibreSSL; install OpenSSL 3 (for example
  with Homebrew) and put it first on `PATH`.

## Owner's steps (spec §9, word for word)

> **Signing and publishing (owner's steps; nothing here runs in CI)**

`tools/pack-key.sh` uses OpenSSL 3, which is already on the owner's computer:

- `pack-key.sh new <keydir>`: makes a passphrase-encrypted Ed25519 PEM in `<keydir>`, which must be outside the repo (the script refuses otherwise). It prints the key id and the base64 public key, and the Kotlin line to paste into `PackKeys.kt` and the hub's `[packs] public_keys`.
- `pack-key.sh sign <keydir> <file>`: writes `<file>.sig`.
- `pack-key.sh verify <pubkey> <file>`: checks it (CI uses this too).

To publish a pack:

1. Open the draft release that CI made.
2. Download `manifest.json` (a few KB).
3. Optionally run `tools/check-pack-release.sh <tag>`, which downloads the assets and re-hashes them against the manifest.
4. `pack-key.sh sign` the manifest, and upload `manifest.json.sig`.
5. Run `tools/update-catalog.sh <tag>`, which writes the new `catalog.json`. Sign it, then upload it and its `.sig` to the `packs` release (replacing the old assets).
6. Publish the release.

Publishing is owner-only. Until the real key is pasted into `PackKeys.kt` and an app is released with it, release builds can install packs only from user-trusted keys.

The publish step (6) and uploading the catalog are what make a pack public under the ODbL (spec §14.3); that,
and accepting GitHub's terms for release assets, is the owner's call.
