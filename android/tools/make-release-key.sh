#!/usr/bin/env bash
# Generates the Private Nav release signing key in a directory OUTSIDE the git work tree.
# Usage: tools/make-release-key.sh <directory outside the repo>
# keytool prompts for the passwords; none are passed on the command line.
set -euo pipefail
umask 077   # the directory and keystore are private from the moment they exist
dir="${1:?usage: make-release-key.sh <directory outside the repo>}"
mkdir -p "$dir"
dir="$(cd "$dir" && pwd -P)"
here="$(cd "$(dirname "$0")" && pwd -P)"
top="$(git -C "$here" rev-parse --show-toplevel 2>/dev/null || true)"
if [ -n "$top" ]; then
  top="$(cd "$top" && pwd -P)"
  case "$dir/" in
    "$top"/*) echo "Refusing: $dir is inside the git work tree ($top). Keep the key outside the repository." >&2; exit 1 ;;
  esac
fi
if git -C "$dir" rev-parse --is-inside-work-tree >/dev/null 2>&1; then
  echo "Refusing: $dir is inside a git work tree. Keep the key outside any repository." >&2; exit 1
fi
store="$dir/privatenav-release.jks"
[ -e "$store" ] && { echo "Refusing: $store already exists. Never replace a published key." >&2; exit 1; }
keytool -genkeypair -keystore "$store" -alias privatenav -keyalg RSA -keysize 4096 -validity 10000 -dname "CN=Private Nav"
chmod 600 "$store"
cat <<PROPS

Key written to $store
Back it up (password manager + offline copy). Then put these lines in android/keystore.properties
(gitignored), filling in the passwords you just chose:

storeFile=$store
storePassword=
keyAlias=privatenav
keyPassword=
PROPS
