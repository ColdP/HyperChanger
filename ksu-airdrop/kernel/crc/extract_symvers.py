#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-2.0-only
"""Extract exact __versions symbol CRCs from an ELF64 kernel module into Module.symvers format."""
from __future__ import annotations

import argparse
import hashlib
import json
import struct
import sys
from pathlib import Path


def parse_elf_sections(data: bytes) -> dict[str, bytes]:
    if len(data) < 64 or data[:6] != b"\x7fELF\x02\x01":
        raise ValueError("Input is not a 64-bit little-endian ELF file")
    e_shoff = struct.unpack_from("<Q", data, 40)[0]
    e_shentsize, e_shnum, e_shstrndx = struct.unpack_from("<HHH", data, 58)
    headers = [
        struct.unpack_from("<IIQQQQIIQQ", data, e_shoff + i * e_shentsize)
        for i in range(e_shnum)
    ]

    def section_bytes(idx: int) -> bytes:
        sh = headers[idx]
        if sh[1] == 8:  # SHT_NOBITS
            return b""
        return data[sh[4] : sh[4] + sh[5]]

    shstr = section_bytes(e_shstrndx)

    def section_name(offset: int) -> str:
        end = shstr.index(0, offset)
        return shstr[offset:end].decode("ascii", errors="replace")

    return {section_name(h[0]): section_bytes(i) for i, h in enumerate(headers)}


def extract_modinfo(modinfo: bytes) -> dict[str, str]:
    info: dict[str, str] = {}
    for entry in modinfo.split(b"\0"):
        if b"=" in entry:
            key, val = entry.split(b"=", 1)
            k = key.decode("ascii", errors="replace")
            if k in ("name", "vermagic", "depends"):
                info[k] = val.decode("ascii", errors="replace")
    return info


def extract_versions(versions_sec: bytes) -> list[tuple[str, int]]:
    if not versions_sec:
        return []
    if len(versions_sec) % 64 != 0:
        raise ValueError(f"Unexpected __versions section size: {len(versions_sec)}")
    symbols: list[tuple[str, int]] = []
    for crc, raw_name in struct.iter_unpack("<Q56s", versions_sec):
        name = raw_name.split(b"\0", 1)[0].decode("ascii", errors="replace")
        if name:
            symbols.append((name, crc & 0xFFFFFFFF))
    return symbols


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("ko_path", type=Path, help="Path to stock .ko ELF64 module")
    parser.add_argument("--out", type=Path, required=True, help="Output Module.symvers path")
    parser.add_argument("--json", type=Path, help="Optional JSON metadata output path")
    parser.add_argument("--module-label", default="vmlinux", help="Column 3 label in Module.symvers")
    args = parser.parse_args()

    raw = args.ko_path.read_bytes()
    sections = parse_elf_sections(raw)
    modinfo = extract_modinfo(sections.get(".modinfo", b""))
    versions = extract_versions(sections.get("__versions", b""))
    if not versions:
        raise RuntimeError(f"No __versions entries found in {args.ko_path}")

    args.out.parent.mkdir(parents=True, exist_ok=True)
    lines = [
        f"0x{crc:08x}\t{name}\t{args.module_label}\tEXPORT_SYMBOL\n"
        for name, crc in sorted(versions, key=lambda item: item[0])
    ]
    args.out.write_text("".join(lines), encoding="utf-8", newline="\n")

    if args.json:
        args.json.parent.mkdir(parents=True, exist_ok=True)
        payload = {
            "source": str(args.ko_path.name),
            "size": len(raw),
            "sha256": hashlib.sha256(raw).hexdigest(),
            "modinfo": modinfo,
            "symbol_count": len(versions),
            "symbols": {name: f"0x{crc:08x}" for name, crc in versions},
        }
        args.json.write_text(json.dumps(payload, indent=2) + "\n", encoding="utf-8", newline="\n")

    print(
        f"[extract_symvers] {args.ko_path.name}: extracted {len(versions)} versioned symbols "
        f"(vermagic={modinfo.get('vermagic', 'unknown')}) -> {args.out}"
    )
    return 0


if __name__ == "__main__":
    sys.exit(main())
