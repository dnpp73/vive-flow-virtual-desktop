#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "$0")/.." && pwd)"
# shellcheck source=_env.sh
source "$ROOT_DIR/scripts/_env.sh"
ADB="$(resolve_adb)"
LOCAL_PORT="${LOCAL_PORT:-17455}"

resolve_sill_bin() {
  if [[ -n "${SILL_BIN:-}" && -x "${SILL_BIN}" ]]; then
    printf '%s\n' "${SILL_BIN}"
    return 0
  fi
  if [[ "$AUTO_BUILD_SILL" -eq 1 ]]; then
    "$ROOT_DIR/scripts/build-sill.sh" >&2
  fi
  local candidates=(
    "$ROOT_DIR/bin/SillHost"
    "$ROOT_DIR/third_party/sill/.build/release/SillHost"
  )
  local c
  for c in "${candidates[@]}"; do
    if [[ -x "$c" ]]; then
      printf '%s\n' "$c"
      return 0
    fi
  done
  return 1
}

usage() {
  cat >&2 <<EOF
Usage: $0 [options] [-- extra SillHost flags]

Options:
  --profile <name>   Display profile tuned for VIVE Flow (~16 PPD, <=4096x2304):
                       reading   -> 1280x720@2:60  (2560x1440, largest crisp text)
                       balanced  -> 1440x900@2:60  (2880x1800, recommended default)
                       wide      -> 1600x900@2:60  (3200x1800, multi-pane)
                       ultrawide -> 1920x800@2:60  (3840x1600, curved dual-window)
                       native    -> stream Mac physical screen directly
  --no-audio         Disable Mac AAC-ELD audio streaming (enabled by default)
  --serial <id>      Target a specific VIVE Flow ADB serial
  --auto-launch      Automatically launch ViveFlowDesktop on USB connection
  --no-build         Skip checking/building third_party/sill via scripts/build-sill.sh
  --synthetic        Stream SillHost synthetic 60fps test pattern & tone
  -h, --help         Show this help
EOF
}

PROFILE="balanced"
ENABLE_AUDIO=1
ADB_SERIAL="${ANDROID_SERIAL:-}"
AUTO_LAUNCH=0
AUTO_BUILD_SILL=1
EXTRA_ARGS=()

while [[ $# -gt 0 ]]; do
  case "$1" in
    --profile)
      PROFILE="${2:-}"
      shift 2
      ;;
    --profile=*)
      PROFILE="${1#*=}"
      shift
      ;;
    --no-audio)
      ENABLE_AUDIO=0
      shift
      ;;
    --audio)
      ENABLE_AUDIO=1
      shift
      ;;
    --serial)
      ADB_SERIAL="${2:-}"
      shift 2
      ;;
    --auto-launch)
      AUTO_LAUNCH=1
      shift
      ;;
    --no-build)
      AUTO_BUILD_SILL=0
      shift
      ;;
    --synthetic)
      EXTRA_ARGS+=("--synthetic")
      shift
      ;;
    -h | --help)
      usage
      exit 0
      ;;
    --)
      shift
      EXTRA_ARGS+=("$@")
      break
      ;;
    *)
      EXTRA_ARGS+=("$1")
      shift
      ;;
  esac
done

SILL_PATH="$(resolve_sill_bin || true)"
if [[ -z "$SILL_PATH" ]]; then
  echo "Error: SillHost binary not found." >&2
  echo "Run ./scripts/build-sill.sh (or make build-sill) or set SILL_BIN=/path/to/SillHost" >&2
  exit 1
fi

HOST_FLAGS=()
HAS_CUSTOM_VD=0
for arg in "${EXTRA_ARGS[@]+"${EXTRA_ARGS[@]}"}"; do
  if [[ "$arg" == --virtual-desktop* ]]; then
    HAS_CUSTOM_VD=1
  fi
done

