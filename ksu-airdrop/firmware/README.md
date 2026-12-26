# External WLAN Firmware (User-Supplied Only)

Stock Xiaomi `peach` firmware (`amss20.bin`, SHA-256 `8d0ac09be5489393ed23c19ace3ea9e44ceff5e29c4bb75ea3d22acf26d92e8f`) does not expose the PASSTHRU vdev required for AWDL TX/RX.

This repository **never** redistributes proprietary Samsung/Qualcomm firmware. Users who wish to run the companion KernelSU module must obtain Samsung Galaxy S26 Ultra (`SM-S948B`, `S948BXXS6BZK1`) `firmware/peach/amss20.bin` independently:

- Expected size: `7364672` bytes
- Expected SHA-256: `71fc5c2eb2df048b6c4b494564cfbef730db879a3d8b4426c31ad23b5d448860`

Verify locally before pushing to the device:

```sh
python ksu-airdrop/firmware/verify_firmware.py s26u-amss20.bin
adb push s26u-amss20.bin /sdcard/Download/s26u-amss20.bin
```

The firmware is only bind-mounted transiently during an active AirDrop session and is never written to any device partition.
