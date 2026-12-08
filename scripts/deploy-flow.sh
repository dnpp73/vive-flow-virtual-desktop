#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "$0")/.." && pwd)"
# shellcheck source=_env.sh
source "$ROOT_DIR/scripts/_env.sh"
JAVA_HOME="$(resolve_java_home)"
export JAVA_HOME
ADB="$(resolve_adb)"

BUILD_VARIANT="Debug"
APK_SUBPATH="debug/app-debug.apk"
TAIL_LOGS=1

while [[ $# -gt 0 ]]; do
  case "$1" in
    --release)
      BUILD_VARIANT="Release"
      APK_SUBPATH="release/app-release.apk"
      shift
      ;;
    --no-tail)
      TAIL_LOGS=0
      shift
      ;;
    *)
      echo "Usage: $0 [--release] [--no-tail]" >&2
      exit 2
      ;;
  esac
done

echo "Building assemble${BUILD_VARIANT} (JAVA_HOME=$JAVA_HOME)..."
(cd "$ROOT_DIR/client" && ./gradlew "assemble${BUILD_VARIANT}")

APK="$ROOT_DIR/client/app/build/outputs/apk/$APK_SUBPATH"
echo "Installing $APK to VIVE Flow..."
"$ADB" install -r "$APK"

echo "Clearing logcat and launching org.dnpp.viveflowdesktop/.MainActivity..."
"$ADB" logcat -c
"$ADB" shell am start -n org.dnpp.viveflowdesktop/.MainActivity

if [[ "$TAIL_LOGS" -eq 1 ]]; then
  echo "Streaming ViveFlowDesktop logs (Ctrl-C to stop)..."
  "$ADB" logcat -s ViveFlowDesktop:I AndroidRuntime:E
fi
