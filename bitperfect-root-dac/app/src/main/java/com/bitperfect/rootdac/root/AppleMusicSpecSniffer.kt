package com.bitperfect.rootdac.root

import android.content.Context
import android.content.pm.PackageManager
import android.os.Process
import com.bitperfect.rootdac.capture.InstalledAppScanner
import com.topjohnwu.superuser.Shell
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

data class DetectedAudioSpec(
    val sampleRate: Int,
    val bitDepth: Int = 24,
    val rawFormatName: String = "FormatInfo(24-bit S24_3LE)",
    val detectionSource: String = "dumpsys audio",
    val piid: Long = 0L,
    val uid: Int = -1,
    val packageName: String? = null,
    val appLabel: String? = null
) {
    fun sameAudioParams(other: DetectedAudioSpec?): Boolean {
        return other != null && sampleRate == other.sampleRate && bitDepth == other.bitDepth
    }
}

data class RemoteSubmixProfile(
    val supportedRates: Set<Int> = setOf(44100, 48000),
    val maxRate: Int = 48000,
    val formatSummary: String = "PCM_16_BIT"
) {
    val rawSummary: String
        get() = "$formatSummary · max ${maxRate / 1000} kHz (${supportedRates.sorted().joinToString("/") { "${it / 1000}k" }})"

    /**
     * Resolves the highest-fidelity native r_submix sample rate for a given source rate.
     * - If r_submix natively supports sourceRate, returns sourceRate directly (100% Zero-SRC).
     * - If sourceRate exceeds r_submix's native ceiling, maps by EXACT integer divisor
     *   (192k/96k -> 48k, 176.4k/88.2k -> 44.1k) so RecordThread never performs blurry upsampling.
     */
    fun resolveCaptureSampleRate(sourceRate: Int): Pair<Int, Boolean> {
        if (sourceRate in supportedRates) {
            return sourceRate to true
        }
        val is441Family = (sourceRate % 44100 == 0)
        val sameFamilyHighest = supportedRates
            .filter { r -> if (is441Family) (r % 44100 == 0) else (r % 48000 == 0) }
            .filter { it <= sourceRate }
            .maxOrNull()
        if (sameFamilyHighest != null) {
            return sameFamilyHighest to false
        }
        val highestUnder = supportedRates.filter { it <= sourceRate }.maxOrNull()
        return (highestUnder ?: maxRate) to false
    }
}

data class SnifferStatus(
    val running: Boolean = false,
    val trackedUid: Int = -1,
    val trackedPackage: String = "",
    val trackedPids: List<Int> = emptyList(),
    val isPlaying: Boolean = false,
    val currentSpec: DetectedAudioSpec? = null,
    val isoSchedFifoActive: Boolean = false,
    val isoSchedTid: Int = 0
)

/**
 * Universal Multi-Player Root Spec Sniffer & Kernel RT Scheduler (Android 14-17).
 *
 * - Supports BOTH Global Auto-Track (`targetUid == null`, monitors ANY active music/audio/game app
 *   via `dumpsys audio`) AND Single-App Lock (`targetUid > 0`).
 * - Dynamically whitelists active player packages against OEM background freezer / Doze via `libsu`.
 * - Elevates the native USB ISO streaming thread to Linux `SCHED_FIFO` priority 50 via `chrt`.
 */
