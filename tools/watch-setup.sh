#!/usr/bin/env bash
# Install Tether on the watch and apply the always-connected hardening (PLAN.md §1.4).
# Idempotent: safe to re-run after every install.
#   tools/watch-setup.sh            build + install + harden + launch
#   tools/watch-setup.sh --no-build use the existing debug APK
source "$(dirname "$0")/_adb.sh"
require_device

APK="$ROOT/wearApp/build/outputs/apk/debug/wearApp-debug.apk"
if [[ "${1:-}" != "--no-build" ]]; then
  (cd "$ROOT" && ./gradlew -q :wearApp:assembleDebug)
fi
[[ -f "$APK" ]] || { echo "APK missing: $APK" >&2; exit 1; }

echo "== install"
adb install -r -g "$APK"   # -g grants all runtime permissions declared in the manifest

SDK="$(adb shell getprop ro.build.version.sdk | tr -d '\r')"

echo "== runtime permissions (explicit, in case -g was ignored)"
perms=()
if (( SDK >= 31 )); then perms+=(android.permission.BLUETOOTH_CONNECT android.permission.BLUETOOTH_ADVERTISE); fi
if (( SDK >= 33 )); then perms+=(android.permission.POST_NOTIFICATIONS); fi
for p in "${perms[@]}"; do adb shell pm grant "$PKG" "$p" 2>/dev/null || echo "  (could not grant $p)"; done

echo "== battery / background exemptions"
adb shell dumpsys deviceidle whitelist +"$PKG" >/dev/null
adb shell cmd appops set "$PKG" RUN_ANY_IN_BACKGROUND allow
adb shell cmd appops set "$PKG" RUN_IN_BACKGROUND allow
adb shell am set-standby-bucket "$PKG" active
adb shell cmd appops set "$PKG" USE_FULL_SCREEN_INTENT allow 2>/dev/null || echo "  (USE_FULL_SCREEN_INTENT appop not supported on this build)"
# Some builds hibernate unused apps and revoke permissions; opt out.
adb shell cmd appops set "$PKG" AUTO_REVOKE_PERMISSIONS_IF_UNUSED ignore 2>/dev/null || true

echo "== launch"
adb shell am start -n "$PKG/.spike.SpikeActivity" >/dev/null

echo "== verify"
echo -n "deviceidle whitelist: "; adb shell dumpsys deviceidle whitelist | tr -d '\r' | grep -q "$PKG" && echo yes || echo NO
echo -n "standby bucket:       "; adb shell am get-standby-bucket "$PKG" | tr -d '\r'
echo "appops:"; adb shell cmd appops get "$PKG" | tr -d '\r' | grep -E 'RUN_ANY_IN_BACKGROUND|RUN_IN_BACKGROUND|USE_FULL_SCREEN_INTENT|AUTO_REVOKE' | sed 's/^/  /'
echo -n "service running:      "; sleep 2; adb shell dumpsys activity services "$PKG" | tr -d '\r' | grep -q SpikeService && echo yes || echo NO

echo
echo "Logs:  $ADB_BIN logcat -s TetherSpike"
