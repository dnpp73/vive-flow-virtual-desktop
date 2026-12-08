#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "$0")/.." && pwd)"
# shellcheck source=_env.sh
source "$ROOT_DIR/scripts/_env.sh"
JAVA_HOME="$(resolve_java_home)"
export JAVA_HOME

echo "==> [1/3] Formatting Shell scripts (shfmt)..."
shfmt -w -i 2 -ci "$ROOT_DIR"/scripts/*.sh

echo "==> [2/3] Formatting C++ sources (clang-format)..."
find "$ROOT_DIR/client/app/src/main/jni" \( -name '*.cpp' -o -name '*.h' \) -print0 |
  xargs -0 clang-format -i

echo "==> [3/3] Formatting Kotlin & Gradle Kotlin DSL (ktlintFormat)..."
(cd "$ROOT_DIR/client" && ./gradlew ktlintFormat)

echo "All files formatted cleanly."
