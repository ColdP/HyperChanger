#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-2.0-only
"""Verify user-supplied Samsung Galaxy S26 Ultra (SM-S948B) peach WLAN firmware SHA-256."""
from __future__ import annotations

import argparse
import hashlib
import sys
from pathlib import Path

EXPECTED_SHA256 = "71fc5c2eb2df048b6c4b494564cfbef730db879a3d8b4426c31ad23b5d448860"
EXPECTED_SIZE = 7364672


def sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("firmware", type=Path, help="Path to user-supplied s26u-amss20.bin")
    args = parser.parse_args()

    if not args.firmware.is_file():
        print(f"ERROR: file not found: {args.firmware}", file=sys.stderr)
        return 1
    size = args.firmware.stat().st_size
    digest = sha256_file(args.firmware)
    print(f"file:   {args.firmware}")
    print(f"size:   {size} (expected {EXPECTED_SIZE})")
    print(f"sha256: {digest}")
    if size != EXPECTED_SIZE or digest != EXPECTED_SHA256:
        print(f"ERROR: mismatch! expected sha256={EXPECTED_SHA256}", file=sys.stderr)
        return 1
    print("OK: firmware matches verified S948BXXS6BZK1 amss20.bin")
    return 0


if __name__ == "__main__":
    sys.exit(main())
