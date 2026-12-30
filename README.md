<div align="center">

# BitPerfect Android DAC

**Exclusive UAC 1.0 / 2.0 USB DAC driver for Android 14–17**  
True 1:1 Bit-Perfect up to 32-bit/384 kHz (Root) · Zero-SRC 44.1/48 kHz (No-Root)

[![Release](https://img.shields.io/github/v/release/AnnChongS/BitPerfect-Android-DAC?style=flat-square&color=00B8D4)](https://github.com/AnnChongS/BitPerfect-Android-DAC/releases/latest)
[![Android](https://img.shields.io/badge/Android-14%E2%80%9317%20%7C%20arm64--v8a-3DDC84?style=flat-square)](https://github.com/AnnChongS/BitPerfect-Android-DAC/releases)
[![Page Size](https://img.shields.io/badge/Page%20Size-16%20KB%20Aligned-0288D1?style=flat-square)](https://github.com/AnnChongS/BitPerfect-Android-DAC/releases)
[![License](https://img.shields.io/github/license/AnnChongS/BitPerfect-Android-DAC?style=flat-square)](LICENSE)

[**English**](#english) · [**简体中文**](#简体中文) · [**Download APKs**](https://github.com/AnnChongS/BitPerfect-Android-DAC/releases)

</div>

---

## English

Two independent Android apps sharing a custom C++17 `libusb` UAC1/UAC2 engine:

| | **BitPerfect Root DAC `v1.2.1`** | **BitPerfect USB Bridge `v1.2.0`** |
| :--- | :--- | :--- |
| **Directory / Package** | [`bitperfect-root-dac/`](bitperfect-root-dac/) · `com.bitperfect.rootdac` | [`bitperfect-usb-bridge/`](bitperfect-usb-bridge/) · `com.bitperfect.usbbridge` |
| **Privileges** | **Root + LSPosed** (or Root Loopback without LSPosed) | **No Root** (Manual) or **Shizuku** (`uid=2000`) |
| **Sample Rates** | **1:1 Bit-Perfect `44.1 – 384 kHz`** (`16/24/32-bit`) | **Zero-SRC `44.1 / 48.0 kHz`** (`24/32-bit`) |
| **Capture Engines** | Pre-`AudioFlinger` LSPosed Direct + `40 ms` Root Loopback | `MediaProjection` + `60 ms` Game Mode |
| **Volume & Controls** | Screen-ON/OFF physical keys (`evdev`) · Per-DAC `-20 dB` · QS Tiles · USB Auto-Launch | Screen-ON Accessibility keys (phone locked 100%) · Per-DAC `-20 dB` · QS Tiles |
| **Xiaomi XRING O1** | **Auto kernel `debugfs` ADSP bypass** (Direct USB, no Hub) | Direct USB guarded against ADSP freeze (Hub allowed) |
| **Best For** | Rooted audiophiles wanting true `24/32-bit 192 kHz` | Unrooted phones wanting clean zero-SRC DAC output |

### Highlights

- **Pure C++17 `libusb` UAC1/UAC2 Engine** — Multi-SoC safe USB takeover, `16 KB` page-aligned, `SCHED_FIFO` (Root) / Android 14+ ADPF Anti-Freeze (No-Root), zero pops, built-in `440 Hz` crystal self-test.
- **Bit-Perfect + Smart Fallback SRC** — Strictly 1:1 zero-resampling whenever your DAC supports the track's native rate; automatically engages a 32-tap Blackman-Harris Sinc resampler only on fixed-rate dongles (e.g., `48 kHz`-only UAC 1.0).
- **Always-On Virtual-Clock Bypass (Root)** — Eliminates speaker hijacking, background silence kills, and multi-app handoff glitches in LSPosed Direct mode.
- **Ear-Safe & Convenient** — Per-DAC (`VID:PID`) volume memory with `-20.0 dB` safe first-plug start, physical volume key takeover with Glacier Cyan HUD, Quick Settings tiles, USB Auto-Start & Auto-Launch, and one-tap privacy-redacted Issue logs.

### Quick Start

**Root DAC (`v1.2.1`)**
1. Install the APK, grant **Root**, and allow **Unrestricted Background Battery** (XRING O1 auto-bypasses ADSP).
2. **LSPosed Direct (`192 kHz`)**: Enable the module in LSPosed / Vector → check your music apps (Android-on-PC `userId 10`: `<package>/10`) → **force-stop** them once.
3. **Root Loopback (Rhythm Games / Spotify)**: Switch to **Root Loopback** or tap the **`40ms Game Mode`** QS tile. Plug in your DAC and play.  
   *(Upgrading to `v1.2.1`? Force-stop hooked apps or reboot once to load hook `v2.2.3`.)*

**USB Bridge (`v1.2.0`, No-Root / Shizuku)**
1. Plug in your DAC → choose **Global Auto** or **Single App** → select `44.1` / `48.0 kHz` (or **Shizuku Auto**).
2. Tap **Start Bridge**, keep **phone media volume at 100%**, and control loudness via DAC Hardware Volume or optional Accessibility volume keys.

### Hardware Compatibility

| Platform | Root DAC `v1.2.1` | USB Bridge `v1.2.0` |
| :--- | :--- | :--- |
| **Qualcomm Snapdragon** (`SM8750`, `SM8650`, `Redmi Note 9S`) | Verified | Verified |
| **Xiaomi XRING O1** (`Pad 7 Ultra`, HyperOS Android 17) | Verified (Direct USB) | Guard Verified |
| **MediaTek Dimensity** (`MT6991` / Redmi K80 Ultra) | Verified | Untested |
| **Samsung Exynos** (One UI) | Untested | Verified (ADPF) |
| **`x86_64` Android 17 PC** (`CapivaOS` via `libndk_translation`) | Verified (`24-bit/192 kHz`) | Untested |
| **Google Tensor / Generic ARM** | Experimental | Experimental |

**Verified USB DACs**: MOONDROP Muse Dash & Quark2 · YULONG Audio DSD DAC · Shanling UA6 · FiiO KA5 · Hidizs S9 Pro · Generic AB13X (`48 kHz` UAC1).

### FAQ

- **Apple Music recommended settings**: Enable **Lossless**; disable **Dolby Atmos**, **Sound Check**, and **Crossfade** (prevents mid-song clock switches).
- **Unchecked apps in LSPosed Exclusive mode**: Because the DAC is claimed exclusively, apps not checked in LSPosed (e.g., YouTube) cannot output to the DAC and may stay silent, stutter, or fast-forward — check them in LSPosed or switch to **Root Loopback**.
- **Rhythm games & Spotify**: They output via native `AAudio` / `OpenSL ES` (bypassing Java `AudioTrack`), so use **Root Loopback** (`40 ms` mode).
- **Why No-Root caps at `48 kHz` / can't bypass XRING ADSP**: Stock `r_submix` is capped at `48 kHz`, and XRING's `/sys/kernel/debug/audio_debug/audio_usb` requires Root.

### Build from Source

Requires JDK 17+, Android SDK 36, NDK `27.0.12077973`, CMake `3.22.1` (`libusb v1.0.27` is fetched automatically).

```bash
cd bitperfect-root-dac   # or: cd bitperfect-usb-bridge
./gradlew assembleRelease
```

### Credits & License

- **`@cohuynhkien6969`** — PR #1 (*Auto-Start on USB Attach*), PR #5 (*Auto-Launch Selected App on USB Attach*), and Redmi Note 9S + FiiO KA5 testing.
- **`@dacap777-coder`** — `CapivaOS` x86_64 Android 17 (`libndk_translation` + Headless User `/10`) & Hidizs S9 Pro verification (Issue #3).
- **`@StarrySky37N`** — Meizu 21 Pro (ColorOS 17) + Shanling UA6 testing & feedback (Issue #2).
- **Community Testers** — MediaTek MT6991 + YULONG DSD DAC logs & log-sanitizer privacy hardening.

MIT License ([LICENSE](LICENSE)) · `libusb v1.0.27` (LGPL-2.1).

---

## 简体中文

本仓库包含两款独立的 Android 14–17（`arm64-v8a`，**16 KB 页对齐**）USB DAC 独占直通应用，共享自研 C++17 `libusb` UAC1/UAC2 引擎：

| | **BitPerfect Root DAC `v1.2.1`** | **BitPerfect USB Bridge `v1.2.0`** |
| :--- | :--- | :--- |
| **目录 / 包名** | [`bitperfect-root-dac/`](bitperfect-root-dac/) · `com.bitperfect.rootdac` | [`bitperfect-usb-bridge/`](bitperfect-usb-bridge/) · `com.bitperfect.usbbridge` |
| **权限要求** | **Root + LSPosed**（内置免 LSPosed 的 Root 环回） | **免 Root**（纯手动）或 **Shizuku**（`uid=2000`） |
| **采样率 / 位深** | **真 1:1 源码 `44.1 – 384 kHz`**（`16/24/32-bit`） | **整数零重采样 `44.1 / 48.0 kHz`**（`24/32-bit`） |
| **音频引擎** | 绕过 `AudioFlinger` 的 LSPosed 直截 + `40 ms` Root 环回 | `MediaProjection` 内录 + `60 ms` 音游模式 |
| **音量与快捷控制** | 亮屏/熄屏物理音量键 · 按设备 `-20 dB` 记忆 · 磁贴 · 插入自启 | 亮屏无障碍物理键（手机锁 100%）· 按设备 `-20 dB` 记忆 · 磁贴 |
| **小米玄戒 O1** | **全自动内核 `debugfs` ADSP 旁路**（免 Hub 直插） | 直插防死机锁定（外接 Hub 免责兼容） |
| **适用场景** | 已 Root 玩家追求真 `24/32-bit 192 kHz` 源码直通 | 未 Root 手机追求纯净无重采样 USB 小尾巴输出 |

### 核心特性

- **纯 C++17 `libusb` 异步等时引擎** — 多平台安全接管、`16 KB` 页对齐、`SCHED_FIFO` 实时调度（Root）/ Android 14+ ADPF 抗冻结（无 Root），内置 `440 Hz` 硬件晶振自检。
- **原生 1:1 直通 + 智能兜底重采样** — 小尾巴支持原生采样率时严格 1:1 零重采样；仅在定频小尾巴（如仅支持 `48 kHz` 的 UAC 1.0 设备）上自动启用 32-tap Blackman-Harris Sinc 高精度兜底，杜绝倍速变调。
- **常驻 `1.0x` 虚拟时钟旁路（Root 版）** — LSPosed 直截彻底告别外放抢占、后台静音断流与多应用切换卡死。
- **防炸耳与顺手体验** — 按小尾巴 `VID:PID` 独立记忆音量（新设备 `-20.0 dB` 安全起音）、物理音量键直控 + 冰川青浮窗、控制中心快捷磁贴、插拔自动直通/自启播放器，以及一键隐私脱敏 Issue 日志。

### 快速开始

**BitPerfect Root DAC（`v1.2.1`）**
1. 安装 APK、授予 **Root** 权限，并在系统设置中设为**后台无限制**（玄戒 O1 会自动开启内核 ADSP 旁路）。
2. **LSPosed 直截（`192 kHz`）**：在 LSPosed / Vector 中启用模块 → 勾选音乐 App（PC 多用户按 `<包名>/10`）→ **强行停止目标 App 一次**。
3. **Root 环回（音游 / Spotify）**：切换至 **Root 环回** 或下拉点 **`40ms 音游模式`** 磁贴，插上小尾巴即可播放。  
   *（升级到 `v1.2.1` 后，请强行停止已勾选 App 或重启一次以加载 `v2.2.3` 钩子。）*

**BitPerfect USB Bridge（`v1.2.0` · 免 Root / Shizuku）**
1. 插入小尾巴 → 选择**全局自动**或**指定单应用** → 选 `44.1` / `48.0 kHz`（或启用 **Shizuku 自动**）。
2. 点击**启动直通**，**保持手机媒体音量 100%**，使用 DAC 硬件音量滑块或可选无障碍物理音量键调节响度。

### 实测兼容表

| 芯片平台 | Root DAC `v1.2.1` | USB Bridge `v1.2.0` |
| :--- | :--- | :--- |
| **高通骁龙**（`SM8750`、`SM8650`、`Redmi Note 9S`） | 已真机验证 | 已真机验证 |
| **小米玄戒 O1**（小米平板 7 Ultra，澎湃 OS Android 17） | 已真机验证（免 Hub 直插） | 已验证防死机锁定 |
| **联发科天玑**（`MT6991` / Redmi K80 至尊版） | 已真机验证 | 暂未实测 |
| **三星 Exynos**（One UI） | 暂未实测 | 已真机验证（ADPF） |
| **`x86_64` Android 17 PC**（`CapivaOS` · `libndk_translation`） | 已真机验证（`24-bit/192 kHz`） | 暂未实测 |
| **Google Tensor / 通用 ARM** | 实验性支持 | 实验性支持 |

**已实测 USB 小尾巴 / 解码器**：水月雨 Muse Dash & Quark2 · 玉龙 YULONG DSD DAC · 山灵 UA6 · 飞傲 FiiO KA5 · 海帝思 Hidizs S9 Pro · 通用 AB13X（`48 kHz` UAC1）。

### 常见问题

- **Apple Music 推荐设置**：开启**无损音频**；关闭**杜比全景声**、**音量平衡**和**交叉淡入淡出**（避免切歌中途提前锁频）。
- **LSPosed 独占模式下未勾选的应用**：由于 USB DAC 已被独占接管，未勾选进 LSPosed 的视频/其他应用（如 YouTube）无法经小尾巴出声，可能无声、卡顿或倍速——需要声音时请勾选进 LSPosed 或切换至 **Root 环回**。
- **为什么音游和 Spotify 要走 Root 环回？** 它们走原生 C++ `AAudio` / `OpenSL ES`（绕过 Java `AudioTrack`），切至 **Root 环回**（`40 ms` 模式）即可零漏音捕获。
- **为什么无 Root 版上限 `48 kHz` 且不支持玄戒 O1 直插？** 系统 `r_submix` 上限为 `48 kHz`，玄戒内核旁路节点 `/sys/kernel/debug/audio_debug/audio_usb` 仅允许 Root 访问。

### 社区致谢与协议

- **`@cohuynhkien6969`** — 贡献 PR #1（插入 USB 自动启动直通）、PR #5（插入 USB 自动拉起指定 App），并完成 Redmi Note 9S + 飞傲 KA5 实测。
- **`@dacap777-coder`** — 完成 `CapivaOS` x86_64 Android 17（`libndk_translation` + Headless 多用户 `/10`）与 Hidizs S9 Pro 实测（Issue #3）。
- **`@StarrySky37N`** — 完成魅族 21 Pro（ColorOS 17）+ 山灵 UA6 实测与反馈（Issue #2）。
- **社区测试与审查伙伴** — 提供天玑 MT6991 + 玉龙 DSD DAC 诊断日志，以及本地路径隐私脱敏建议。

基于 [MIT License](LICENSE) 开源；编译时由 CMake 自动拉取 [`libusb v1.0.27`](https://github.com/libusb/libusb)（LGPL-2.1）。
