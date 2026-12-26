#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-2.0-only
"""Package the HyperChanger AirDrop Companion KernelSU module.

Modes:
  1. Default / full flashable ZIP:
       python ksu-airdrop/package.py --payload-dir <dir> [--out <zip>]
     Requires all 5 Linux/Rust payload binaries:
       - qca_cld3_peach_v2.ko
       - wonder.ko
       - hc_wonder_bridge.ko
       - hc_mhi_fw.ko
       - owly-xosd
     Refuses to emit a production flashable ZIP if any required binary is missing.

  2. Userspace staging archive (explicitly non-flashable, for CI handoff / local verification):
       python ksu-airdrop/package.py --userspace-staging <zip>
"""
from __future__ import annotations

import argparse
import hashlib
import subprocess
import sys
import zipfile
from pathlib import Path

HERE = Path(__file__).resolve().parent
REPO_ROOT = HERE.parent
MODULE_DIR = HERE / "module"
RUNTIME_DIR = HERE / "runtime"
BUILD_TMP = REPO_ROOT / ".build-tmp" / "airdrop-ksu-build"

REQUIRED_KERNEL_AND_RUST_BINARIES = (
    "qca_cld3_peach_v2.ko",
    "wonder.ko",
    "hc_wonder_bridge.ko",
    "hc_mhi_fw.ko",
    "owly-xosd",
)

MODULE_FILES = (
    "module.prop",
    "skip_mount",
    "sepolicy.rule",
    "common.sh",
    "customize.sh",
    "service.sh",
    "action.sh",
    "uninstall.sh",
)

RUNTIME_FILES = (
    "radio.sh",
    "bridge-supervisor.sh",
)

LF_CHECK_EXTENSIONS = {".sh", ".prop", ".rule"}


