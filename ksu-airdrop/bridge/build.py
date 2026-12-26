#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-or-later
"""Compile XosBridge.java into a standalone DEX loadable by /system/bin/app_process."""
from __future__ import annotations

import argparse
import os
import re
import shutil
import subprocess
import sys
import tempfile
from pathlib import Path

HERE = Path(__file__).resolve().parent
REPO_ROOT = HERE.parent.parent
SRC_FILE = HERE / "src" / "com" / "hyperchanger" / "airdrop" / "XosBridge.java"


def find_sdk_dir() -> Path:
    for env in ("ANDROID_HOME", "ANDROID_SDK_ROOT"):
        val = os.environ.get(env)
        if val and Path(val).is_dir():
            return Path(val)
    local_props = REPO_ROOT / "local.properties"
    if local_props.is_file():
        for line in local_props.read_text(encoding="utf-8", errors="ignore").splitlines():
            if line.startswith("sdk.dir="):
                raw = line.split("=", 1)[1].strip()
                raw = raw.replace("\\:", ":").replace("\\\\", "\\")
                cand = Path(raw)
                if cand.is_dir():
                    return cand
    raise FileNotFoundError("Could not locate Android SDK (set ANDROID_HOME or local.properties)")


def version_key(path: Path) -> tuple[int, ...]:
    nums = re.findall(r"\d+", path.name)
    return tuple(int(n) for n in nums) if nums else (0,)


def find_android_jar(sdk: Path) -> Path:
    platforms = sorted(
        (p for p in (sdk / "platforms").glob("android-*") if (p / "android.jar").is_file()),
        key=version_key,
        reverse=True,
    )
    if not platforms:
        raise FileNotFoundError(f"No android.jar found under {sdk / 'platforms'}")
    return platforms[0] / "android.jar"


def find_d8(sdk: Path) -> Path:
    bt_dirs = sorted(
        (p for p in (sdk / "build-tools").iterdir() if p.is_dir()),
        key=version_key,
        reverse=True,
    )
    names = ("d8.bat", "d8") if os.name == "nt" else ("d8",)
    for bt in bt_dirs:
        for name in names:
            cand = bt / name
            if cand.is_file():
                return cand
    raise FileNotFoundError(f"No d8 found under {sdk / 'build-tools'}")


def find_dexdump(sdk: Path) -> Path | None:
    bt_dirs = sorted(
        (p for p in (sdk / "build-tools").iterdir() if p.is_dir()),
        key=version_key,
        reverse=True,
    )
    names = ("dexdump.exe", "dexdump") if os.name == "nt" else ("dexdump",)
    for bt in bt_dirs:
        for name in names:
            cand = bt / name
            if cand.is_file():
                return cand
    return None


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument(
        "--out",
        type=Path,
        default=REPO_ROOT / ".build-tmp" / "airdrop-ksu-build" / "xos-bridge.dex",
    )
    args = parser.parse_args()

    sdk = find_sdk_dir()
    android_jar = find_android_jar(sdk)
    d8 = find_d8(sdk)
    javac = shutil.which("javac")
    if not javac:
        raise FileNotFoundError("javac not found on PATH")

    work_root = REPO_ROOT / ".build-tmp" / "airdrop-ksu-build" / "_bridge_work"
    if work_root.exists():
        shutil.rmtree(work_root)
    classes_dir = work_root / "classes"
    dex_dir = work_root / "dex"
    classes_dir.mkdir(parents=True, exist_ok=True)
    dex_dir.mkdir(parents=True, exist_ok=True)

    print(f"[XosBridge] SDK={sdk}")
    print(f"[XosBridge] android.jar={android_jar}")
    print(f"[XosBridge] d8={d8}")

    subprocess.run(
        [
            javac,
            "--release",
            "17",
            "-encoding",
            "UTF-8",
            "-cp",
            str(android_jar),
            "-d",
            str(classes_dir),
            str(SRC_FILE),
        ],
        check=True,
    )

    class_files = sorted(str(p) for p in classes_dir.rglob("*.class"))
    if not class_files:
        raise RuntimeError("javac produced no .class files")

    subprocess.run(
        [str(d8), "--min-api", "35", "--lib", str(android_jar), "--output", str(dex_dir), *class_files],
        check=True,
    )

    built_dex = dex_dir / "classes.dex"
    if not built_dex.is_file():
        raise RuntimeError("d8 produced no classes.dex")

    args.out.parent.mkdir(parents=True, exist_ok=True)
    shutil.copy2(built_dex, args.out)
    shutil.rmtree(work_root, ignore_errors=True)

    dexdump = find_dexdump(sdk)
    if dexdump is not None:
        out = subprocess.check_output([str(dexdump), "-d", str(args.out)], text=True, errors="replace")
        for needle in (
            "Lcom/hyperchanger/airdrop/XosBridge;",
            "onTransact",
            "main",
            "com.domestic.xoscomm.IDomesticXOsComm",
        ):
            if needle not in out:
                raise RuntimeError(f"dexdump verification missing {needle!r}")
        print(f"[XosBridge] dexdump verification passed ({dexdump.name})")

    print(f"[XosBridge] Wrote {args.out} ({args.out.stat().st_size} bytes)")
    return 0


if __name__ == "__main__":
    sys.exit(main())
