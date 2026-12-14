#!/usr/bin/env bash
# Checks an APK against the Private Nav allowlist: permissions (all uses-permission forms), features,
# manifest flags, exported components, and no tracker, Play Services or Mapbox code in its dex files.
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

if [ $fail -ne 0 ]; then exit 1; fi
echo OK
