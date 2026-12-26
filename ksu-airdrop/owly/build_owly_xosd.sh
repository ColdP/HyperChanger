#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-2.0-only
# Cross-compile MIT-licensed t4t5/owly for aarch64-linux-android using Rust + Android NDK r30.
set -euo pipefail

: "${ANDROID_NDK_HOME:?Set ANDROID_NDK_HOME to Android NDK r30}"
OWLY_REPO="${OWLY_REPO:-https://github.com/t4t5/owly.git}"
OWLY_REF="${OWLY_REF:-main}"
WORK_DIR="${WORK_DIR:-$(pwd)/owly-build}"
OUT_DIR="${OUT_DIR:-$(pwd)/out}"
BIN_CRATE="${BIN_CRATE:-owlyd}"

mkdir -p "$WORK_DIR" "$OUT_DIR"

if [ ! -d "$WORK_DIR/src/.git" ]; then
    git clone --depth 1 --branch "$OWLY_REF" "$OWLY_REPO" "$WORK_DIR/src"
fi

HOST_BIN="$(find "$ANDROID_NDK_HOME/toolchains/llvm/prebuilt" -maxdepth 2 -type d -name bin | head -n 1)"
test -d "$HOST_BIN"

export CC_aarch64_linux_android="$HOST_BIN/aarch64-linux-android35-clang"
export CXX_aarch64_linux_android="$HOST_BIN/aarch64-linux-android35-clang++"
export AR_aarch64_linux_android="$HOST_BIN/llvm-ar"
export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$HOST_BIN/aarch64-linux-android35-clang"

rustup target add aarch64-linux-android

cd "$WORK_DIR/src"
cargo build --release --target aarch64-linux-android -p "$BIN_CRATE"

BUILT="target/aarch64-linux-android/release/$BIN_CRATE"
test -f "$BUILT"
"$HOST_BIN/llvm-strip" --strip-unneeded "$BUILT"
cp "$BUILT" "$OUT_DIR/owly-xosd"
echo "[build_owly_xosd] Built $OUT_DIR/owly-xosd"
