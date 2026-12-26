# owly-xosd Android Cross-Build

Builds the MIT-licensed [t4t5/owly](https://github.com/t4t5/owly) AWDL userspace daemon for `aarch64-linux-android` (API 35+) using Rust and Android NDK r30.

The compiled binary is staged as `owly-xosd` for `ksu-airdrop/package.py --payload-dir`.

> Note: upstream `owlyd` targets Linux D-Bus/nl80211 (`--interface` adaptation for Android `xos0` TUN/netlink bridging must be validated on device before production use).
