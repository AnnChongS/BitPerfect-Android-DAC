package com.bitperfect.rootdac.util

import android.os.Build

/**
 * Privacy-first diagnostic log sanitizer & compressor for public GitHub Issues.
 *
 * Preserves full USB/UAC/SoC/AudioFlinger technical diagnostics while redacting:
 *  - Non-mainstream third-party app labels & package names (consistently mapped to [App#N]/[pkg#N])
 *  - Bluetooth MAC addresses, custom BT device names, non-localhost IPs, emails, serial numbers
 *  - App UIDs (>= 10000), PIDs, kernel TIDs, AudioPolicy random registration hashes, heap pointers
 * Also folds long runs of steady [CAP-HEALTH] / [LSP-HEALTH] heartbeat lines while keeping all
 * error/underrun/drift-anomaly lines intact so logs paste cleanly into GitHub Issues.
 */
object IssueLogSanitizer {

    data class EnvironmentHeader(
        val edition: String,
        val versionName: String,
        val versionCode: Int,
        val socSummary: String,
        val dacSummary: String,
        val modeSummary: String
    )

    private val ALLOWED_PACKAGES = setOf(
        "com.apple.android.music",
        "com.google.android.apps.youtube.music",
        "com.google.android.youtube",
        "com.spotify.music",
        "com.aspiro.tidal",
        "com.qobuz.music",
        "com.netease.cloudmusic",
        "com.tencent.qqmusic",
        "com.kugou.android",
        "cn.kuwo.player",
        "com.amazon.mp3",
        "deezer.android.app",
        "com.maxmpz.audioplayer",
        "com.hiby.music",
        "com.fiio.music",
        "com.extreamsd.usbaudioplayerpro",
        "org.videolan.vlc",
        "com.foobar2000.foobar2000",
        "com.neutroncode.mp",
        "tv.danmaku.bili",
        "com.bilibili.app.in",
        "com.bitperfect.rootdac",
        "com.bitperfect.usbbridge",
        "com.android.shell",
        "com.android.systemui"
    )

    private val ALLOWED_PACKAGE_PREFIXES = listOf(
        "android.",
        "androidx.",
        "java.",
        "javax.",
        "kotlin.",
        "kotlinx.",
        "dalvik.",
        "libcore.",
        "com.android.",
        "com.bitperfect."
    )

    private val ALLOWED_APP_LABELS_LOWER = setOf(
        "apple music",
        "youtube music",
        "youtube",
        "spotify",
        "tidal",
        "qobuz",
        "netease cloud music",
        "网易云音乐",
        "qq music",
        "qq音乐",
        "酷狗音乐",
        "酷我音乐",
        "amazon music",
        "deezer",
        "poweramp",
        "hiby music",
        "fiio music",
        "uapp",
        "usb audio player pro",
        "vlc",
        "foobar2000",
        "neutron",
        "bilibili",
        "哔哩哔哩",
        "lsposed app",
        "bitperfect root dac",
        "bitperfect usb bridge",
        "global",
        "none",
        "unknown"
    )

    // Local user-storage file paths (prevents ROM logcat lines from leaking local song/folder names;
    // preserves kernel/system diagnostic paths such as /sys/kernel/debug/... and /dev/bus/usb/...)
    private val LOCAL_PATH_REGEX = Regex(
        """(?i)(?:file://)?(?:/storage/emulated/\d+/|/storage/[0-9A-F]{4}-[0-9A-F]{4}/|/sdcard/|/mnt/media_rw/|/data/media/\d+/)[^\s"'\)\],;<>]+"""
    )

    // Matches reverse-DNS package identifiers such as com.vendor.app or jp.co.studio.game
    private val PACKAGE_REGEX = Regex(
        """(?<![A-Za-z0-9_./-])(?:com|net|org|io|jp|cn|co|me|tv|app|de|fr|uk|kr|tw|ru|dev|xyz|gg|pro|music|audio)\.[A-Za-z][A-Za-z0-9_]*(?:\.[A-Za-z0-9_]+)+(?![A-Za-z0-9_])"""
    )