if [[ "$HAS_CUSTOM_VD" -eq 0 ]]; then
  case "$PROFILE" in
    reading)
      HOST_FLAGS+=("--virtual-desktop=1280x720@2:60")
      ;;
    balanced)
      HOST_FLAGS+=("--virtual-desktop=1440x900@2:60")
      ;;
    wide)
      HOST_FLAGS+=("--virtual-desktop=1600x900@2:60")
      ;;
    ultrawide)
      HOST_FLAGS+=("--virtual-desktop=1920x800@2:60")
      ;;
    native) ;;
    *)
      echo "Unknown --profile '$PROFILE' (expected: reading|balanced|wide|ultrawide|native)" >&2
      exit 2
      ;;
  esac
fi

if [[ "$ENABLE_AUDIO" -eq 1 ]]; then
  HOST_FLAGS+=("--audio")
fi
if [[ "${#EXTRA_ARGS[@]}" -gt 0 ]]; then
  HOST_FLAGS+=("${EXTRA_ARGS[@]}")
fi

adb_cmd() {
  if [[ -n "$ADB_SERIAL" ]]; then
    "$ADB" -s "$ADB_SERIAL" "$@"
  else
    "$ADB" "$@"
  fi
}

echo "Starting SillHost (profile=$PROFILE): $SILL_PATH ${HOST_FLAGS[*]}"
"$SILL_PATH" "${HOST_FLAGS[@]}" &
HOST_PID=$!

cleanup() {
  echo "Stopping SillHost (PID=$HOST_PID) and cleaning up adb reverse..."
  kill "$HOST_PID" 2>/dev/null || true
  wait "$HOST_PID" 2>/dev/null || true
  adb_cmd reverse --remove "tcp:$LOCAL_PORT" 2>/dev/null || true
}
trap cleanup EXIT INT TERM

HOST_PORT=""
for _ in $(seq 1 50); do
  if ! kill -0 "$HOST_PID" 2>/dev/null; then
    echo "Error: SillHost exited before opening a listening port." >&2
    exit 1
  fi
  HOST_PORT=$(
    (lsof -nP -iTCP -sTCP:LISTEN -a -p "$HOST_PID" 2>/dev/null || true) |
      awk 'NR==2 {split($9,a,":"); print a[length(a)]}'
  )
  if [[ -n "$HOST_PORT" ]]; then
    break
  fi
  sleep 0.2
done

if [[ -z "$HOST_PORT" ]]; then
  echo "Error: Timed out detecting SillHost TCP port." >&2
  exit 1
fi

echo "SillHost listening on Mac 127.0.0.1:$HOST_PORT"
echo "Watching USB connection for VIVE Flow (auto-restores adb reverse on hotplug)..."

LAST_CONNECTED=0
while kill -0 "$HOST_PID" 2>/dev/null; do
  STATE="$(adb_cmd get-state 2>/dev/null || true)"
  if [[ "$STATE" == "device" ]]; then
    CURRENT_REV="$(adb_cmd reverse --list 2>/dev/null || true)"
    if [[ "$CURRENT_REV" != *"tcp:$LOCAL_PORT tcp:$HOST_PORT"* ]]; then
      if adb_cmd reverse "tcp:$LOCAL_PORT" "tcp:$HOST_PORT" >/dev/null 2>&1; then
        echo "USB tunnel ready: VIVE Flow 127.0.0.1:$LOCAL_PORT -> Mac 127.0.0.1:$HOST_PORT"
        if [[ "$AUTO_LAUNCH" -eq 1 && "$LAST_CONNECTED" -eq 0 ]]; then
          adb_cmd shell am start -n org.dnpp.viveflowdesktop/.MainActivity >/dev/null 2>&1 || true
        fi
        LAST_CONNECTED=1
      fi
    else
      LAST_CONNECTED=1
    fi
  else
    if [[ "$LAST_CONNECTED" -eq 1 ]]; then
      echo "VIVE Flow USB disconnected; standing by for reconnect..."
      LAST_CONNECTED=0
    fi
  fi
  sleep 1
done

wait "$HOST_PID"
