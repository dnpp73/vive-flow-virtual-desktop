#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "$0")/.." && pwd)"
SILL_DIR="$ROOT_DIR/third_party/sill"
OUT_DIR="$ROOT_DIR/bin"
OUT_BIN="$OUT_DIR/SillHost"
STAMP_FILE="$OUT_DIR/.sill-build-rev"

usage() {
  cat >&2 <<EOF
Usage: $0 [options]

Build the pinned SillHost binary from the third_party/sill git submodule and
install it to bin/SillHost (gitignored).

Options:
  --release      Build release configuration (default)
  --debug        Build debug configuration
  --force        Rebuild even if bin/SillHost already matches the pinned commit
  --clean        Remove third_party/sill/.build and bin/SillHost before building
  --clean-only   Remove build artifacts and exit
  -h, --help     Show this help
EOF
}

CONFIG="release"
FORCE=0
CLEAN=0
CLEAN_ONLY=0

while [[ $# -gt 0 ]]; do
  case "$1" in
    --release)
      CONFIG="release"
      shift
      ;;
    --debug)
      CONFIG="debug"
      shift
      ;;
    --force)
      FORCE=1
      shift
      ;;
    --clean)
      CLEAN=1
      shift
      ;;
    --clean-only)
      CLEAN=1
      CLEAN_ONLY=1
      shift
      ;;
    -h | --help)
      usage
      exit 0
      ;;
    *)
      echo "Unknown option: $1" >&2
      usage
      exit 2
      ;;
  esac
done

if [[ "$CLEAN" -eq 1 ]]; then
  echo "Cleaning Sill build artifacts..."
  rm -rf "$SILL_DIR/.build" "$OUT_BIN" "$STAMP_FILE"
  if [[ "$CLEAN_ONLY" -eq 1 ]]; then
    exit 0
  fi
fi

if [[ ! -f "$SILL_DIR/Package.swift" ]]; then
  echo "Initializing third_party/sill git submodule..."
  git -C "$ROOT_DIR" submodule update --init -- third_party/sill
fi

if ! command -v swift >/dev/null 2>&1; then
  echo "Error: 'swift' toolchain not found. Install Xcode Command Line Tools (xcode-select --install)." >&2
  exit 1
fi

SILL_REV="$(git -C "$SILL_DIR" rev-parse HEAD 2>/dev/null || echo "unknown")"
EXPECTED_STAMP="${SILL_REV}:${CONFIG}"

if [[ "$FORCE" -eq 0 && -x "$OUT_BIN" && -f "$STAMP_FILE" ]]; then
  CURRENT_STAMP="$(cat "$STAMP_FILE" 2>/dev/null || true)"
  if [[ "$CURRENT_STAMP" == "$EXPECTED_STAMP" ]]; then
    echo "SillHost is up to date: $OUT_BIN (${SILL_REV:0:8}, $CONFIG)"
    exit 0
  fi
fi

echo "Building SillHost from third_party/sill (${SILL_REV:0:8}, config=$CONFIG)..."
swift build --package-path "$SILL_DIR" -c "$CONFIG" --product SillHost

BIN_DIR="$(swift build --package-path "$SILL_DIR" -c "$CONFIG" --show-bin-path)"
BUILT_BIN="$BIN_DIR/SillHost"
if [[ ! -x "$BUILT_BIN" ]]; then
  echo "Error: Built SillHost binary not found at $BUILT_BIN" >&2
  exit 1
fi

mkdir -p "$OUT_DIR"
install -m 0755 "$BUILT_BIN" "$OUT_BIN"
printf '%s\n' "$EXPECTED_STAMP" >"$STAMP_FILE"

echo "Installed SillHost -> $OUT_BIN (${SILL_REV:0:8}, $CONFIG)"
