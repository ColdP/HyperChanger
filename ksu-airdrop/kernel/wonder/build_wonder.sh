#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-2.0-only
# Build wonder.ko against an android16-6.12 GKI kernel tree on Linux.
set -euo pipefail

: "${KDIR:?Set KDIR to the prepared android16-6.12 kernel output directory}"
: "${WONDER_SRC:?Set WONDER_SRC to the wonder kernel module source directory}"
OUT_DIR="${OUT_DIR:-$(pwd)/out}"
STOCK_SYMVERS="${STOCK_SYMVERS:-}"

mkdir -p "$OUT_DIR"

export ARCH=arm64
export LLVM=1
export LLVM_IAS=1
export KBUILD_GENDWARFKSYMS_STABLE=1

EXTRA_SYMVERS=()
if [ -n "$STOCK_SYMVERS" ] && [ -f "$STOCK_SYMVERS" ]; then
    EXTRA_SYMVERS=("KBUILD_EXTRA_SYMBOLS=$STOCK_SYMVERS")
fi

make -C "$KDIR" M="$WONDER_SRC" \
    CONFIG_NL80211_TESTMODE=y \
    "${EXTRA_SYMVERS[@]}" \
    modules -j"$(nproc)"

cp "$WONDER_SRC/wonder.ko" "$OUT_DIR/wonder.ko"
echo "[build_wonder] Built $OUT_DIR/wonder.ko"
