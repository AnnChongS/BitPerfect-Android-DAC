# BitPerfect Root DAC

[English](#english) | [中文说明](#中文说明)

---

## English

**BitPerfect Root DAC (`v1.1.0`)** is an audiophile **Root + LSPosed** native `16/24/32-bit`, `44.1 kHz – 192 kHz` (up to `384 kHz`) true **1:1 Bit-Perfect** USB Audio Class 1.0/2.0 (UAC1/UAC2) DAC driver for **Android 14 – 17** (`arm64-v8a`, **16 KB page-size aligned**), supporting **all music, audio, and rhythm-game apps** (`Global Auto-Track` & searchable `Single-App Lock`).

### What's New in `v1.1.0`
1. **Xiaomi XRING O1 Direct-USB Root ADSP Bypass (No Hub Needed)**:
   - Automatically detects Xiaomi XRING SoCs and arms the kernel `debugfs` bypass switch (`/sys/kernel/debug/audio_debug/audio_usb = 1`), preventing `xring_audio_asoc` from handing direct-plugged USB DACs over to ADSP Host Mode (`start adsp host`).
   - Even if you plug in the USB DAC *before* opening the app, it automatically releases the DAC from ADSP via a safe `snd-usb-audio` unbind + re-enumeration without needing to unplug (never touching `soc:xr_usb_adsp`), and cleanly restores factory HyperOS audio (`audio_usb = 0`) when you tap **Release DAC**.
2. **Universal Multi-App Support (Global & Single-App Lock)**:
   - **LSPosed In-Process Direct Engine (`192 kHz / 384 kHz` True Bit-Perfect)**: Check any music or audio apps in LSPosed Manager (Apple Music, YouTube Music, NetEase Cloud Music, QQ Music, Tidal, Qobuz, DLsite Sound, etc.) to intercept raw PCM pre-`AudioFlinger` over `127.0.0.1:39528`.
   - **Root AudioPolicy Loopback Engine (No LSPosed · Zero Speaker Leak)**: Captures `USAGE_MEDIA` + `USAGE_GAME` + `USAGE_UNKNOWN` via privileged `ROUTE_FLAG_LOOP_BACK` (`AudioMixingRule.Builder.excludeMixRule`) — supports all apps and rhythm games without LSPosed, automatically muting the built-in speaker.
3. **60 ms Rhythm-Game Low-Latency + Self-Healing SPSC Buffer (`300 ms / 75%`)**:
   - Select **`60 ms`** for rhythm games (`Phigros`, `Arcaea`, `Muse Dash`, `Project SEKAI`, etc.) or **`150 / 250 / 300 / 400 ms`** for Hi-Fi anti-jitter playback.
   - New lock-free **auto-rebuffer gate** inside `UsbIsoStreamer`: if an OS hiccup or DeepBuffer burst ever depletes the ring buffer, USB output holds clean digital silence (keeping the DAC PLL locked with zero pops) until the cushion refills to `75%`, eliminating sawtooth underrun loops. Raising the buffer preset live also tops up the buffer immediately.
4. **Anti-Speaker-Blast & Anti-0dB-Ear-Blast Shields**:
   - Sends `KEYCODE_MEDIA_PAUSE` when stopping/disconnecting to prevent accidental speaker playback.
   - Hardware FeatureUnit volume retries `3x` per channel and automatically re-applies your target dB *after* every `SET_INTERFACE` sample-rate / bit-depth switch so volume never jumps back to `0.0 dB`.

### Platform Verification Status (Honest Matrix)
| SoC Platform | Root DAC `v1.1.0` Status | Notes |
| :--- | :--- | :--- |
| **Qualcomm Snapdragon** | **Verified on Real Hardware** | PAL DeepBuffer clock anchor + two-stage zero-reset USB takeover. |
| **Xiaomi XRING O1** | **Verified on Real Hardware** | Verified on Xiaomi Pad 7 Ultra (`OS4.0.6.0`, Android 17): direct-USB Root `debugfs` ADSP bypass works without a USB Hub. |
| **MediaTek Dimensity** | **Experimental (Untested on Physical Root Device)** | Uses universal offload-safe USB detach + single-segment xHCI ring (`< 255 TRBs`). Community feedback & logs welcome. |
| **Samsung Exynos** | **Experimental (Root Edition Untested)** | *Non-Root `USB Bridge` was verified on Exynos; Root edition shares the same C++ USB engine but has not been physically tested on a rooted Exynos phone yet.* |
| **Google Tensor / Generic ARM** | **Experimental (Untested)** | Standard universal offload-safe USB path. Community feedback & logs welcome. |

### Quick Setup
1. Install the APK and grant **Root** permission in Magisk / KernelSU / APatch.
2. *(For True 192 kHz Bit-Perfect)*: Open **LSPosed Manager**, enable **BitPerfect Root DAC**, check your target music/audio apps (e.g. **Apple Music**, **YouTube Music**, **DLsite Sound**), and force-stop those apps once.
3. *(For Rhythm Games / No-LSPosed)*: Switch the in-app engine bar to **Root Loopback** (choose **Global Auto** or **Single App Lock**, and optionally select **`60 ms`** buffer).
4. Plug in your USB Type-C DAC, open **BitPerfect Root DAC**, and tap **Start Bridge**.

### Recommended Apple Music Settings
- **Lossless Audio**: **ON** (`Hi-Res Lossless ALAC up to 24-bit/192 kHz`).
- **Dolby Atmos**: **OFF** (Atmos forces multichannel 48 kHz processing; turning it OFF unlocks pure stereo 24-bit/192 kHz).
- **Sound Check**: **OFF** (avoids digital loudness normalization altering original samples).
- **Crossfade**: **OFF (Strongly Recommended)** — when Crossfade is enabled and the next track has a different sample rate (e.g. `44.1 kHz` -> `96/192 kHz`), Apple Music opens the next track's `AudioTrack` *before* the current song finishes, triggering an abrupt mid-song hardware clock switch that sounds like the ending was forcibly cut off.

### Building from Source
1. Requirements: JDK 17+, Android SDK Platform 36, Android NDK `27.0.12077973`, CMake `3.22.1`.
2. *(On Windows / macOS / x86_64 Linux)*: Comment out `android.aapt2FromMavenOverride` in `gradle.properties` if present.
3. Build APK:
   ```bash
   ./gradlew assembleRelease
   ```

---

## 中文说明

**BitPerfect Root DAC (`v1.1.0`)** 是一款面向 **Android 14 – 17**（`arm64-v8a`，原生 **16 KB 页对齐**）的 **Root + LSPosed 真 `16/24/32-bit` · `44.1 kHz – 192 kHz`（最高 `384 kHz`）1:1 Bit-Perfect** USB UAC1/UAC2 解码耳放独占直通应用，全面支持 **全应用音乐/音声/音游**（支持「全局自动追踪」与「指定单个 App 锁定」）。

### `v1.1.0` 核心新特性
1. **小米玄戒 O1（Xiaomi XRING O1）免 Hub 直插 Root 内核 ADSP 旁路**：
   - 基于玄戒真机闭源驱动分析，检测到玄戒平台后自动读写内核 `debugfs` 开关 `/sys/kernel/debug/audio_debug/audio_usb = 1`，跳过 ADSP 劫持，无需外接 USB Hub 即可直插 Type-C 小尾巴跑原生 `24/32-bit 192 kHz` 独占。
   - **先插耳机再开 App 也免拔插**：若打开应用前小尾巴已被 ADSP 接管，App 会安全解绑标准 `snd-usb-audio`（绝不触碰 `soc:xr_usb_adsp`）并在重枚举窗口维持 `audio_usb = 1` 自动切回纯净 ARM xHCI；点击「释放 DAC」时自动写回 `0` 完整恢复澎湃 OS 原厂音频。
2. **全应用双引擎（LSPosed 192kHz 直截 + Root 免 LSPosed 环回）**：
   - **LSPosed 进程内源码直截**：作用域支持勾选任意音乐/音声 App（Apple Music、YouTube Music、网易云、QQ 音乐、Tidal、Qobuz、DLsite Sound 等），在 `AudioFlinger` 之前零损耗直截原生 PCM。
   - **Root AudioPolicy 零漏音环回（免 LSPosed）**：通过 Root 级 `ROUTE_FLAG_LOOP_BACK` 同时捕获 `USAGE_MEDIA` + `USAGE_GAME` + `USAGE_UNKNOWN`，支持全局自动追踪（自动排除本应用）或单应用锁定，适配各类音游且手机内置扬声器零外放漏音。
3. **60 ms 音游低延迟 + 自愈式 SPSC 缓冲（默认 `300 ms / 75%`）**：
   - 新增 **`60 ms`** 音游低延迟档位，保留 **`150 / 250 / 300 / 400 ms`** Hi-Fi 抗抖动档位。
   - C++ `UsbIsoStreamer` 内置无锁**见底自动关闸蓄水自愈**：偶发抖动导致缓冲耗尽时，USB 保持静音锁频不断链，待水位重新蓄满至 `75%` 后无缝恢复，根治 `0 ms` 锯齿死循环；实时调大缓冲档位也会立即自动补水。
4. **防外放社死保护 & 防切频回弹 0 dB 炸耳保护**：
   - 停止或断开时自动发送 `KEYCODE_MEDIA_PAUSE` 防止外放；硬件音量写入失败自动 3 次重试，且每次切换采样率/位深（`SET_INTERFACE`）后强制二次复写目标 dB，防止音量回弹 `0.0 dB`。

### 芯片平台实测状态（如实说明）
| 芯片平台 | Root DAC `v1.1.0` 状态 | 说明 |
| :--- | :--- | :--- |
| **高通骁龙 (Snapdragon)** | **已真机实测通过** | 骁龙 PAL 护航 + 两阶段无重置 USB 接管。 |
| **小米玄戒 O1 (XRING O1)** | **已真机实测通过** | 已在小米平板 7 Ultra（`OS4.0.6.0` / Android 17）实测免 Hub 直插 + 自动 ADSP 旁路 + 192kHz 直通与 Root 环回。 |
| **联发科天玑 (Dimensity)** | **实验性支持（未真机实测）** | 采用通用 Offload 安全接管与单段 xHCI 环（`< 255 TRBs`），目前无天玑 Root 真机实测，欢迎提交日志反馈。 |
| **三星 Exynos** | **实验性支持（Root 版未实测）** | *无 Root 版 `USB Bridge` 已在 Exynos 实测通过；Root 版复用同套 C++ USB 引擎，但尚未在已 Root 的 Exynos 真机上验证。* |
| **Google Tensor / 通用 ARM** | **实验性支持（未真机实测）** | 走标准通用 Offload 安全接管路径，欢迎社区反馈。 |

### 快速使用
1. 安装 APK 并在 Magisk / KernelSU / APatch 中授予 **Root** 权限。
2. **（推荐 · 真 192kHz 直通）**：在 **LSPosed 管理器** 中启用本模块，勾选要接管的音乐/音声 App（如 Apple Music、YouTube Music、网易云、DLsite Sound 等），强行停止目标 App 一次。
3. **（免 LSPosed / 玩音游）**：界面顶部切至 **「Root 环回 (全应用/音游)」**，按需选择 **「全局自动追踪」** 或 **「指定单个 App」**，音游玩家可将缓冲切至 **`60 ms`**。
4. 插入 USB 小尾巴，打开本应用点击 **「启动源码直通」** 即可。

### Apple Music 推荐设置
- **无损音频**：开启（高解析度无损 `ALAC 最高 24-bit/192 kHz`）。
- **杜比全景声（Dolby Atmos）**：**建议关闭**（全景声会强制走多声道 48 kHz 管线）。
- **音量平衡（Sound Check）**：**建议关闭**，避免数字增益改动原始采样位深。
- **交叉渐入渐出（Crossfade）**：**强烈建议关闭**——开启后在上一首歌尚未播完时，如果下一首曲目采样率不同（例如 `44.1 kHz` 切 `96/192 kHz`），Apple Music 会提前创建并切换新音轨，导致 DAC 硬件晶振中途强制切频，听感会非常割裂、像结尾被强行打断。

### 源码编译
1. 环境要求：JDK 17+、Android SDK 36、NDK `27.0.12077973`、CMake `3.22.1`。
2. 在 Windows / macOS / x86_64 Linux 上编译前，若 `gradle.properties` 中存在 `android.aapt2FromMavenOverride` 请注释掉。
3. 执行构建：
   ```bash
   ./gradlew assembleRelease
   ```

## License
Released under the [MIT License](LICENSE).