class AppleMusicSpecSniffer(
    context: Context,
    private val onLog: (level: Int, msg: String) -> Unit
) {
    companion object {
        const val APPLE_MUSIC_PKG = "com.apple.android.music"
        private const val POLL_INTERVAL_MS = 800L
        private const val FIXED_TARGET_BIT_DEPTH = 24

        private val FORMAT_INFO_SRATE_REGEX = Regex("""FormatInfo\{[^}]*sampleRate=(\d+)""")
        private val PIID_REGEX = Regex("""piid:(\d+)""")
        private val UID_PID_REGEX = Regex("""u/pid:(\d+)/(\d+)""")
        private val VALID_RATES = setOf(
            44100, 48000, 88200, 96000, 176400, 192000, 352800, 384000
        )
        private val IGNORED_USAGES = listOf(
            "USAGE_NOTIFICATION",
            "USAGE_ALARM",
            "USAGE_VOICE_COMMUNICATION",
            "USAGE_ASSISTANCE_SONIFICATION",
            "USAGE_ASSISTANCE_NAVIGATION",
            "USAGE_ASSISTANT"
        )
    }

    private val appContext = context.applicationContext
    private val selfUid = Process.myUid()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val whitelistedPackages = ConcurrentHashMap.newKeySet<String>()
    private var pollJob: Job? = null

    private val _status = MutableStateFlow(SnifferStatus())
    val status: StateFlow<SnifferStatus> = _status.asStateFlow()

    fun resolvePackageUid(pkg: String): Int {
        try {
            val info = appContext.packageManager.getApplicationInfo(pkg, 0)
            if (info.uid > 0) return info.uid
        } catch (_: PackageManager.NameNotFoundException) {
        } catch (_: Exception) {
        }
        val safePkg = pkg.replace("'", "")
        val res = Shell.cmd(
            "stat -c %u /data/data/$safePkg 2>/dev/null || " +
                "dumpsys package $safePkg | grep -m1 -E 'userId=|appId=' | sed 's/[^0-9]//g'"
        ).exec()
        val uidStr = res.out.firstOrNull { it.trim().all(Char::isDigit) && it.trim().isNotEmpty() }?.trim()
        return uidStr?.toIntOrNull() ?: -1
    }

    /**
     * Dynamically applies Root Doze & AppOps background exemption for our app plus any active/selected
     * music or rhythm-game packages (deduplicated per session).
     */
    fun applyRootBackgroundKeepAlive(extraPackages: List<String> = emptyList()) {
        scope.launch {
            val targets = buildList {
                if (whitelistedPackages.add(appContext.packageName)) {
                    add(appContext.packageName)
                }
                for (raw in extraPackages) {
                    val clean = raw.trim()
                    if (clean.isNotEmpty() && !clean.contains(' ') && whitelistedPackages.add(clean)) {
                        add(clean)
                    }
                }
            }
            if (targets.isEmpty()) return@launch
            val joined = targets.joinToString(" ")
            val cmd = """
                for P in $joined; do
                    dumpsys deviceidle whitelist +${'$'}P >/dev/null 2>&1 || true
                    cmd appops set ${'$'}P RUN_IN_BACKGROUND allow >/dev/null 2>&1 || true
                    cmd appops set ${'$'}P RUN_ANY_IN_BACKGROUND allow >/dev/null 2>&1 || true
                    am set-standby-bucket ${'$'}P active >/dev/null 2>&1 || true
                done
            """.trimIndent()
            val res = Shell.cmd(cmd).exec()
            if (res.isSuccess) {
                onLog(1, "✓ Root 后台常驻白名单已生效: ${targets.joinToString(", ")}")
            }
        }
    }

    /**
     * One-shot Root verification against `dumpsys audio`: detects whether Android's per-device
     * Built-in Speaker route STILL reports `mutedState:streamVolume`/`portVolume` for the active
     * LSPosed track (which causes Xiaomi HyperOS AudioFlinger `AT::remove` at exactly 60.0s).
     * Returns true if `PortMuted` was detected and silently raised to step 1 (`flags = 0`).
     */
    fun checkAndClearSpeakerPortMutedViaRoot(uid: Int): Boolean {
        val uidFilter = if (uid > 0) " | grep \"u/pid:$uid/\"" else ""
        val probeCmd =
            "dumpsys audio | grep \"state:started\"$uidFilter | grep -E \"streamVolume|portVolume\""
        val res = Shell.cmd(probeCmd).exec()
        val mutedHit = res.out.any { it.contains("streamVolume") || it.contains("portVolume") }
        if (!mutedHit) return false
        Shell.cmd(
            "cmd media_session volume --stream 3 --set 1 >/dev/null 2>&1 || " +
                "media volume --stream 3 --set 1 >/dev/null 2>&1 || true"
        ).exec()
        return true
    }

    /**
     * Queries `dumpsys media.audio_policy` once to inspect the true native sample rates & format
     * supported by this ROM's `r_submix` HAL.
     */
    fun probeRemoteSubmixProfile(): RemoteSubmixProfile {
        val cmd = "dumpsys media.audio_policy | grep -iA 10 '\"r_submix input\"'"
        val res = Shell.cmd(cmd).exec()
        if (!res.isSuccess || res.out.isEmpty()) {
            return RemoteSubmixProfile()
        }

        val rates = linkedSetOf<Int>()
        val formats = linkedSetOf<String>()
        val numRegex = Regex("""\b(\d{4,6})\b""")
        val fmtRegex = Regex("""AUDIO_FORMAT_[A-Z0-9_]+""")

        for (line in res.out) {
            if (line.contains("sampling rates:", ignoreCase = true)) {
                numRegex.findAll(line).forEach { m ->
                    val r = m.groupValues[1].toIntOrNull()
                    if (r != null && r in 8000..768000) {
                        rates.add(r)
                    }
                }
            }
            fmtRegex.findAll(line).forEach { m ->
                formats.add(m.value.removePrefix("AUDIO_FORMAT_"))
            }
        }

        if (rates.isEmpty()) {
            return RemoteSubmixProfile()
        }
        val profile = RemoteSubmixProfile(
            supportedRates = rates,
            maxRate = rates.maxOrNull() ?: 48000,
            formatSummary = if (formats.isEmpty()) "PCM_16_BIT" else formats.joinToString("/")
        )
        onLog(
            1,
            "检测到系统 r_submix HAL 原生能力: 格式=${profile.formatSummary}, 采样率=${profile.supportedRates.sorted()} Hz " +
                "(上限 ${profile.maxRate} Hz)"
        )
        return profile
    }

    /**
     * Uses persistent libsu Root shell to elevate a native/audio thread TID to kernel SCHED_FIFO.
     */
    fun elevateThreadToSchedFifo(tid: Int, priority: Int, label: String, isIsoThread: Boolean = false) {
        if (tid <= 0) return
        scope.launch {
            val cmd = "(chrt -f -p $tid $priority 2>/dev/null || " +
                "toybox chrt -f -p $tid $priority 2>/dev/null || " +
                "chrt -f -p $priority $tid 2>&1) && " +
                "(chrt -p $tid 2>&1 || toybox chrt -p $tid 2>&1)"
            val res = Shell.cmd(cmd).exec()
            val outJoined = (res.out + res.err).joinToString(" | ").trim()
            val fifoConfirmed = outJoined.contains("SCHED_FIFO", ignoreCase = true)
            if (fifoConfirmed) {
                onLog(1, "✓ Root SCHED_FIFO 已生效 [$label tid=$tid, prio=$priority]: $outJoined")
            } else {
                onLog(2, "Root chrt 提权未确认 [$label tid=$tid]: $outJoined")
            }
            if (isIsoThread) {
                _status.value = _status.value.copy(
                    isoSchedFifoActive = fifoConfirmed,
                    isoSchedTid = tid
                )
            }
        }
    }

    fun clearIsoSchedStatus() {
        _status.value = _status.value.copy(isoSchedFifoActive = false, isoSchedTid = 0)
    }

    fun start(
        targetUid: Int? = null,
        onStableSpecChanged: (DetectedAudioSpec) -> Unit
    ) {
        stop()
        val lockedUid = targetUid?.takeIf { it > 0 }

        pollJob = scope.launch {
            val scopeDesc = lockedUid?.let { "单应用 UID=$it" } ?: "全应用自动追踪"
            onLog(
                1,
                "Root 通用嗅探守护进程已启动 ($scopeDesc, 仅 dumpsys audio, 周期=${POLL_INTERVAL_MS}ms)"
            )
            _status.value = _status.value.copy(
                running = true,
                trackedUid = lockedUid ?: -1
            )

            var pendingSpec: DetectedAudioSpec? = null
            var stableCount = 0
            var lastEmittedSpec: DetectedAudioSpec? = null
            var lastPlayingState = false

            while (isActive) {
                try {
                    val probe = probeDumpsysAudioOnce(lockedUid)
                    if (probe.isPlaying != lastPlayingState) {
                        lastPlayingState = probe.isPlaying
                        val appLabel = probe.spec?.appLabel ?: probe.spec?.packageName ?: "目标应用"
                        onLog(
                            1,
                            if (probe.isPlaying) "检测到 [$appLabel] 处于活跃播放状态 (PIDs=${probe.pids})"
                            else "当前媒体/音游处于暂停或待机状态"
                        )
                    }

                    val detected = probe.spec
                    if (detected != null) {
                        if (detected.sameAudioParams(pendingSpec) && detected.uid == pendingSpec?.uid) {
                            stableCount++
                        } else {
                            pendingSpec = detected
                            stableCount = 1
                        }

                        val readyToEmit = (lastEmittedSpec == null) || (stableCount >= 2)
                        val changed = !detected.sameAudioParams(lastEmittedSpec) || detected.uid != lastEmittedSpec?.uid
                        if (readyToEmit && changed) {
                            lastEmittedSpec = detected
                            val appTag = detected.appLabel ?: detected.packageName ?: "UID=${detected.uid}"
                            onLog(
                                1,
                                "★ 嗅探到活跃音源 [$appTag]: ${detected.sampleRate} Hz (piid=${detected.piid})"
                            )
                            if (!detected.packageName.isNullOrBlank()) {
                                applyRootBackgroundKeepAlive(listOf(detected.packageName))
                            }
                            _status.value = _status.value.copy(
                                running = true,
                                trackedUid = detected.uid,
                                trackedPackage = detected.packageName.orEmpty(),
                                trackedPids = probe.pids,
                                isPlaying = true,
                                currentSpec = detected
                            )
                            onStableSpecChanged(detected)
                        } else {
                            _status.value = _status.value.copy(
                                running = true,
                                trackedUid = detected.uid,
                                trackedPackage = detected.packageName.orEmpty(),
                                trackedPids = probe.pids,
                                isPlaying = probe.isPlaying
                            )
                        }
                    } else {
                        _status.value = _status.value.copy(
                            running = true,
                            trackedPids = probe.pids,
                            isPlaying = probe.isPlaying
                        )
                    }
                } catch (e: Exception) {
                    onLog(2, "Root dumpsys audio 轮询异常: ${e.message}")
                }

                delay(POLL_INTERVAL_MS)
            }
        }
    }

    fun stop() {
        pollJob?.cancel()
        pollJob = null
        _status.value = _status.value.copy(running = false)
    }

    fun dumpDiagnosticSnapshot(
        headerLine: String = "",
        targetUid: Int? = null,
        onReady: ((String) -> Unit)? = null
    ) {
        scope.launch {
            val uidFilter = targetUid?.takeIf { it > 0 }
            val audioGrep = if (uidFilter != null) {
                "dumpsys audio | grep \"u/pid:$uidFilter/\""
            } else {
                "dumpsys audio | grep -E \"state:started|AudioPlaybackConfiguration\" | tail -n 20"
            }
            val cmd = """
                echo "--- dumpsys audio ---"
                $audioGrep
                echo "--- dumpsys media.audio_flinger (threads/submix/underrun) ---"
                dumpsys media.audio_flinger | grep -iE "Output thread|Input thread|Duplicating|submix|Sample rate|HAL frame|Frame count|Standby|underrun|Active tracks" | head -n 45
                echo "--- recent audioserver / LSPosed / USB logcat ---"
                logcat -d -t 300 | grep -iE "BP_LspHook|submix|audioflinger|audiotrack|underrun|overrun|AudioPolicy" | tail -n 25
            """.trimIndent()
            val res = Shell.cmd(cmd).exec()
            val sb = StringBuilder(4096)
            sb.append("========== BitPerfect Root DAC 诊断快照 ==========\n")
            if (headerLine.isNotBlank()) {
                sb.append(headerLine).append('\n')
            }
            onLog(1, "========== Root 嗅探与 audioserver 诊断快照 ==========")
            res.out.forEach { line ->
                sb.append(line).append('\n')
                onLog(0, line)
            }
            if (res.err.isNotEmpty()) {
                res.err.forEach { errLine ->
                    sb.append("stderr: ").append(errLine).append('\n')
                    onLog(2, "stderr: $errLine")
                }
            }
            sb.append("====================================================")
            onLog(1, "====================================================")
            onReady?.invoke(sb.toString())
        }
    }

    private data class ProbeResult(
        val pids: List<Int>,
        val isPlaying: Boolean,
        val spec: DetectedAudioSpec?
    )

    private fun probeDumpsysAudioOnce(lockedUid: Int?): ProbeResult {
        val cmd = if (lockedUid != null && lockedUid > 0) {
            "dumpsys audio | grep \"u/pid:$lockedUid/\""
        } else {
            "dumpsys audio | grep \"state:started\""
        }

        val result = Shell.cmd(cmd).exec()
        if (!result.isSuccess || result.out.isEmpty()) {
            return ProbeResult(emptyList(), false, null)
        }

        val pids = linkedSetOf<Int>()
        var bestSpec: DetectedAudioSpec? = null
        var anyStarted = false

        for (rawLine in result.out) {
            if (!rawLine.contains("state:started")) continue
            val uidPidMatch = UID_PID_REGEX.find(rawLine) ?: continue
            val uid = uidPidMatch.groupValues[1].toIntOrNull() ?: continue
            val pid = uidPidMatch.groupValues[2].toIntOrNull() ?: 0

            if (lockedUid != null) {
                if (uid != lockedUid) continue
            } else {
                // Global Auto-Track: exclude our own app and low system UIDs (<10000)
                if (uid == selfUid || uid < Process.FIRST_APPLICATION_UID) continue
                if (IGNORED_USAGES.any { rawLine.contains(it, ignoreCase = true) }) continue
            }

            anyStarted = true
            if (pid > 0) pids.add(pid)

            val rateMatch = FORMAT_INFO_SRATE_REGEX.find(rawLine) ?: continue
            val sampleRate = rateMatch.groupValues[1].toIntOrNull() ?: continue
            if (sampleRate !in VALID_RATES) continue

            val piid = PIID_REGEX.find(rawLine)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
            val resolved = InstalledAppScanner.resolveUidToApp(appContext, uid)
            val candidate = DetectedAudioSpec(
                sampleRate = sampleRate,
                bitDepth = FIXED_TARGET_BIT_DEPTH,
                rawFormatName = "FormatInfo(sampleRate=$sampleRate)",
                detectionSource = "dumpsys audio",
                piid = piid,
                uid = uid,
                packageName = resolved?.packageName,
                appLabel = resolved?.label
            )

            // Prefer the newest active AudioTrack (highest piid)
            if (bestSpec == null || candidate.piid >= bestSpec.piid) {
                bestSpec = candidate
            }
        }

        return ProbeResult(
            pids = pids.toList(),
            isPlaying = anyStarted,
            spec = bestSpec
        )
    }
}
