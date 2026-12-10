#!/usr/bin/env bash
# Keeps the watch's Bluetooth hands-free link to the iPhone up, so every iPhone call (incoming and outgoing) uses
# Samsung's call screen with audio on the watch. Runs tools/hfp-keeper/HfpKeeper.java on the watch under adb's shell
# user (which may manage Bluetooth profiles; Tether may not). Keeps running after adb disconnects, until the watch
# reboots: re-run `start` after every reboot.
#   tools/watch-calls-helper.sh start | stop | status | connect | log
source "$(dirname "$0")/_adb.sh"
require_device

NAME=tether_hfp
DEX=/data/local/tmp/hfp-keeper.dex
SRC="$ROOT/tools/hfp-keeper/HfpKeeper.java"
OUT="$ROOT/build/hfp-keeper"

phone_address() {
  adb shell run-as "$PKG" cat shared_prefs/tether.xml 2>/dev/null | tr -d '\r' \
    | sed -n 's/.*name="phone_address">\([^<]*\)<.*/\1/p'
}

build() {
  local sdk javac d8 jar
  sdk="$(dirname "$(dirname "$ADB_BIN")")"
  jar="$(ls -d "$sdk"/platforms/android-*/android.jar | sort -V | tail -1)"
  d8="$(ls -d "$sdk"/build-tools/*/d8 | sort -V | tail -1)"
  javac="$(command -v javac || ls -d "$HOME"/.gradle/jdks/*/bin/javac 2>/dev/null | sort -V | tail -1)"
  [[ -x "$javac" && -x "$d8" && -f "$jar" ]] || { echo "need javac, d8 and an Android platform jar" >&2; exit 1; }
  rm -rf "$OUT" && mkdir -p "$OUT/classes"
  "$javac" -nowarn --release 11 -cp "$jar" -d "$OUT/classes" "$SRC" 2>&1 | grep -v '^Note:' || true
  JAVA_HOME="$(dirname "$(dirname "$javac")")" "$d8" --min-api 30 --output "$OUT" "$OUT"/classes/*.class
  adb push "$OUT/classes.dex" "$DEX" >/dev/null
}

run() { adb shell "CLASSPATH=$DEX app_process /system/bin --nice-name=${NAME}_cmd HfpKeeper $1 ${2:-} ${3:-}"; }
pid() { adb shell pidof "$NAME" 2>/dev/null | tr -d '\r' || true; }

ADDR="$(phone_address)"
[[ -n "$ADDR" ]] || { echo "Tether hasn't saved the iPhone's address yet (link the iPhone first)" >&2; exit 1; }

case "${1:-status}" in
  start)
    build
    [[ -n "$(pid)" ]] && adb shell kill "$(pid)"
    adb shell "setsid nohup app_process -Djava.class.path=$DEX /system/bin --nice-name=$NAME HfpKeeper $ADDR keep >/dev/null 2>&1 < /dev/null &"
    sleep 3
    if [[ -n "$(pid)" ]]; then echo "keeper running (pid $(pid)); logs: $0 log"; else echo "keeper failed to start" >&2; exit 1; fi
    ;;
  stop)
    if [[ -n "$(pid)" ]]; then adb shell kill "$(pid)"; echo "keeper stopped"; else echo "keeper not running"; fi
    ;;
  status)
    if [[ -n "$(pid)" ]]; then echo "keeper running (pid $(pid))"; else echo "keeper NOT running"; fi
    [[ -f "$OUT/classes.dex" ]] || build
    run "$ADDR" state | grep -v '^$'
    ;;
  connect)
    [[ -f "$OUT/classes.dex" ]] || build
    run "$ADDR" connect | grep -v '^$'
    ;;
  log)
    adb logcat -d -v time -s TetherHfp:I | tail -30
    ;;
  *) echo "usage: $0 start|stop|status|connect|log" >&2; exit 1 ;;
esac
