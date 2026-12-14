#!/usr/bin/env bash
# Checks an APK against the Private Nav allowlist: permissions (all uses-permission forms), features,
# manifest flags, exported components, and no tracker, Play Services or Mapbox code in its dex files.
# Native code: every 64-bit .so (arm64-v8a, x86_64) has 16 KB LOAD alignment (Android 15+ 16 KB page devices),
# and a single-ABI APK is under 60 MB.
# Usage: tools/check-apk.sh <apk>
set -euo pipefail
apk="${1:?usage: check-apk.sh <apk>}"
sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-/opt/android-sdk}}"
bt="$sdk/build-tools/37.0.0"
aapt2="$bt/aapt2"
dexdump="$bt/dexdump"
[ -x "$aapt2" ] || { echo "aapt2 not found at $aapt2" >&2; exit 2; }
[ -x "$dexdump" ] || { echo "dexdump not found at $dexdump" >&2; exit 2; }
[ -f "$apk" ] || { echo "FAIL: no such APK: $apk" >&2; exit 2; }

allowed=(
  android.permission.INTERNET
  android.permission.ACCESS_FINE_LOCATION
  android.permission.ACCESS_COARSE_LOCATION
  android.permission.ACCESS_NETWORK_STATE
  android.permission.FOREGROUND_SERVICE
  android.permission.FOREGROUND_SERVICE_LOCATION
  android.permission.FOREGROUND_SERVICE_DATA_SYNC
  android.permission.POST_NOTIFICATIONS
  android.permission.WAKE_LOCK
)
# Components that may be exported. Debug builds also carry the test-manifest activity.
exported_ok=(
  org.privatenav.app.MainActivity
  androidx.profileinstaller.ProfileInstallReceiver
  # WorkManager's JobScheduler service (map pack downloads): exported only to the system, behind BIND_JOB_SERVICE.
  androidx.work.impl.background.systemjob.SystemJobService
)
# Package prefixes (dex form) that must never be in the APK.
forbidden=(
  com/google/android/gms com/google/firebase com/google/android/play/core com/google/android/datatransport
  com/google/mlkit com/google/android/ump com/mapbox com/crashlytics io/sentry com/bugsnag org/acra ch/acra
  com/amplitude com/segment com/appsflyer com/adjust io/branch com/facebook com/newrelic com/datadog
  io/opentelemetry com/huawei/hms com/flurry com/mixpanel
)

perms="$("$aapt2" dump permissions "$apk")"
badging="$("$aapt2" dump badging "$apk")"
manifest="$("$aapt2" dump xmltree --file AndroidManifest.xml "$apk")"
fail=0

# uses-permission and uses-permission-sdk-23 both grant permissions.
while read -r perm; do
  [ -z "$perm" ] && continue
  ok=0
  for a in "${allowed[@]}"; do [ "$perm" = "$a" ] && ok=1; done
  if [[ "$perm" =~ ^org\.privatenav\.app.*\.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION$ ]]; then ok=1; fi
  if [ $ok -eq 0 ]; then echo "FAIL: permission not allowed: $perm"; fail=1; fi
done < <(printf '%s\n' "$perms" | sed -n "s/^uses-permission\(-sdk-23\)\{0,1\}: name='\([^']*\)'.*/\2/p")

if printf '%s\n' "$badging" | grep -q "uses-feature: name='android.hardware.vulkan.version'"; then
  echo "FAIL: APK requires Vulkan (use the MapLibre OpenGL build)"; fail=1
fi

debuggable=0
if printf '%s\n' "$badging" | grep -q "^application-debuggable"; then debuggable=1; fi
case "$apk" in *release*) [ $debuggable -eq 1 ] && { echo "FAIL: release APK is debuggable"; fail=1; } ;; esac
if printf '%s\n' "$manifest" | grep -qE ':allowBackup\(0x[0-9a-f]+\)=true'; then
  echo "FAIL: allowBackup is on"; fail=1
fi

# Exported components: walk the manifest tree, remembering the last component name seen.
while read -r comp; do
  [ -z "$comp" ] && continue
  ok=0
  for a in "${exported_ok[@]}"; do [ "$comp" = "$a" ] && ok=1; done
  if [ $debuggable -eq 1 ] && [[ "$comp" =~ ^androidx\.(compose\.ui\.tooling\.PreviewActivity|activity\.ComponentActivity)$ ]]; then ok=1; fi
  if [ $ok -eq 0 ]; then echo "FAIL: exported component not allowed: $comp"; fail=1; fi
