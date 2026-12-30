package com.bitperfect.rootdac.root

import android.content.Context
import android.media.AudioManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

sealed interface RootVolumeKeyStatus {
    data object Disabled : RootVolumeKeyStatus
    data object Standby : RootVolumeKeyStatus
    data class ActiveEvdev(val devicesSummary: String) : RootVolumeKeyStatus
    data class ForegroundOnly(val reason: String) : RootVolumeKeyStatus
}

/**
 * Coordinates the uid=0 evdev + uinput volume-key interceptor daemon with Android call-mode safety
 * and smooth uniform hold-to-repeat stepping (380 ms initial delay, 95 ms repeat cadence).
 */
class RootVolumeKeyController(
    private val appContext: Context,
    private val scope: CoroutineScope,
    private val onStepVolume: (direction: Int) -> Unit,
    private val onLog: (level: Int, msg: String) -> Unit
) {
    companion object {
        private const val REPEAT_INITIAL_DELAY_MS = 380L
        private const val REPEAT_INTERVAL_MS = 95L
    }

    private val audioManager = appContext.getSystemService(AudioManager::class.java)
    private val modeExecutor = Executors.newSingleThreadExecutor()
    private val daemonExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "BP_VolKeyCtrl").apply { isDaemon = true }
    }

    private val _status = MutableStateFlow<RootVolumeKeyStatus>(RootVolumeKeyStatus.Standby)
    val status: StateFlow<RootVolumeKeyStatus> = _status.asStateFlow()

    private val daemonRunning = AtomicBoolean(false)
    @Volatile
    private var process: Process? = null
    @Volatile
    private var stdinWriter: OutputStreamWriter? = null
    @Volatile
    private var stdoutThread: Thread? = null
    @Volatile
    private var stderrThread: Thread? = null
    @Volatile
    private var repeatJob: Job? = null
    @Volatile
    private var repeatDirection: Int = 0
    @Volatile
    private var desiredRunning: Boolean = false
    @Volatile
    private var evdevReady: Boolean = false

    private val modeListener = AudioManager.OnModeChangedListener { mode ->
        syncActiveStateWithAudioMode(mode)
    }
    private var modeListenerRegistered = false

    val isEvdevActivelyGrabbing: Boolean
        get() = daemonRunning.get() && evdevReady

    fun isInCallOrRingtone(mode: Int = runCatching { audioManager.mode }.getOrDefault(AudioManager.MODE_NORMAL)): Boolean {
        return mode == AudioManager.MODE_IN_CALL ||
            mode == AudioManager.MODE_IN_COMMUNICATION ||
            mode == AudioManager.MODE_RINGTONE ||
            mode == AudioManager.MODE_CALL_SCREENING
    }

    fun updateDesiredState(enabled: Boolean, dacHasHwVolume: Boolean) {
        if (!enabled) {
            desiredRunning = false
            _status.value = RootVolumeKeyStatus.Disabled
            daemonExecutor.execute { stopDaemon() }
            return
        }
        if (!dacHasHwVolume) {
            desiredRunning = false
            _status.value = RootVolumeKeyStatus.Standby
            daemonExecutor.execute { stopDaemon() }
            return
        }
        desiredRunning = true
        daemonExecutor.execute {
            if (!desiredRunning) {
                stopDaemon()
                return@execute
            }
            if (!daemonRunning.get()) {
                startDaemon()
            } else {
                syncActiveStateWithAudioMode(runCatching { audioManager.mode }.getOrDefault(AudioManager.MODE_NORMAL))
            }
        }
    }

    fun startForegroundHold(direction: Int) {
        onStepVolume(direction)
        startHoldRepeat(direction)
    }

    fun stopForegroundHold(direction: Int) {
        stopHoldRepeat(direction)
    }

    fun stopAll() {
        desiredRunning = false
        unregisterModeListener()
        daemonExecutor.execute { stopDaemon() }
    }

    private fun startDaemon() {
        stopDaemon()
        registerModeListener()

        val apkPath = appContext.applicationInfo.sourceDir
        val nativeLibDir = appContext.applicationInfo.nativeLibraryDir.orEmpty()
        if (apkPath.isNullOrBlank()) {
            _status.value = RootVolumeKeyStatus.ForegroundOnly("APK path unavailable")
            return
        }

        val escapedApk = apkPath.replace("'", "'\"'\"'")
        val escapedLib = nativeLibDir.replace("'", "'\"'\"'")
        val shellCmd = "APP_PROC=/system/bin/app_process64; " +
            "[ -x \"\$APP_PROC\" ] || APP_PROC=/system/bin/app_process; " +
            "CLASSPATH='$escapedApk' exec \"\$APP_PROC\" /system/bin " +
            "--nice-name=bitperfect_rootdac_volkey " +
            "${RootVolumeKeyDaemon::class.java.name} '$escapedApk' '$escapedLib'"

        val proc = try {
            ProcessBuilder("su", "-c", shellCmd)
                .redirectErrorStream(false)
                .start()
        } catch (e: Exception) {
            val msg = "无法启动 Root 音量键拦截守护进程: ${e.message}"
            onLog(2, msg)
            _status.value = RootVolumeKeyStatus.ForegroundOnly(e.message ?: "su failed")
            return
        }

        process = proc
        stdinWriter = OutputStreamWriter(proc.outputStream, Charsets.UTF_8)
        daemonRunning.set(true)
        evdevReady = false

        if (!desiredRunning) {
            stopDaemon()
            return
        }

        stderrThread = Thread({
            try {
                BufferedReader(InputStreamReader(proc.errorStream)).use { br ->
                    var line: String?
                    while (br.readLine().also { line = it } != null) {
                        val trimmed = line?.trim().orEmpty()
                        if (trimmed.isNotEmpty()) {
                            onLog(0, "[VOLKEY-ERR] $trimmed")
                        }
                    }
                }
            } catch (_: Throwable) {
            }
        }, "BP_VolKeyErr").also { it.start() }

        stdoutThread = Thread({
            try {
                BufferedReader(InputStreamReader(proc.inputStream)).use { br ->
                    var line: String?
                    while (br.readLine().also { line = it } != null) {
                        val trimmed = line?.trim().orEmpty()
                        if (trimmed.isEmpty()) continue
                        handleDaemonLine(trimmed)
                    }
                }
            } catch (_: Throwable) {
            } finally {
                stopHoldRepeat(0)
                val wasReady = evdevReady
                evdevReady = false
                daemonRunning.set(false)
                if (desiredRunning && wasReady) {
                    onLog(2, "Root 音量键守护进程意外退出，降级为仅应用前台生效")
                    _status.value = RootVolumeKeyStatus.ForegroundOnly("daemon exited")
                }
            }
        }, "BP_VolKeyOut").also { it.start() }
    }

    private fun handleDaemonLine(line: String) {
        when {
            line.startsWith("READY ") -> {
                if (!desiredRunning) return
                val rest = line.removePrefix("READY ").trim()
                val summary = rest.substringAfter(' ', rest)
                evdevReady = true
                _status.value = RootVolumeKeyStatus.ActiveEvdev(summary)
                onLog(1, "✓ Root 物理音量键接管已就绪 (亮屏 & 熄屏可用 · 电源+音量-截屏自动放行): $summary")
                syncActiveStateWithAudioMode(runCatching { audioManager.mode }.getOrDefault(AudioManager.MODE_NORMAL))
            }
            line.startsWith("ERR ") -> {
                if (!desiredRunning) return
                val code = line.removePrefix("ERR ").trim()
                evdevReady = false
                onLog(2, "Root 音量键 evdev 不可用 ($code)，已安全回退为仅应用前台生效（绝不锁死按键）")
                _status.value = RootVolumeKeyStatus.ForegroundOnly(code)
            }
            line == "DOWN UP" -> {
                if (!isInCallOrRingtone()) {
                    onStepVolume(+1)
                    startHoldRepeat(+1)
                }
            }
            line == "DOWN DOWN" -> {
                if (!isInCallOrRingtone()) {
                    onStepVolume(-1)
                    startHoldRepeat(-1)
                }
            }
            line == "UP UP" -> stopHoldRepeat(+1)
            line == "UP DOWN" -> stopHoldRepeat(-1)
        }
    }

    private fun startHoldRepeat(direction: Int) {
        repeatJob?.cancel()
        repeatDirection = direction
        repeatJob = scope.launch(Dispatchers.Default) {
            delay(REPEAT_INITIAL_DELAY_MS)
            while (isActive && repeatDirection == direction) {
                if (!isInCallOrRingtone()) {
                    onStepVolume(direction)
                }
                delay(REPEAT_INTERVAL_MS)
            }
        }
    }

    private fun stopHoldRepeat(direction: Int) {
        if (direction == 0 || repeatDirection == direction) {
            repeatDirection = 0
            repeatJob?.cancel()
            repeatJob = null
        }
    }

    private fun syncActiveStateWithAudioMode(mode: Int) {
        if (!daemonRunning.get()) return
        val inCall = isInCallOrRingtone(mode)
        sendCommand(if (inCall) "ACTIVE 0" else "ACTIVE 1")
        if (inCall) {
            stopHoldRepeat(0)
        }
    }

    @Synchronized
    private fun sendCommand(cmd: String) {
        val w = stdinWriter ?: return
        runCatching {
            w.write(cmd)
            w.write("\n")
            w.flush()
        }
    }

    @Synchronized
    private fun stopDaemon() {
        stopHoldRepeat(0)
        evdevReady = false
        val p = process
        process = null
        val w = stdinWriter
        stdinWriter = null
        if (w != null) {
            runCatching {
                w.write("QUIT\n")
                w.flush()
                w.close()
            }
        }
        if (p != null) {
            runCatching { p.destroy() }
            runCatching {
                if (!p.waitFor(250, java.util.concurrent.TimeUnit.MILLISECONDS)) {
                    p.destroyForcibly()
                }
            }
        }
        daemonRunning.set(false)
        stdoutThread = null
        stderrThread = null
    }

    private fun registerModeListener() {
        if (modeListenerRegistered) return
        runCatching {
            audioManager.addOnModeChangedListener(modeExecutor, modeListener)
            modeListenerRegistered = true
        }
    }

    private fun unregisterModeListener() {
        if (!modeListenerRegistered) return
        runCatching {
            audioManager.removeOnModeChangedListener(modeListener)
        }
        modeListenerRegistered = false
    }
}
