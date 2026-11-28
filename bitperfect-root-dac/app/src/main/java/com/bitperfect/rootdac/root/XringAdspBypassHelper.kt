package com.bitperfect.rootdac.root

import com.topjohnwu.superuser.Shell
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

enum class XringBypassState {
    /** Non-XRING SoC (Qualcomm / MediaTek / Exynos / Tensor / Generic). */
    NOT_APPLICABLE,

    /** XRING SoC detected; probing kernel debugfs bypass node. */
    CHECKING,

    /** Root access not granted — cannot access root-only debugfs switch. */
    NO_ROOT,

    /** Debugfs bypass switch not present on this ROM / future SoC revision. */
    UNSUPPORTED,

    /** Actively releasing an already-plugged direct DAC from ADSP Host Mode. */
    RELEASING_ADSP,

    /** `/sys/kernel/debug/audio_debug/audio_usb` is armed (`1`) — direct USB bypasses ADSP cleanly. */
    ARMED,

    /** Restored to stock HyperOS ADSP mode (`0`) upon DAC release. */
    RESTORED_STOCK,

    /** Unexpected error while reading/writing debugfs node. */
    ERROR
}

data class XringBypassStatus(
    val state: XringBypassState = XringBypassState.NOT_APPLICABLE,
    val nodeExists: Boolean = false,
    val audioUsbValue: Int = -1, // -1 = unknown, 0 = stock ADSP, 1 = direct bypass armed
    val directSndAudioBound: Boolean = false,
    val lastAdspEventIsStart: Boolean = false,
    val detail: String = ""
) {
    /**
     * True when a direct-plugged USB DAC is currently bound to `snd-usb-audio` while the kernel
     * either ran `xr_audio_usb_connect` with `audio_usb=0` OR `dmesg` shows `start adsp host`
     * without a subsequent `stop adsp host`.
     */
    val isTrappedInAdsp: Boolean
        get() = nodeExists && directSndAudioBound && (audioUsbValue == 0 || lastAdspEventIsStart)

    fun diagnosticSummary(): String {
        return "state=${state.name}, node=$nodeExists, audio_usb=$audioUsbValue, " +
            "directSndBound=$directSndAudioBound, lastAdspStart=$lastAdspEventIsStart" +
            if (detail.isNotBlank()) " ($detail)" else ""
    }
}

data class XringReleaseResult(
    val success: Boolean,
    val reEnumerated: Boolean,
    val status: XringBypassStatus
)

/**
 * Xiaomi XRING (玄戒 O1+) Root Kernel ADSP Bypass Controller.
 *
 * Proven via ARM64 disassembly of `xring_audio_asoc.ko` & `xring_usb_adsp_v1.ko`:
 * - Kernel `audio_debugfs_init()` exposes `/sys/kernel/debug/audio_debug/audio_usb` (`0644 root:root`).
 * - Writing `1` sets `acore_client[+172] = 1`.
 * - When `xr_audio_usb_connect()` sees `acore_client[+172] != 0`, it SKIPS sending IPC `0x84` to
 *   ADSP, so `start adsp host` NEVER triggers and the USB DAC remains on standard ARM `xhci-hcd`.
 * - Every `xr_audio_usb_disconnect()` (on unplug or `libusb_detach_kernel_driver`) resets
 *   `acore_client[+172]` back to `0`, so this controller automatically checks & re-arms `1`
 *   on startup, post-claim, and unplug, and cleanly restores `0` when the user releases the DAC.
 *
 * SAFETY INVARIANT:
 * This helper NEVER touches or unbinds `soc:xr_usb_adsp` / `xring_usb_adsp` (which would stall
 * `xr_usb_state_work` until reboot). To release a DAC that was plugged in *before* the app ran,
 * it ONLY unbinds standard Linux `snd-usb-audio` interfaces while asserting `audio_usb=1` across
 * the clean `stop adsp host` -> ARM xHCI re-enumeration transition.
 */
