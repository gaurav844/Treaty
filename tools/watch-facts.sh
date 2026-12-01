#!/usr/bin/env bash
# Phase 0 step 1: record the watch's OS / Bluetooth facts into docs/progress/phase0-watch-facts.txt
source "$(dirname "$0")/_adb.sh"
require_device

OUT="$ROOT/docs/progress/phase0-watch-facts.txt"
mkdir -p "$(dirname "$OUT")"

{
  echo "# Watch facts — $(date -Iseconds)"
  for p in ro.product.manufacturer ro.product.model ro.build.version.release ro.build.version.sdk \
           ro.build.display.id ro.build.version.security_patch ro.build.version.oneui ro.cw.build.wear_sdk.version; do
    printf '%-36s %s\n' "$p" "$(adb shell getprop "$p" | tr -d '\r')"
  done
  echo
  echo "## Health Services / companion packages"
  adb shell pm list packages | tr -d '\r' | grep -iE 'healthservices|wearable\.app|samsung\.android\.(app\.)?watchmanager|shealth' || echo "(none matched)"
  echo
  echo "## Time settings"
  echo "auto_time=$(adb shell settings get global auto_time | tr -d '\r')  auto_time_zone=$(adb shell settings get global auto_time_zone | tr -d '\r')  tz=$(adb shell getprop persist.sys.timezone | tr -d '\r')"
  echo
  echo "## Bluetooth (adapter state, LE capabilities, bonded devices)"
  adb shell dumpsys bluetooth_manager | tr -d '\r' | grep -iE 'enabled:|state:|name:|address:|LE|extended|bonded|Bonded devices' | awk 'NR<=80'   # not head: SIGPIPE + pipefail
} | sed -E 's/\b([0-9A-Fa-f]{2}:){4}([0-9A-Fa-f]{2}:[0-9A-Fa-f]{2})\b/XX:XX:XX:XX:\2/g' | tee "$OUT"  # mask MACs (file is committed)

echo
echo "Saved to $OUT"