def sha256_bytes(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def ensure_lf(path: Path) -> None:
    raw = path.read_bytes()
    if b"\r" in raw:
        raise ValueError(f"CRLF detected in {path}; KernelSU shell/metadata files must use LF only")


def build_userspace_artifacts() -> tuple[Path, Path]:
    BUILD_TMP.mkdir(parents=True, exist_ok=True)
    dex_out = BUILD_TMP / "xos-bridge.dex"
    bin_out = BUILD_TMP / "wonder-init"
    subprocess.run([sys.executable, str(HERE / "bridge" / "build.py"), "--out", str(dex_out)], check=True)
    subprocess.run([sys.executable, str(HERE / "native" / "wonder-init" / "build.py"), "--out", str(bin_out)], check=True)
    return dex_out, bin_out


def write_zip_entry(zf: zipfile.ZipFile, arcname: str, data: bytes, mode: int = 0o644) -> None:
    info = zipfile.ZipInfo(arcname)
    info.compress_type = zipfile.ZIP_DEFLATED
    info.external_attr = ((0o100000 | mode) << 16)
    zf.writestr(info, data)


def read_version() -> str:
    for line in (MODULE_DIR / "module.prop").read_text(encoding="utf-8").splitlines():
        if line.startswith("version="):
            return line.split("=", 1)[1].strip()
    return "v1.0.0"


def check_all_lf() -> None:
    for name in MODULE_FILES:
        p = MODULE_DIR / name
        if p.suffix in LF_CHECK_EXTENSIONS or name in ("skip_mount", "module.prop", "sepolicy.rule"):
            ensure_lf(p)
    for name in RUNTIME_FILES:
        ensure_lf(RUNTIME_DIR / name)


def build_staging_zip(out_zip: Path, dex_path: Path, wonder_init_path: Path) -> None:
    out_zip.parent.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(out_zip, "w", compression=zipfile.ZIP_DEFLATED) as zf:
        for name in MODULE_FILES:
            p = MODULE_DIR / name
            mode = 0o755 if name.endswith(".sh") and name != "common.sh" else 0o644
            write_zip_entry(zf, f"module/{name}", p.read_bytes(), mode)
        for name in RUNTIME_FILES:
            p = RUNTIME_DIR / name
            write_zip_entry(zf, f"payload/{name}", p.read_bytes(), 0o755)
        write_zip_entry(zf, "payload/xos-bridge.dex", dex_path.read_bytes(), 0o644)
        write_zip_entry(zf, "payload/wonder-init", wonder_init_path.read_bytes(), 0o755)
        notice = (
            "NON-FLASHABLE USERSPACE STAGING ARCHIVE\n"
            "Missing required Linux/Rust payload binaries:\n"
            + "\n".join(f"  - {b}" for b in REQUIRED_KERNEL_AND_RUST_BINARIES)
            + "\nBuild them via .github/workflows/airdrop-ksu.yml and repack with --payload-dir.\n"
        )
        write_zip_entry(zf, "STAGING_ONLY_NOT_FLASHABLE.txt", notice.encode("utf-8"), 0o644)
    print(f"[package] Wrote non-flashable staging archive: {out_zip} ({out_zip.stat().st_size} bytes)")


def build_full_ksu_zip(out_zip: Path, payload_dir: Path, dex_path: Path, wonder_init_path: Path) -> None:
    missing = [name for name in REQUIRED_KERNEL_AND_RUST_BINARIES if not (payload_dir / name).is_file()]
    if missing:
        raise FileNotFoundError(
            "Refusing to build production flashable KernelSU ZIP; missing required payload binaries in "
            f"{payload_dir}: {', '.join(missing)}"
        )

    out_zip.parent.mkdir(parents=True, exist_ok=True)
    checksums: list[str] = []
    with zipfile.ZipFile(out_zip, "w", compression=zipfile.ZIP_DEFLATED) as zf:
        for name in MODULE_FILES:
            p = MODULE_DIR / name
            mode = 0o755 if name.endswith(".sh") and name != "common.sh" else 0o644
            write_zip_entry(zf, name, p.read_bytes(), mode)

        for name in RUNTIME_FILES:
            data = (RUNTIME_DIR / name).read_bytes()
            write_zip_entry(zf, f"payload/{name}", data, 0o755)
            checksums.append(f"{sha256_bytes(data)}  {name}")

        dex_data = dex_path.read_bytes()
        write_zip_entry(zf, "payload/xos-bridge.dex", dex_data, 0o644)
        checksums.append(f"{sha256_bytes(dex_data)}  xos-bridge.dex")

        wi_data = wonder_init_path.read_bytes()
        write_zip_entry(zf, "payload/wonder-init", wi_data, 0o755)
        checksums.append(f"{sha256_bytes(wi_data)}  wonder-init")

        for name in REQUIRED_KERNEL_AND_RUST_BINARIES:
            data = (payload_dir / name).read_bytes()
            mode = 0o755 if name == "owly-xosd" else 0o644
            write_zip_entry(zf, f"payload/{name}", data, mode)
            checksums.append(f"{sha256_bytes(data)}  {name}")

        sha_manifest = ("\n".join(checksums) + "\n").encode("utf-8")
        write_zip_entry(zf, "payload/installation.sha256", sha_manifest, 0o644)

    print(f"[package] Wrote flashable KernelSU module: {out_zip} ({out_zip.stat().st_size} bytes)")


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--payload-dir", type=Path, help="Directory holding the 5 compiled .ko / owly-xosd binaries")
    parser.add_argument("--out", type=Path, help="Output flashable ZIP path")
    parser.add_argument("--userspace-staging", type=Path, help="Emit a non-flashable userspace staging ZIP")
    args = parser.parse_args()

    check_all_lf()
    dex_path, wonder_init_path = build_userspace_artifacts()

    if args.userspace_staging:
        build_staging_zip(args.userspace_staging, dex_path, wonder_init_path)
        return 0

    if not args.payload_dir:
        print(
            "ERROR: --payload-dir is required to build a flashable KernelSU ZIP "
            f"(must contain: {', '.join(REQUIRED_KERNEL_AND_RUST_BINARIES)}).\n"
            "Use --userspace-staging <zip> to build a non-flashable userspace staging archive.",
            file=sys.stderr,
        )
        return 2

    version = read_version()
    out_zip = args.out or (REPO_ROOT / "outputs" / f"HyperChanger-AirDrop-KSU-{version}.zip")
    build_full_ksu_zip(out_zip, args.payload_dir, dex_path, wonder_init_path)
    return 0


if __name__ == "__main__":
    sys.exit(main())