class XringAdspBypassHelper(
    private val log: (level: Int, msg: String) -> Unit
) {
    companion object {
        const val DEBUGFS_NODE = "/sys/kernel/debug/audio_debug/audio_usb"
        private val AUDIO_USB_STATE_REGEX = Regex("""audio usb connect state\s*:\s*(\d+)""")
    }

    private val opMutex = Mutex()
    private val _status = MutableStateFlow(XringBypassStatus())
    val status: StateFlow<XringBypassStatus> = _status.asStateFlow()

    /**
     * Read live kernel state WITHOUT mutating `audio_usb`.
     * Note: `audio_usb_conn_fs_show` logs `"audio usb connect state : %d"` via `printk` without
     * a trailing newline; reading it twice flushes the kernel continuation buffer into `dmesg`.
     */
    suspend fun inspectStatus(): XringBypassStatus = withContext(Dispatchers.IO) {
        opMutex.withLock {
            inspectStatusLocked()
        }
    }

    /**
     * Ensure `/sys/kernel/debug/audio_debug/audio_usb` is set to `1`.
     * Checks current kernel value first and only writes `1` if it is not already `1`.
     */
    suspend fun armDirectBypassIfNeeded(reason: String): XringBypassStatus = withContext(Dispatchers.IO) {
        opMutex.withLock {
            armDirectBypassLocked(reason)
        }
    }

    /**
     * Startup routine for XRING devices:
     * 1. Inspects live kernel state BEFORE writing `audio_usb`, so we accurately detect whether
     *    a direct-plugged DAC was already hijacked into ADSP before the app opened.
     * 2. If a direct DAC is already trapped in ADSP -> releases it via clean `snd-usb-audio`
     *    unbind + `audio_usb=1` assertion.
     * 3. Otherwise -> ensures `audio_usb=1` is armed (skipping write if already `1`).
     */
    suspend fun initializeOnStartup(
        onBounceStateChanged: (Boolean) -> Unit
    ): XringReleaseResult = withContext(Dispatchers.IO) {
        opMutex.withLock {
            _status.value = _status.value.copy(state = XringBypassState.CHECKING)
            val pre = inspectStatusLocked()
            when (pre.state) {
                XringBypassState.NO_ROOT,
                XringBypassState.UNSUPPORTED,
                XringBypassState.ERROR -> {
                    return@withLock XringReleaseResult(
                        success = pre.state == XringBypassState.UNSUPPORTED,
                        reEnumerated = false,
                        status = pre
                    )
                }
                else -> Unit
            }

            if (pre.isTrappedInAdsp) {
                log(
                    1,
                    "检测到直插 DAC 在打开应用前已被玄戒 ADSP 接管 (${pre.diagnosticSummary()})，正在自动释放并切换至纯净 xHCI 直通..."
                )
                return@withLock releaseActiveDeviceFromAdspLocked(onBounceStateChanged)
            }

            val armed = if (pre.audioUsbValue == 1) {
                log(1, "✓ 玄戒内核旁路开关已处于就绪态 ($DEBUGFS_NODE = 1)，无需重复写入")
                pre.copy(state = XringBypassState.ARMED, detail = "already armed")
            } else {
                armDirectBypassLocked("应用启动自动激活")
            }
            _status.value = armed
            XringReleaseResult(
                success = armed.state == XringBypassState.ARMED,
                reEnumerated = false,
                status = armed
            )
        }
    }

    /**
     * Safely release an already-plugged direct DAC from ADSP Host Mode without unplugging:
     * unbinds ONLY `snd-usb-audio` direct-port interfaces and asserts `echo 1 > audio_usb`
     * across the ~650ms `stop adsp host` -> ARM xHCI re-enumeration window.
     */
    suspend fun releaseActiveDeviceFromAdspAndRearm(
        onBounceStateChanged: (Boolean) -> Unit
    ): XringReleaseResult = withContext(Dispatchers.IO) {
        opMutex.withLock {
            releaseActiveDeviceFromAdspLocked(onBounceStateChanged)
        }
    }

    /**
     * Restore factory HyperOS ADSP behavior (`echo 0 > audio_usb`) right before `libusb`
     * re-attaches `snd-usb-audio` on intentional DAC release or app shutdown.
     */
    suspend fun restoreStockAdspMode(reason: String): XringBypassStatus = withContext(Dispatchers.IO) {
        opMutex.withLock {
            if (!hasRootShell()) {
                val st = _status.value.copy(state = XringBypassState.NO_ROOT, detail = "no root")
                _status.value = st
                return@withLock st
            }

            val res = Shell.cmd(
                "[ -e $DEBUGFS_NODE ] || mount -t debugfs none /sys/kernel/debug 2>/dev/null",
                "if [ -e $DEBUGFS_NODE ]; then",
                "  echo 0 > $DEBUGFS_NODE",
                "  cat $DEBUGFS_NODE >/dev/null 2>&1",
                "  cat $DEBUGFS_NODE >/dev/null 2>&1",
                "  echo \"NODE_OK=1\"",
                "  echo \"AUDIO_USB_LINE=$(dmesg | grep 'audio usb connect state' | tail -n 1)\"",
                "else",
                "  echo \"NODE_OK=0\"",
                "fi"
            ).exec()

            val kv = parseKvOutput(res.out)
            val nodeOk = kv["NODE_OK"] == "1"
            if (!nodeOk) {
                val st = XringBypassStatus(
                    state = XringBypassState.UNSUPPORTED,
                    nodeExists = false,
                    detail = "debugfs node absent"
                )
                _status.value = st
                return@withLock st
            }

            val valInt = parseAudioUsbValue(kv["AUDIO_USB_LINE"])
            val st = XringBypassStatus(
                state = XringBypassState.RESTORED_STOCK,
                nodeExists = true,
                audioUsbValue = if (valInt >= 0) valInt else 0,
                directSndAudioBound = false,
                lastAdspEventIsStart = false,
                detail = reason
            )
            _status.value = st
            log(1, "✓ 已恢复玄戒系统默认音频模式 ($DEBUGFS_NODE = ${st.audioUsbValue}, $reason)")
            st
        }
    }

    private fun inspectStatusLocked(): XringBypassStatus {
        if (!hasRootShell()) {
            val st = XringBypassStatus(
                state = XringBypassState.NO_ROOT,
                nodeExists = false,
                detail = "Root access not granted"
            )
            _status.value = st
            return st
        }

        val res = Shell.cmd(
            "[ -e $DEBUGFS_NODE ] || mount -t debugfs none /sys/kernel/debug 2>/dev/null",
            "if [ -e $DEBUGFS_NODE ]; then",
            "  echo \"NODE_OK=1\"",
            "  cat $DEBUGFS_NODE >/dev/null 2>&1",
            "  cat $DEBUGFS_NODE >/dev/null 2>&1",
            "  echo \"AUDIO_USB_LINE=$(dmesg | grep 'audio usb connect state' | tail -n 1)\"",
            "else",
            "  echo \"NODE_OK=0\"",
            "fi",
            "echo \"DIRECT_IFACES=$(ls /sys/bus/usb/drivers/snd-usb-audio 2>/dev/null | grep -E '^[0-9]+-[0-9]+:[0-9]+\\.[0-9]+$' | tr '\\n' ' ')\"",
            "echo \"LAST_ADSP_EVT=$(dmesg | grep -E 'start adsp host|stop adsp host' | tail -n 1)\""
        ).exec()

        val kv = parseKvOutput(res.out)
        val nodeOk = kv["NODE_OK"] == "1"
        if (!nodeOk) {
            val st = XringBypassStatus(
                state = XringBypassState.UNSUPPORTED,
                nodeExists = false,
                detail = "debugfs audio_usb not present"
            )
            _status.value = st
            log(2, "未发现 $DEBUGFS_NODE（可能为新版系统或芯片架构），将直接尝试标准 libusb 接管")
            return st
        }

        val audioUsbVal = parseAudioUsbValue(kv["AUDIO_USB_LINE"])
        val directIfaces = kv["DIRECT_IFACES"].orEmpty().trim()
        val directBound = directIfaces.isNotEmpty()
        val lastAdspEvt = kv["LAST_ADSP_EVT"].orEmpty()
        val lastIsStart = lastAdspEvt.contains("start adsp host", ignoreCase = true)

        val nextState = when {
            audioUsbVal == 1 && !(directBound && lastIsStart) -> XringBypassState.ARMED
            else -> XringBypassState.RESTORED_STOCK
        }
        val st = XringBypassStatus(
            state = nextState,
            nodeExists = true,
            audioUsbValue = audioUsbVal,
            directSndAudioBound = directBound,
            lastAdspEventIsStart = lastIsStart,
            detail = if (directBound) "ifaces=$directIfaces" else "idle"
        )
        _status.value = st
        return st
    }

    private fun armDirectBypassLocked(reason: String): XringBypassStatus {
        val current = inspectStatusLocked()
        if (current.state == XringBypassState.NO_ROOT || current.state == XringBypassState.UNSUPPORTED) {
            return current
        }
        if (current.audioUsbValue == 1) {
            val armed = current.copy(state = XringBypassState.ARMED, detail = "already=1 ($reason)")
            _status.value = armed
            return armed
        }

        val res = Shell.cmd(
            "[ -e $DEBUGFS_NODE ] || mount -t debugfs none /sys/kernel/debug 2>/dev/null",
            "echo 1 > $DEBUGFS_NODE",
            "RC=$?",
            "cat $DEBUGFS_NODE >/dev/null 2>&1",
            "cat $DEBUGFS_NODE >/dev/null 2>&1",
            "echo \"WRITE_RC=\$RC\"",
            "echo \"AUDIO_USB_LINE=$(dmesg | grep 'audio usb connect state' | tail -n 1)\""
        ).exec()

        val kv = parseKvOutput(res.out)
        val writeRc = kv["WRITE_RC"]?.toIntOrNull() ?: -1
        val verifiedVal = parseAudioUsbValue(kv["AUDIO_USB_LINE"])
        val ok = (writeRc == 0) && (verifiedVal == 1 || verifiedVal == -1)

        val st = current.copy(
            state = if (ok) XringBypassState.ARMED else XringBypassState.ERROR,
            audioUsbValue = if (verifiedVal >= 0) verifiedVal else if (writeRc == 0) 1 else current.audioUsbValue,
            detail = if (ok) reason else "write rc=$writeRc, readback=$verifiedVal"
        )
        _status.value = st
        if (ok) {
            log(1, "✓ 已自动写入玄戒内核 ADSP 旁路开关 ($DEBUGFS_NODE = 1 · $reason)")
        } else {
            log(3, "写入 $DEBUGFS_NODE 失败 (rc=$writeRc, readback=$verifiedVal)")
        }
        return st
    }

    private fun releaseActiveDeviceFromAdspLocked(
        onBounceStateChanged: (Boolean) -> Unit
    ): XringReleaseResult {
        if (!hasRootShell()) {
            val st = XringBypassStatus(state = XringBypassState.NO_ROOT, detail = "Root access not granted")
            _status.value = st
            return XringReleaseResult(success = false, reEnumerated = false, status = st)
        }

        _status.value = _status.value.copy(
            state = XringBypassState.RELEASING_ADSP,
            detail = "unbinding snd-usb-audio & arming audio_usb=1"
        )

        onBounceStateChanged(true)
        try {
            val res = Shell.cmd(
                "[ -e $DEBUGFS_NODE ] || mount -t debugfs none /sys/kernel/debug 2>/dev/null",
                "if [ -e $DEBUGFS_NODE ]; then",
                "  echo 'NODE_OK=1'",
                "  IFACES=$(ls /sys/bus/usb/drivers/snd-usb-audio 2>/dev/null | grep -E '^[0-9]+-[0-9]+:[0-9]+\\.[0-9]+$')",
                "  echo \"UNBIND_TARGETS=$(echo \"\$IFACES\" | tr '\\n' ' ')\"",
                "  for iface in \$IFACES; do",
                "    if [ -e \"/sys/bus/usb/drivers/snd-usb-audio/\$iface\" ]; then",
                "      printf '%s' \"\$iface\" > /sys/bus/usb/drivers/snd-usb-audio/unbind 2>/dev/null",
                "    fi",
                "  done",
                "  echo 1 > $DEBUGFS_NODE",
                "  REENUM=0",
                "  i=0",
                "  while [ \$i -lt 36 ]; do",
                "    /system/bin/sleep 0.05 2>/dev/null || sleep 0.05 2>/dev/null || usleep 50000 2>/dev/null || sleep 1",
                "    echo 1 > $DEBUGFS_NODE",
                "    i=\$((i + 1))",
                "    if [ \$i -ge 7 ]; then",
                "      if ls /sys/bus/usb/drivers/snd-usb-audio 2>/dev/null | grep -qE '^[0-9]+-[0-9]+:[0-9]+\\.[0-9]+$'; then",
                "        REENUM=1",
                "        /system/bin/sleep 0.15 2>/dev/null || sleep 0.15 2>/dev/null || usleep 150000 2>/dev/null || true",
                "        echo 1 > $DEBUGFS_NODE",
                "        break",
                "      fi",
                "    fi",
                "  done",
                "  echo \"REENUM=\$REENUM\"",
                "  cat $DEBUGFS_NODE >/dev/null 2>&1",
                "  cat $DEBUGFS_NODE >/dev/null 2>&1",
                "  echo \"AUDIO_USB_LINE=$(dmesg | grep 'audio usb connect state' | tail -n 1)\"",
                "  echo \"LAST_ADSP_EVT=$(dmesg | grep -E 'start adsp host|stop adsp host' | tail -n 1)\"",
                "  echo \"DIRECT_IFACES=$(ls /sys/bus/usb/drivers/snd-usb-audio 2>/dev/null | grep -E '^[0-9]+-[0-9]+:[0-9]+\\.[0-9]+$' | tr '\\n' ' ')\"",
                "else",
                "  echo 'NODE_OK=0'",
                "fi"
            ).exec()

            val kv = parseKvOutput(res.out)
            if (kv["NODE_OK"] != "1") {
                val st = XringBypassStatus(
                    state = XringBypassState.UNSUPPORTED,
                    nodeExists = false,
                    detail = "debugfs node absent"
                )
                _status.value = st
                return XringReleaseResult(success = true, reEnumerated = false, status = st)
            }

            val targets = kv["UNBIND_TARGETS"].orEmpty().trim()
            val reEnum = kv["REENUM"] == "1"
            val audioUsbVal = parseAudioUsbValue(kv["AUDIO_USB_LINE"])
            val directIfaces = kv["DIRECT_IFACES"].orEmpty().trim()
            val directBound = directIfaces.isNotEmpty()
            val lastAdspEvt = kv["LAST_ADSP_EVT"].orEmpty()
            val lastIsStart = lastAdspEvt.contains("start adsp host", ignoreCase = true)

            val bypassed = (audioUsbVal == 1 || audioUsbVal == -1) && !(directBound && lastIsStart)
            val st = XringBypassStatus(
                state = if (bypassed) XringBypassState.ARMED else XringBypassState.ERROR,
                nodeExists = true,
                audioUsbValue = if (audioUsbVal >= 0) audioUsbVal else 1,
                directSndAudioBound = directBound,
                lastAdspEventIsStart = lastIsStart,
                detail = "unbind=[$targets] reEnum=$reEnum"
            )
            _status.value = st
            if (bypassed) {
                log(
                    1,
                    "✓ 玄戒 ADSP 接管已自动解除 (unbind=[$targets], reEnum=$reEnum, audio_usb=${st.audioUsbValue})，现已处于纯净 ARM xHCI 直通态！"
                )
            } else {
                log(
                    2,
                    "玄戒 ADSP 解除后仍检测到残留状态 (${st.diagnosticSummary()})；旁路开关已写入 audio_usb=1，可拔插一次小尾巴生效"
                )
            }
            return XringReleaseResult(success = bypassed, reEnumerated = reEnum, status = st)
        } finally {
            onBounceStateChanged(false)
        }
    }

    private fun hasRootShell(): Boolean {
        return runCatching { Shell.getShell().isRoot }.getOrDefault(false)
    }

    private fun parseKvOutput(lines: List<String>): Map<String, String> {
        val map = LinkedHashMap<String, String>()
        for (line in lines) {
            val idx = line.indexOf('=')
            if (idx > 0) {
                val key = line.substring(0, idx).trim()
                val value = line.substring(idx + 1).trim()
                map[key] = value
            }
        }
        return map
    }

    private fun parseAudioUsbValue(line: String?): Int {
        if (line.isNullOrBlank()) return -1
        val match = AUDIO_USB_STATE_REGEX.find(line) ?: return -1
        return match.groupValues[1].toIntOrNull() ?: -1
    }
}
