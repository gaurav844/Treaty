#!/usr/bin/env bash
# Set the watch clock from this computer's (NTP-synced) clock via the time_detector "network" origin.
# The standalone watch has no time source of its own (PLAN.md R5a). Safe to run any time ADB is connected.
source "$(dirname "$0")/_adb.sh"
require_device

if command -v timedatectl >/dev/null && [[ "$(timedatectl show -p NTPSynchronized --value 2>/dev/null)" != "yes" ]]; then
  echo "WARNING: this computer's clock is not NTP-synchronised; the watch will inherit its error." >&2
fi

echo "before: watch=$(adb shell date | tr -d '\r')   host=$(date)"

# Sample the watch's elapsedRealtime (CLOCK_BOOTTIME = /proc/uptime) and bracket it with host epoch reads.
t0=$(date +%s%3N)
uptime_s=$(adb shell cat /proc/uptime | tr -d '\r' | cut -d' ' -f1)
t1=$(date +%s%3N)

elapsed_ms=$(awk -v u="$uptime_s" 'BEGIN { printf "%d", u * 1000 }')
epoch_ms=$(( (t0 + t1) / 2 ))
uncertainty_ms=$(( (t1 - t0) / 2 + 20 )) # half the round trip, plus /proc/uptime's 10 ms resolution

adb shell cmd time_detector suggest_network_time \
  --elapsed_realtime "$elapsed_ms" --unix_epoch_time "$epoch_ms" --uncertainty_millis "$uncertainty_ms"

sleep 1
echo "after:  watch=$(adb shell date | tr -d '\r')   host=$(date)"
w=$(adb shell date +%s | tr -d '\r'); h=$(date +%s)
echo "offset: $(( w - h )) s (watch − host), round trip $(( t1 - t0 )) ms"
