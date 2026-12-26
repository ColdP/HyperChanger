# HyperChanger AirDrop Kernel Modules

This directory contains the clean-room auxiliary kernel module sources, symbol CRC extractor, and Linux build scripts required to assemble the companion KernelSU radio backend for `pandora` / SM8850 (`peach_v2`, GKI `6.12.69-android16-6-*-4k`).

## Components

| Path | License | Purpose |
| --- | --- | --- |
| `mhi_fw/hc_mhi_fw.c` | GPL-2.0 | kprobe helper to clear CNSS2 `img_pre_alloc` before runtime loading of a larger `amss20.bin`. |
| `bridge/hc_wonder_bridge.c` | GPL-2.0 | DT-free `qcom,cnss-vendor-wlan-wonder` platform device bridge and `/proc/sys/net/wonder/wonder_enable` sysctl. |
| `crc/extract_symvers.py` | GPL-2.0 | Offline extractor converting stock `.ko` `__versions` CRCs into `Module.symvers`. |
| `wonder/build_wonder.sh` | GPL-2.0 | Out-of-tree Linux build script for `wonder.ko`. |
| `wlan/build_wlan_passthru.sh` | GPL-2.0 | Out-of-tree Linux build script for PASSTHRU/WonderTap `qca_cld3_peach_v2.ko` with CRC verification. |

## Critical ABI Requirements (SM8850 / Android 17 / GKI 6.12.69)

1. **`KBUILD_GENDWARFKSYMS_STABLE=1`**: required so exported symbol CRCs match the stock Android 16/17 GKI kernel.
2. **`CONFIG_NL80211_TESTMODE=y`**: the stock vendor `cfg80211`/`mac80211` ops structs include testmode fields (+0x10 bytes).
3. **`EXTENDED_MODVERSIONS` / `__versions` CRC verification**: verify every shared symbol CRC matches the device's stock `qca_cld3_peach_v2.ko` before loading.
4. **No proprietary binaries**: firmware (`amss20.bin`) and closed vendor blobs are never committed or bundled.

These Linux modules are built in `.github/workflows/airdrop-ksu.yml` (`ubuntu-24.04` with LLVM/Clang), not on Windows.
