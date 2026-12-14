#!/usr/bin/env bash
# Offline signing key for Private Nav map packs (spec §9). Owner-run, on the owner's own computer; never in CI.
#
#   pack-key.sh new <keydir> [letter]   make a passphrase-encrypted Ed25519 key in <keydir> (outside any git repo)
#   pack-key.sh sign <keydir> <file>    write <file>.sig (asks for the passphrase)
#   pack-key.sh verify <pub.json> <file>   check <file>.sig against the public key (exit 0 good, 1 bad)
#
# Needs OpenSSL 3. The private key is written only to <keydir>/pack-signing-key.pem (mode 0600, AES-256 encrypted)
# and is never printed. The passphrase is asked for on the terminal. PN_KEY_PASS, if set, is used as the passphrase
# instead: it exists for the automated tests only (tests make throwaway keys); never set it for the real key.
set -euo pipefail

KEY=pack-signing-key.pem
PUB=pack-signing-key.pub.json
# DER prefix of an Ed25519 SubjectPublicKeyInfo; the raw 32-byte key follows it.
DER_PREFIX=302a300506032b6570032100

die() { echo "pack-key: $*" >&2; exit 2; }

TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT

need_openssl() {
    command -v openssl >/dev/null || die "openssl not found"
    case "$(openssl version)" in
        "OpenSSL 3"*|"OpenSSL 4"*) ;;
        *) die "needs OpenSSL 3 or newer (found: $(openssl version))" ;;
    esac
}

# How openssl gets the passphrase: from the terminal, or from PN_KEY_PASS in tests. (Plain arrays, so the
# script also runs on macOS's bash 3.2.)
PASS_OUT=()
PASS_IN=()
if [ -n "${PN_KEY_PASS:-}" ]; then
    PASS_OUT=(-pass env:PN_KEY_PASS)
    PASS_IN=(-passin env:PN_KEY_PASS)
fi

json_field() {  # json_field <file> <name>: a string field of the small JSON files this tool reads
    sed -n "s/.*\"$2\"[[:space:]]*:[[:space:]]*\"\\([^\"]*\\)\".*/\\1/p" "$1" | head -n 1
}

inside_git() {  # true when the folder (or its nearest existing parent) is inside a git work tree
    local d="$1"
    while [ ! -d "$d" ]; do d="$(dirname "$d")"; done
    if command -v git >/dev/null 2>&1 && git -C "$d" rev-parse --show-toplevel >/dev/null 2>&1; then
        return 0
    fi
    # Without git (or outside what it recognises): look for a .git folder or file in the folder or above it.
    d="$(cd "$d" && pwd -P)"
    while :; do
        [ -e "$d/.git" ] && return 0
        [ "$d" = / ] && return 1
        d="$(dirname "$d")"
    done
}

cmd_new() {
    [ $# -ge 1 ] || die "usage: pack-key.sh new <keydir> [letter]"
    local dir="$1" letter="${2:-a}"
    case "$letter" in [a-z]) ;; *) die "letter must be one of a-z" ;; esac
    need_openssl
    if inside_git "$dir"; then
        die "$dir is inside a git work tree; keep the signing key outside every repository"
    fi
    mkdir -p "$dir"
    chmod 700 "$dir"
    [ ! -e "$dir/$KEY" ] || die "$dir/$KEY already exists; not overwriting a key"
    local id; id="pn-$(date -u +%Y)$letter"
    umask 077
    openssl genpkey -algorithm ed25519 -aes-256-cbc ${PASS_OUT[@]+"${PASS_OUT[@]}"} -out "$dir/$KEY"
    chmod 600 "$dir/$KEY"
    local b64
    b64="$(openssl pkey -in "$dir/$KEY" ${PASS_IN[@]+"${PASS_IN[@]}"} -pubout -outform DER | tail -c 32 | openssl base64 -A)"
    printf '{"key_id": "%s", "public_key": "%s"}\n' "$id" "$b64" > "$dir/$PUB"
    chmod 644 "$dir/$PUB"
    cat <<MSG
