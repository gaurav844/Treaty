# Sourced by the tools/*.sh scripts. Resolves adb and the target watch.
#   ADB_SERIAL=<ip:port> tools/watch-setup.sh   to pick a device when several are attached.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"

if command -v adb >/dev/null 2>&1; then
  ADB_BIN="$(command -v adb)"   # absolute path: the adb() wrapper below would otherwise call itself
else
  SDK_DIR="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
  if [[ -z "$SDK_DIR" && -f "$ROOT/local.properties" ]]; then
    SDK_DIR="$(grep '^sdk.dir=' "$ROOT/local.properties" | cut -d= -f2-)"
  fi
  ADB_BIN="$SDK_DIR/platform-tools/adb"
  [[ -x "$ADB_BIN" ]] || { echo "adb not found (set ANDROID_HOME or put adb on PATH)" >&2; exit 1; }
fi

adb() { "$ADB_BIN" ${ADB_SERIAL:+-s "$ADB_SERIAL"} "$@"; }

require_device() {
  local n
  n="$("$ADB_BIN" devices | awk 'NR>1 && $2=="device"' | wc -l)"
  if [[ "$n" -eq 0 ]]; then
    echo "No device. On the watch: Settings > Developer options > Wireless debugging, then:" >&2
    echo "  $ADB_BIN pair <ip>:<pair-port>   (once)" >&2
    echo "  $ADB_BIN connect <ip>:<port>" >&2
    exit 1
  fi
  if [[ "$n" -gt 1 && -z "${ADB_SERIAL:-}" ]]; then
    echo "Several devices attached; set ADB_SERIAL=<serial>." >&2
    "$ADB_BIN" devices >&2
    exit 1
  fi
}

PKG=com.example.treaty.wear
