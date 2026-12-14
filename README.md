# BitPerfect Android DAC Suite

> Audiophile USB Audio Class 1.0 / 2.0 (UAC1/UAC2) Exclusive DAC Suite for **Android 14 – 17** (`arm64-v8a`, **16 KB page-size aligned**), featuring a custom C++17 `libusb` isochronous engine and dual **`v1.2.0`** **Root + LSPosed (True 24/32-bit 192 kHz + Xiaomi XRING O1 Direct-USB Bypass)** & **Zero-Root / Shizuku (Integer Zero-SRC 44.1 / 48 kHz)** editions.

[English](#english) | [中文说明](#中文说明)

---

## English

### 1. Choose Your Edition (Both `v1.2.0`)

This repository contains **two independent Android apps** sharing the same flagship C++17 `libusb` UAC1/UAC2 hardware engine and unified Obsidian & Glacier Cyan bilingual UI:

| Feature | **BitPerfect Root DAC `v1.2.0`** (`bitperfect-root-dac/`) | **BitPerfect USB Bridge `v1.2.0`** (`bitperfect-usb-bridge/`) |
| :--- | :--- | :--- |
| **Package ID** | `com.bitperfect.rootdac` | `com.bitperfect.usbbridge` |
| **Privileges Needed** | **Root + LSPosed** (includes no-LSPosed Root AudioPolicy Loopback engine) | **Zero Root** (Manual mode) or **Shizuku ADB (`uid=2000`)** |
| **Supported Apps** | **All music, audio & rhythm-game apps** (`Global Auto` or `Single App Lock`) | **All music, audio & rhythm-game apps** (`Global Auto` or `Single App Lock`) |
| **Audio Capture Path** | In-process `AudioTrack` hook (**pre-`AudioFlinger`**) or Root `ROUTE_FLAG_LOOP_BACK` | `MediaProjection` (`AudioPlaybackCapture`, **post-`AudioFlinger`**) |
| **Native Sample Rates** | **True 1:1 Bit-Perfect `44.1 / 48 / 88.2 / 96 / 176.4 / 192 / 384 kHz`** | **`44.1 kHz`** (`44.1/88.2/176.4k`) & **`48.0 kHz`** (`48/96/192k`) integer divisor |
| **Bit Depth** | Auto-Match (`16 / 24 / 32-bit`), `24-bit (S24_3LE)`, `32-bit (S32_LE)` | `24-bit (S24_3LE)` or `32-bit (S32_LE)` |
| **Physical Volume Keys** | **Root `evdev/uinput` Screen-ON & OFF** (`0.5–3.0 dB` step) + 1.5 s Cyan HUD | **Minimal AccessibilityService Screen-ON** (locks phone at 100%) + built-in Cyan HUD |
| **Per-DAC Safe Volume** | **Per-`VID:PID` memory · `-20.0 dB` safe first-plug start** | **Per-`VID:PID` memory · `-20.0 dB` safe first-plug start** |
| **Quick Settings Tiles** | **Bridge Toggle** + **40 ms Game Mode** (zero-leak transition) | **Bridge Toggle** + **60 ms Game Mode** |
| **USB Auto-Start** | **Auto-Start Bridge on USB Attach** toggle (XRING mutex hardened) | Armed standby on attach + 1-tap QS Tile start |
| **Rhythm-Game Low Latency** | **`40 / 60 ms` PLL-locked mode** + `150 / 300 / 400 ms` per-engine presets | **`60 ms` mode** + `150 / 250 / 400 ms` Hi-Fi presets |
| **System Volume Impact** | **None** (100% immune to phone volume buttons, even at volume `0`) | **Must keep phone media volume at 100% (`0 dB`)** |
| **Xiaomi XRING O1 Support** | **Automatic Kernel `debugfs` ADSP Bypass (Direct USB, No Hub Needed!)** | Direct USB locked by default (anti-freeze guard + high-risk test unlock / Hub disclaimer) |
| **Background Stability** | Linux `SCHED_FIFO` across `USB_ISO`, `ROOT_CAP` & `ROOT_PIPE` threads | Post-claim Anti-Freeze AudioTrack anchor + Android 14+ **ADPF `PerformanceHintManager`** |
| **Issue Log Privacy** | **One-tap Sanitized Log Export** (redacts apps, local paths, MAC/IP/UID) | **One-tap Sanitized Log Export** (redacts apps, local paths, MAC/IP/UID) |
| **Best For** | Rooted audiophiles (including XRING O1 / Dimensity / x86_64 PC) demanding true `24/32-bit 192 kHz` | Unrooted phones (Snapdragon / Exynos One UI) wanting clean zero-SRC USB DAC bypass |

> **Pre-built APKs**: Download the latest signed `v1.2.0` Release APKs (`~4.0 MB` each, R8 + `-O3`, **16 KB aligned**) from the [**GitHub Releases**](../../releases) page.

---

### 2. What's New in `v1.2.0`

- **Physical Volume Keys Direct DAC Hardware Volume + 1.5 s Glacier Cyan HUD (Both Editions)**:
  - **Root DAC**: Pure-C 16 KB aligned `libbitperfect_volkey.so` (`evdev + uinput`) supports **Foreground, Background, AND Screen-OFF** hardware volume stepping (`0.5 / 1.0 / 1.5 / 2.0 / 3.0 dB`, default `1.0 dB`, hold-to-repeat `380 ms / 95 ms`), read-only `KEY_POWER` observer preserving `Power + Vol-` screenshots & force-reboot, and automatic bypass during calls/ringtones.
  - **USB Bridge**: Privacy-first zero-root `VolumeKeyAccessibilityService` (`canRetrieveWindowContent=false`, zero UI scraping, `flagRequestFilterKeyEvents` only) keeps Android media volume locked at 100% (`0 dB`) while stepping DAC gain directly with a built-in `TYPE_ACCESSIBILITY_OVERLAY` Glacier Cyan HUD (no overlay permission needed).
- **Per-DAC (`VID:PID`) Safe Startup Volume Memory (Both Editions)**: Remembers your last hardware gain per USB DAC (`VID:PID`) and applies it directly during C++ `openAndInspect` handshake before any audio plays; newly connected dongles start safely at **`-20.0 dB`** (never blasting sensitive IEMs at `0.0 dB`!), while pure DACs without a UAC FeatureUnit are cleanly skipped.
- **Android 14–17 Quick Settings Tiles (Both Editions)**: Swipe down Control Center → Edit (pencil icon) to add **`BitPerfect Bridge`** (1-tap start/stop with live rate subtitle) and **`40ms / 60ms Game Mode`** (1-tap low-latency toggle).
- **Auto-Start Bridge on USB Attach (Root DAC · Community PR #1 by `@cohuynhkien6969`)**: Automatically claims and starts the bridge on USB DAC plug-in, hardened with `xringBypassMutex` serialization (preventing XRING O1 cold-plug race), `USB_DEVICE_DETACHED` `deviceId` filtering, and 440 Hz self-test guard.
- **MediaTek Dimensity (`MT6991`) & Large-DeepBuffer SoC Zero-Crackle Fix (Root DAC)**: Disabled single-sample dropping (`driftDir = -1`) in LSPosed Direct (`burstMode`) and raised burst headroom (`720 ms` TCP ceiling / `850 ms` `hardMax`), eliminating broadband crackle on large Speaker-HAL DeepBuffer SoCs (`MT6991`, ColorOS 17) for true `drift(+0/-0)` 1:1 Bit-Perfect playback, plus silenced harmless FeatureUnit warnings on pure DACs (`YULONG Audio DSD DAC`).
- **Root Zero-Leak Transition Guard (Root DAC)**: Added reentrant `withTransitionSpeakerMute` across `LSPosed <-> Root Loopback` engine switches and live loopback rate/buffer reconfigs, eliminating brief speaker leak windows during daemon handoff.
- **Samsung Exynos / One UI Background Anti-Freeze Shield (USB Bridge)**: Added a post-claim zero-audibility `ALLOW_CAPTURE_BY_NONE` 15 Hz infrasonic AudioTrack anchor for non-Qualcomm SoCs plus Android 14+ official zero-root **ADPF (`PerformanceHintManager`)** 4 ms real-time thread hinting for `USB_ISO` & `AudioRecord`, completely eliminating `580–1,540 ms` stutters when opening apps or entering Task Manager on Samsung One UI.
- **Local File Path Log Redaction (Both Editions)**: Extended `IssueLogSanitizer` with `LOCAL_PATH_REGEX` (`[LOCAL_PATH_REDACTED]`) to scrub `/storage/emulated/...`, `/sdcard/...`, `/mnt/media_rw/...`, and `/data/media/...` paths while preserving `/sys`, `/dev`, and `/vendor` diagnostic lines.

---

### 3. Requirements & Honest Hardware Compatibility Matrix (`v1.2.0`)

- **Android Version**: Android 14 (API 34) – Android 17 (API 37), `arm64-v8a` only (also verified via `libndk_translation` on `x86_64` Android 17 PC!).
- **16 KB Page Size Ready**: All native libraries (`libbitperfect_usb_audio.so`, `libbitperfect_volkey.so`, `libc++_shared.so`) are compiled with `-Wl,-z,max-page-size=16384` (`PT_LOAD` alignment `0x4000`) and stored uncompressed for Android 15–17 devices.
- **Real-Hardware Verified USB DACs**:
  - **MOONDROP Muse Dash & Quark2** (`3302:1269`, UAC 2.0 Adaptive, Per-Channel HW Volume)
  - **YULONG Audio DSD DAC** (`20B1:301E`, UAC 2.0 Async + Feedback EP, Pure DAC without FeatureUnit)
  - **Shanling UA6** (`20B1:303A`, UAC 2.0 Master HW Volume)
  - **FiiO KA5** (UAC 2.0, verified by `@cohuynhkien6969`)
  - **Hidizs S9 Pro** (UAC 2.0 Master HW Volume, 24-bit/192 kHz LED verified by `@dacap777-coder`)

We strictly separate **real-hardware verified** platforms from **experimental / untested** ones:

| Platform / SoC | **BitPerfect Root DAC `v1.2.0`** | **BitPerfect USB Bridge `v1.2.0`** |
| :--- | :--- | :--- |
| **Qualcomm Snapdragon** (`SM8750`, `SM8650 ColorOS 17`, `Redmi Note 9S`) | **Verified on Real Hardware** | **Verified on Real Hardware** |
| **Xiaomi XRING O1** (`Pad 7 Ultra`, HyperOS Android 17) | **Verified on Real Hardware** (Auto `debugfs` direct-USB ADSP bypass, no Hub needed) | **Verified Guard Behavior** (Direct USB locked by default against ADSP freeze; Hub allowed with disclaimer) |
| **MediaTek Dimensity** (`MT6991` / Redmi K80 Ultra) | **Verified on Real Hardware** (`44.1–192 kHz` 1:1 Bit-Perfect, zero crackle, `err=0`) | **Experimental (Not yet tested on physical hardware)** |
| **Samsung Exynos** (One UI) | **Experimental (Not yet tested on rooted Exynos)** | **Verified on Real Hardware** (Zero-Root + Anti-Freeze & ADPF verified) |
| **x86_64 PC Android 17** (`CapivaOS` / AMD 8645HS) | **Verified on Real Hardware** (`arm64-v8a` via `libndk_translation` + Vector v2.2, `24-bit/192 kHz` Bit-Perfect, `@dacap777-coder`) | **Experimental (Not yet tested)** |
| **Google Tensor / Generic ARM** | **Experimental (Not yet tested on physical hardware)** | **Experimental (Not yet tested on physical hardware)** |

*(If you test on Tensor, rooted Exynos, or Dimensity Zero-Root, please share a compatibility report using the in-app **Copy Sanitized (Issue)** button!)*

---

### 4. How to Use

#### Edition A: BitPerfect Root DAC `v1.2.0` (Root + LSPosed · True 24/32-bit 192 kHz)
1. Install `BitPerfect-Root-DAC-v1.2.0-arm64-v8a-release.apk` and grant **Root** permission in Magisk / KernelSU / APatch.
   - *Xiaomi XRING O1 users*: The app automatically writes `/sys/kernel/debug/audio_debug/audio_usb = 1` on launch (and even auto-releases an already-plugged DAC from ADSP without unplugging!), then restores `0` when you tap **Release DAC**.
2. *(LSPosed 192 kHz Direct Mode)*: Open **LSPosed Manager** (or **Vector v2.2** on Android 17) -> enable **BitPerfect Root DAC** -> check target music/audio apps (**Apple Music**, **YouTube Music**, **NetEase**, **QQ Music**, **Tidal**, **DLsite Sound**, etc.) in the module scope, ensure Magisk/KSU exclude-list isn't blocking module injection, then **force-stop** those apps once.
   - *Android-on-PC / Headless System User (`userId 10`)*: Scope via CLI as `<package>/10` (e.g., `com.apple.android.music/10`).
3. *(Root Loopback Mode — No LSPosed / Rhythm Games / Spotify)*: Switch the engine toggle to **Root Loopback** (or tap the **`40ms Game Mode`** Quick Settings Tile), choose **Global Auto** or **Single App Lock**. Uses `SCHED_FIFO` + tight constant-offset PLL with zero speaker leak.
4. Tap **Allow** on the in-app **Background Battery Exemption** banner (strongly recommended on Xiaomi HyperOS / ColorOS).
5. Plug in your USB DAC dongle — with **Auto-Start on USB Attach** & **Per-DAC Safe Volume (`-20.0 dB`)** enabled, it claims cleanly without ear-blasting. Adjust loudness via the slider or directly with your phone's **physical volume buttons** (even screen-off!).
6. *(Quick Settings Tiles)*: Swipe down Android **Control Center** → tap **Edit (pencil icon)** → drag **`BitPerfect Bridge`** and **`40ms Game Mode`** into your active tiles.

#### Edition B: BitPerfect USB Bridge `v1.2.0` (Zero-Root / Shizuku)
- **Pure Non-Root Manual Mode (No ADB / No Shizuku required)**:
  1. Plug in your USB DAC and grant Android USB permission (new dongles start safely at **`-20.0 dB`**).
  2. Choose **Global Auto** or lock a **Single App**, and select **`44.1 kHz Base`** (for `44.1 / 88.2 / 176.4 kHz` music) or **`48.0 kHz Base`** (for `48 / 96 / 192 kHz` music).
  3. Tap **Start Bridge** (or use the **`BitPerfect Bridge`** Quick Settings Tile) and confirm the system capture dialog (`MediaProjection`).
  4. **Keep Phone System Media Volume at 100% (`0 dB`)** (tap **Set 100%** if alerted), and control loudness via **DAC Hardware Volume** or enable the optional zero-content-reading **Accessibility Volume Keys** service for global physical button control + built-in Cyan HUD.
- **Shizuku Auto-Rate Mode (`uid=2000`, Still Zero Root)**:
  1. Start **Shizuku** via Wireless Debugging, tap **Grant**, and switch to **Shizuku Auto** (works seamlessly even if authorized mid-stream) for automatic `44.1 <-> 48.0 kHz` crystal switching across active players.

---

### 5. FAQ & Recommended Settings

#### Recommended Apple Music Audio Settings
- **Audio Quality -> Lossless Audio**: **ON** (`Lossless` / `Hi-Res Lossless ALAC up to 24-bit/192 kHz`).
- **Dolby Atmos**: **OFF** (Atmos outputs multichannel spatial audio capped at 48 kHz; turning it OFF unlocks pure stereo 24-bit/192 kHz ALAC).
- **Sound Check (Volume Normalization)**: **OFF** for true bit-exact output.
- **Crossfade**: **OFF (Strongly Recommended)** — when enabled across differing sample rates, Apple Music opens the next track's `AudioTrack` before the current song ends, causing an abrupt mid-song hardware clock switch.
- **Apple Music not hooking in LSPosed?** Check: (1) Apple Music is checked in LSPosed scope, (2) Magisk/KernelSU DenyList/Exclude-List isn't blocking LSPosed injection, (3) Force-stop Apple Music once, start BitPerfect LSPosed mode first, then open Apple Music — look for `✓ LSPosed 钩子已握手连接: com.apple.android.music` in the log.

#### Why do Rhythm Games & Spotify use Root Loopback instead of LSPosed?
- Music apps like Apple Music / QQ Music / YouTube Music output through Android Java `AudioTrack` (intercepted pre-`AudioFlinger` by LSPosed for true 192 kHz). Most rhythm games (Unity / FMOD / CRIWARE / Oboe) and **Spotify music playback** output directly via native C++ **`AAudio` / `OpenSL ES`**, bypassing Java `AudioTrack` — switch to **Root Loopback** to capture them cleanly with zero speaker leak (note that Root Loopback sample rate ceiling depends on your ROM's `r_submix` HAL, typically `48 kHz`).

#### Why can't Zero-Root / Shizuku output native `192 kHz` or bypass Xiaomi XRING O1 ADSP?
- **Stock Android `r_submix` 48 kHz ceiling**: Non-Root `MediaProjection` routes through the system virtual `r_submix` HAL (capped at `48 kHz`), so `BitPerfect USB Bridge` locks clean integer divisors (`88.2/176.4 -> 44.1 kHz`, `96/192 -> 48.0 kHz`).
- **Why XRING O1 direct-USB bypass requires Root**: Xiaomi's kernel bypass node `/sys/kernel/debug/audio_debug/audio_usb` is `root:root` (`0644`) inside Linux `debugfs`, strictly blocked by SELinux from normal apps and `adb`/`Shizuku` (`uid=2000`). Only **BitPerfect Root DAC** with Root access can arm this kernel switch cleanly.

#### Why is there no sound in Non-Root USB Bridge?
1. **Phone System Media Volume is `0`**: Tap **Set 100%** in the app and adjust loudness using the **DAC Hardware Volume** slider or physical keys.
2. **Root DAC LSPosed module still enabled on the same phone**: Disable the Root DAC LSPosed scope for that player (and force-stop the player) before testing Non-Root `USB Bridge`.

#### Language, Issue Diagnostics & Hardware Self-Test
- **Bilingual UI (EN / 中文)**: Auto-follows system language with instant top-right **`EN` / `中文`** toggle and `System / 中文 / English` selector in the **Device & SoC** tab.
- **One-Tap Sanitized Log (Issue)**: In the **Logs** tab, tap **Copy Sanitized (Issue)** to export a clean, privacy-redacted report (masks private apps, local file paths, MAC/IP/UID & memory pointers).
- **440 Hz Crystal Self-Test**: Built-in `-24 dBFS` double-precision C++ sine oscillator to verify `44.1 / 48 / 96 / 192 kHz` DAC hardware PLL lock independently of any player.

---

### 6. Technical Architecture (`v1.2.0`)
- **Multi-SoC Safe USB Engine (`C++17 + libusb 1.0.27`)**: Qualcomm two-stage takeover (`IF#2 -> 4 ms silent ISO -> IF#0`); non-Qualcomm offload-safe detach (`IF#0 -> 50 ms settle -> IF#0/IF#2`, zero illegal ISO `clear_halt`, zero `libusb_reset_device()`, `< 255 TRBs` single-segment xHCI ring); 3x per-channel hardware volume retry + post-`SET_INTERFACE` gain re-apply + per-`VID:PID` safe startup volume.
- **Self-Healing `4 MB` Lock-Free SPSC Ring Buffer & Constant-Offset PLL**: Zero single-sample dropping in LSPosed `burstMode` (`drift(+0/-0)`, `850 ms` `hardMax` headroom accommodating MediaTek MT6991 / ColorOS large DeepBuffers), live `[LATENCY-GUARD]` trim (`3 ms` de-click fade), `SCHED_FIFO` real-time scheduling (`USB_ISO`, `ROOT_CAP`, `ROOT_PIPE`), and tight `60% ± 3.5 ms` PLL lock in Root Loopback low-latency mode.
- **Zero-Root Anti-Freeze & ADPF Protection**: Combines post-claim `ALLOW_CAPTURE_BY_NONE` 15 Hz infrasonic keep-alive anchor with Android 14–17 `PerformanceHintManager` (`4.0 ms` target deadline on `USB_ISO` & `AudioRecord` TIDs) so OEM App-Launch / Recents boosters (Samsung One UI `FREECESS` / `SDHMS`) never freeze background USB audio.
- **Root Hardware Input Takeover (`libbitperfect_volkey.so`)**: Pure-C 16 KB aligned `evdev + uinput` daemon with read-only `KEY_POWER` combo observer (`Power + Vol-` screenshot safe) and zero touchscreen/BT interference.
- **Xiaomi XRING O1 Root Kernel Bypass**: Reads/writes `/sys/kernel/debug/audio_debug/audio_usb` (`acore_client[+172]`) serialized by `xringBypassMutex`, bypassing `xring_audio_asoc` IPC `0x84` cleanly.

---

### 7. Community Credits
Huge thanks to our community contributors and hardware testers who helped shape `v1.2.0`:
- **`@cohuynhkien6969`** — Contributed **PR #1** (*Auto-Start Bridge on USB Attach* toggle) and real-hardware verification on **Redmi Note 9S + FiiO KA5**.
- **`@dacap777-coder`** — Verified 24-bit/192 kHz Bit-Perfect on **x86_64 Android 17 (`CapivaOS` / AMD 8645HS)** via `libndk_translation` + Vector v2.2 + **Hidizs S9 Pro** & documented Headless System User scope (`com.apple.android.music/10`) (Issue #3).
- **`@StarrySky37N`** — Real-hardware testing on **Meizu 21 Pro (ColorOS 17 / Android 17) + Shanling UA6** across QQ Music / Apple Music / Bilibili / Salt Player & Spotify `AAudio` feedback (Issue #2).
- **Community MediaTek & Privacy Reviewers** — Real-device **MediaTek Dimensity MT6991 + YULONG Audio DSD DAC** diagnostic logs that led to the zero-crackle `burstMode` fix, and the `LOCAL_PATH_REGEX` privacy hardening suggestion.

---

### 8. Build from Source
1. **Prerequisites**: JDK 17+, Android SDK Platform 36, Android NDK `27.0.12077973`, CMake `3.22.1`. Official `libusb v1.0.27` is fetched automatically by CMake `FetchContent`.
2. **Build either app**:
   ```bash
   cd bitperfect-root-dac   # or: cd bitperfect-usb-bridge
   ./gradlew assembleRelease
   ```
   *(Optional)* Create a git-ignored `keystore.properties` (`storeFile`, `storePassword`, `keyAlias`, `keyPassword`) in the project directory for custom release signing; without it, Gradle automatically falls back to debug signing.
   *(ARM64 Linux build hosts only)*: Pass `-Pandroid.aapt2FromMavenOverride=/path/to/arm64/aapt2`.

---

## 中文说明

### 1. 双版本选型对照（均已更新至 `v1.2.0`）

本仓库包含两款独立 Android 14 – 17（`arm64-v8a`，**16 KB 页对齐**）发烧级 USB DAC 独占直通应用，共享自研 C++17 `libusb` 异步等时引擎与深海曜石黑 + 冰川青双语 UI：

| 特性对比 | **BitPerfect Root DAC `v1.2.0`** (`bitperfect-root-dac/`) | **BitPerfect USB Bridge `v1.2.0`** (`bitperfect-usb-bridge/`) |
| :--- | :--- | :--- |
| **应用包名** | `com.bitperfect.rootdac` | `com.bitperfect.usbbridge` |
| **权限要求** | **Root + LSPosed**（内置免 LSPosed 的 Root 零漏音环回引擎） | **完全免 Root**（纯手动）或 **Shizuku 无线调试 (`uid=2000`)** |
| **支持软件** | **全应用音乐 / 音声 / 音游**（全局自动追踪 / 指定单应用锁定） | **全应用音乐 / 音声 / 音游**（全局自动追踪 / 指定单应用锁定） |
| **音频截取层级** | 进程内 `AudioTrack` 源码直截（**绕过 `AudioFlinger`**）或 Root 环回 | `MediaProjection` 内部录屏捕获（位于 `AudioFlinger` 之后） |
| **支持采样率** | **真 1:1 源码直通 `44.1 / 48 / 88.2 / 96 / 176.4 / 192 / 384 kHz`** | **`44.1 kHz`**（`44.1/88.2/176.4k`）与 **`48.0 kHz`**（`48/96/192k`）整数分频 |
| **USB 传输位深** | 自动匹配原生（`16 / 24 / 32-bit`）、`24-bit`、`32-bit` | `24-bit (S24_3LE)` 或 `32-bit (S32_LE)` |
| **物理音量键直控** | **Root 内核 `evdev/uinput` 亮屏 + 熄屏可用** + 1.5s 冰川青悬浮条 | **轻量无障碍亮屏全局接管**（手机死锁 100%）+ 内置冰川青悬浮条 |
| **小尾巴防炸耳记忆** | **按 `VID:PID` 独立记忆硬件音量 · 新设备默认 `-20.0 dB` 安全起音** | **按 `VID:PID` 独立记忆硬件音量 · 新设备默认 `-20.0 dB` 安全起音** |
| **控制中心快捷磁贴** | **「BitPerfect 直通」** + **「音游 40ms 模式」**（切换零漏音） | **「BitPerfect 直通」** + **「音游 60ms 模式」** |
| **插拔自动直通** | **支持插入 USB DAC 自动接管并启动直通**（含玄戒 O1 互斥加固） | 接入自动待命 + 磁贴一键拉起直通 |
| **音游低延迟 & 缓冲** | **`40 / 60 ms` PLL 稳态锁相** + `150 / 300 / 400 ms` 分引擎独立记忆 | **`60 ms` 音游低延迟** + `150 / 250 / 400 ms` Hi-Fi 缓冲 |
| **受手机音量影响** | **不受影响**（彻底免疫系统音量缩放，手机静音 `0` 亦可正常播放） | **必须保持手机媒体音量满格 (`100% / 0 dB`)** |
| **小米玄戒 O1 支持** | **全自动 Root 内核 `debugfs` 旁路（免 Hub 直插原生 192kHz！）** | 默认锁定直插防死机（保留高风险解锁自测 / Hub 免责应急模式） |
| **后台防卡顿调度** | Root `SCHED_FIFO` 全链路实时线程（`USB_ISO` + `ROOT_CAP` + `ROOT_PIPE`） | 后置抗冻结保活音轨 + Android 14+ 官方 **ADPF `PerformanceHintManager`** |
| **隐私脱敏日志** | **一键复制脱敏日志（Issue 专用）**，屏蔽应用名/本地路径/MAC/IP/UID | **一键复制脱敏日志（Issue 专用）**，屏蔽应用名/本地路径/MAC/IP/UID |
| **适用人群** | 已 Root 玩家（骁龙 / 玄戒 O1 / 天玑 / x86_64 PC）追求真 `24/32-bit 192 kHz` | 未 Root 手机（骁龙 / 三星 Exynos One UI）追求纯净零重采样直通 |

> **直接下载正式安装包**：前往 [**GitHub Releases**](../../releases) 下载已编译签名的 **`v1.2.0`** 正式精简包（开启 R8 与 C++ `-O3` 优化，单包约 `4.0 MB`）。

---

### 2. `v1.2.0` 核心更新亮点

- **物理音量键直接接管 DAC 硬件音量 + 1.5s 冰川青浮窗 HUD（双版同步上线）**：
  - **Root 版**：自研纯 C 16 KB 对齐 `libbitperfect_volkey.so`（`evdev + uinput`），支持**前台、后台乃至熄屏盲操**按物理键直调 DAC 硬件音量（支持 `0.5 / 1.0 / 1.5 / 2.0 / 3.0 dB` 步进、默认 `1.0 dB`、长按连发 `380 ms / 95 ms`），内置只读电源键监测确保 `电源 + 音量-` 截屏/强重启与通话自动放行。
  - **无 Root 版**：零读屏极简无障碍服务（`canRetrieveWindowContent=false`），锁死手机媒体音量 `100%` 不掉位深，亮屏任意 App 下直接调 DAC 硬件音量并自带免权限冰川青悬浮条。
- **按小尾巴 `VID:PID` 记忆安全启动音量（双版同步上线）**：按每个小尾巴独立持久化记忆上次硬件音量，下次插入在 C++ `openAndInspect` 握手阶段直接写入；**首次接入的陌生小尾巴自动以 `-20.0 dB` 安全起音**，彻底防换插高敏动铁/平板耳机炸耳（无 FeatureUnit 的纯 DAC 自动跳过零警告）。
- **Android 14–17 控制中心快捷磁贴 QS Tile（双版同步上线）**：从屏幕右上角下拉控制中心 → 点编辑（小铅笔）即可拖出 **「BitPerfect 直通」**（实时显示采样率、一键启停）和 **「音游 40ms / 60ms 模式」** 两个快捷开关。
- **插入 USB DAC 自动启动直通（Root 版 · 感谢社区 `@cohuynhkien6969` 提交 PR #1）**：支持插上小尾巴自动接管并拉起直通，并补齐 3 项安全守卫（玄戒 O1 冷插 `xringBypassMutex` 并发互斥、非音频 USB 拔出 `deviceId` 过滤、`440 Hz` 自检期间防打断守卫）。
- **联发科天玑（`MT6991`）与大 DeepBuffer 机型 LSPosed 零噪点根修（Root 版）**：彻底关闭 LSPosed 直截模式（`burstMode`）的高水位单帧丢样并抬高突发缓冲天花板（`720 ms` 反压 / `850 ms` `hardMax`），消除天玑 MT6991 / ColorOS 17 等大 DeepBuffer 机型全采样率细碎噪点，实现全程 `drift(+0/-0)` 严格 1:1 Bit-Perfect；顺手消除纯解码器（如 YULONG）切歌时的多余硬件音量警告。
- **Root 切模式 / 热切采样率零漏音护罩（Root 版）**：新增可重入 `withTransitionSpeakerMute`，彻底封死 `LSPosed ↔ Root 环回` 互切与环回热切采样率/40ms 缓冲时的 1~2 秒外放漏音空窗。
- **三星 Exynos / One UI 切后台与进任务管理器抗冻结双保险（无 Root 版）**：非高通机在 `libusb` 剥离后自动挂载 `ALLOW_CAPTURE_BY_NONE` + 15 Hz 不可闻静音保活音轨，叠加 Android 14+ 官方免 Root **ADPF (`PerformanceHintManager`)** 4 ms 实时线程性能提示，彻底根治开其他 App 或进任务管理器瞬间 `580~1,540 ms` 卡顿。
- **本地歌名路径脱敏加固（双版内置）**：`IssueLogSanitizer` 补齐 `LOCAL_PATH_REGEX`（`[LOCAL_PATH_REDACTED]`），严防厂商音频日志带出 `/storage/emulated/...`、`/sdcard/...` 等本地歌名路径。

---

### 3. 环境要求与如实平台兼容表（`v1.2.0`）

- **系统要求**：Android 14 – Android 17（`arm64-v8a`），原生通过 Android 15–17 **16 KB 内存页对齐**（`0x4000`）；亦已由社区实测通过 `libndk_translation` 在 `x86_64` Android 17 PC 上运行！
- **已真机验证的 USB 小尾巴 / 解码器**：
  - **水月雨 MOONDROP Muse Dash & Quark2**（`3302:1269`，UAC 2.0 Adaptive，分声道硬件音量）
  - **玉龙 YULONG Audio DSD DAC**（`20B1:301E`，UAC 2.0 异步 + Feedback EP，无 FeatureUnit 纯解码器）
  - **山灵 Shanling UA6**（`20B1:303A`，UAC 2.0 主硬件音量）
  - **飞傲 FiiO KA5**（UAC 2.0，由 `@cohuynhkien6969` 实测）
  - **海帝思 Hidizs S9 Pro**（UAC 2.0 主硬件音量，24-bit/192 kHz 蓝灯由 `@dacap777-coder` 实测）

我们严格区分**已真机实测**与**实验性/未真机验证**平台，绝不虚标：

| 平台 / 芯片 | **BitPerfect Root DAC `v1.2.0`** | **BitPerfect USB Bridge `v1.2.0`** |
| :--- | :--- | :--- |
| **高通骁龙 (Snapdragon)**（`SM8750`、`SM8650 ColorOS 17`、`Redmi Note 9S`） | **已真机实测通过** | **已真机实测通过** |
| **小米玄戒 O1**（小米平板 7 Ultra，澎湃 OS Android 17） | **已真机实测通过**（免 Hub 直插自动内核 `debugfs` ADSP 旁路） | **已实测防护逻辑**（直插默认防死机锁定；外接 Hub 免责兼容） |
| **联发科天玑 (Dimensity)**（`MT6991` / Redmi K80 至尊版） | **已真机实测通过**（`44.1~192 kHz` 1:1 Bit-Perfect 零噪点 `err=0`） | **实验性支持（尚无真机实测）** |
| **三星 Exynos**（One UI） | **实验性支持（尚未在 Exynos Root 真机实测）** | **已真机实测通过**（纯无 Root + 抗冻结与 ADPF 实测通过） |
| **`x86_64` PC Android 17**（`CapivaOS` / AMD 8645HS） | **已真机实测通过**（`arm64-v8a` 经 `libndk_translation` + Vector v2.2 跑通 `24-bit/192 kHz`，感谢 `@dacap777-coder`） | **实验性支持（尚无真机实测）** |
| **Google Tensor / 通用 ARM** | **实验性支持（尚无真机实测）** | **实验性支持（尚无真机实测）** |

*（欢迎用应用内 **「复制脱敏日志 (Issue)」** 提交更多机型与小尾巴的实测兼容报告！）*

---

### 4. 快速使用指南

#### 方案 A：BitPerfect Root DAC `v1.2.0`（Root + LSPosed · 真 24/32-bit 192 kHz）
1. 安装 `BitPerfect-Root-DAC-v1.2.0-arm64-v8a-release.apk`，并在 Magisk / KernelSU / APatch 中授予 **Root** 权限。
   - **小米玄戒 O1 用户**：无需任何手动命令或外接 Hub，App 启动会自动写入 `/sys/kernel/debug/audio_debug/audio_usb = 1`；即使先插小尾巴再开 App 也会自动释放 ADSP 切回纯净 xHCI，点「释放 DAC」自动还原系统默认音频。
2. **（LSPosed 真 192 kHz 直截模式）**：在 **LSPosed 管理器**（Android 17 可用 **Vector v2.2**）中启用 **BitPerfect Root DAC** -> 作用域勾选音乐/音声 App（Apple Music、YouTube Music、网易云、QQ 音乐、DLsite Sound 等）-> 确认 Magisk/KSU 排除列表未挡掉模块注入 -> **强行停止目标 App 一次**。
   - *Android-on-PC / 多用户（`userId 10`）*：作用域按 `<包名>/10` 勾选（如 `com.apple.android.music/10`）。
3. **（Root 环回模式 · 免 LSPosed / 音游 / Spotify）**：将引擎切至 **「Root 环回」**（或直接下拉点 **「音游 40ms 模式」** 磁贴），借助全链路 `SCHED_FIFO` + 紧锁相环保持恒定延迟，切换全程零外放漏音。
4. 点击顶部 **后台无限制省电豁免**（小米澎湃 OS / ColorOS 必开）。
5. 插入 USB 小尾巴即可自动接管并以记忆音量 / `-20.0 dB` 安全起音，支持应用内滑块或**侧边物理音量键（亮屏 & 熄屏）**直控 DAC 硬件音量。
6. **（控制中心快捷磁贴）**：屏幕右上角下拉控制中心 → 点编辑（小铅笔）→ 添加 **「BitPerfect 直通」** 与 **「音游 40ms 模式」**。

#### 方案 B：BitPerfect USB Bridge `v1.2.0`（免 Root / Shizuku 双模式）
- **纯无 Root 手动模式**：插入小尾巴并授权（新设备默认 `-20.0 dB` 安全起音）-> 选全局或单应用 -> 按曲目选 **`44.1 kHz`** 或 **`48.0 kHz`** 基准 -> 点 **「启动直通」**（或下拉磁贴）并允许录屏捕获 -> **保持手机系统媒体音量 100%**，用应用内 **DAC 硬件音量** 或开启轻量无障碍物理音量键调响度。
- **Shizuku 自动切频模式（免 Root）**：无线调试启动 Shizuku 并授权后切至 **「Shizuku 自动」**（播中授权亦可即时生效），自动追踪活跃播放器真实采样率并无缝切换 `44.1 / 48.0 kHz`。

---

### 5. 常见问题与避坑说明（必读）

#### 1. Apple Music 推荐设置与排查（强烈建议核对）
- **音频质量 -> 无损音频**：开启（高解析度无损 `ALAC 最高 24-bit/192 kHz`）。
- **杜比全景声（Dolby Atmos）**：**建议关闭**（全景声会强制走 48 kHz 空间音频管线，关闭后才能解锁纯正双声道 24-bit/192 kHz 源码）。
- **音量平衡（Sound Check）**：**建议关闭**，避免数字增益改动原始采样位深。
- **交叉渐入渐出（Crossfade）**：**强烈建议关闭**——不同采样率切歌时提前建新音轨会导致 DAC 硬件提前强制切频。
- **若 Apple Music 没走通 LSPosed**：核对 LSPosed 作用域已勾选 Apple Music、Magisk/KSU 排除列表未拦截注入，强行停止 Apple Music 后先开 BitPerfect 再打开播歌（成功时日志会出现 `✓ LSPosed 钩子已握手连接: com.apple.android.music`）。

#### 2. 为什么音游和 Spotify 需要使用 Root 环回模式？
- 常见音乐播放器走 Android Java `AudioTrack`，可由 LSPosed 在进入 `AudioFlinger` 前实现原生 192 kHz 源码直截；而绝大多数音游（Unity / FMOD / CRIWARE / Oboe）以及 **Spotify 音乐播放**直接走底层原生 C++ **`AAudio` / `OpenSL ES`** 绕过了 Java `AudioTrack`，切换至 **Root 环回模式** 即可完美零漏音捕获（采样率上限取决于系统 `r_submix` HAL 开放能力，通常为 `48 kHz`）。

#### 3. 为什么无 Root / Shizuku 不能直通 `192 kHz`，也不能实现玄戒 O1 免 Hub 直插？
- **Android 原生 `r_submix` 48 kHz 上限**：无 Root 内录受 `r_submix` HAL 48 kHz 限制，且免 Root `LSPatch` 重签名会破坏 Apple Music 的 FairPlay/Widevine DRM 并已停止维护。
- **玄戒 O1 内核开关权限限制**：小米玄戒内核的旁路节点 `/sys/kernel/debug/audio_debug/audio_usb` 属于 `root:root`（`0644`）且位于内核 `debugfs` 下，SELinux 严格禁止普通 App 和 `adb`/`Shizuku`（`uid=2000`）访问，因此只有拥有 Root 权限的 **BitPerfect Root DAC** 能够全自动启用。

#### 4. 为什么无 Root 版偶尔没声？
1. **手机系统媒体音量变成了 `0`**：点击应用内 **「一键满格」** 恢复 100%，只用下方 DAC 硬件音量或物理音量键调响度。
2. **同机开启了 Root 版的 LSPosed 作用域**：测试无 Root 版前请先在 LSPosed 中取消勾选目标播放器并重启一次。

#### 5. 双语切换、脱敏日志、版本升级与晶振自检
- **中英双语**：默认跟随系统语言，右上角 **`EN` / `中文`** 可一键切换。
- **一键脱敏反馈**：日志页点击 **「复制脱敏日志 (Issue)」** 可自动隐藏隐私包名、本地文件路径与地址信息，直接粘贴提交 GitHub Issue。
- **签名与覆盖升级**：GitHub Releases 正式包使用统一正式签名密钥，可直接在旧正式版或官方签名测试版上覆盖安装（Root 版覆盖后建议重启一次让 LSPosed 重新加载模块）。
- **440 Hz 硬件晶振自检**：底部「晶振自检」内置 `-24 dBFS` C++ 双精度正弦波，可独立校验 `44.1 / 48 / 96 / 192 kHz` 硬件锁频。

---

### 6. 社区致谢
衷心感谢参与 `v1.2.0` 贡献、真机实测与反馈的社区伙伴：
- **`@cohuynhkien6969`**：贡献 **PR #1**（插入 USB DAC 自动启动直通开关）并完成 **Redmi Note 9S + 飞傲 FiiO KA5** 真机验证。
- **`@dacap777-coder`**：完成 **`x86_64` Android 17（`CapivaOS` / AMD 8645HS）** 经 `libndk_translation` + Vector v2.2 与 **Hidizs S9 Pro** 的 24-bit/192 kHz 实测，并分享了 Headless System User 多用户作用域用法（Issue #3）。
- **`@StarrySky37N`**：完成 **魅族 21 Pro（ColorOS 17 / Android 17）+ 山灵 UA6** 真机验证及 Spotify `AAudio` 场景反馈（Issue #2）。
- **天玑平台与隐私审查社区伙伴**：提供 **联发科天玑 MT6991 + 玉龙 YULONG DSD DAC** 珍贵真机日志促成大 DeepBuffer 零噪点根修，并提出本地文件路径脱敏正则建议。

---

### 7. 开源协议
本项目基于 [MIT License](LICENSE) 开源；底层 USB 通信库在编译时由 CMake 自动拉取官方 [`libusb v1.0.27`](https://github.com/libusb/libusb)（LGPL-2.1）。
