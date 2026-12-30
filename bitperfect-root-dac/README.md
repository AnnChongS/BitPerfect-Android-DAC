# BitPerfect Root DAC (`v1.2.1`)

Exclusive **Root + LSPosed** UAC 1.0/2.0 USB DAC driver for **Android 14–17** (`arm64-v8a`, 16 KB page-aligned) — true 1:1 Bit-Perfect `44.1 – 384 kHz` (`16/24/32-bit`), `40 ms` Root Loopback, Screen-OFF `evdev` hardware volume keys, and automatic Xiaomi XRING O1 direct-USB ADSP bypass.

See the [root README](../README.md) for full features, compatibility matrix, quick start, and FAQ.

## Build from Source

Requires JDK 17+, Android SDK 36, NDK `27.0.12077973`, CMake `3.22.1` (`libusb v1.0.27` is fetched automatically).

```bash
./gradlew assembleRelease
```

Optional: add a git-ignored `keystore.properties` (`storeFile`, `storePassword`, `keyAlias`, `keyPassword`) for custom release signing; otherwise Gradle falls back to debug signing.

## License

[MIT License](../LICENSE) · `libusb v1.0.27` (LGPL-2.1).