done < <(printf '%s\n' "$manifest" | awk '
  /E: (activity|activity-alias|service|receiver|provider) / { name = ""; inc = 1; next }
  /E: / && !/E: (intent-filter|action|category|data|meta-data)/ { inc = 0 }
  inc && /A: [^ ]*:name\(0x01010003\)=/ { if (name == "") { s = $0; sub(/.*=/, "", s); sub(/ \(Raw.*/, "", s); sub(/^[^=]*=/, "", s); gsub(/"/, "", s); name = s } }
  inc && /A: [^ ]*:exported\(0x01010010\)=true/ { if (name != "") print name }
')

# Dex scan: class definitions and type references, so shaded or vendored trackers are caught too.
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
unzip -q -o "$apk" 'classes*.dex' -d "$tmp"
for f in "$tmp"/classes*.dex; do
  "$dexdump" "$f" 2>/dev/null | sed -n "s/^  Class descriptor  : 'L\(.*\);'/\1/p"
  strings -n 6 "$f" | grep -oE '^\[*L[A-Za-z0-9_$/]+;' | sed 's/^\[*L//; s/;$//' || true
done | sort -u > "$tmp/types.txt"
[ -s "$tmp/types.txt" ] || { echo "FAIL: no classes found in $apk"; fail=1; }
for p in "${forbidden[@]}"; do
  hit="$(grep -m1 "^$p/" "$tmp/types.txt" || true)"
  if [ -n "$hit" ]; then echo "FAIL: forbidden code in APK: ${p//\//.} (${hit//\//.})"; fail=1; fi
done

# Native libraries: 16 KB alignment of every LOAD segment. Only 64-bit ABIs run on 16 KB page devices, so 32-bit
# libraries (armeabi-v7a, x86, ...) are listed but not required to be aligned. Read with llvm-readelf (PATH or the
# NDK) or Python's elftools; with neither this check fails rather than being skipped.
readelf_bin="$(command -v llvm-readelf || true)"
if [ -z "$readelf_bin" ]; then
  readelf_bin="$(ls -1 "$sdk"/ndk/*/toolchains/llvm/prebuilt/*/bin/llvm-readelf 2>/dev/null | tail -n1 || true)"
fi
unzip -q -o "$apk" 'lib/*' -d "$tmp/native" 2>/dev/null || true
abis=()
if [ -d "$tmp/native/lib" ]; then
  while IFS= read -r so; do
    abi="$(basename "$(dirname "$so")")"
    case "$abi" in arm64-v8a|x86_64|riscv64) ;; *) continue ;; esac
    if [ -n "$readelf_bin" ]; then
      aligns="$("$readelf_bin" -lW "$so" | awk '$1 == "LOAD" { print $NF }')"
    elif python3 -c 'import elftools' 2>/dev/null; then
      aligns="$(python3 -I -c 'import sys
from elftools.elf.elffile import ELFFile
with open(sys.argv[1], "rb") as f:
    for s in ELFFile(f).iter_segments():
        if s["p_type"] == "PT_LOAD": print(hex(s["p_align"]))' "$so")"
    else
      echo "FAIL: neither llvm-readelf nor python elftools is available to check .so alignment" >&2; exit 2
    fi
    [ -n "$aligns" ] || { echo "FAIL: no LOAD segments in ${so#$tmp/native/}"; fail=1; continue; }
    while read -r a; do
      [ -z "$a" ] && continue
      if [ $((a)) -lt 16384 ] || [ $(( a % 16384 )) -ne 0 ]; then
        echo "FAIL: ${so#$tmp/native/} has a LOAD segment aligned to $a, not 16 KB"; fail=1
      fi
    done <<< "$aligns"
  done < <(find "$tmp/native/lib" -name '*.so' | sort)
  while IFS= read -r d; do abis+=("$(basename "$d")"); done < <(find "$tmp/native/lib" -mindepth 1 -maxdepth 1 -type d | sort)
fi

# Size: a single-ABI APK (what a phone installs) must stay under 60 MB. The universal APK carries every ABI and is
# not held to it.
size=$(stat -c %s "$apk")
if [ ${#abis[@]} -le 1 ] && [[ "$(basename "$apk")" != *universal* ]]; then
  if [ "$size" -ge 60000000 ]; then echo "FAIL: APK is $size bytes, over the 60 MB per-ABI limit"; fail=1; fi
fi

if [ $fail -ne 0 ]; then exit 1; fi
echo OK