    private val MAC_REGEX = Regex("""\b(?:[0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}\b""")
    private val EMAIL_REGEX = Regex("""\b[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}\b""")
    private val IPV4_REGEX = Regex("""(?<![A-Za-z0-9_.])(\d{1,3}\.\d{1,3}\.\d{1,3}\.\d{1,3})(?![A-Za-z0-9_.])""")
    private val PTR_REGEX = Regex("""\bhandle=0x[0-9a-fA-F]{8,16}\b""")
    private val SERIAL_REGEX = Regex("""(?i)\b(serial(?:no|number)?\s*[=:]\s*)([A-Za-z0-9_-]{5,})""")
    private val BT_NAME_REGEX = Regex("""(?i)\b(mName|btName|bluetoothName|mDeviceName)\s*=\s*([^,\n\]]+?)(?=\s+[A-Za-z_][A-Za-z0-9_]*=|[,\]\n]|$)""")
    private val AUDIO_REG_REGEX = Regex("""\breg=-?\d+(:ap:[^\s,)]+)""")

    // UID / PID / TID redaction (keeps system UIDs < 10000 such as 0 / 1000 / 2000 and VID:PID intact)
    private val APP_UID_REGEX = Regex("""\b(UID=|uid=|excl=|SINGLE:)(\d{5,})\b""")
    private val UPID_REGEX = Regex("""\bu/pid:(\d{5,})/(\d+)\b""")
    private val PID_LIST_REGEX = Regex("""\bPIDs=\[[^\]]+\]""")
    private val PID_EQ_REGEX = Regex("""(?<!VID:)\b(PID=|pid=|tid=|daemonTid=|tid\s+)(\d+)\b""")
    private val CHRT_PID_REGEX = Regex("""\bpid\s+(\d+)'s\b""")

    // App-label patterns inside BitPerfect Kotlin log lines
    private val LABEL_PATTERNS = listOf(
        Regex("""(已锁定单应用目标:\s*)([^(\n]+?)(\s*\()"""),
        Regex("""(指定单个应用锁定\s*\()([^)\n]+?)(\))"""),
        Regex("""(检测到\s*\[)([^\]\n]+?)(\]\s*处于活跃播放状态)"""),
        Regex("""(嗅探到活跃音源\s*\[)([^\]\n]+?)(\]:)"""),
        Regex("""(===\s*硬件锁频:\s*\[)([^\]\n]+?)(\])"""),
        Regex("""(锁频完成:\s*)([^·\n]+?)(\s*·)"""),
        Regex("""(Single-App Lock\s*\()([^)\n]+?)(\))"""),
        Regex("""(Locked target app:\s*)([^(\n]+?)(\s*\()""")
    )

    private val HEALTH_LINE_REGEX = Regex("""\[(?:CAP|LSP)-HEALTH\]""")
    private val SPSC_MS_REGEX = Regex("""SPSC=([0-9]+(?:\.[0-9]+)?)/""")
    private val ERR_NONZERO_REGEX = Regex("""err=([1-9]\d*)""")
    private val UNDERRUN_NONZERO_REGEX = Regex("""underrun=([1-9]\d*)""")
    private val MISALIGN_NONZERO_REGEX = Regex("""misalign=([1-9]\d*)""")
    private val DRIFT_REGEX = Regex("""drift\(\+(\d+)/-(\d+)\)""")

    private class RedactionContext(extraSensitiveLabels: Collection<String>) {
        private val pkgMap = LinkedHashMap<String, String>()
        private val labelMap = LinkedHashMap<String, String>()
        private val uidMap = LinkedHashMap<String, String>()
        private val explicitLabels: List<String> = extraSensitiveLabels
            .map { it.trim() }
            .filter { it.length >= 2 && !isAllowedLabel(it) }
            .distinct()
            .sortedByDescending { it.length }

        fun isAllowedPackage(pkg: String): Boolean {
            if (pkg in ALLOWED_PACKAGES) return true
            return ALLOWED_PACKAGE_PREFIXES.any { pkg.startsWith(it) }
        }

        fun isAllowedLabel(label: String): Boolean {
            val norm = label.trim().lowercase()
            if (norm.isEmpty()) return true
            if (norm in ALLOWED_APP_LABELS_LOWER) return true
            if (norm.startsWith("[app#") || norm.startsWith("[pkg#")) return true
            return ALLOWED_PACKAGES.any { it.equals(norm, ignoreCase = true) }
        }

