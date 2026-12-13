package com.bitperfect.usbbridge.platform

import android.content.Context
import android.os.PerformanceHintManager

/**
 * Pure Zero-Root Android 14-17 ADPF (Android Dynamic Performance Framework) guard.
 *
 * Registers the C++ USB ISO streaming thread (`USB_ISO`) and Kotlin AudioRecord capture
 * thread (`BP_AudioCapture`) with the platform PowerHAL (`PerformanceHintManager.Session`)
 * using a 4 ms real-time audio deadline so OEM App-Launch / Recents boosters (e.g. Samsung
 * One UI Exynos SDHMS / FREECESS, MediaTek PowerHAL) keep uclamp_min and CPU scheduling
 * active instead of starving background audio threads when opening apps or Task Manager.
 */
class AudioPerformanceHintGuard(
    context: Context,
    private val onLog: (level: Int, msg: String) -> Unit
) {
    companion object {
        private const val TARGET_WORK_DURATION_NS = 4_000_000L // 4.0 ms USB ISO period
    }

    private val hintManager: PerformanceHintManager? = runCatching {
        context.applicationContext.getSystemService(PerformanceHintManager::class.java)
    }.getOrNull()

    private val lock = Any()
    private var session: PerformanceHintManager.Session? = null
    private var isoTid: Int = -1
    private var captureTid: Int = -1
    private var loggedUnsupported: Boolean = false

    fun registerIsoThread(tid: Int) {
        if (tid <= 0) return
        synchronized(lock) {
            isoTid = tid
            syncSessionLocked()
        }
    }

    fun registerCaptureThread(tid: Int) {
        if (tid <= 0) return
        synchronized(lock) {
            captureTid = tid
            syncSessionLocked()
        }
    }

    fun clearCaptureThread() {
        synchronized(lock) {
            captureTid = -1
            syncSessionLocked()
        }
    }

    fun reportWorkDurationNs(actualDurationNs: Long) {
        val activeSession = synchronized(lock) { session } ?: return
        val clampedNs = actualDurationNs.coerceIn(1_000_000L, 12_000_000L)
        runCatching {
            activeSession.reportActualWorkDuration(clampedNs)
        }
    }

    fun release() {
        synchronized(lock) {
            isoTid = -1
            captureTid = -1
            closeSessionLocked()
        }
    }

    private fun syncSessionLocked() {
        val mgr = hintManager
        if (mgr == null) {
            if (!loggedUnsupported) {
                loggedUnsupported = true
                onLog(0, "[ADPF] 当前 ROM 未开放 PerformanceHintManager，跳过 ADPF 线程提示")
            }
            return
        }

        val tids = buildList {
            if (isoTid > 0) add(isoTid)
            if (captureTid > 0 && captureTid != isoTid) add(captureTid)
        }.toIntArray()

        if (tids.isEmpty()) {
            closeSessionLocked()
            return
        }

        val cur = session
        if (cur != null) {
            val updated = runCatching {
                cur.setThreads(tids)
                true
            }.getOrDefault(false)
            if (updated) {
                onLog(1, "[ADPF] ✓ 实时音频线程性能提示已更新 (tids=${tids.contentToString()}, target=4.0ms)")
                return
            }
            closeSessionLocked()
        }

        val created = runCatching {
            mgr.createHintSession(tids, TARGET_WORK_DURATION_NS)
        }.getOrNull()

        if (created != null) {
            session = created
            onLog(1, "[ADPF] ✓ 实时音频线程性能提示已激活 (tids=${tids.contentToString()}, target=4.0ms)")
        } else if (!loggedUnsupported) {
            loggedUnsupported = true
            onLog(0, "[ADPF] PowerHAL 未创建 HintSession，继续由静音 AudioTrack 抗冻结保活护航")
        }
    }

    private fun closeSessionLocked() {
        val cur = session
        session = null
        if (cur != null) {
            runCatching { cur.close() }
        }
    }
}
