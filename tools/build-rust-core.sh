#!/usr/bin/env bash
set -euo pipefail

# Builds rust-core (ap_fastcore) into app/src/main/jniLibs/<abi>/libap_fastcore.so
# Requirements: rustup, cargo-ndk, Android NDK (ANDROID_NDK_HOME set).

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT_DIR="$(cd "$SCRIPT_DIR/.." && pwd)"
RUST_DIR="$ROOT_DIR/rust-core"
OUT_DIR="$ROOT_DIR/app/src/main/jniLibs"

if ! command -v cargo-ndk >/dev/null 2>&1; then
    echo "Missing cargo-ndk. Install with: cargo install cargo-ndk"
    exit 1
fi

if [ -z "${ANDROID_NDK_HOME:-}" ]; then
    echo "ANDROID_NDK_HOME is not set. Point it to your Android NDK folder."
    exit 1
fi

ABIS=("arm64-v8a" "armeabi-v7a")
if [ "${ALL_ABIS:-0}" = "1" ]; then
    ABIS=("arm64-v8a" "armeabi-v7a" "x86" "x86_64")
fi

mkdir -p "$OUT_DIR"
cd "$RUST_DIR"

ARGS=()
for abi in "${ABIS[@]}"; do
    ARGS+=(-t "$abi")
done

echo "Building libap_fastcore.so for: ${ABIS[*]}"
cargo ndk "${ARGS[@]}" -o "$OUT_DIR" build --release

echo "Done! Built libraries:"
find "$OUT_DIR" -name "libap_fastcore.so" -exec ls -lh {} \;