        fun maskPackage(pkg: String): String {
            if (isAllowedPackage(pkg)) return pkg
            return pkgMap.getOrPut(pkg) { "[pkg#${pkgMap.size + 1}]" }
        }

        fun maskLabel(label: String): String {
            val trimmed = label.trim()
            if (isAllowedLabel(trimmed)) return trimmed
            if (PACKAGE_REGEX.matches(trimmed)) return maskPackage(trimmed)
            return labelMap.getOrPut(trimmed) { "[App#${labelMap.size + 1}]" }
        }

        fun maskUid(uid: String): String {
            return uidMap.getOrPut(uid) { "u#${uidMap.size + 1}" }
        }

        fun sanitizeLine(raw: String): String {
            var s = raw

            // 0. Redact local user-storage file paths FIRST (so paths containing package-like
            //    folder segments collapse cleanly into one [LOCAL_PATH_REDACTED] token)
            s = LOCAL_PATH_REGEX.replace(s, "[LOCAL_PATH_REDACTED]")

            // 1. Redact non-allowlisted reverse-DNS package names FIRST (before label replacement
            //    so e.g. com.Reflektone.AstroDX is replaced as one token [pkg#1], never partial!)
            s = PACKAGE_REGEX.replace(s) { m -> maskPackage(m.value) }

            // 2. Redact structured app labels (captures CJK/JP/custom app names)
            for (pat in LABEL_PATTERNS) {
                s = pat.replace(s) { m ->
                    val prefix = m.groupValues[1]
                    val label = m.groupValues[2]
                    val suffix = m.groupValues[3]
                    "$prefix${maskLabel(label)}$suffix"
                }
            }

            // 3. Redact any explicitly known non-allowlisted selected/tracked app labels anywhere in text
            for (lbl in explicitLabels) {
                if (s.contains(lbl)) {
                    s = s.replace(lbl, maskLabel(lbl))
                }
            }

            // 4. Redact MAC, emails, non-localhost IPv4, serials, BT names, pointers, UIDs/PIDs
            s = MAC_REGEX.replace(s, "[MAC_REDACTED]")
            s = EMAIL_REGEX.replace(s, "[EMAIL_REDACTED]")
            s = IPV4_REGEX.replace(s) { m ->
                val ip = m.groupValues[1]
                if (ip == "127.0.0.1" || ip == "0.0.0.0") ip else "[IP_REDACTED]"
            }
            s = PTR_REGEX.replace(s, "handle=0x[PTR]")
            s = SERIAL_REGEX.replace(s) { m -> "${m.groupValues[1]}[REDACTED]" }
            s = BT_NAME_REGEX.replace(s) { m -> "${m.groupValues[1]}=[BT_NAME_REDACTED]" }
            s = AUDIO_REG_REGEX.replace(s) { m -> "reg=[REG]${m.groupValues[1]}" }

            s = UPID_REGEX.replace(s) { m -> "u/pid:${maskUid(m.groupValues[1])}/***" }
            s = APP_UID_REGEX.replace(s) { m -> "${m.groupValues[1]}${maskUid(m.groupValues[2])}" }
            s = PID_LIST_REGEX.replace(s, "PIDs=[***]")
            s = PID_EQ_REGEX.replace(s) { m -> "${m.groupValues[1]}***" }
            s = CHRT_PID_REGEX.replace(s, "pid ***'s")

            return s
        }
    }

    /**
     * Sanitizes a freeform diagnostic snapshot (e.g., `dumpsys audio` / `logcat` dump).
     */
    fun sanitizeSnapshot(
        rawSnapshot: String,
        extraSensitiveLabels: Collection<String> = emptyList()
    ): String {
        val ctx = RedactionContext(extraSensitiveLabels)
        val out = StringBuilder(rawSnapshot.length + 128)
        out.append("[Sanitized Diagnostic Snapshot — non-mainstream apps, MAC/IP/BT names, UID/PID & pointers redacted]\n")
        rawSnapshot.lineSequence().forEach { line ->
            out.append(ctx.sanitizeLine(line)).append('\n')
        }
        return out.toString().trimEnd()
    }