Made $dir/$KEY (encrypted; keep it and its passphrase offline and backed up).
Public key file: $dir/$PUB
Key id: $id
Public key: $b64

Paste into android/core/src/main/kotlin/org/privatenav/core/pack/PackKeys.kt (the pinned map):
    "$id" to java.util.Base64.getDecoder().decode("$b64"),

Hub ([packs] in hub.toml):
    public_keys = [{ key_id = "$id", public_key = "$b64" }]
MSG
}

cmd_sign() {
    [ $# -eq 2 ] || die "usage: pack-key.sh sign <keydir> <file>"
    local dir="$1" file="$2"
    need_openssl
    [ -f "$dir/$KEY" ] && [ -f "$dir/$PUB" ] || die "no key in $dir (run: pack-key.sh new $dir)"
    [ -f "$file" ] || die "no such file: $file"
    local id; id="$(json_field "$dir/$PUB" key_id)"
    [ -n "$id" ] || die "$dir/$PUB has no key_id"
    openssl pkeyutl -sign -inkey "$dir/$KEY" ${PASS_IN[@]+"${PASS_IN[@]}"} -rawin -in "$file" -out "$TMP/new.sig.bin"
    local sig; sig="$(openssl base64 -A -in "$TMP/new.sig.bin")"
    printf '{"alg": "ed25519", "key_id": "%s", "sig": "%s"}\n' "$id" "$sig" > "$file.sig.tmp"
    mv "$file.sig.tmp" "$file.sig"
    if cmd_verify "$dir/$PUB" "$file" >/dev/null; then
        echo "signed: $file.sig (key $id)"
    else
        rm -f "$file.sig"
        die "the new signature did not verify; nothing written"
    fi
}

cmd_verify() {
    [ $# -eq 2 ] || die "usage: pack-key.sh verify <pub.json> <file>"
    local pub="$1" file="$2"
    need_openssl
    [ -f "$pub" ] && [ -f "$file" ] && [ -f "$file.sig" ] || { echo "missing $pub, $file or $file.sig" >&2; return 1; }
    local id key alg sid sig
    id="$(json_field "$pub" key_id)"; key="$(json_field "$pub" public_key)"
    alg="$(json_field "$file.sig" alg)"; sid="$(json_field "$file.sig" key_id)"; sig="$(json_field "$file.sig" sig)"
    if [ "$alg" != ed25519 ] || [ -z "$id" ] || [ "$sid" != "$id" ] || [ -z "$sig" ] || [ -z "$key" ]; then
        echo "BAD: $file.sig is not an ed25519 signature by $id" >&2
        return 1
    fi
    local tmp="$TMP"
    printf '%b' "$(printf '%s' "$DER_PREFIX" | sed 's/../\\x&/g')" > "$tmp/pub.der"
    printf '%s' "$key" | openssl base64 -d -A >> "$tmp/pub.der"
    printf '%s' "$sig" | openssl base64 -d -A > "$tmp/sig.bin"
    if [ "$(wc -c < "$tmp/pub.der" | tr -d ' ')" != 44 ] || [ "$(wc -c < "$tmp/sig.bin" | tr -d ' ')" != 64 ]; then
        echo "BAD: malformed key or signature" >&2
        return 1
    fi
    if openssl pkeyutl -verify -pubin -inkey "$tmp/pub.der" -keyform DER -rawin -in "$file" -sigfile "$tmp/sig.bin" >/dev/null 2>&1; then
        echo "OK: $file is signed by $id"
        return 0
    fi
    echo "BAD: $file does not match $file.sig" >&2
    return 1
}

case "${1:-}" in
    new) shift; cmd_new "$@" ;;
    sign) shift; cmd_sign "$@" ;;
    verify) shift; cmd_verify "$@" ;;
    *) die "usage: pack-key.sh new <keydir> [letter] | sign <keydir> <file> | verify <pub.json> <file>" ;;
esac
