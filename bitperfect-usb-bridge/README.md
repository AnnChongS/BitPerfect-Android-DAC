# BitPerfect USB Bridge (`v1.2.0`)

Exclusive **Zero-Root / Shizuku** UAC 1.0/2.0 USB DAC bridge for **Android 14–17** (`arm64-v8a`, 16 KB page-aligned) — clean integer zero-SRC `44.1 / 48.0 kHz` (`24/32-bit`), `60 ms` rhythm-game mode, Android 14+ ADPF background anti-freeze, and Accessibility physical volume keys.

See the [root README](../README.md) for full features, compatibility matrix, quick start, and FAQ.

## Build from Source

Requires JDK 17+, Android SDK 36, NDK `27.0.12077973`, CMake `3.22.1` (`libusb v1.0.27` is fetched automatically).

```bash
./gradlew assembleRelease
```

Optional: add a git-ignored `keystore.properties` (`storeFile`, `storePassword`, `keyAlias`, `keyPassword`) for custom release signing; otherwise Gradle falls back to debug signing.

## License

[MIT License](../LICENSE) · `libusb v1.0.27` (LGPL-2.1).
