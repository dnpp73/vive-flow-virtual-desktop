#!/usr/bin/env bash
# Shared tool discovery helpers sourced by scripts/*.sh.

resolve_adb() {
  if [[ -n "${ADB:-}" && -x "${ADB}" ]]; then
    printf '%s\n' "${ADB}"
    return 0
  fi
  if command -v adb >/dev/null 2>&1; then
    command -v adb
    return 0
  fi
  local candidates=(
    "${ANDROID_HOME:-}/platform-tools/adb"
    "${ANDROID_SDK_ROOT:-}/platform-tools/adb"
    "$HOME/Library/Android/sdk/platform-tools/adb"
  )
  local c
  for c in "${candidates[@]}"; do
    if [[ -n "$c" && -x "$c" ]]; then
      printf '%s\n' "$c"
      return 0
    fi
  done
  echo "Error: 'adb' not found. Add Android SDK platform-tools to PATH or set ANDROID_HOME / ADB." >&2
  return 1
}

resolve_java_home() {
  if [[ -n "${JAVA_HOME:-}" && -x "${JAVA_HOME}/bin/java" ]]; then
    printf '%s\n' "${JAVA_HOME}"
    return 0
  fi
  local studio_jbr="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
  if [[ -x "${studio_jbr}/bin/java" ]]; then
    printf '%s\n' "${studio_jbr}"
    return 0
  fi
  if [[ -x "/usr/libexec/java_home" ]]; then
    local detected
    detected="$(/usr/libexec/java_home -v 17+ 2>/dev/null || true)"
    if [[ -n "$detected" && -x "${detected}/bin/java" ]]; then
      printf '%s\n' "$detected"
      return 0
    fi
  fi
  echo "Error: JDK 17+ not found. Set JAVA_HOME or install Android Studio / OpenJDK 17+." >&2
  return 1
}

resolve_clang_tidy() {
  if [[ -n "${CLANG_TIDY_BIN:-}" && -x "${CLANG_TIDY_BIN}" ]]; then
    printf '%s\n' "${CLANG_TIDY_BIN}"
    return 0
  fi
  if command -v clang-tidy >/dev/null 2>&1; then
    command -v clang-tidy
    return 0
  fi
  local candidates=(
    "/opt/homebrew/opt/llvm/bin/clang-tidy"
    "/usr/local/opt/llvm/bin/clang-tidy"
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
