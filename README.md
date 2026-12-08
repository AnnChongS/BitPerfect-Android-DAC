# BitPerfect Android DAC Suite

> Audiophile USB Audio Class 1.0 / 2.0 (UAC1/UAC2) Exclusive DAC Suite for **Android 14 – 17** (`arm64-v8a`, **16 KB page-size aligned**), featuring a custom C++17 `libusb` isochronous engine and dual **`v1.1.1`** **Root + LSPosed (True 24/32-bit 192 kHz + Xiaomi XRING O1 Direct-USB Bypass)** & **Zero-Root / Shizuku (Integer Zero-SRC 44.1 / 48 kHz)** editions.

[English](#english) | [中文说明](#中文说明)

---

## English

### 1. Choose Your Edition (Both `v1.1.1`)

This repository contains **two independent Android apps** sharing the same flagship C++17 `libusb` UAC1/UAC2 hardware engine and unified Obsidian & Glacier Cyan bilingual UI:

| Feature | **BitPerfect Root DAC `v1.1.1`** (`bitperfect-root-dac/`) | **BitPerfect USB Bridge `v1.1.1`** (`bitperfect-usb-bridge/`) |
| :--- | :--- | :--- |
| **Package ID** | `com.bitperfect.rootdac` | `com.bitperfect.usbbridge` |
| **Privileges Needed** | **Root + LSPosed** (includes no-LSPosed Root AudioPolicy Loopback engine) | **Zero Root** (Manual mode) or **Shizuku ADB (`uid=2000`)** |
| **Supported Apps** | **All music, audio & rhythm-game apps** (`Global Auto` or `Single App Lock`) | **All music, audio & rhythm-game apps** (`Global Auto` or `Single App Lock`) |
| **Audio Capture Path** | In-process `AudioTrack` hook (**pre-`AudioFlinger`**) or Root `ROUTE_FLAG_LOOP_BACK` | `MediaProjection` (`AudioPlaybackCapture`, **post-`AudioFlinger`**) |
| **Native Sample Rates** | **True 1:1 Bit-Perfect `44.1 / 48 / 88.2 / 96 / 176.4 / 192 / 384 kHz`** | **`44.1 kHz`** (`44.1/88.2/176.4k`) & **`48.0 kHz`** (`48/96/192k`) integer divisor |
| **Bit Depth** | Auto-Match (`16 / 24 / 32-bit`), `24-bit (S24_3LE)`, `32-bit (S32_LE)` | `24-bit (S24_3LE)` or `32-bit (S32_LE)` |
| **Rhythm-Game Low Latency** | **`40 / 60 ms` PLL-locked mode** + `150 / 300 / 400 ms` per-engine presets | **`60 ms` mode** + `150 / 250 / 400 ms` Hi-Fi presets |
| **System Volume Impact** | **None** (100% immune to phone volume buttons, even at volume `0`) | **Must keep phone media volume at 100% (`0 dB`)** |
| **Xiaomi XRING O1 Support** | **Automatic Kernel `debugfs` ADSP Bypass (Direct USB, No Hub Needed!)** | Direct USB locked by default (anti-freeze guard + high-risk test unlock / Hub disclaimer) |
| **Kernel RT Scheduling** | Linux `SCHED_FIFO` across `USB_ISO`, `ROOT_CAP` & `ROOT_PIPE` threads | High-priority non-root audio thread + `4 MB` SPSC ring buffer |
| **Issue Log Privacy** | **One-tap Sanitized Log Export** (redacts private app names/MAC/IP/UID) | **One-tap Sanitized Log Export** (redacts private app names/MAC/IP/UID) |
| **Best For** | Rooted audiophiles (including XRING O1) demanding true `24/32-bit 192 kHz` | Unrooted phones wanting clean zero-SRC USB DAC bypass without UAPP |

> **Pre-built APKs**: Download the latest signed `v1.1.1` Release APKs (`~4.0 MB` each, R8 + `-O3`, **16 KB aligned**) from the [**GitHub Releases**](../../releases) page.

---

### 2. What's New in `v1.1.1`

- **Zero 60 s HyperOS Silence-Kill Stutters (Both Editions)**: Replaced legacy Nyquist ultrasonic dither / zero buffers with a phase-continuous **`15 Hz` pure infrasonic sine** (`-50.5 dBFS`, exact integer period for every `44.1 – 384 kHz` rate) on the dummy Speaker / PAL DeepBuffer keep-alive path only — completely isolated from the USB DAC PCM stream (verified `-120.0 dBFS` noise floor & `drift(+0/-0)` across 15 min of `44.1 / 48 / 192 kHz`, with **zero system volume mutation** even when phone volume is `0`).
- **Apple Music LSPosed Latency Stability (Root DAC)**: Eliminated progressive latency pile-up and false re-kicks via startup settle window, `65% / 240 ms` rebuffer cap, live SPSC buffer trimming with `3 ms` de-click fade, and frame-proportional drift servo.
- **Root Loopback Rhythm-Game Overhaul (Root DAC)**: Slashed loopback capture buffer 10× (`76800 B -> 7680 B`) with `5 ms` atomic single-syscall piping, elevated `ROOT_CAP` (prio 46) & `ROOT_PIPE` (prio 45) to Linux `SCHED_FIFO`, added tight constant-offset PLL lock (`60% ± 3.5 ms`) to eliminate `±20 ms` 50 s sawtooth drift, and introduced per-engine buffer memory (`300 ms` LSPosed / `60 ms` Root Loopback default + new **`40 ms`** preset).
- **Mid-Stream Shizuku Auto-Rate Fix (USB Bridge)**: Granting Shizuku permission after already starting the bridge now immediately probes `r_submix` and activates automatic `44.1 <-> 48.0 kHz` switching without needing to stop/restart playback.
- **One-Tap Privacy-Safe Issue Logs (Both Editions)**: Added **`Copy Sanitized (Issue)`** button and auto-sanitized snapshots in the Logs tab so users can report bugs or share SoC test logs without leaking private app names, MAC/IP addresses, UIDs, or memory pointers.

---

### 3. Requirements & Honest Hardware Compatibility Matrix (`v1.1.1`)

- **Android Version**: Android 14 (API 34) – Android 17 (API 36+), `arm64-v8a` only.
- **16 KB Page Size Ready**: Both `libbitperfect_usb_audio.so` and `libc++_shared.so` are compiled with `-Wl,-z,max-page-size=16384` (`PT_LOAD` alignment `0x4000`) and stored uncompressed for Android 15–17 devices.
- **Hardware**: External USB Type-C UAC 1.0 / UAC 2.0 Audio DAC dongle (extensively tested on **MOONDROP Muse Dash & Quark2**).

We clearly separate **real-hardware verified** platforms from **experimental / untested** ones:

| SoC Platform | **BitPerfect Root DAC `v1.1.1`** | **BitPerfect USB Bridge `v1.1.1`** |
| :--- | :--- | :--- |
| **Qualcomm Snapdragon** | **Verified on Real Hardware** | **Verified on Real Hardware** |
| **Xiaomi XRING O1** (`Pad 7 Ultra`) | **Verified on Real Hardware** (Auto `debugfs` direct-USB ADSP bypass, no Hub needed) | **Verified Guard Behavior** (Direct USB locked by default against ADSP freeze; Hub allowed with disclaimer) |
| **Samsung Exynos** | **Experimental (Not yet tested on rooted Exynos)** | **Verified on Real Hardware** (Pure Zero-Root verified) |
| **MediaTek Dimensity** | **Experimental (Not yet tested on physical hardware)** | **Experimental (Not yet tested on physical hardware)** |
| **Google Tensor / Generic ARM** | **Experimental (Not yet tested on physical hardware)** | **Experimental (Not yet tested on physical hardware)** |

*(If you test on Dimensity, rooted Exynos, or Tensor, please open an Issue using the in-app **Copy Sanitized (Issue)** button — real-device logs help us harden support honestly!)*

---

### 4. How to Use

#### Edition A: BitPerfect Root DAC `v1.1.1` (Root + LSPosed · True 24/32-bit 192 kHz)
1. Install `BitPerfect-Root-DAC-v1.1.1-arm64-v8a-release.apk` and grant **Root** permission in Magisk / KernelSU / APatch.
   - *Xiaomi XRING O1 users*: The app automatically writes `/sys/kernel/debug/audio_debug/audio_usb = 1` on launch (and even auto-releases an already-plugged DAC from ADSP without unplugging!), then restores `0` when you tap **Release DAC**.
2. *(LSPosed 192 kHz Direct Mode)*: Open **LSPosed Manager** -> enable **BitPerfect Root DAC** -> check any target music/audio apps (**Apple Music**, **YouTube Music**, **NetEase**, **QQ Music**, **Tidal**, **DLsite Sound**, etc.) in the module scope, then **force-stop** those apps once.
3. *(Root Loopback Mode — No LSPosed / Rhythm Games)*: Switch the engine toggle to **Root Loopback**, choose **Global Auto** or **Single App Lock**. It defaults to **`60 ms`** (with an optional **`40 ms`** low-latency preset) and locks latency flat via `SCHED_FIFO` + tight PLL so in-game audio offset calibration stays rock-solid.
4. Tap **Allow** on the in-app **Background Battery Exemption** banner (strongly recommended on Xiaomi HyperOS / ColorOS).
5. Plug in your USB DAC dongle, open **BitPerfect Root DAC**, and tap **Start Bridge** — adjust loudness via the in-app **DAC Hardware Volume (`0.5 dB` precision)** slider.

#### Edition B: BitPerfect USB Bridge `v1.1.1` (Zero-Root / Shizuku)
- **Pure Non-Root Manual Mode (No ADB / No Shizuku required)**:
  1. Plug in your USB DAC and grant Android USB permission.
  2. Choose **Global Auto** or lock a **Single App**, and select **`44.1 kHz Base`** (for `44.1 / 88.2 / 176.4 kHz` music) or **`48.0 kHz Base`** (for `48 / 96 / 192 kHz` music).
  3. Tap **Start Bridge** and confirm the system capture dialog (`MediaProjection`).
  4. **Keep Phone System Media Volume at 100% (`0 dB`)** (tap **Set 100%** if alerted), and control actual loudness via **DAC Hardware Volume** inside the app.
- **Shizuku Auto-Rate Mode (`uid=2000`, Still Zero Root)**:
  1. Start **Shizuku** via Wireless Debugging, tap **Grant**, and switch to **Shizuku Auto** (works seamlessly even if authorized mid-stream) for automatic `44.1 <-> 48.0 kHz` crystal switching across active players.

---

### 5. FAQ & Recommended Settings

#### Recommended Apple Music Audio Settings
- **Audio Quality -> Lossless Audio**: **ON** (`Lossless` / `Hi-Res Lossless ALAC up to 24-bit/192 kHz`).
- **Dolby Atmos**: **OFF** (Atmos outputs multichannel spatial audio capped at 48 kHz; turning it OFF unlocks pure stereo 24-bit/192 kHz ALAC).
- **Sound Check (Volume Normalization)**: **OFF** for true bit-exact output.
- **Crossfade**: **OFF (Strongly Recommended)** — when Crossfade is enabled and the next song has a different sample rate (e.g. `44.1 kHz` -> `96/192 kHz`), Apple Music opens the next track's `AudioTrack` *before* the current track finishes, causing an abrupt mid-song hardware clock switch that sounds like the song ending was forcibly cut off.

#### Why do rhythm games use Root Loopback instead of LSPosed?
- Music apps output through Android Java `AudioTrack` (which LSPosed intercepts pre-`AudioFlinger` for true 192 kHz). Most rhythm games (Unity / FMOD / CRIWARE / Oboe) output directly via native C++ `AAudio` / `OpenSL ES`, bypassing Java `AudioTrack` — so switching to **Root Loopback** captures them cleanly with zero speaker leak and PLL-stabilized latency.

#### Why can't Zero-Root / Shizuku output native `192 kHz` or bypass Xiaomi XRING O1 ADSP?
- **Stock Android `r_submix` 48 kHz ceiling**: Non-Root `MediaProjection` routes through the system virtual `r_submix` HAL (capped at `48 kHz`), so `BitPerfect USB Bridge` locks clean integer divisors (`88.2/176.4 -> 44.1 kHz`, `96/192 -> 48.0 kHz`). Non-Root `LSPatch` cannot be used with Apple Music because APK re-signing breaks FairPlay/Widevine DRM and `LSPatch` does not support Android 16/17.
- **Why XRING O1 direct-USB bypass requires Root**: Xiaomi's kernel bypass node `/sys/kernel/debug/audio_debug/audio_usb` is `root:root` (`0644`) inside Linux `debugfs`, which SELinux strictly blocks from both normal apps and `adb`/`Shizuku` (`uid=2000`). Only **BitPerfect Root DAC** with Root access can arm this kernel switch cleanly.

#### Why is there no sound in Non-Root USB Bridge?
1. **Phone System Media Volume is `0`**: Tap **Set 100%** in the app and adjust loudness using the **DAC Hardware Volume** slider.
2. **Root DAC LSPosed module still enabled on the same phone**: Disable the Root DAC LSPosed scope for that player (and force-stop the player) before testing Non-Root `USB Bridge`.

#### Language, Issue Diagnostics & Hardware Self-Test
- **Bilingual UI (EN / 中文)**: Auto-follows system language with instant top-right **`EN` / `中文`** toggle and `System / 中文 / English` selector in the **Device & SoC** tab.
- **One-Tap Sanitized Log (Issue)**: In the **Logs** tab, tap **Copy Sanitized (Issue)** to export a clean, privacy-redacted report ready to paste into GitHub Issues.
- **440 Hz Crystal Self-Test**: Built-in `-24 dBFS` double-precision C++ sine oscillator to verify `44.1 / 48 / 96 / 192 kHz` DAC hardware PLL lock independently of any player.

---

### 6. Technical Architecture (`v1.1.1`)
- **Multi-SoC Safe USB Engine (`C++17 + libusb 1.0.27`)**: Qualcomm two-stage takeover (`IF#2 -> 4 ms silent ISO -> IF#0`); non-Qualcomm offload-safe detach (`IF#0 -> 50 ms settle -> IF#0/IF#2`, zero illegal ISO `clear_halt`, zero `libusb_reset_device()`, `< 255 TRBs` single-segment xHCI ring); 3x per-channel hardware volume retry + post-`SET_INTERFACE` gain re-apply.
- **Self-Healing `4 MB` Lock-Free SPSC Ring Buffer & Constant-Offset PLL**: Auto-rebuffer gate holds clean digital silence on depletion until refilling safely (`min(65%, 240 ms)`), with live `[LATENCY-GUARD]` trim (`3 ms` de-click fade), `SCHED_FIFO` real-time scheduling (`USB_ISO`, `ROOT_CAP`, `ROOT_PIPE`), and tight `60% ± 3.5 ms` PLL lock in Root Loopback low-latency mode.
- **Xiaomi XRING O1 Root Kernel Bypass**: Reads/writes `/sys/kernel/debug/audio_debug/audio_usb` (`acore_client[+172]`), bypassing `xring_audio_asoc` IPC `0x84` so `xring_usb_adsp` never enters ADSP Host Mode; cleanly unbinds only `snd-usb-audio` (never `soc:xr_usb_adsp`) to hot-release already-plugged DACs.
- **HyperOS 60 s Silence-Kill Immunity (Zero Volume Mutation)**: Feeds an isolated, phase-continuous `15 Hz` pure infrasonic sine (`-50.5 dBFS`, exact integer period, zero DC offset) into the dummy `TYPE_BUILTIN_SPEAKER` / PAL DeepBuffer anchor plus a `110 ms` frozen-head safety net — zero audio leakage into the DAC stream (`-120.0 dBFS` silence floor) and zero system volume manipulation.

---

### 7. Build from Source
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

### 1. 双版本选型对照（均已更新至 `v1.1.1`）

本仓库包含两款独立 Android 14 – 17（`arm64-v8a`，**16 KB 页对齐**）发烧级 USB DAC 独占直通应用，共享自研 C++17 `libusb` 异步等时引擎与深海曜石黑 + 冰川青双语 UI：

| 特性对比 | **BitPerfect Root DAC `v1.1.1`** (`bitperfect-root-dac/`) | **BitPerfect USB Bridge `v1.1.1`** (`bitperfect-usb-bridge/`) |
| :--- | :--- | :--- |
| **应用包名** | `com.bitperfect.rootdac` | `com.bitperfect.usbbridge` |
| **权限要求** | **Root + LSPosed**（内置免 LSPosed 的 Root 零漏音环回引擎） | **完全免 Root**（纯手动）或 **Shizuku 无线调试 (`uid=2000`)** |
| **支持软件** | **全应用音乐 / 音声 / 音游**（全局自动追踪 / 指定单应用锁定） | **全应用音乐 / 音声 / 音游**（全局自动追踪 / 指定单应用锁定） |
| **音频截取层级** | 进程内 `AudioTrack` 源码直截（**绕过 `AudioFlinger`**）或 Root 环回 | `MediaProjection` 内部录屏捕获（位于 `AudioFlinger` 之后） |
| **支持采样率** | **真 1:1 源码直通 `44.1 / 48 / 88.2 / 96 / 176.4 / 192 / 384 kHz`** | **`44.1 kHz`**（`44.1/88.2/176.4k`）与 **`48.0 kHz`**（`48/96/192k`）整数分频 |
| **USB 传输位深** | 自动匹配原生（`16 / 24 / 32-bit`）、`24-bit`、`32-bit` | `24-bit (S24_3LE)` 或 `32-bit (S32_LE)` |
| **音游低延迟 & 缓冲** | **`40 / 60 ms` PLL 稳态锁相** + `150 / 300 / 400 ms` 分引擎独立记忆 | **`60 ms` 音游低延迟** + `150 / 250 / 400 ms` Hi-Fi 缓冲 |
| **受手机音量影响** | **不受影响**（彻底免疫系统音量缩放，手机静音 `0` 亦可正常播放） | **必须保持手机媒体音量满格 (`100% / 0 dB`)** |
| **小米玄戒 O1 支持** | **全自动 Root 内核 `debugfs` 旁路（免 Hub 直插原生 192kHz！）** | 默认锁定直插防死机（保留高风险解锁自测 / Hub 免责应急模式） |
| **内核实时调度** | Root `SCHED_FIFO` 全链路实时线程（`USB_ISO` + `ROOT_CAP` + `ROOT_PIPE`） | 高优先级用户态音频线程 + `4 MB` 零锁 SPSC 环形缓冲 |
| **隐私脱敏日志** | **一键复制脱敏日志（Issue 专用）**，自动隐藏非主流包名/MAC/IP/UID | **一键复制脱敏日志（Issue 专用）**，自动隐藏非主流包名/MAC/IP/UID |
| **适用人群** | 已 Root 玩家（含小米玄戒 O1）追求 **真 `24/32-bit 192 kHz`** 直通 | 未 Root 手机、希望绕过系统 48k 强制重采样的用户 |

> **直接下载正式安装包**：前往 [**GitHub Releases**](../../releases) 下载已编译签名的 **`v1.1.1`** 正式精简包（开启 R8 与 C++ `-O3` 优化，单包约 `4.0 MB`）。

---

### 2. `v1.1.1` 核心更新亮点

- **彻底根除澎湃 OS 60 秒静音回收卡顿（双版同步升级）**：将虚拟占位 Speaker / PAL DeepBuffer 保活信号全面升级为**相位连续 `15 Hz` 纯次声正弦波（`-50.5 dBFS`，完美整周期无直流偏置）**，彻底穿过系统重采样低通滤波器；该信号与 USB DAC 音频流完全物理隔离（真机实测静音底噪 `-120.0 dBFS`、连续 15 分钟 `44.1 / 48 / 192 kHz` 零卡顿零丢帧 `drift(+0/-0)`，且**不再改动系统媒体音量**，手机静音 `0` 同样稳如泰山）。
- **Apple Music LSPosed 延迟稳定与防堆积（Root 版）**：引入启动防抖稳态窗口、`65% / 240 ms` 复播蓄水上限、带 `3 ms` 淡入淡出防爆音的实时延迟裁剪（`[LATENCY-GUARD]`）与按帧比例漂移伺服，杜绝长时间听歌延迟越积越高。
- **Root 环回音游低延迟重构（Root 版）**：`AudioRecord` 内核缓冲直降 10 倍（`76800 B -> 7680 B`），改为 `5 ms` 单次原子管道转发，为 `ROOT_CAP` / `ROOT_PIPE` 同步提权至 Linux `SCHED_FIFO` 实时内核调度，配合 **`60% ± 3.5 ms` 紧锁相环（PLL）**彻底消除 50 秒周期 `±20 ms` 延迟锯齿漂移；新增 **`40 ms`** 极限档位并支持 LSPosed（默认 `300 ms`）与 Root 环回（默认 `60 ms`）独立记忆。
- **Shizuku 播中授权自动切频修复（无 Root 版）**：已开启直通后再点击「Shizuku 自动」完成授权时，无需重启直通即可自动探测 `r_submix` 并毫秒级切频追踪播放器真实采样率。
- **一键隐私脱敏 Issue 日志（双版内置）**：日志页新增 **「复制脱敏日志 (Issue)」** 与脱敏快照导出，自动屏蔽非主流应用名称/包名、MAC/IP/蓝牙名称及 UID/内存地址，反馈 Bug 更安心。

---

### 3. 环境要求与如实平台兼容表（`v1.1.1`）

- **系统要求**：Android 14 – Android 17（`arm64-v8a`），原生通过 Android 15–17 **16 KB 内存页对齐**（`0x4000`）。
- **外接硬件**：支持标准 USB Audio Class 1.0 / 2.0（UAC1/UAC2）的 Type-C 解码耳放小尾巴（已在水月雨 `MOONDROP Muse Dash & Quark2` 等小尾巴上深度实测）。

我们严格区分**已真机实测**与**实验性/未真机验证**平台，绝不虚标：

| 芯片平台 | **BitPerfect Root DAC `v1.1.1`** | **BitPerfect USB Bridge `v1.1.1`** |
| :--- | :--- | :--- |
| **高通骁龙 (Snapdragon)** | **已真机实测通过** | **已真机实测通过** |
| **小米玄戒 O1**（小米平板 7 Ultra） | **已真机实测通过**（免 Hub 直插自动内核 `debugfs` ADSP 旁路） | **已实测防护逻辑**（直插默认防死机锁定；外接 Hub 免责兼容） |
| **三星 Exynos** | **实验性支持（尚未在 Exynos Root 真机实测）** | **已真机实测通过**（纯无 Root 实测通过） |
| **联发科天玑 (Dimensity)** | **实验性支持（尚无真机实测）** | **实验性支持（尚无真机实测）** |
| **Google Tensor / 通用 ARM** | **实验性支持（尚无真机实测）** | **实验性支持（尚无真机实测）** |

*（如果你在天玑、已 Root 的三星 Exynos 或 Google Tensor 上测试，非常欢迎用应用内 **「复制脱敏日志 (Issue)」** 提 Issue 反馈！）*

---

### 4. 快速使用指南

#### 方案 A：BitPerfect Root DAC `v1.1.1`（Root + LSPosed · 真 24/32-bit 192 kHz）
1. 安装 `BitPerfect-Root-DAC-v1.1.1-arm64-v8a-release.apk`，并在 Magisk / KernelSU / APatch 中授予 **Root** 权限。
   - **小米玄戒 O1 用户**：无需任何手动命令或外接 Hub，App 启动会自动写入 `/sys/kernel/debug/audio_debug/audio_usb = 1`；即使先插小尾巴再开 App 也会自动释放 ADSP 切回纯净 xHCI，点「释放 DAC」自动还原系统默认音频。
2. **（LSPosed 真 192 kHz 直截模式）**：在 **LSPosed 管理器** 中启用 **BitPerfect Root DAC** -> 作用域勾选要接管的音乐/音声 App（Apple Music、YouTube Music、网易云、QQ 音乐、DLsite Sound 等）-> **强行停止目标 App 一次**。
3. **（Root 环回模式 · 免 LSPosed / 音游）**：将引擎切至 **「Root 环回」**，按需选择 **「全局自动追踪」** 或 **「指定单个 App」**，默认 **`60 ms`**（可选 **`40 ms`** 极限档位），借助全链路 `SCHED_FIFO` + 紧锁相环保持恒定延迟，便于在音游设置中精准微调判定偏移，全程零外放漏音。
4. 点击顶部 **后台无限制省电豁免**（小米澎湃 OS / ColorOS 必开）。
5. 插入 USB 小尾巴 -> 点击 **「启动源码直通」**，用应用内 **DAC 硬件音量滑块（`0.5 dB` 步进）** 调响度即可。

#### 方案 B：BitPerfect USB Bridge `v1.1.1`（免 Root / Shizuku 双模式）
- **纯无 Root 手动模式**：插入小尾巴并授权 -> 选全局或单应用 -> 按曲目选 **`44.1 kHz`** 或 **`48.0 kHz`** 基准 -> 点 **「启动直通」** 并允许录屏捕获 -> **保持手机系统媒体音量 100%**，用应用内 **DAC 硬件音量** 调节实际响度。
- **Shizuku 自动切频模式（免 Root）**：无线调试启动 Shizuku 并授权后切至 **「Shizuku 自动」**（播中授权亦可即时生效），自动追踪活跃播放器真实采样率并无缝切换 `44.1 / 48.0 kHz`。

---

### 5. 常见问题与避坑说明（必读）

#### 1. Apple Music 推荐设置（强烈建议核对）
- **音频质量 -> 无损音频**：开启（高解析度无损 `ALAC 最高 24-bit/192 kHz`）。
- **杜比全景声（Dolby Atmos）**：**建议关闭**（全景声会输出多声道空间音频并强制进入 48 kHz 管线，关闭后才能解锁纯正双声道 24-bit/192 kHz 源码）。
- **音量平衡（Sound Check）**：**建议关闭**，避免数字增益改动原始采样位深。
- **交叉渐入渐出（Crossfade）**：**强烈建议关闭**——打开后在上一首歌还没播完时，如果下一首曲目采样率不同（如 `44.1 kHz` 切 `96/192 kHz`），Apple Music 会提前创建并切换新音轨，导致 DAC 硬件提前强制切频，听起来会非常割裂、像歌曲结尾被强行打断。

#### 2. 为什么音游不能用 LSPosed，需要使用 Root 环回模式？
- 音乐播放器通常通过 Android Java `AudioTrack` 输出，因此 LSPosed 可在进入 `AudioFlinger` 前实现原生 192 kHz 源码直截；而绝大多数音游（Unity / FMOD / CRIWARE / Oboe 引擎）直接走底层 C++ `AAudio` / `OpenSL ES` 绕过了 Java `AudioTrack`，切换至 **Root 环回模式** 即可完美捕获并保持恒定低延迟。

#### 3. 为什么无 Root / Shizuku 不能直通 `192 kHz`，也不能实现玄戒 O1 免 Hub 直插？
- **Android 原生 `r_submix` 48 kHz 上限**：无 Root 内录受 `r_submix` HAL 48 kHz 限制，且免 Root `LSPatch` 重签名会破坏 Apple Music 的 FairPlay/Widevine DRM 并已停止维护。
- **玄戒 O1 内核开关权限限制**：小米玄戒内核的旁路节点 `/sys/kernel/debug/audio_debug/audio_usb` 属于 `root:root`（`0644`）且位于内核 `debugfs` 下，SELinux 严格禁止普通 App 和 `adb`/`Shizuku`（`uid=2000`）访问，因此只有拥有 Root 权限的 **BitPerfect Root DAC** 能够全自动启用。

#### 4. 为什么无 Root 版偶尔没声？
1. **手机系统媒体音量变成了 `0`**：点击应用内 **「一键满格」** 恢复 100%，只用下方 DAC 硬件音量调响度。
2. **同机开启了 Root 版的 LSPosed 作用域**：测试无 Root 版前请先在 LSPosed 中取消勾选目标播放器并重启一次。

#### 5. 双语切换、脱敏日志、版本升级与晶振自检
- **中英双语**：默认跟随系统语言，右上角 **`EN` / `中文`** 可一键切换。
- **一键脱敏反馈**：日志页点击 **「复制脱敏日志 (Issue)」** 可自动隐藏隐私包名与地址信息，直接粘贴提交 GitHub Issue。
- **签名与覆盖升级**：GitHub Releases 正式包使用统一正式签名密钥，可直接在 `v1.1.0` 或官方签名测试版上覆盖安装；如此前安装过 Debug 签名测试版，首次换装正式版需先卸载旧测试版一次（Root 版卸载重装后记得在 LSPosed 重新勾选作用域）。
- **440 Hz 硬件晶振自检**：底部「晶振自检」内置 `-24 dBFS` C++ 双精度正弦波，可独立校验 `44.1 / 48 / 96 / 192 kHz` 硬件锁频。

---

### 6. 开源协议
本项目基于 [MIT License](LICENSE) 开源；底层 USB 通信库在编译时由 CMake 自动拉取官方 [`libusb v1.0.27`](https://github.com/libusb/libusb)（LGPL-2.1）。
