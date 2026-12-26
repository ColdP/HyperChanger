#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-2.0-only
# Build PASSTHRU/WonderTap-enabled qca_cld3_peach_v2.ko against an android16-6.12 kernel tree.
# Requires MiCode SM8850 qcacld-3.0 source with CONFIG_DRIVER_PASSTHRU_MODE and CONFIG_WONDER_SUPPORT.
set -euo pipefail

: "${KDIR:?Set KDIR to the prepared android16-6.12 kernel output directory}"
: "${QCACLD_SRC:?Set QCACLD_SRC to the patched qcacld-3.0 source directory}"
OUT_DIR="${OUT_DIR:-$(pwd)/out}"
STOCK_KO="${STOCK_KO:-}"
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

make -C "$KDIR" M="$QCACLD_SRC" \
    WLAN_PROFILE=peach_v2 \
    CONFIG_QCA_CLD_WLAN=m \
    CONFIG_DRIVER_PASSTHRU_MODE=y \
    CONFIG_WONDER_SUPPORT=y \
    CONFIG_NL80211_TESTMODE=y \
    "${EXTRA_SYMVERS[@]}" \
    modules -j"$(nproc)"

BUILT_KO="$(find "$QCACLD_SRC" -name 'qca_cld3_peach_v2.ko' | head -n 1)"
test -f "$BUILT_KO"
cp "$BUILT_KO" "$OUT_DIR/qca_cld3_peach_v2.ko"

if [ -n "$STOCK_KO" ] && [ -f "$STOCK_KO" ]; then
    python3 "$(dirname "$0")/../crc/extract_symvers.py" "$STOCK_KO" --out "$OUT_DIR/stock.symvers"
    python3 "$(dirname "$0")/../crc/extract_symvers.py" "$OUT_DIR/qca_cld3_peach_v2.ko" --out "$OUT_DIR/built.symvers"
    echo "[build_wlan_passthru] Comparing __versions CRCs against $STOCK_KO"
    python3 - "$OUT_DIR/stock.symvers" "$OUT_DIR/built.symvers" <<'PY'
import sys
def load(p):
    out = {}
    with open(p, encoding="utf-8") as f:
        for line in f:
            crc, sym, *_ = line.strip().split("\t")
            out[sym] = crc
    return out
stock, built = load(sys.argv[1]), load(sys.argv[2])
shared = stock.keys() & built.keys()
mismatch = sorted(s for s in shared if stock[s] != built[s])
print(f"shared={len(shared)} mismatches={len(mismatch)}")
if mismatch:
    for s in mismatch[:30]:
        print(f"  MISMATCH {s}: stock={stock[s]} built={built[s]}")
    sys.exit(1)
PY
fi

echo "[build_wlan_passthru] Built $OUT_DIR/qca_cld3_peach_v2.ko"
