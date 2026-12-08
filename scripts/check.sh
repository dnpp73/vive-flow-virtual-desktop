#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "$0")/.." && pwd)"
# shellcheck source=_env.sh
source "$ROOT_DIR/scripts/_env.sh"
JAVA_HOME="$(resolve_java_home)"
export JAVA_HOME
CLANG_TIDY_BIN="$(resolve_clang_tidy || true)"
HOST_TEST_DIR="${HOST_TEST_DIR:-/tmp/vfd-host-tests-check}"

echo "==> [1/7] Shell format & static analysis (shfmt + shellcheck)..."
shfmt -d -i 2 -ci "$ROOT_DIR"/scripts/*.sh
shellcheck -x -P "$ROOT_DIR/scripts" "$ROOT_DIR"/scripts/*.sh

echo "==> [2/7] C++ format check (clang-format --dry-run --Werror)..."
find "$ROOT_DIR/client/app/src/main/jni" \( -name '*.cpp' -o -name '*.h' \) -print0 |
  xargs -0 clang-format --dry-run --Werror

echo "==> [3/7] C++ host unit tests with ASan + UBSan (cmake + ctest)..."
cmake -S "$ROOT_DIR/client/app/src/main/jni/tests" -B "$HOST_TEST_DIR" -DENABLE_SANITIZERS=ON >/dev/null
cmake --build "$HOST_TEST_DIR" >/dev/null
ctest --test-dir "$HOST_TEST_DIR" --output-on-failure

if [[ -n "$CLANG_TIDY_BIN" && -x "$CLANG_TIDY_BIN" ]]; then
  echo "==> [4/7] C++ static analysis (clang-tidy)..."
  SDK_PATH="$(xcrun --show-sdk-path)"
  "$CLANG_TIDY_BIN" \
    --config-file="$ROOT_DIR/.clang-tidy" \
    -p "$HOST_TEST_DIR" \
    --extra-arg="-isysroot$SDK_PATH" \
    "$ROOT_DIR/client/app/src/main/jni/core/frame_pacer.cpp" \
    "$ROOT_DIR/client/app/src/main/jni/input/desktop_workspace.cpp" \
    "$ROOT_DIR/client/app/src/main/jni/input/controller_logic.cpp"
else
  echo "==> [4/7] Skipping clang-tidy (not installed; install llvm or set CLANG_TIDY_BIN)"
fi

echo "==> [5/7] Kotlin formatting check (ktlintCheck)..."
(cd "$ROOT_DIR/client" && ./gradlew ktlintCheck)

echo "==> [6/7] Kotlin pure JVM unit tests & Android Lint (testDebugUnitTest + lintRelease)..."
(cd "$ROOT_DIR/client" && ./gradlew testDebugUnitTest lintRelease)

echo "==> [7/7] Production Debug & R8-minified Release APK builds..."
(cd "$ROOT_DIR/client" && ./gradlew assembleDebug assembleRelease)

echo "ALL QUALITY GATES PASSED."
