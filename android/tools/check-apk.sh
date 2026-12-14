#!/usr/bin/env bash
# Checks an APK's permissions and features against the Private Nav allowlist.
# Usage: tools/check-apk.sh <apk>
set -euo pipefail
apk="${1:?usage: check-apk.sh <apk>}"
sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-/opt/android-sdk}}"
aapt2="$sdk/build-tools/37.0.0/aapt2"
[ -x "$aapt2" ] || { echo "aapt2 not found at $aapt2" >&2; exit 2; }

allowed=(
  android.permission.INTERNET
  android.permission.ACCESS_FINE_LOCATION
  android.permission.ACCESS_COARSE_LOCATION
  android.permission.ACCESS_NETWORK_STATE
  android.permission.FOREGROUND_SERVICE
  android.permission.FOREGROUND_SERVICE_LOCATION
  android.permission.POST_NOTIFICATIONS
  android.permission.WAKE_LOCK
)

[ -f "$apk" ] || { echo "FAIL: no such APK: $apk" >&2; exit 2; }
perms="$("$aapt2" dump permissions "$apk")"
badging="$("$aapt2" dump badging "$apk")"

fail=0
while read -r perm; do
  [ -z "$perm" ] && continue
  ok=0
  for a in "${allowed[@]}"; do [ "$perm" = "$a" ] && ok=1; done
  if [[ "$perm" =~ ^org\.privatenav\.app.*\.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION$ ]]; then ok=1; fi
  if [ $ok -eq 0 ]; then echo "FAIL: permission not allowed: $perm"; fail=1; fi
done < <(printf '%s\n' "$perms" | sed -n "s/^uses-permission: name='\([^']*\)'.*/\1/p")

if printf '%s\n' "$badging" | grep -q "uses-feature: name='android.hardware.vulkan.version'"; then
  echo "FAIL: APK requires Vulkan (use the MapLibre OpenGL build)"; fail=1
fi

if [ $fail -ne 0 ]; then exit 1; fi
echo OK
