#!/usr/bin/env bash
# Phase 0 done check #4: time from "iPhone back in range" to "link up" on the watch.
#
#   tools/watch-time-sync.sh          # first, so watch and host clocks agree
#   tools/watch-reconnect-timer.sh
#
# Walk away with the iPhone. When you're back next to the watch, press Enter.
# The script reports the delay to the next `link up` and to `subscribed to ANCS NotificationSource`.
# Press Enter again for another round; Ctrl-C to quit. The raw log stays in $LOG.
source "$(dirname "$0")/_adb.sh"
require_device

LOG="${LOG:-$ROOT/build/reconnect-$(date +%Y%m%d-%H%M%S).log}"
mkdir -p "$(dirname "$LOG")"
: > "$LOG"

adb logcat -v epoch -T 1 -s TetherSpike:I > "$LOG" &
LOGCAT_PID=$!
tail -n0 -F "$LOG" 2>/dev/null \
  | grep --line-buffered -E 'link (up|lost)|subscribed to ANCS NotificationSource|ANCS ADDED|bond |auth|createBond|bluetooth (on|off)' \
  | while IFS= read -r line; do
      ts="${line%%.*}"; ts="${ts// /}"
      printf '  %s  %s\n' "$(date -d "@$ts" +%T 2>/dev/null || echo '?')" "${line#*TetherSpike: }"
    done &
TAIL_PID=$!
trap 'kill $LOGCAT_PID $TAIL_PID 2>/dev/null; echo; echo "log: $LOG"' EXIT

# first watch-log epoch strictly after $1 whose message matches $2 (empty if none yet)
first_after() { awk -v t="$1" -v re="$2" '$1+0 > t+0 && $0 ~ re { print $1; exit }' "$LOG"; }

echo "Watching (log: $LOG). Press Enter the moment the iPhone is back in range."
while read -r _; do
  mark="$(date +%s.%N)"
  echo "  $(date +%T)  >> back in range (mark)"
  (
    for _ in $(seq 1 240); do   # give up after 2 min
      up="$(first_after "$mark" 'link up')"
      [[ -n "$up" ]] && break
      sleep 0.5
    done
    if [[ -z "$up" ]]; then echo "  !! no 'link up' within 120 s"; exit; fi
    printf '  == link up after %.1f s\n' "$(echo "$up - $mark" | bc)"
    for _ in $(seq 1 60); do
      sub="$(first_after "$up" 'subscribed to ANCS NotificationSource')"
      [[ -n "$sub" ]] && { printf '  == ANCS subscribed after %.1f s (target < 30 s)\n' "$(echo "$sub - $mark" | bc)"; exit; }
      sleep 0.5
    done
    echo "  !! link up but no ANCS subscription within 30 s"
  ) &
done