    /**
     * Builds a GitHub-Issue-ready sanitized diagnostic log report with environment header,
     * privacy redaction, and smart steady-heartbeat folding.
     */
    fun buildSanitizedIssueReport(
        header: EnvironmentHeader,
        rawLines: List<String>,
        extraSensitiveLabels: Collection<String> = emptyList()
    ): String {
        val ctx = RedactionContext(extraSensitiveLabels)
        val sanitizedLines = rawLines.map { ctx.sanitizeLine(it) }
        val foldedLines = foldSteadyHeartbeats(sanitizedLines)

        val androidRel = runCatching { Build.VERSION.RELEASE }.getOrNull().orEmpty().ifBlank { "unknown" }
        val androidSdk = runCatching { Build.VERSION.SDK_INT }.getOrDefault(0)
        val sb = StringBuilder(4096)
        sb.append("### BitPerfect Diagnostic Report (Sanitized)\n")
        sb.append("- **Edition**: ${header.edition} `v${header.versionName}` (code ${header.versionCode})\n")
        sb.append("- **Android**: Android $androidRel (API $androidSdk)\n")
        sb.append("- **Device / SoC**: ${ctx.sanitizeLine(header.socSummary)}\n")
        sb.append("- **USB DAC**: ${ctx.sanitizeLine(header.dacSummary)}\n")
        sb.append("- **Active Mode**: ${ctx.sanitizeLine(header.modeSummary)}\n")
        sb.append("- **Privacy Note**: Non-mainstream app names/packages, MAC/IP/BT names, UID/PID & pointers auto-redacted; steady heartbeats folded.\n\n")
        sb.append("```text\n")
        if (foldedLines.isEmpty()) {
            sb.append("(no logs recorded yet)\n")
        } else {
            for (line in foldedLines) {
                sb.append(line).append('\n')
            }
        }
        sb.append("```")
        return sb.toString()
    }

    private fun foldSteadyHeartbeats(lines: List<String>): List<String> {
        if (lines.size <= 12) return lines
        val out = ArrayList<String>(lines.size)
        val run = ArrayList<String>()
        var lastDriftKey = ""

        fun isAnomalousHealth(line: String): Boolean {
            if (ERR_NONZERO_REGEX.containsMatchIn(line)) return true
            if (UNDERRUN_NONZERO_REGEX.containsMatchIn(line)) return true
            if (MISALIGN_NONZERO_REGEX.containsMatchIn(line)) return true
            val driftMatch = DRIFT_REGEX.find(line)
            if (driftMatch != null) {
                val key = "${driftMatch.groupValues[1]}/${driftMatch.groupValues[2]}"
                if (lastDriftKey.isNotEmpty() && key != lastDriftKey) {
                    lastDriftKey = key
                    return true
                }
                lastDriftKey = key
            }
            return false
        }

        fun flushRun() {
            if (run.isEmpty()) return
            if (run.size <= 6) {
                out.addAll(run)
            } else {
                out.add(run[0])
                out.add(run[1])
                var minSpsc = Double.MAX_VALUE
                var maxSpsc = -1.0
                for (i in 2 until run.size - 3) {
                    val m = SPSC_MS_REGEX.find(run[i])
                    val v = m?.groupValues?.get(1)?.toDoubleOrNull()
                    if (v != null) {
                        if (v < minSpsc) minSpsc = v
                        if (v > maxSpsc) maxSpsc = v
                    }
                }
                val omitted = run.size - 5
                val rangeStr = if (maxSpsc >= 0.0 && minSpsc < Double.MAX_VALUE) {
                    "SPSC ${"%.1f".format(minSpsc)}..${"%.1f".format(maxSpsc)}ms, "
                } else {
                    ""
                }
                out.add("... (omitted $omitted steady heartbeat lines: ${rangeStr}0 err, 0 underrun) ...")
                out.add(run[run.size - 3])
                out.add(run[run.size - 2])
                out.add(run[run.size - 1])
            }
            run.clear()
        }

        for (line in lines) {
            if (HEALTH_LINE_REGEX.containsMatchIn(line) && !isAnomalousHealth(line)) {
                run.add(line)
            } else {
                flushRun()
                out.add(line)
            }
        }
        flushRun()
        return out
    }
}
