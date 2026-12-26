#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-2.0-only
"""Compile wonder_init.c into a standalone AArch64 PIE binary using Android NDK r30."""
from __future__ import annotations

import argparse
import os
import struct
import subprocess
import sys
from pathlib import Path

HERE = Path(__file__).resolve().parent
REPO_ROOT = HERE.parent.parent.parent
SRC_FILE = HERE / "wonder_init.c"


def find_ndk() -> Path:
    candidates = [
        os.environ.get("ANDROID_NDK_HOME"),
        os.environ.get("ANDROID_NDK_ROOT"),
        os.environ.get("NDK_HOME"),
        str(REPO_ROOT / ".build-tmp" / "android-ndk-r30"),
    ]
    for c in candidates:
        if c and Path(c).is_dir() and (Path(c) / "toolchains" / "llvm" / "prebuilt").is_dir():
            return Path(c)
    raise FileNotFoundError("Android NDK not found (checked ANDROID_NDK_HOME and .build-tmp/android-ndk-r30)")


def find_clang_and_strip(ndk: Path) -> tuple[Path, Path]:
    prebuilt = ndk / "toolchains" / "llvm" / "prebuilt"
    host_dirs = [p for p in prebuilt.iterdir() if p.is_dir()]
    if not host_dirs:
        raise FileNotFoundError(f"No LLVM prebuilt host dir under {prebuilt}")
    bin_dir = host_dirs[0] / "bin"
    clang_names = ("aarch64-linux-android35-clang.cmd", "aarch64-linux-android35-clang") if os.name == "nt" else ("aarch64-linux-android35-clang",)
    strip_names = ("llvm-strip.exe", "llvm-strip") if os.name == "nt" else ("llvm-strip",)
    clang = next((bin_dir / n for n in clang_names if (bin_dir / n).is_file()), None)
    strip = next((bin_dir / n for n in strip_names if (bin_dir / n).is_file()), None)
    if clang is None or strip is None:
        raise FileNotFoundError(f"Missing clang/llvm-strip in {bin_dir}")
    return clang, strip


def verify_elf64_aarch64(path: Path) -> None:
    header = path.read_bytes()[:20]
    if len(header) < 20 or header[:4] != b"\x7fELF":
        raise RuntimeError(f"{path} is not a valid ELF file")
    ei_class, ei_data = header[4], header[5]
    e_machine = struct.unpack_from("<H", header, 18)[0]
    if ei_class != 2 or ei_data != 1 or e_machine != 183:
        raise RuntimeError(f"{path} is not ELF64 little-endian AArch64 (class={ei_class}, data={ei_data}, machine={e_machine})")


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument(
        "--out",
        type=Path,
        default=REPO_ROOT / ".build-tmp" / "airdrop-ksu-build" / "wonder-init",
    )
    args = parser.parse_args()

    ndk = find_ndk()
    clang, strip = find_clang_and_strip(ndk)
    args.out.parent.mkdir(parents=True, exist_ok=True)

    print(f"[wonder-init] NDK={ndk}")
    print(f"[wonder-init] clang={clang}")
    subprocess.run(
        [
            str(clang),
            "-std=c11",
            "-O2",
            "-Wall",
            "-Wextra",
            "-Werror",
            "-fPIE",
            "-pie",
            str(SRC_FILE),
            "-o",
            str(args.out),
        ],
        check=True,
    )
    subprocess.run([str(strip), "--strip-unneeded", str(args.out)], check=True)
    verify_elf64_aarch64(args.out)
    print(f"[wonder-init] Verified ELF64 AArch64: {args.out} ({args.out.stat().st_size} bytes)")
    return 0


if __name__ == "__main__":
    sys.exit(main())
