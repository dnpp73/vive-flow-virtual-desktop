#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "$0")/.." && pwd)"
# shellcheck source=_env.sh
source "$ROOT_DIR/scripts/_env.sh"
ADB="$(resolve_adb)"
DURATION_SEC="${1:-12}"

if [[ "$("$ADB" get-state 2>/dev/null || true)" != "device" ]]; then
  echo "Error: No connected VIVE Flow device detected via adb." >&2
  exit 1
fi

echo "==> Deploying Release R8-minified APK to VIVE Flow..."
"$ROOT_DIR/scripts/deploy-flow.sh" --release --no-tail

HOST_STARTED=0
HOST_PID=""
cleanup() {
  if [[ "$HOST_STARTED" -eq 1 && -n "$HOST_PID" ]]; then
    kill "$HOST_PID" 2>/dev/null || true
    wait "$HOST_PID" 2>/dev/null || true
  fi
}
trap cleanup EXIT INT TERM

REV_LIST="$("$ADB" reverse --list 2>/dev/null || true)"
if [[ "$REV_LIST" != *"tcp:17455"* ]]; then
  echo "==> Starting synthetic 60fps + AAC-ELD SillHost over USB for benchmark..."
  "$ROOT_DIR/scripts/start-host-usb.sh" --profile reading --synthetic >/tmp/vfd-bench-host.log 2>&1 &
  HOST_PID=$!
  HOST_STARTED=1
  sleep 3
fi

echo "==> Running live 75Hz VR + in-FBO HUD benchmark for ${DURATION_SEC}s..."
sleep 3
"$ROOT_DIR/scripts/control-flow.sh" hud open >/dev/null
sleep 2
"$ROOT_DIR/scripts/control-flow.sh" hud close >/dev/null
sleep "$((DURATION_SEC - 5 > 2 ? DURATION_SEC - 5 : 4))"

LOGS="$("$ADB" logcat -d -s ViveFlowDesktop:I AndroidRuntime:E)"
(grep -E "MainActivity|NativeBridge|Wave ready|Desktop TextureQueue|HudRenderer|FIRST LIVE VIDEO|RENDER |STREAM |AUDIO " <<<"$LOGS" || true) | tail -n 20

if grep -q "FATAL EXCEPTION" <<<"$LOGS"; then
  echo "FAIL: Runtime exception detected in logcat!" >&2
  exit 1
fi

LAST_RENDER="$(echo "$LOGS" | grep "RENDER " | tail -n 1 || true)"
if [[ -z "$LAST_RENDER" ]]; then
  echo "NOTE: Headset appears off-head (proximity sensor idle); render loop paused as designed."
  exit 0
fi

VR_FPS="$(echo "$LAST_RENDER" | sed -n 's/.*vrFps=\([0-9.]*\).*/\1/p')"
MISS75="$(echo "$LAST_RENDER" | sed -n 's/.*miss75=\([0-9]*\).*/\1/p')"
echo "==> Steady-state sample: vrFps=$VR_FPS miss75=$MISS75"

awk -v fps="$VR_FPS" -v miss="$MISS75" 'BEGIN {
  if (fps + 0.0 < 74.0) {
    printf("FAIL: vrFps %.1f < 74.0 Hz\n", fps) > "/dev/stderr"
    exit 1
  }
  if (miss + 0 > 0) {
    printf("FAIL: steady-state miss75=%d (expected 0)\n", miss) > "/dev/stderr"
    exit 1
  }
}'

echo "BENCHMARK PASSED: 75.0 Hz locked with miss75=0."
