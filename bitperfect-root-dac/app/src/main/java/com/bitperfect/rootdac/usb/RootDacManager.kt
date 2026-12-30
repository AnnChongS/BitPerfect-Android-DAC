package com.bitperfect.rootdac.usb

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.media.AudioManager
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import androidx.core.content.ContextCompat
import com.bitperfect.rootdac.BuildConfig
import com.bitperfect.rootdac.capture.ActiveCaptureConfig
import com.bitperfect.rootdac.capture.InstalledAppScanner
import com.bitperfect.rootdac.capture.InstalledAudioApp
import com.bitperfect.rootdac.capture.LspConnectionStatus
import com.bitperfect.rootdac.capture.LspDirectServer
import com.bitperfect.rootdac.capture.LspSourceFormatEvent
import com.bitperfect.rootdac.capture.ResolvedUidApp
import com.bitperfect.rootdac.capture.RootLoopbackPipeline
import com.bitperfect.rootdac.i18n.AppLanguageManager
import com.bitperfect.rootdac.nativebridge.CaptureHardwareResult
import com.bitperfect.rootdac.nativebridge.DacProfile
import com.bitperfect.rootdac.nativebridge.InspectResult
import com.bitperfect.rootdac.nativebridge.NativeIsoThreadListener
import com.bitperfect.rootdac.nativebridge.NativeLogListener
import com.bitperfect.rootdac.nativebridge.NativeUsbAudioBridge
import com.bitperfect.rootdac.nativebridge.StreamTelemetry
import com.bitperfect.rootdac.platform.SocCompatibilityProfile
import com.bitperfect.rootdac.platform.SocVendor
import com.bitperfect.rootdac.platform.UsbConnectionTopology
import com.bitperfect.rootdac.platform.UsbTopologyDetector
import com.bitperfect.rootdac.platform.UsbTopologyInfo
import com.bitperfect.rootdac.root.AppleMusicSpecSniffer
import com.bitperfect.rootdac.root.DetectedAudioSpec
import com.bitperfect.rootdac.root.RemoteSubmixProfile
import com.bitperfect.rootdac.root.RootVolumeKeyController
import com.bitperfect.rootdac.root.RootVolumeKeyStatus
import com.bitperfect.rootdac.root.SnifferStatus
import com.bitperfect.rootdac.root.XringAdspBypassHelper
import com.bitperfect.rootdac.root.XringBypassState
import com.bitperfect.rootdac.root.XringBypassStatus
import com.bitperfect.rootdac.service.RootDacService
import com.bitperfect.rootdac.tile.RootQsTileHelper
import com.bitperfect.rootdac.ui.VolumeHudOverlay
import com.bitperfect.rootdac.util.IssueLogSanitizer
import com.topjohnwu.superuser.Shell
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class RootCaptureEngineMode {
    /** LSPosed in-process AudioTrack hook -> True 16/24/32-bit 44.1k..192kHz Bit-Perfect (ZERO r_submix cap) */
    LSPOSED_DIRECT,

    /** Root AudioPolicy (ROUTE_FLAG_LOOP_BACK, NO RENDER) -> Works for ALL apps & rhythm games without LSPosed */
    ROOT_SUBMIX_LOOPBACK
}

enum class CaptureScopeMode(val code: String) {
    GLOBAL_MEDIA("global"),
    SINGLE_APP("single");

    companion object {
        fun fromCode(code: String?): CaptureScopeMode =
            entries.firstOrNull { it.code == code } ?: GLOBAL_MEDIA
    }
}

data class LogEntry(
    val timestamp: String,
    val level: Int, // 0=D, 1=I, 2=W, 3=E
    val source: String,
    val message: String
)

data class DiscoveredUsbAudioDevice(
    val device: UsbDevice,
    val displayName: String,
    val vidPid: String,
    val hasPermission: Boolean,
    val audioInterfaceCount: Int,
    val topologyInfo: UsbTopologyInfo
)

data class SineTestPreset(
    val sampleRate: Int,
    val bitDepth: Int,
    val label: String
)

data class RootLoopbackBridgeState(
    val active: Boolean = false,
    val engineMode: RootCaptureEngineMode = RootCaptureEngineMode.LSPOSED_DIRECT,
    val captureScopeMode: CaptureScopeMode = CaptureScopeMode.GLOBAL_MEDIA,
    val targetUid: Int? = null,
    val statusMessage: String = "待机",
    val sourceSpec: DetectedAudioSpec? = null,
    val sourceEncodingTag: String = "",
    val dacHardware: CaptureHardwareResult? = null,
    val captureConfig: ActiveCaptureConfig? = null,
    val isBitPerfectRateMatch: Boolean = true,
    val submixRateCapped: Boolean = false,
    val reconfigureCount: Int = 0
) {
    fun formatPathSummary(): String? {
        val src = sourceSpec ?: return null
        val dac = dacHardware ?: return null
        val srcKhz = "%.1f kHz".format(src.sampleRate / 1000.0)
        val dacKhz = "%.1f kHz".format(dac.dacSampleRate / 1000.0)
        val appPrefix = src.appLabel?.takeIf { it.isNotBlank() }?.let { "$it · " } ?: ""
        val encSuffix = if (sourceEncodingTag.isNotBlank()) " ($sourceEncodingTag)" else ""
        return appPrefix + when {
            engineMode == RootCaptureEngineMode.LSPOSED_DIRECT && isBitPerfectRateMatch ->
                "${src.bitDepth}-bit/$srcKhz$encSuffix -> ${dac.shortFormatTag}/$dacKhz [1:1 Bit-Perfect]"
            engineMode == RootCaptureEngineMode.LSPOSED_DIRECT ->
                "${src.bitDepth}-bit/$srcKhz$encSuffix -> ${dac.shortFormatTag}/$dacKhz [LSPosed 直截]"
            submixRateCapped ->
                "${src.bitDepth}-bit/$srcKhz -> r_submix $dacKhz -> ${dac.shortFormatTag}/$dacKhz (Int)"
            isBitPerfectRateMatch ->
                "${src.bitDepth}-bit/$srcKhz -> ${dac.shortFormatTag}/$dacKhz (Zero-SRC)"
            else ->
                "${src.bitDepth}-bit/$srcKhz -> ${dac.shortFormatTag}/$dacKhz (Rate-Mapped)"
        }
    }
}

sealed class DacConnectionState {
    data object Disconnected : DacConnectionState()
    data class RequestingPermission(val deviceName: String) : DacConnectionState()
    data class Connecting(val deviceName: String) : DacConnectionState()
    data class Connected(
        val device: UsbDevice,
        val profile: DacProfile,
        val fullReport: String
    ) : DacConnectionState()

    data class Error(val message: String) : DacConnectionState()
}

data class VolumeHudState(
    val volumeDb: Double,
    val minDb: Double,
    val maxDb: Double,
    val direction: Int,
    val eventId: Long
)

private data class ActiveUsbSession(
    val device: UsbDevice,
    val connection: UsbDeviceConnection,
    val profile: DacProfile
)

sealed class UsbAutoStartOutcome {
    data object Success : UsbAutoStartOutcome()
    data class Failed(val reason: String) : UsbAutoStartOutcome()
}

@OptIn(FlowPreview::class)
class RootDacManager(context: Context) {

    companion object {
        private const val TAG = "RootDacManager"
        private const val PREFS_NAME = "bitperfect_root_universal_prefs"
        private const val KEY_CAPTURE_SCOPE = "capture_scope_mode"
        private const val KEY_SELECTED_APP_PKG = "selected_app_pkg"
        private const val KEY_AUTO_START_ON_USB_ATTACH = "auto_start_bridge_on_usb_attach"
        private const val KEY_AUTO_LAUNCH_ON_USB_ATTACH = "auto_launch_app_on_usb_attach"
        private const val KEY_AUTO_LAUNCH_APP_PKG = "auto_launch_app_pkg"
        private const val AUTO_START_DEBOUNCE_MS = 2500L
        private const val KEY_VOLUME_KEY_ENABLED = "volume_key_takeover_enabled"
        private const val KEY_VOLUME_KEY_STEP_DB = "volume_key_step_db"
        private const val KEY_SAFE_VOLUME_MEMORY_ENABLED = "dac_safe_volume_memory_enabled"
        private const val KEY_DAC_VOLUME_PREFIX = "dac_vol_db_"
        private const val DEFAULT_SAFE_STARTUP_VOLUME_DB = -20.0
        private const val RHYTHM_GAME_BUFFER_MS = 40
        private const val ACTION_USB_PERMISSION = "com.bitperfect.rootdac.ACTION_USB_PERMISSION"
        private const val USB_AUDIO_SUBCLASS_CONTROL = 1
        private const val USB_AUDIO_SUBCLASS_STREAMING = 2
        private const val MAX_LOG_LINES = 650
        private const val VOLUME_DEBOUNCE_MS = 35L
        private const val LOW_LATENCY_THRESHOLD_MS = 85
        private const val IN_APP_HUD_AUTO_HIDE_MS = 1500L
    }

    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val usbManager = appContext.getSystemService(Context.USB_SERVICE) as UsbManager
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val timeFormat = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

    val socProfile: SocCompatibilityProfile = SocCompatibilityProfile.detect()

    private val reconfigureMutex = Mutex()
    private val xringBypassMutex = Mutex()

    @Volatile
    private var activeSession: ActiveUsbSession? = null

    @Volatile
    private var lastAppliedVolumeDb: Double = Double.NaN

    @Volatile
    private var pendingAutoStartBridge = false

    @Volatile
    private var pendingAutoLaunchAfterConnect = false

    @Volatile
    private var rootAccessConfirmed: Boolean = false

    @Volatile
    private var pendingUsbAttachDevice: UsbDevice? = null

    @Volatile
    private var lastAutoStartTriggerElapsedMs: Long = 0L

    private val autoStartGuardLock = Any()

    // Reentrant transition speaker-mute guard (eliminates 1-2s speaker leak during engine/rate/buffer switches)
    private val transitionMuteLock = Any()
    private var transitionMuteDepth: Int = 0
    private var savedTransitionMusicVol: Int = -1

    @Volatile
    private var preGameEngineMode: RootCaptureEngineMode = RootCaptureEngineMode.LSPOSED_DIRECT

    @Volatile
    private var preGameBufferMs: Int = 300

    // Xiaomi XRING Root Kernel ADSP Bypass (debugfs audio_debug/audio_usb)
    @Volatile
    private var isBouncingXringAdsp: Boolean = false

    private var receiversRegistered = false
    private var telemetryJob: Job? = null

    private val volumeInputFlow = MutableSharedFlow<Double>(
        replay = 0,
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )

    private val keyVolumeFlow = MutableSharedFlow<Double>(
        replay = 0,
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )

    private val volumeWriteMutex = Mutex()
    private val volumeHudOverlay = VolumeHudOverlay(appContext)
    @Volatile
    private var isActivityInForeground: Boolean = false
    @Volatile
    private var hudHideJob: Job? = null
    @Volatile
    private var hudEventSeq: Long = 0L

    private val volumeKeyController = RootVolumeKeyController(
        appContext = appContext,
        scope = scope,
        onStepVolume = { direction -> stepHardwareVolumeByKeys(direction) },
        onLog = { level, msg -> appendLog(level, "VOLKEY", msg) }
    )

    private val specSniffer = AppleMusicSpecSniffer(appContext) { level, msg ->
        appendLog(level, "ROOT", msg)
    }

    private val rootLoopbackPipeline = RootLoopbackPipeline(appContext) { level, msg ->
        appendLog(level, "CAP", msg)
    }

    private val lspDirectServer = LspDirectServer { level, msg ->
        appendLog(level, "LSP", msg)
    }

    private val xringBypassHelper = XringAdspBypassHelper { level, msg ->
        appendLog(level, "XRING", msg)
    }

    val snifferStatus: StateFlow<SnifferStatus> = specSniffer.status
    val lspStatus: StateFlow<LspConnectionStatus> = lspDirectServer.status
    val xringBypassStatus: StateFlow<XringBypassStatus> = xringBypassHelper.status

    private val _remoteSubmixProfile = MutableStateFlow<RemoteSubmixProfile?>(null)
    val remoteSubmixProfile: StateFlow<RemoteSubmixProfile?> = _remoteSubmixProfile.asStateFlow()

    private val _engineMode = MutableStateFlow(RootCaptureEngineMode.LSPOSED_DIRECT)
    val engineMode: StateFlow<RootCaptureEngineMode> = _engineMode.asStateFlow()

    private val _captureScopeMode = MutableStateFlow(
        CaptureScopeMode.fromCode(prefs.getString(KEY_CAPTURE_SCOPE, CaptureScopeMode.GLOBAL_MEDIA.code))
    )
    val captureScopeMode: StateFlow<CaptureScopeMode> = _captureScopeMode.asStateFlow()

    private val _autoStartBridgeOnUsbAttach = MutableStateFlow(
        prefs.getBoolean(KEY_AUTO_START_ON_USB_ATTACH, true)
    )
    val autoStartBridgeOnUsbAttach: StateFlow<Boolean> = _autoStartBridgeOnUsbAttach.asStateFlow()

    private val _autoLaunchAppOnUsbAttach = MutableStateFlow(
        prefs.getBoolean(KEY_AUTO_LAUNCH_ON_USB_ATTACH, false)
    )
    val autoLaunchAppOnUsbAttach: StateFlow<Boolean> = _autoLaunchAppOnUsbAttach.asStateFlow()

    private val _autoLaunchApp = MutableStateFlow<InstalledAudioApp?>(null)
    val autoLaunchApp: StateFlow<InstalledAudioApp?> = _autoLaunchApp.asStateFlow()

    private val _usbAutoStartOutcomes = MutableSharedFlow<UsbAutoStartOutcome>(
        replay = 0,
        extraBufferCapacity = 4,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    val usbAutoStartOutcomes: SharedFlow<UsbAutoStartOutcome> = _usbAutoStartOutcomes.asSharedFlow()

    private val _selectedApp = MutableStateFlow<InstalledAudioApp?>(null)
    val selectedApp: StateFlow<InstalledAudioApp?> = _selectedApp.asStateFlow()

    private val _installedApps = MutableStateFlow<List<InstalledAudioApp>>(emptyList())
    val installedApps: StateFlow<List<InstalledAudioApp>> = _installedApps.asStateFlow()

    private val _isScanningApps = MutableStateFlow(false)
    val isScanningApps: StateFlow<Boolean> = _isScanningApps.asStateFlow()

    private val _trackedPlayer = MutableStateFlow<ResolvedUidApp?>(null)
    val trackedPlayer: StateFlow<ResolvedUidApp?> = _trackedPlayer.asStateFlow()

    private val _discoveredDevices = MutableStateFlow<List<DiscoveredUsbAudioDevice>>(emptyList())
    val discoveredDevices: StateFlow<List<DiscoveredUsbAudioDevice>> = _discoveredDevices.asStateFlow()

    private val _connectionState = MutableStateFlow<DacConnectionState>(DacConnectionState.Disconnected)
    val connectionState: StateFlow<DacConnectionState> = _connectionState.asStateFlow()

    private val _telemetry = MutableStateFlow(StreamTelemetry())
    val telemetry: StateFlow<StreamTelemetry> = _telemetry.asStateFlow()

    private val _bridgeState = MutableStateFlow(RootLoopbackBridgeState())
    val bridgeState: StateFlow<RootLoopbackBridgeState> = _bridgeState.asStateFlow()

    private val _selectedPreset = MutableStateFlow(SineTestPreset(192000, 24, "192 kHz / 24-bit"))
    val selectedPreset: StateFlow<SineTestPreset> = _selectedPreset.asStateFlow()

    private val _volumeDb = MutableStateFlow(0.0)
    val volumeDb: StateFlow<Double> = _volumeDb.asStateFlow()

    private val _volumeKeyEnabled = MutableStateFlow(
        prefs.getBoolean(KEY_VOLUME_KEY_ENABLED, true)
    )
    val volumeKeyEnabled: StateFlow<Boolean> = _volumeKeyEnabled.asStateFlow()

    private val _volumeKeyStepDb = MutableStateFlow(
        prefs.getFloat(KEY_VOLUME_KEY_STEP_DB, 1.0f).toDouble().coerceIn(0.5, 3.0)
    )
    val volumeKeyStepDb: StateFlow<Double> = _volumeKeyStepDb.asStateFlow()

    private val _safeVolumeMemoryEnabled = MutableStateFlow(
        prefs.getBoolean(KEY_SAFE_VOLUME_MEMORY_ENABLED, true)
    )
    val safeVolumeMemoryEnabled: StateFlow<Boolean> = _safeVolumeMemoryEnabled.asStateFlow()

    val volumeKeyStatus: StateFlow<RootVolumeKeyStatus> = volumeKeyController.status

    private val _inAppVolumeHud = MutableStateFlow<VolumeHudState?>(null)
    val inAppVolumeHud: StateFlow<VolumeHudState?> = _inAppVolumeHud.asStateFlow()

    @Volatile
    private var lspBufferDurationMs: Int = 300

    @Volatile
    private var loopbackBufferDurationMs: Int = 60

    private val _bufferDurationMs = MutableStateFlow(300)
    val bufferDurationMs: StateFlow<Int> = _bufferDurationMs.asStateFlow()

    /** 0 = Auto match source bit-depth (16/24/32-bit), 24 = S24_3LE (Alt#2), 32 = S32_LE (Alt#3) */
    private val _preferredBridgeBitDepth = MutableStateFlow(0)
    val preferredBridgeBitDepth: StateFlow<Int> = _preferredBridgeBitDepth.asStateFlow()

    private val _logs = MutableStateFlow<List<LogEntry>>(emptyList())
    val logs: StateFlow<List<LogEntry>> = _logs.asStateFlow()

    private val nativeLogListener = object : NativeLogListener {
        override fun onNativeLog(level: Int, message: String) {
            appendLog(level = level, source = "C++", message = message)
        }
    }

    private val nativeIsoThreadListener = object : NativeIsoThreadListener {
        override fun onIsoThreadStarted(tid: Int) {
            specSniffer.elevateThreadToSchedFifo(
                tid = tid,
                priority = 50,
                label = "USB_ISO",
                isIsoThread = true
            )
        }
    }

    private val permissionReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != ACTION_USB_PERMISSION) return
            val device = intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
            val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
            refreshDevices()
            if (device == null) {
                appendLog(3, "KT", "USB 授权回调缺少 UsbDevice 参数")
                _connectionState.value = DacConnectionState.Error("USB permission callback missing device")
                return
            }
            if (granted) {
                val autoStart = pendingAutoStartBridge
                val autoLaunch = pendingAutoLaunchAfterConnect
                pendingAutoStartBridge = false
                pendingAutoLaunchAfterConnect = false
                appendLog(1, "KT", "USB 权限已授予: ${deviceDisplayName(device)}")
                connectWithPermission(
                    device,
                    autoStartBridgeAfterConnect = autoStart,
                    triggeredByUsbAttach = autoLaunch
                )
            } else {
                pendingAutoStartBridge = false
                pendingAutoLaunchAfterConnect = false
                appendLog(2, "KT", "USB 权限被拒绝: ${deviceDisplayName(device)}")
                _connectionState.value = DacConnectionState.Error("用户拒绝了 USB 授权")
                _usbAutoStartOutcomes.tryEmit(UsbAutoStartOutcome.Failed("USB permission denied"))
            }
        }
    }

    private val hotplugReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                UsbManager.ACTION_USB_DEVICE_ATTACHED -> {
                    val dev = intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
                    if (isBouncingXringAdsp) {
                        appendLog(0, "XRING", "ADSP 旁路重枚举：检测到新 USB 设备接入 (${dev?.let(::deviceDisplayName) ?: "unknown"})")
                    } else {
                        appendLog(1, "KT", "检测到 USB 设备接入: ${dev?.let(::deviceDisplayName) ?: "unknown"}")
                    }
                    refreshDevices()
                    RootQsTileHelper.requestUpdates(appContext)
                    if (!isBouncingXringAdsp) {
                        handleUsbDeviceAttached(dev, "hotplug_receiver")
                    }
                }
                UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                    val dev = intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
                    if (isBouncingXringAdsp) {
                        appendLog(0, "XRING", "ADSP 旁路重枚举中，忽略瞬态 USB 断连事件")
                        return
                    }
                    synchronized(autoStartGuardLock) {
                        val isRelevantAudioDetach = dev == null ||
                            pendingUsbAttachDevice?.deviceId == dev.deviceId ||
                            activeSession?.device?.deviceId == dev.deviceId ||
                            collectUniqueAudioInterfaces(dev).isNotEmpty()
                        if (isRelevantAudioDetach) {
                            pendingUsbAttachDevice = null
                            lastAutoStartTriggerElapsedMs = 0L
                        }
                    }
                    appendLog(2, "KT", "检测到 USB 设备拔出: ${dev?.let(::deviceDisplayName) ?: "unknown"}")
                    if (dev != null && activeSession?.device?.deviceId == dev.deviceId) {
                        disconnect("USB DAC 已物理拔出", restoreXringStockAdsp = false)
                    }
                    refreshDevices()
                    RootQsTileHelper.requestUpdates(appContext)
                    if (socProfile.vendor == SocVendor.XRING) {
                        scope.launch {
                            xringBypassHelper.armDirectBypassIfNeeded("USB 拔出后自动保持旁路就绪")
                        }
                    }
                }
            }
        }
    }

    init {
        scope.launch {
            volumeInputFlow
                .debounce(VOLUME_DEBOUNCE_MS)
                .distinctUntilChanged()
                .collectLatest { db ->
                    applyHardwareVolumeDb(db)
                }
        }
        scope.launch {
            keyVolumeFlow.collectLatest { db ->
                applyHardwareVolumeDb(db)
            }
        }
        syncVolumeKeyController()
    }

    fun start() {
        NativeUsbAudioBridge.setLogListener(nativeLogListener)
        NativeUsbAudioBridge.setIsoThreadListener(nativeIsoThreadListener)

        // Crash-proof fsync() USB syscall trace surfacing
        val traceFile = File(appContext.filesDir, "last_usb_trace.txt")
        NativeUsbAudioBridge.setTraceFilePath(traceFile.absolutePath)
        if (traceFile.isFile) {
            val prevTrace = runCatching { traceFile.readText().trim() }.getOrDefault("")
            if (prevTrace.isNotEmpty() && !prevTrace.contains("DONE closeLocked")) {
                appendLog(2, "PREV-USB", "检测到上次未正常关闭的 USB 系统调用轨迹 (last_usb_trace.txt):")
                prevTrace.lines().takeLast(20).forEach { line ->
                    appendLog(2, "PREV-USB", "  $line")
                }
            }
        }

        restoreSavedSelectedApp()
        restoreSavedAutoLaunchApp()
        refreshInstalledApps()

        appendLog(
            1,
            "KT",
            "BitPerfect Root DAC v${BuildConfig.VERSION_NAME} (全平台通用 · 全应用 LSPosed 192kHz + Root 环回) 已启动"
        )
        appendLog(1, "SOC", "${socProfile.diagnosticSummary()} -> ${socProfile.strategyDescription(isZh = true)}")

        if (!receiversRegistered) {
            ContextCompat.registerReceiver(
                appContext,
                permissionReceiver,
                IntentFilter(ACTION_USB_PERMISSION),
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
            val hotplugFilter = IntentFilter().apply {
                addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
                addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
            }
            ContextCompat.registerReceiver(
                appContext,
                hotplugReceiver,
                hotplugFilter,
                ContextCompat.RECEIVER_EXPORTED
            )
            receiversRegistered = true
        }
        refreshDevices()

        if (socProfile.vendor == SocVendor.XRING) {
            scope.launch {
                initializeXringBypassOnStartup()
            }
        }
    }

    fun onRootAccessConfirmed() {
        rootAccessConfirmed = true
        val needXringInit = socProfile.vendor == SocVendor.XRING &&
            xringBypassStatus.value.state in setOf(
                XringBypassState.NO_ROOT,
                XringBypassState.NOT_APPLICABLE,
                XringBypassState.ERROR
            )
        val queued = synchronized(autoStartGuardLock) {
            pendingUsbAttachDevice.also { pendingUsbAttachDevice = null }
        }
        if (needXringInit) {
            scope.launch {
                initializeXringBypassOnStartup()
                if (queued != null) {
                    val fresh = resolveLiveUsbAudioDevice(queued, queued.vendorId, queued.productId) ?: queued
                    handleUsbDeviceAttached(fresh, "root_confirmed")
                }
            }
        } else if (queued != null) {
            handleUsbDeviceAttached(queued, "root_confirmed")
        }
    }

    fun setAutoStartBridgeOnUsbAttach(enabled: Boolean) {
        if (_autoStartBridgeOnUsbAttach.value == enabled) return
        _autoStartBridgeOnUsbAttach.value = enabled
        prefs.edit().putBoolean(KEY_AUTO_START_ON_USB_ATTACH, enabled).apply()
        appendLog(1, "KT", "Auto-Start Bridge on USB Attach: ${if (enabled) "ON" else "OFF"}")
    }

    fun handleUsbDeviceAttached(device: UsbDevice?, source: String) {
        if (!_autoStartBridgeOnUsbAttach.value || isBouncingXringAdsp) return
        if (device != null && collectUniqueAudioInterfaces(device).isEmpty()) return
        refreshDevices()
        val targetDevice = device ?: _discoveredDevices.value.firstOrNull()?.device ?: return

        synchronized(autoStartGuardLock) {
            if (_telemetry.value.sineRunning) {
                return
            }
            if (activeSession != null && _bridgeState.value.active) {
                appendLog(1, "KT", "Auto-Start ($source): bridge already active, skipped")
                return
            }
            val conn = _connectionState.value
            if (conn is DacConnectionState.Connecting || conn is DacConnectionState.RequestingPermission) {
                return
            }
            if (!rootAccessConfirmed) {
                pendingUsbAttachDevice = targetDevice
                appendLog(1, "KT", "Auto-Start ($source): queued awaiting Root confirmation")
                return
            }
            val now = SystemClock.elapsedRealtime()
            if (now - lastAutoStartTriggerElapsedMs < AUTO_START_DEBOUNCE_MS) {
                return
            }
            lastAutoStartTriggerElapsedMs = now
            pendingUsbAttachDevice = null
        }

        if (activeSession != null && activeSession?.device?.deviceId == targetDevice.deviceId) {
            appendLog(1, "KT", "Auto-Start ($source): DAC already claimed, starting bridge...")
            scope.launch {
                startBridgeWithActiveSessionInternal(triggeredByUsbAttach = true)
            }
        } else {
            appendLog(1, "KT", "Auto-Start ($source): claiming ${deviceDisplayName(targetDevice)} & starting bridge...")
            scope.launch {
                val readyDev = prepareXringDeviceForConnect(targetDevice) ?: run {
                    _usbAutoStartOutcomes.tryEmit(UsbAutoStartOutcome.Failed("XRING prepare failed"))
                    return@launch
                }
                requestConnectDirect(readyDev, autoStartBridge = true, triggeredByUsbAttach = true)
            }
        }
    }

    fun setAutoLaunchAppOnUsbAttach(enabled: Boolean) {
        if (_autoLaunchAppOnUsbAttach.value == enabled) return
        _autoLaunchAppOnUsbAttach.value = enabled
        prefs.edit().putBoolean(KEY_AUTO_LAUNCH_ON_USB_ATTACH, enabled).apply()
        appendLog(1, "KT", "Auto-Launch App on USB Attach: ${if (enabled) "ON" else "OFF"}")
    }

    fun setAutoLaunchApp(app: InstalledAudioApp?) {
        _autoLaunchApp.value = app
        if (app == null) {
            prefs.edit().remove(KEY_AUTO_LAUNCH_APP_PKG).apply()
            appendLog(1, "KT", "Auto-Launch App cleared")
        } else {
            prefs.edit().putString(KEY_AUTO_LAUNCH_APP_PKG, app.packageName).apply()
            appendLog(1, "KT", "Auto-Launch App set: ${app.label} (${app.packageName})")
        }
    }

    fun isBridgeActive(): Boolean = activeSession != null && _bridgeState.value.active

    fun resolveAutoLaunchPackageForUsbAttach(device: UsbDevice?): String? {
        if (!_autoStartBridgeOnUsbAttach.value || !_autoLaunchAppOnUsbAttach.value) return null
        if (_telemetry.value.sineRunning || isBouncingXringAdsp) return null
        if (device != null && collectUniqueAudioInterfaces(device).isEmpty()) return null
        val pkg = _autoLaunchApp.value?.packageName?.takeIf { it.isNotBlank() } ?: return null
        return pkg.takeIf { appContext.packageManager.getLaunchIntentForPackage(it) != null }
    }

    fun launchPackageViaRoot(pkg: String, reason: String) {
        scope.launch {
            val launchIntent = appContext.packageManager.getLaunchIntentForPackage(pkg) ?: return@launch
            val component = launchIntent.component?.flattenToShortString()
            val safeComponent = component?.replace("'", "'\"'\"'")
            val safePkg = pkg.replace("'", "'\"'\"'")
            val cmd = if (!safeComponent.isNullOrBlank()) {
                "cmd activity start-activity --user current -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n '$safeComponent' -f 0x10200000"
            } else {
                "monkey -p '$safePkg' -c android.intent.category.LAUNCHER 1"
            }
            val res = Shell.cmd(cmd).exec()
            val detail = (res.out + res.err).joinToString(" ").trim()
            appendLog(
                if (res.isSuccess) 1 else 2,
                "KT",
                "Auto-Launch ($reason): ${component ?: pkg} (rc=${res.code}) $detail"
            )
        }
    }

    private suspend fun initializeXringBypassOnStartup() {
        xringBypassMutex.withLock {
            val result = xringBypassHelper.initializeOnStartup { bouncing ->
                isBouncingXringAdsp = bouncing
            }
            if (result.reEnumerated) {
                delay(250L)
                refreshDevices()
            }
        }
    }

    fun stop() {
        runBlocking {
            withTimeoutOrNull(1800L) {
                val hadSession = activeSession != null
                disconnectInternal(
                    reason = "Manager stopped",
                    restoreXringStockAdsp = (socProfile.vendor == SocVendor.XRING)
                )
                if (!hadSession && socProfile.vendor == SocVendor.XRING) {
                    xringBypassHelper.restoreStockAdspMode("应用退出恢复默认")
                }
            }
        }
        if (receiversRegistered) {
            runCatching { appContext.unregisterReceiver(permissionReceiver) }
            runCatching { appContext.unregisterReceiver(hotplugReceiver) }
            receiversRegistered = false
        }
        NativeUsbAudioBridge.setIsoThreadListener(null)
        NativeUsbAudioBridge.setLogListener(null)
    }

    fun clearLogs() {
        _logs.value = emptyList()
    }

    fun formatAllLogs(): String {
        return _logs.value.joinToString(separator = "\n") { entry ->
            val lvl = when (entry.level) {
                0 -> "D"
                1 -> "I"
                2 -> "W"
                else -> "E"
            }
            "${entry.timestamp} [$lvl/${entry.source}] ${entry.message}"
        }
    }

    private fun collectSensitiveAppLabels(): List<String> {
        return buildList {
            _selectedApp.value?.label?.let { add(it) }
            _trackedPlayer.value?.label?.let { add(it) }
            _bridgeState.value.sourceSpec?.appLabel?.let { add(it) }
        }
    }

    fun formatSanitizedLogsForIssue(): String {
        val rawLines = _logs.value.map { entry ->
            val lvl = when (entry.level) {
                0 -> "D"
                1 -> "I"
                2 -> "W"
                else -> "E"
            }
            "${entry.timestamp} [$lvl/${entry.source}] ${entry.message}"
        }
        val dacSummary = activeSession?.profile?.let { p ->
            "${p.productName} (${p.manufacturer.ifBlank { "USB" }}) | VID:PID=${p.vidPidHex} | ${p.uacVersion} | ${p.usbSpeed}"
        } ?: _discoveredDevices.value.firstOrNull()?.let { d ->
            "${d.displayName} | VID:PID=${d.vidPid} (unclaimed)"
        } ?: "none"
        val bitStr = when (_preferredBridgeBitDepth.value) {
            0 -> "Auto"
            32 -> "32-bit"
            else -> "24-bit"
        }
        val modeSummary = "${_engineMode.value.name} / ${_captureScopeMode.value.name} | Buffer=${_bufferDurationMs.value}ms | BitDepth=$bitStr | active=${_bridgeState.value.active}"
        val header = IssueLogSanitizer.EnvironmentHeader(
            edition = "BitPerfect Root DAC",
            versionName = BuildConfig.VERSION_NAME,
            versionCode = BuildConfig.VERSION_CODE,
            socSummary = socProfile.diagnosticSummary(),
            dacSummary = dacSummary,
            modeSummary = modeSummary
        )
        return IssueLogSanitizer.buildSanitizedIssueReport(
            header = header,
            rawLines = rawLines,
            extraSensitiveLabels = collectSensitiveAppLabels()
        )
    }

    // -------------------------------------------------------------------------
    // Universal Multi-Player Scope & App Picker Management
    // -------------------------------------------------------------------------

    private fun restoreSavedSelectedApp() {
        val savedPkg = prefs.getString(KEY_SELECTED_APP_PKG, null)?.trim().orEmpty()
        if (savedPkg.isNotEmpty()) {
            val resolved = InstalledAppScanner.resolvePackageToApp(appContext, savedPkg)
            if (resolved != null) {
                _selectedApp.value = resolved
            } else if (_captureScopeMode.value == CaptureScopeMode.SINGLE_APP) {
                _captureScopeMode.value = CaptureScopeMode.GLOBAL_MEDIA
                prefs.edit().putString(KEY_CAPTURE_SCOPE, CaptureScopeMode.GLOBAL_MEDIA.code).apply()
            }
        }
    }

    private fun restoreSavedAutoLaunchApp() {
        val savedPkg = prefs.getString(KEY_AUTO_LAUNCH_APP_PKG, null)?.trim().orEmpty()
        if (savedPkg.isNotEmpty()) {
            val resolved = InstalledAppScanner.resolvePackageToApp(appContext, savedPkg)
            if (resolved != null) {
                _autoLaunchApp.value = resolved
            } else {
                prefs.edit().remove(KEY_AUTO_LAUNCH_APP_PKG).apply()
            }
        }
    }

    fun refreshInstalledApps() {
        if (_isScanningApps.value) return
        scope.launch {
            _isScanningApps.value = true
            try {
                val scanned = InstalledAppScanner.scanLaunchableApps(appContext)
                _installedApps.value = scanned
                val curSelPkg = _selectedApp.value?.packageName
                    ?: prefs.getString(KEY_SELECTED_APP_PKG, null)
                if (!curSelPkg.isNullOrBlank()) {
                    scanned.firstOrNull { it.packageName == curSelPkg }?.let { fresh ->
                        _selectedApp.value = fresh
                    }
                }
                val curAutoPkg = _autoLaunchApp.value?.packageName
                    ?: prefs.getString(KEY_AUTO_LAUNCH_APP_PKG, null)
                if (!curAutoPkg.isNullOrBlank()) {
                    scanned.firstOrNull { it.packageName == curAutoPkg }?.let { fresh ->
                        _autoLaunchApp.value = fresh
                    }
                }
            } finally {
                _isScanningApps.value = false
            }
        }
    }

    fun setCaptureScopeMode(mode: CaptureScopeMode) {
        if (_captureScopeMode.value == mode) return
        _captureScopeMode.value = mode
        prefs.edit().putString(KEY_CAPTURE_SCOPE, mode.code).apply()

        val label = if (mode == CaptureScopeMode.GLOBAL_MEDIA) {
            "全局自动追踪 (任意音乐/音声/音游)"
        } else {
            "指定单个应用锁定 (${_selectedApp.value?.label ?: "待选择应用"})"
        }
        appendLog(1, "KT", "捕获范围已切换: $label")

        if (mode == CaptureScopeMode.SINGLE_APP && _selectedApp.value == null) {
            return
        }

        if (_bridgeState.value.active) {
            rebindScopeIfActive()
        }
    }

    fun selectTargetApp(app: InstalledAudioApp) {
        _selectedApp.value = app
        _captureScopeMode.value = CaptureScopeMode.SINGLE_APP
        prefs.edit()
            .putString(KEY_CAPTURE_SCOPE, CaptureScopeMode.SINGLE_APP.code)
            .putString(KEY_SELECTED_APP_PKG, app.packageName)
            .apply()

        _trackedPlayer.value = ResolvedUidApp(
            uid = app.uid,
            packageName = app.packageName,
            label = app.label,
            icon = app.icon
        )
        appendLog(1, "KT", "已锁定单应用目标: ${app.label} (${app.packageName}, UID=${app.uid})")
        specSniffer.applyRootBackgroundKeepAlive(listOf(app.packageName))

        if (_bridgeState.value.active) {
            rebindScopeIfActive()
        }
    }

    private fun rebindScopeIfActive() {
        scope.launch {
            val curState = _bridgeState.value
            if (!curState.active) return@launch
            val targetUid = resolveEffectiveTargetUid()
            if (curState.engineMode == RootCaptureEngineMode.LSPOSED_DIRECT) {
                lspDirectServer.setTargetUidFilter(targetUid)
                _bridgeState.update {
                    it.copy(
                        captureScopeMode = _captureScopeMode.value,
                        targetUid = targetUid
                    )
                }
            } else {
                stopRootLoopbackBridgeInternal(updateServiceNotification = false, pauseMedia = false)
                startBridgeWithActiveSessionInternal()
            }
        }
    }

    fun resolveEffectiveTargetUid(): Int? {
        return when (_captureScopeMode.value) {
            CaptureScopeMode.GLOBAL_MEDIA -> null
            CaptureScopeMode.SINGLE_APP -> _selectedApp.value?.uid?.takeIf { it > 0 }
        }
    }

    fun resolvePreferredLaunchTarget(): Pair<String, String>? {
        if (_captureScopeMode.value == CaptureScopeMode.SINGLE_APP) {
            _selectedApp.value?.let { return it.packageName to it.label }
        }
        _trackedPlayer.value?.let { return it.packageName to it.label }
        _bridgeState.value.sourceSpec?.let { spec ->
            val pkg = spec.packageName
            if (!pkg.isNullOrBlank()) {
                return pkg to (spec.appLabel ?: pkg)
            }
        }
        val firstAudio = _installedApps.value.firstOrNull { it.isRecommendedAudio }
        if (firstAudio != null) {
            return firstAudio.packageName to firstAudio.label
        }
        return null
    }

    private fun isLowLatencyMode(): Boolean = _bufferDurationMs.value <= LOW_LATENCY_THRESHOLD_MS

    private fun pauseExternalMediaPlayback() {
        runCatching {
            val now = SystemClock.uptimeMillis()
            audioManager.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PAUSE, 0))
            audioManager.dispatchMediaKeyEvent(KeyEvent(now, now + 10, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PAUSE, 0))
            appendLog(1, "GUARD", "防外放保护已触发：已发送媒体暂停指令")
        }
    }

    /**
     * Reentrant zero-leak guard for live engine / sample-rate / buffer transitions.
     * Temporarily zeroes STREAM_MUSIC before tearing down the active capture policy/socket so
     * audio never leaks out of the phone speaker during the 0.6-2.0s daemon restart gap.
     */
    private suspend fun <T> withTransitionSpeakerMute(
        pauseBeforeTeardown: Boolean = false,
        restoreDelayMs: Long = 60L,
        block: suspend () -> T
    ): T {
        val (acquired, mutedNow) = synchronized(transitionMuteLock) {
            val first = (transitionMuteDepth == 0)
            transitionMuteDepth++
            var didMute = false
            if (first) {
                val curVol = runCatching {
                    audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
                }.getOrDefault(0)
                if (curVol > 0) {
                    savedTransitionMusicVol = curVol
                    runCatching {
                        audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, 0, 0)
                    }
                    didMute = true
                } else {
                    savedTransitionMusicVol = -1
                }
            }
            first to didMute
        }
        if (acquired && pauseBeforeTeardown) {
            pauseExternalMediaPlayback()
        }
        if (acquired && (mutedNow || pauseBeforeTeardown)) {
            delay(35L)
        }
        return try {
            block()
        } finally {
            val volToRestore = synchronized(transitionMuteLock) {
                transitionMuteDepth = (transitionMuteDepth - 1).coerceAtLeast(0)
                if (transitionMuteDepth == 0) {
                    val v = savedTransitionMusicVol
                    savedTransitionMusicVol = -1
                    v
                } else {
                    -1
                }
            }
            if (volToRestore > 0) {
                withContext(NonCancellable) {
                    if (restoreDelayMs > 0L) delay(restoreDelayMs)
                    if (!_bridgeState.value.active && !pauseBeforeTeardown) {
                        pauseExternalMediaPlayback()
                        delay(80L)
                    }
                    runCatching {
                        audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, volToRestore, 0)
                    }
                }
            }
        }
    }

    fun dumpSnifferDiagnosticSnapshot(onReady: ((String) -> Unit)? = null) {
        val t = NativeUsbAudioBridge.getTelemetry()
        val usbTopo = _discoveredDevices.value.firstOrNull()?.let { d ->
            "${d.topologyInfo.topology.name} (${d.topologyInfo.detail})"
        } ?: "none"
        val diagHeader = buildString {
            append("Platform: ${socProfile.diagnosticSummary()}\n")
            append("UsbTopology: $usbTopo | XringBypass: ${xringBypassStatus.value.diagnosticSummary()}\n")
            append("Scope: ${_captureScopeMode.value.name} (selected=${_selectedApp.value?.packageName ?: "GLOBAL"}, tracked=${_trackedPlayer.value?.packageName ?: "none"})\n")
            append("Engine: ${_engineMode.value.name} | lspConnected=${lspStatus.value.clientConnected} (${lspStatus.value.connectedPackages}) | submix=${_remoteSubmixProfile.value?.rawSummary ?: "unprobed"}\n")
            append("Telemetry: streaming=${t.streaming}, rate=${t.sampleRate}Hz, fmt=${t.format}, SPSC=${"%.1f".format(t.bufferedMs)}/${t.targetBufferMs}ms (min=${"%.1f".format(t.minBufferedMs)}ms), underruns=${t.underruns}, xferErr=${t.transferErrors}, maxGap=${"%.2f".format(t.maxUsbGapMs)}ms, drift=(+${t.driftInsertedFrames}/-${t.driftDroppedFrames}), peak=${"%.1f".format(t.peakDbfs)}dBFS")
        }
        appendLog(1, "DIAG", diagHeader.replace('\n', ' '))
        val uid = resolveEffectiveTargetUid() ?: _trackedPlayer.value?.uid
        val sensitiveLabels = collectSensitiveAppLabels()
        specSniffer.dumpDiagnosticSnapshot(headerLine = diagHeader, targetUid = uid) { rawSnapshot ->
            val sanitized = IssueLogSanitizer.sanitizeSnapshot(rawSnapshot, sensitiveLabels)
            onReady?.invoke(sanitized)
        }
    }

    fun setEngineMode(mode: RootCaptureEngineMode) {
        if (_engineMode.value == mode) return
        _engineMode.value = mode
        val nextBufMs = if (mode == RootCaptureEngineMode.LSPOSED_DIRECT) {
            lspBufferDurationMs
        } else {
            loopbackBufferDurationMs
        }
        _bufferDurationMs.value = nextBufMs
        NativeUsbAudioBridge.setBufferDurationMs(nextBufMs)
        val modeLabel = when (mode) {
            RootCaptureEngineMode.LSPOSED_DIRECT -> "LSPosed 源码直截 (全应用真 16/24/32-bit · 192kHz · ${nextBufMs}ms)"
            RootCaptureEngineMode.ROOT_SUBMIX_LOOPBACK -> "Root 免 LSPosed 环回 (全应用/视频·游戏 · ${nextBufMs}ms 低延迟 · 0 外放漏音)"
        }
        appendLog(1, "KT", "已切换捕获引擎 -> $modeLabel")
        if (_bridgeState.value.active) {
            scope.launch {
                val switchingToLsp = (mode == RootCaptureEngineMode.LSPOSED_DIRECT)
                withTransitionSpeakerMute(
                    pauseBeforeTeardown = switchingToLsp,
                    restoreDelayMs = if (switchingToLsp) 120L else 60L
                ) {
                    stopRootLoopbackBridgeInternal(updateServiceNotification = false, pauseMedia = false)
                    startBridgeWithActiveSessionInternal()
                }
                RootQsTileHelper.requestUpdates(appContext)
            }
        } else {
            _bridgeState.update { it.copy(engineMode = mode) }
            RootQsTileHelper.requestUpdates(appContext)
        }
    }

    fun isRhythmGameModeActive(): Boolean {
        return _engineMode.value == RootCaptureEngineMode.ROOT_SUBMIX_LOOPBACK &&
            _bufferDurationMs.value <= LOW_LATENCY_THRESHOLD_MS
    }

    fun toggleRhythmGameMode() {
        val enableGameMode = !isRhythmGameModeActive()
        if (enableGameMode) {
            preGameEngineMode = _engineMode.value
            preGameBufferMs = _bufferDurationMs.value
            loopbackBufferDurationMs = RHYTHM_GAME_BUFFER_MS
            _engineMode.value = RootCaptureEngineMode.ROOT_SUBMIX_LOOPBACK
            _bufferDurationMs.value = RHYTHM_GAME_BUFFER_MS
            NativeUsbAudioBridge.setBufferDurationMs(RHYTHM_GAME_BUFFER_MS)
            appendLog(1, "QS", "快捷磁贴：已开启音游 ${RHYTHM_GAME_BUFFER_MS}ms 低延迟模式 (Root 环回 · 恒定 PLL)")
        } else {
            val targetMode = if (preGameEngineMode == RootCaptureEngineMode.ROOT_SUBMIX_LOOPBACK &&
                preGameBufferMs <= LOW_LATENCY_THRESHOLD_MS
            ) {
                RootCaptureEngineMode.LSPOSED_DIRECT
            } else {
                preGameEngineMode
            }
            val targetBufMs = if (targetMode == RootCaptureEngineMode.LSPOSED_DIRECT) {
                lspBufferDurationMs.coerceIn(150, 600)
            } else {
                preGameBufferMs.coerceIn(150, 600)
            }
            _engineMode.value = targetMode
            _bufferDurationMs.value = targetBufMs
            NativeUsbAudioBridge.setBufferDurationMs(targetBufMs)
            appendLog(
                1,
                "QS",
                if (targetMode == RootCaptureEngineMode.LSPOSED_DIRECT) {
                    "快捷磁贴：已切回 Hi-Fi 音乐模式 (LSPosed 直截 · ${targetBufMs}ms)"
                } else {
                    "快捷磁贴：已切回 Hi-Fi 音乐模式 (Root 环回 · ${targetBufMs}ms)"
                }
            )
        }

        if (_bridgeState.value.active) {
            val switchingToLsp = (_engineMode.value == RootCaptureEngineMode.LSPOSED_DIRECT)
            scope.launch {
                withTransitionSpeakerMute(
                    pauseBeforeTeardown = switchingToLsp,
                    restoreDelayMs = if (switchingToLsp) 120L else 60L
                ) {
                    stopRootLoopbackBridgeInternal(updateServiceNotification = false, pauseMedia = false)
                    startBridgeWithActiveSessionInternal()
                }
                RootQsTileHelper.requestUpdates(appContext)
            }
        } else {
            _bridgeState.update { it.copy(engineMode = _engineMode.value) }
            RootQsTileHelper.requestUpdates(appContext)
        }
    }

    /**
     * Quick Settings Tile one-tap bridge toggle.
     * Returns true when handled silently in background; returns false only when USB permission
     * requires opening MainActivity to display Android's USB permission dialog.
     */
    fun toggleBridgeFromTile(): Boolean {
        if (_bridgeState.value.active) {
            appendLog(1, "QS", "快捷磁贴：一键停止直通并保护防外放")
            stopRootLoopbackBridge()
            return true
        }
        if (activeSession != null) {
            appendLog(1, "QS", "快捷磁贴：一键启动音频直通")
            startRootLoopbackBridge()
            return true
        }
        refreshDevicesQuietly()
        val firstDev = _discoveredDevices.value.firstOrNull() ?: return true
        return if (usbManager.hasPermission(firstDev.device)) {
            appendLog(1, "QS", "快捷磁贴：自动接管 ${firstDev.displayName} 并启动直通")
            startRootLoopbackBridge()
            true
        } else {
            appendLog(1, "QS", "快捷磁贴：需要首次 USB 授权，正在拉起主界面...")
            false
        }
    }

    // -------------------------------------------------------------------------
    // USB Discovery & XRING Root Kernel ADSP Bypass Preparation
    // -------------------------------------------------------------------------

    fun refreshDevicesQuietly() {
        refreshDevices(silentLog = true)
    }

    fun refreshDevices(silentLog: Boolean = false) {
        val allUsbDevices = usbManager.deviceList.values
        val audioDevices = allUsbDevices
            .mapNotNull { dev ->
                val uniqueAudioIfIds = collectUniqueAudioInterfaces(dev)
                if (uniqueAudioIfIds.isEmpty()) return@mapNotNull null
                val topo = UsbTopologyDetector.detect(dev, allUsbDevices, socProfile.vendor)
                DiscoveredUsbAudioDevice(
                    device = dev,
                    displayName = deviceDisplayName(dev),
                    vidPid = "%04X:%04X".format(dev.vendorId, dev.productId),
                    hasPermission = usbManager.hasPermission(dev),
                    audioInterfaceCount = uniqueAudioIfIds.size,
                    topologyInfo = topo
                )
            }
            .sortedBy { it.displayName }

        _discoveredDevices.value = audioDevices
        if (!silentLog) {
            appendLog(1, "KT", "扫描 USB 总线: 发现 ${audioDevices.size} 台 USB Audio DAC")
        }
    }

    fun requestConnect(device: UsbDevice) {
        scope.launch {
            val readyDev = prepareXringDeviceForConnect(device) ?: return@launch
            requestConnectDirect(readyDev, autoStartBridge = false)
        }
    }

    private fun requestConnectDirect(
        device: UsbDevice,
        autoStartBridge: Boolean,
        triggeredByUsbAttach: Boolean = false
    ) {
        if (usbManager.hasPermission(device)) {
            appendLog(1, "KT", "已有 USB 权限: ${deviceDisplayName(device)}")
            connectWithPermission(
                device,
                autoStartBridgeAfterConnect = autoStartBridge,
                triggeredByUsbAttach = triggeredByUsbAttach
            )
        } else {
            pendingAutoStartBridge = autoStartBridge
            pendingAutoLaunchAfterConnect = triggeredByUsbAttach
            appendLog(1, "KT", "正在请求 USB 权限: ${deviceDisplayName(device)}...")
            _connectionState.value = DacConnectionState.RequestingPermission(deviceDisplayName(device))
            val explicitIntent = Intent(ACTION_USB_PERMISSION).setPackage(appContext.packageName)
            val pendingIntent = PendingIntent.getBroadcast(
                appContext,
                device.deviceId,
                explicitIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
            )
            usbManager.requestPermission(device, pendingIntent)
        }
    }

    private suspend fun prepareXringDeviceForConnect(device: UsbDevice): UsbDevice? {
        if (socProfile.vendor != SocVendor.XRING) return device

        return xringBypassMutex.withLock {
            val origVid = device.vendorId
            val origPid = device.productId
            val origDevName = device.deviceName
            val topo = UsbTopologyDetector.detect(device, usbManager.deviceList.values, socProfile.vendor)
            if (topo.topology == UsbConnectionTopology.VIA_USB_HUB) {
                // External USB Hub already stays on ARM xHCI natively.
                return@withLock resolveLiveUsbAudioDevice(device, origVid, origPid) ?: device
            }

            val status = xringBypassHelper.inspectStatus()
            when (status.state) {
                XringBypassState.NO_ROOT -> {
                    val msg = "需要 Root 权限以自动写入玄戒内核旁路开关 (${XringAdspBypassHelper.DEBUGFS_NODE})"
                    appendLog(3, "XRING", msg)
                    _connectionState.value = DacConnectionState.Error(msg)
                    return@withLock null
                }
                XringBypassState.UNSUPPORTED -> {
                    // Future XRING ROM/SoC without this debugfs node: proceed with standard libusb takeover.
                    return@withLock resolveLiveUsbAudioDevice(device, origVid, origPid) ?: device
                }
                else -> Unit
            }

            if (!status.isTrappedInAdsp) {
                if (status.audioUsbValue != 1) {
                    xringBypassHelper.armDirectBypassIfNeeded("接管前自动确认")
                }
                return@withLock resolveLiveUsbAudioDevice(device, origVid, origPid) ?: device
            }

            // Direct-plugged DAC is currently trapped in ADSP Host Mode (plugged in before bypass was armed
            // or after a previous Release DAC). Release cleanly via snd-usb-audio unbind + audio_usb=1!
            val name = deviceDisplayName(device)
            _connectionState.value = DacConnectionState.Connecting(name)
            appendLog(1, "XRING", "检测到 $name 当前由玄戒 ADSP 托管，正在自动释放并切回纯净 ARM xHCI 直通...")

            val rel = xringBypassHelper.releaseActiveDeviceFromAdspAndRearm { bouncing ->
                isBouncingXringAdsp = bouncing
            }

            val freshDev = awaitFreshUsbAudioDevice(
                vendorId = origVid,
                productId = origPid,
                previousDeviceName = origDevName,
                preferNewDeviceName = rel.reEnumerated
            )
            refreshDevices()

            if (rel.success && freshDev != null) {
                appendLog(1, "XRING", "✓ ADSP 旁路完成，准备独占接管 ${deviceDisplayName(freshDev)} (${freshDev.deviceName})")
                return@withLock freshDev
            }

            // Fallback safety: make sure audio_usb=1 stays armed so a single physical replug works immediately.
            xringBypassHelper.armDirectBypassIfNeeded("兜底保持旁路就绪")
            val hint = "玄戒内核旁路开关已写入 (audio_usb=1)，请拔下小尾巴重新插入一次即可直通"
            appendLog(2, "XRING", hint)
            _connectionState.value = DacConnectionState.Error(hint)
            null
        }
    }

    private suspend fun resolveLiveUsbAudioDevice(
        candidate: UsbDevice,
        vendorId: Int,
        productId: Int
    ): UsbDevice? {
        val currentList = usbManager.deviceList.values
        if (currentList.any { it.deviceId == candidate.deviceId }) {
            return candidate
        }
        return awaitFreshUsbAudioDevice(
            vendorId = vendorId,
            productId = productId,
            previousDeviceName = candidate.deviceName,
            preferNewDeviceName = false,
            timeoutMs = 800L
        )
    }

    private suspend fun awaitFreshUsbAudioDevice(
        vendorId: Int,
        productId: Int,
        previousDeviceName: String?,
        preferNewDeviceName: Boolean,
        timeoutMs: Long = 2600L
    ): UsbDevice? {
        val start = SystemClock.elapsedRealtime()
        var fallbackMatch: UsbDevice? = null
        while (SystemClock.elapsedRealtime() - start < timeoutMs) {
            val matches = usbManager.deviceList.values.filter { dev ->
                dev.vendorId == vendorId &&
                    dev.productId == productId &&
                    collectUniqueAudioInterfaces(dev).isNotEmpty()
            }
            val newNameMatch = matches.firstOrNull {
                previousDeviceName.isNullOrBlank() || it.deviceName != previousDeviceName
            }
            if (newNameMatch != null) {
                return newNameMatch
            }
            if (matches.isNotEmpty()) {
                fallbackMatch = matches.first()
                if (!preferNewDeviceName || (SystemClock.elapsedRealtime() - start) >= 900L) {
                    return fallbackMatch
                }
            }
            delay(100L)
        }
        return fallbackMatch
    }

    // -------------------------------------------------------------------------
    // Dual-Engine Bridge Lifecycle: Universal LSPosed 192kHz Direct & Root Loopback
    // -------------------------------------------------------------------------

    fun startRootLoopbackBridge() {
        if (activeSession == null) {
            val firstDev = _discoveredDevices.value.firstOrNull()
            if (firstDev == null) {
                appendLog(2, "KT", "未检测到外接 USB DAC，请插入小尾巴后再启动直通")
                return
            }
            appendLog(1, "KT", "一键启动：先独占接管 ${firstDev.displayName} 再激活源码直通...")
            scope.launch {
                val readyDev = prepareXringDeviceForConnect(firstDev.device) ?: return@launch
                requestConnectDirect(readyDev, autoStartBridge = true)
            }
            return
        }
        scope.launch {
            startBridgeWithActiveSessionInternal()
        }
    }

    private suspend fun startBridgeWithActiveSessionInternal(triggeredByUsbAttach: Boolean = false) {
        reconfigureMutex.withLock {
            if (activeSession == null) return@withLock
            NativeUsbAudioBridge.stopStream()
            lspDirectServer.stop()
            rootLoopbackPipeline.stopCapture()
            specSniffer.stop()

            val scopeMode = _captureScopeMode.value
            val targetUid = resolveEffectiveTargetUid()
            if (scopeMode == CaptureScopeMode.SINGLE_APP && targetUid == null) {
                val msg = "请先选择要锁定的单个应用"
                appendLog(2, "KT", msg)
                _bridgeState.value = RootLoopbackBridgeState(
                    active = false,
                    engineMode = _engineMode.value,
                    captureScopeMode = scopeMode,
                    statusMessage = msg
                )
                return@withLock
            }

            // Apply Root Doze/AppOps keep-alive for self + selected/active apps
            val initialWhitelist = buildList {
                _selectedApp.value?.packageName?.let { add(it) }
                _trackedPlayer.value?.packageName?.let { add(it) }
            }
            specSniffer.applyRootBackgroundKeepAlive(initialWhitelist)

            val mode = _engineMode.value
            if (mode == RootCaptureEngineMode.LSPOSED_DIRECT) {
                NativeUsbAudioBridge.setDirectBurstMode(true)
                val srvRes = lspDirectServer.start(
                    targetUid = targetUid,
                    onPrepareHardwareForFormat = { evt ->
                        reconfigureLspDirectForEvent(evt)
                    },
                    onFlushRequested = { _ ->
                        NativeUsbAudioBridge.flushCaptureBuffer()
                    }
                )
                if (srvRes.isFailure) {
                    val err = "本地端口绑定失败: ${srvRes.exceptionOrNull()?.message}"
                    appendLog(3, "LSP", err)
                    _bridgeState.value = RootLoopbackBridgeState(
                        active = false,
                        engineMode = mode,
                        captureScopeMode = scopeMode,
                        targetUid = targetUid,
                        statusMessage = err
                    )
                    return@withLock
                }

                val targetDesc = if (scopeMode == CaptureScopeMode.SINGLE_APP) {
                    _selectedApp.value?.label ?: "指定应用"
                } else {
                    "任意已勾选的音乐 / 音声应用"
                }
                _bridgeState.value = RootLoopbackBridgeState(
                    active = true,
                    engineMode = mode,
                    captureScopeMode = scopeMode,
                    targetUid = targetUid,
                    statusMessage = "LSPosed 源码直截就绪 · 打开 $targetDesc 播放即可"
                )
                val waitText = if (AppLanguageManager.isChinese(appContext)) {
                    "LSPosed 全应用源码直通 · 等待播放"
                } else {
                    "LSPosed Universal Direct · Waiting for playback"
                }
                RootDacService.updateStatus(appContext, waitText)
                RootQsTileHelper.requestUpdates(appContext)
            } else {
                NativeUsbAudioBridge.setDirectBurstMode(false)
                val submix = _remoteSubmixProfile.value ?: specSniffer.probeRemoteSubmixProfile().also {
                    _remoteSubmixProfile.value = it
                }

                _bridgeState.value = RootLoopbackBridgeState(
                    active = true,
                    engineMode = mode,
                    captureScopeMode = scopeMode,
                    targetUid = targetUid,
                    statusMessage = "Root 免 LSP 环回已激活 · 正在初始化..."
                )

                // Immediately arm Root Loopback at 48 kHz so rhythm games & music play from millisecond 0
                // without waiting for dumpsys polling; specSniffer dynamically shifts to 44.1 kHz / Hi-Res!
                val initialRate = if (48000 in submix.supportedRates) 48000 else submix.maxRate
                val initialSpec = DetectedAudioSpec(
                    sampleRate = initialRate,
                    bitDepth = 24,
                    rawFormatName = "RootLoopback($initialRate Hz)",
                    detectionSource = "Root AudioPolicy",
                    uid = targetUid ?: -1,
                    packageName = if (scopeMode == CaptureScopeMode.SINGLE_APP) _selectedApp.value?.packageName else null,
                    appLabel = if (scopeMode == CaptureScopeMode.SINGLE_APP) _selectedApp.value?.label else null
                )
                val initialOk = reconfigureRootSubmixLocked(initialSpec)
                if (!initialOk) {
                    _bridgeState.update { it.copy(active = false) }
                    return@withLock
                }

                specSniffer.start(targetUid = targetUid) { detectedSpec ->
                    scope.launch {
                        reconfigureMutex.withLock {
                            if (!_bridgeState.value.active ||
                                _bridgeState.value.engineMode != RootCaptureEngineMode.ROOT_SUBMIX_LOOPBACK
                            ) {
                                return@withLock
                            }
                            if (detectedSpec.uid > 0) {
                                _trackedPlayer.value = InstalledAppScanner.resolveUidToApp(appContext, detectedSpec.uid)
                            }
                            val curSubmix = _remoteSubmixProfile.value ?: specSniffer.probeRemoteSubmixProfile().also {
                                _remoteSubmixProfile.value = it
                            }
                            val (nextCaptureRate, _) = curSubmix.resolveCaptureSampleRate(detectedSpec.sampleRate)
                            val curCap = _bridgeState.value.captureConfig
                            if (curCap != null &&
                                rootLoopbackPipeline.isRunning &&
                                curCap.sampleRate == nextCaptureRate &&
                                curCap.lowLatencyMode == isLowLatencyMode() &&
                                curCap.targetUid == resolveEffectiveTargetUid()
                            ) {
                                // Same effective rate -> update metadata seamlessly without restarting daemon!
                                val updated = _bridgeState.value.copy(
                                    sourceSpec = detectedSpec,
                                    submixRateCapped = (detectedSpec.sampleRate != nextCaptureRate),
                                    isBitPerfectRateMatch = (detectedSpec.sampleRate == nextCaptureRate)
                                )
                                _bridgeState.value = updated
                                updated.formatPathSummary()?.let { RootDacService.updateStatus(appContext, it) }
                            } else {
                                reconfigureRootSubmixLocked(detectedSpec)
                            }
                        }
                    }
                }
            }
        }
        if (triggeredByUsbAttach) {
            val state = _bridgeState.value
            if (state.active) {
                _usbAutoStartOutcomes.tryEmit(UsbAutoStartOutcome.Success)
            } else {
                _usbAutoStartOutcomes.tryEmit(UsbAutoStartOutcome.Failed(state.statusMessage))
            }
        }
    }

    private suspend fun reconfigureLspDirectForEvent(evt: LspSourceFormatEvent): Boolean {
        return reconfigureMutex.withLock {
            val session = activeSession ?: return@withLock false
            val state = _bridgeState.value
            if (!state.active || state.engineMode != RootCaptureEngineMode.LSPOSED_DIRECT) {
                return@withLock false
            }

            // Resolve app icon & friendly label for the active LSPosed client
            val resolvedApp = when {
                evt.uid > 0 -> InstalledAppScanner.resolveUidToApp(appContext, evt.uid)
                evt.packageName.isNotBlank() -> InstalledAppScanner.resolvePackageToApp(appContext, evt.packageName)?.let {
                    ResolvedUidApp(it.uid, it.packageName, it.label, it.icon)
                }
                else -> null
            }
            if (resolvedApp != null) {
                _trackedPlayer.value = resolvedApp
            }
            if (evt.packageName.isNotBlank()) {
                specSniffer.applyRootBackgroundKeepAlive(listOf(evt.packageName))
            }

            val appName = resolvedApp?.label ?: evt.packageName.ifBlank { "LSPosed App" }
            val (dacTargetRate, dacExactMatch) = session.profile.resolveDacSampleRate(evt.sampleRate)
            val userPrefBits = _preferredBridgeBitDepth.value
            val desiredBits = if (userPrefBits == 0) {
                evt.sourceBitDepth.coerceIn(16, 32)
            } else {
                userPrefBits
            }

            appendLog(
                1,
                "LSP",
                "=== 硬件锁频: [$appName] ${evt.sourceBitDepth}-bit / ${evt.sampleRate} Hz (${evt.encodingName}) -> DAC ${dacTargetRate} Hz (${desiredBits}-bit) ==="
            )

            NativeUsbAudioBridge.setDirectBurstMode(true)
            val prepRes = NativeUsbAudioBridge.prepareCaptureStream(
                sampleRate = dacTargetRate,
                preferredBitDepth = desiredBits,
                sourceSampleRate = evt.sampleRate
            )
            val hwCfg = prepRes.getOrElse { err ->
                val msg = "DAC 硬件时钟切换失败: ${err.message}"
                appendLog(3, "LSP", msg)
                _bridgeState.update { it.copy(statusMessage = msg) }
                return@withLock false
            }

            lastAppliedVolumeDb = Double.NaN
            applyHardwareVolumeDb(_volumeDb.value)

            val srcSpec = DetectedAudioSpec(
                sampleRate = evt.sampleRate,
                bitDepth = evt.sourceBitDepth,
                rawFormatName = evt.encodingName,
                detectionSource = "LSPosed AudioTrack",
                piid = evt.trackId.toLong(),
                uid = evt.uid,
                packageName = evt.packageName,
                appLabel = appName
            )

            val updated = _bridgeState.value.copy(
                active = true,
                engineMode = RootCaptureEngineMode.LSPOSED_DIRECT,
                captureScopeMode = _captureScopeMode.value,
                targetUid = resolveEffectiveTargetUid(),
                sourceSpec = srcSpec,
                sourceEncodingTag = evt.encodingName,
                dacHardware = hwCfg,
                captureConfig = null,
                isBitPerfectRateMatch = dacExactMatch,
                submixRateCapped = false,
                reconfigureCount = _bridgeState.value.reconfigureCount + 1,
                statusMessage = "源码直通中 · $appName · ${evt.sourceBitDepth}-bit / ${"%.1f".format(evt.sampleRate / 1000.0)} kHz"
            )
            _bridgeState.value = updated

            val summary = updated.formatPathSummary() ?: "LSPosed 源码直通运行中"
            appendLog(1, "LSP", "✓ 锁频完成: $summary (Alt#${hwCfg.altSetting}, 音量=${"%.1f".format(_volumeDb.value)} dB)")
            RootDacService.updateStatus(appContext, summary)
            _telemetry.value = NativeUsbAudioBridge.getTelemetry()
            RootQsTileHelper.requestUpdates(appContext)
            true
        }
    }

    private suspend fun reconfigureRootSubmixLocked(sourceSpec: DetectedAudioSpec): Boolean {
        val session = activeSession ?: return false
        val state = _bridgeState.value
        if (!state.active || state.engineMode != RootCaptureEngineMode.ROOT_SUBMIX_LOOPBACK) return false

        val targetUid = resolveEffectiveTargetUid()
        val lowLatency = isLowLatencyMode()
        val submixProfile = _remoteSubmixProfile.value ?: specSniffer.probeRemoteSubmixProfile().also {
            _remoteSubmixProfile.value = it
        }
        val (captureRate, submixNativeMatch) = submixProfile.resolveCaptureSampleRate(sourceSpec.sampleRate)
        val submixRateCapped = !submixNativeMatch
        val (dacTargetRate, dacExactMatch) = session.profile.resolveDacSampleRate(captureRate)
        val exactRateMatch = submixNativeMatch && dacExactMatch

        val needsTransitionMute = rootLoopbackPipeline.isRunning || transitionMuteDepth > 0
        val setupPair: Pair<CaptureHardwareResult, ActiveCaptureConfig>? = if (needsTransitionMute) {
            withTransitionSpeakerMute(pauseBeforeTeardown = false, restoreDelayMs = 60L) {
                startRootSubmixPipelineLocked(
                    targetUid = targetUid,
                    dacTargetRate = dacTargetRate,
                    lowLatency = lowLatency
                )
            }
        } else {
            startRootSubmixPipelineLocked(
                targetUid = targetUid,
                dacTargetRate = dacTargetRate,
                lowLatency = lowLatency
            )
        }
        val (hwCfg, capCfg) = setupPair ?: return false

        val updated = _bridgeState.value.copy(
            active = true,
            engineMode = RootCaptureEngineMode.ROOT_SUBMIX_LOOPBACK,
            captureScopeMode = _captureScopeMode.value,
            targetUid = targetUid,
            sourceSpec = sourceSpec,
            sourceEncodingTag = capCfg.encodingName,
            dacHardware = hwCfg,
            captureConfig = capCfg,
            isBitPerfectRateMatch = exactRateMatch,
            submixRateCapped = submixRateCapped,
            reconfigureCount = _bridgeState.value.reconfigureCount + 1,
            statusMessage = "Root 环回运行中 · ${capCfg.sampleRate / 1000.0} kHz" +
                if (lowLatency) " · 恒定低延迟" else ""
        )
        _bridgeState.value = updated

        val summary = updated.formatPathSummary() ?: "Root 独占环回运行中"
        RootDacService.updateStatus(appContext, summary)
        _telemetry.value = NativeUsbAudioBridge.getTelemetry()
        RootQsTileHelper.requestUpdates(appContext)
        return true
    }

    private suspend fun startRootSubmixPipelineLocked(
        targetUid: Int?,
        dacTargetRate: Int,
        lowLatency: Boolean
    ): Pair<CaptureHardwareResult, ActiveCaptureConfig>? {
        NativeUsbAudioBridge.stopStream()
        rootLoopbackPipeline.stopCapture()
        NativeUsbAudioBridge.setDirectBurstMode(false)

        val prefBits = _preferredBridgeBitDepth.value
        val targetBits = if (prefBits == 0) 24 else prefBits
        val prepRes = NativeUsbAudioBridge.prepareCaptureStream(
            sampleRate = dacTargetRate,
            preferredBitDepth = targetBits
        )
        val hwCfg = prepRes.getOrElse { err ->
            val msg = "DAC 硬件时钟切换失败: ${err.message}"
            appendLog(3, "KT", msg)
            _bridgeState.update { it.copy(statusMessage = msg) }
            return null
        }

        lastAppliedVolumeDb = Double.NaN
        applyHardwareVolumeDb(_volumeDb.value)

        val capRes = rootLoopbackPipeline.startCapture(
            targetUid = targetUid,
            sampleRate = hwCfg.dacSampleRate,
            lowLatencyMode = lowLatency,
            onCaptureThreadsStarted = { daemonTid, pipeTid ->
                appendLog(1, "KT", "RootLoopback 捕获线程已启动 (daemonTid=$daemonTid, pipeTid=$pipeTid, lowLatency=$lowLatency)")
                if (daemonTid > 0) {
                    specSniffer.elevateThreadToSchedFifo(
                        tid = daemonTid,
                        priority = 46,
                        label = "ROOT_CAP",
                        isIsoThread = false
                    )
                }
                if (pipeTid > 0) {
                    specSniffer.elevateThreadToSchedFifo(
                        tid = pipeTid,
                        priority = 45,
                        label = "ROOT_PIPE",
                        isIsoThread = false
                    )
                }
            },
            onFatalError = { errMsg ->
                scope.launch {
                    appendLog(3, "KT", "Root 环回中止: $errMsg")
                    stopRootLoopbackBridge()
                }
            }
        )
        val capCfg = capRes.getOrElse { err ->
            val msg = "Root 环回启动失败: ${err.message}"
            appendLog(3, "KT", msg)
            NativeUsbAudioBridge.stopStream()
            _bridgeState.update { it.copy(statusMessage = msg) }
            return null
        }
        return hwCfg to capCfg
    }

    fun stopRootLoopbackBridge() {
        scope.launch {
            stopRootLoopbackBridgeInternal(updateServiceNotification = true, pauseMedia = true)
        }
    }

    private suspend fun stopRootLoopbackBridgeInternal(
        updateServiceNotification: Boolean,
        pauseMedia: Boolean = true
    ) {
        reconfigureMutex.withLock {
            val wasActive = _bridgeState.value.active ||
                lspDirectServer.isRunning ||
                rootLoopbackPipeline.isRunning

            if (wasActive && pauseMedia) {
                pauseExternalMediaPlayback()
            }

            if (wasActive) {
                NativeUsbAudioBridge.stopStream()
                specSniffer.clearIsoSchedStatus()
            }

            lspDirectServer.stop()
            specSniffer.stop()
            rootLoopbackPipeline.stopCapture()

            if (_captureScopeMode.value == CaptureScopeMode.GLOBAL_MEDIA) {
                _trackedPlayer.value = null
            }
            _bridgeState.value = RootLoopbackBridgeState(
                active = false,
                engineMode = _engineMode.value,
                captureScopeMode = _captureScopeMode.value,
                statusMessage = "待机"
            )
            _telemetry.value = NativeUsbAudioBridge.getTelemetry()

            if (updateServiceNotification && wasActive) {
                val session = activeSession
                if (session != null) {
                    RootDacService.updateStatus(
                        appContext,
                        "${session.profile.productName} (${session.profile.uacVersion}) · 待机"
                    )
                }
            }
            if (wasActive) {
                appendLog(1, "KT", "已停止直通音频流，DAC 归位 Alt#0 待机态（已启用防外放保护）")
            }
            RootQsTileHelper.requestUpdates(appContext)
        }
    }

    // -------------------------------------------------------------------------
    // Built-in 440Hz Reference Sine Wave Self-Test
    // -------------------------------------------------------------------------

    fun toggleSineTest() {
        if (_telemetry.value.sineRunning) {
            stopAudioStream()
        } else {
            val preset = _selectedPreset.value
            startSineTest(preset.sampleRate, preset.bitDepth)
        }
    }

    fun switchSinePreset(preset: SineTestPreset) {
        _selectedPreset.value = preset
        startSineTest(preset.sampleRate, preset.bitDepth)
    }

    fun startSineTest(sampleRate: Int, bitDepth: Int) {
        scope.launch {
            if (activeSession == null) {
                appendLog(2, "KT", "未连接 USB DAC，无法启动 440Hz 测试音")
                return@launch
            }
            if (_bridgeState.value.active) {
                stopRootLoopbackBridgeInternal(updateServiceNotification = true, pauseMedia = true)
            }
            applyHardwareVolumeDb(_volumeDb.value)
            appendLog(1, "KT", "启动 440Hz 测试音 @ $sampleRate Hz / $bitDepth-bit...")
            val result = NativeUsbAudioBridge.startSineTest(sampleRate, bitDepth)
            if (result.isSuccess) {
                val khz = if (sampleRate % 1000 == 0) "${sampleRate / 1000} kHz" else "${"%.1f".format(sampleRate / 1000.0)} kHz"
                RootDacService.updateStatus(appContext, "440Hz 测试音 · $bitDepth-bit / $khz · Bit-Perfect")
            } else {
                appendLog(3, "KT", "startSineTest failed: ${result.exceptionOrNull()?.message}")
            }
            _telemetry.value = NativeUsbAudioBridge.getTelemetry()
        }
    }

    fun stopAudioStream() {
        scope.launch {
            if (_bridgeState.value.active) {
                stopRootLoopbackBridgeInternal(updateServiceNotification = true, pauseMedia = true)
                return@launch
            }
            NativeUsbAudioBridge.stopStream()
            _telemetry.value = NativeUsbAudioBridge.getTelemetry()
            val state = _connectionState.value
            if (state is DacConnectionState.Connected) {
                RootDacService.updateStatus(
                    appContext,
                    "${state.profile.productName} (${state.profile.uacVersion}) · 待机"
                )
            }
        }
    }

    fun setHardwareVolumeDb(db: Double) {
        val session = activeSession
        val minDb = session?.profile?.volumeMinDb ?: -60.0
        val maxDb = session?.profile?.volumeMaxDb ?: 0.0
        val clamped = db.coerceIn(minDb, maxDb)
        _volumeDb.value = clamped
        volumeInputFlow.tryEmit(clamped)
    }

    fun commitHardwareVolumeDb() {
        val finalDb = _volumeDb.value
        scope.launch {
            applyHardwareVolumeDb(finalDb)
        }
    }

    fun setActivityInForeground(inForeground: Boolean) {
        isActivityInForeground = inForeground
        if (inForeground) {
            volumeHudOverlay.dismiss()
        }
    }

    fun setVolumeKeyEnabled(enabled: Boolean) {
        if (_volumeKeyEnabled.value == enabled) return
        _volumeKeyEnabled.value = enabled
        prefs.edit().putBoolean(KEY_VOLUME_KEY_ENABLED, enabled).apply()
        appendLog(1, "VOLKEY", if (enabled) "物理音量键接管 DAC 硬件音量已开启 (步进 ${"%.1f".format(_volumeKeyStepDb.value)} dB)" else "物理音量键接管已关闭")
        syncVolumeKeyController()
    }

    fun setVolumeKeyStepDb(stepDb: Double) {
        val clamped = (Math.round(stepDb * 2.0) / 2.0).coerceIn(0.5, 3.0)
        if (_volumeKeyStepDb.value == clamped) return
        _volumeKeyStepDb.value = clamped
        prefs.edit().putFloat(KEY_VOLUME_KEY_STEP_DB, clamped.toFloat()).apply()
        appendLog(1, "VOLKEY", "物理音量键单次步进已设为 ${"%.1f".format(clamped)} dB")
    }

    fun handleForegroundVolumeKeyEvent(keyCode: Int, action: Int, repeatCount: Int): Boolean {
        if (keyCode != KeyEvent.KEYCODE_VOLUME_UP && keyCode != KeyEvent.KEYCODE_VOLUME_DOWN) return false
        if (!_volumeKeyEnabled.value) return false
        // When Root evdev daemon is actively grabbing, let it drive stepping exclusively to avoid double-stepping
        if (volumeKeyController.isEvdevActivelyGrabbing) return false
        if (activeSession?.profile?.hasHardwareVolume != true) return false
        if (volumeKeyController.isInCallOrRingtone()) return false

        val dir = if (keyCode == KeyEvent.KEYCODE_VOLUME_UP) +1 else -1
        return when (action) {
            KeyEvent.ACTION_DOWN -> {
                if (repeatCount == 0) {
                    volumeKeyController.startForegroundHold(dir)
                }
                true
            }
            KeyEvent.ACTION_UP -> {
                volumeKeyController.stopForegroundHold(dir)
                true
            }
            else -> true
        }
    }

    private fun stepHardwareVolumeByKeys(direction: Int) {
        val session = activeSession ?: return
        if (!session.profile.hasHardwareVolume) return
        val sliderMinDb = (session.profile.volumeMinDb ?: -60.0).coerceAtLeast(-80.0)
        val effectiveMinDb = minOf(sliderMinDb, _volumeDb.value)
        val maxDb = session.profile.volumeMaxDb ?: 0.0
        val step = _volumeKeyStepDb.value
        val nextDb = (Math.round((_volumeDb.value + direction * step) * 2.0) / 2.0)
            .coerceIn(effectiveMinDb, maxDb)

        _volumeDb.value = nextDb
        keyVolumeFlow.tryEmit(nextDb)

        if (isActivityInForeground) {
            val seq = ++hudEventSeq
            _inAppVolumeHud.value = VolumeHudState(
                volumeDb = nextDb,
                minDb = sliderMinDb,
                maxDb = maxDb,
                direction = direction,
                eventId = seq
            )
            hudHideJob?.cancel()
            hudHideJob = scope.launch {
                delay(IN_APP_HUD_AUTO_HIDE_MS)
                if (_inAppVolumeHud.value?.eventId == seq) {
                    _inAppVolumeHud.value = null
                }
            }
        } else {
            volumeHudOverlay.show(
                volumeDb = nextDb,
                minDb = sliderMinDb,
                maxDb = maxDb,
                direction = direction
            )
        }
    }

    private fun syncVolumeKeyController() {
        val hasHwVol = activeSession?.profile?.hasHardwareVolume == true
        volumeKeyController.updateDesiredState(
            enabled = _volumeKeyEnabled.value,
            dacHasHwVolume = hasHwVol
        )
    }

    fun setSafeVolumeMemoryEnabled(enabled: Boolean) {
        if (_safeVolumeMemoryEnabled.value == enabled) return
        _safeVolumeMemoryEnabled.value = enabled
        prefs.edit().putBoolean(KEY_SAFE_VOLUME_MEMORY_ENABLED, enabled).apply()
        appendLog(
            1,
            "KT",
            if (enabled) {
                "小尾巴安全音量记忆已开启（按 VID:PID 记忆硬件音量 · 新小尾巴默认 ${"%.1f".format(DEFAULT_SAFE_STARTUP_VOLUME_DB)} dB 安全起音）"
            } else {
                "小尾巴安全音量记忆已关闭（后续接入默认 0.0 dB，换插高敏耳机请注意音量）"
            }
        )
        if (enabled) {
            activeSession?.let { persistVolumeForSession(it, _volumeDb.value) }
        }
    }

    private fun resolveStartupVolumeDb(vidPid: String): Pair<Double, Boolean> {
        if (!_safeVolumeMemoryEnabled.value) {
            return 0.0 to false
        }
        val key = "$KEY_DAC_VOLUME_PREFIX$vidPid"
        if (prefs.contains(key)) {
            val saved = prefs.getFloat(key, DEFAULT_SAFE_STARTUP_VOLUME_DB.toFloat()).toDouble()
            if (saved.isFinite()) {
                val quantized = (Math.round(saved * 2.0) / 2.0).coerceIn(-80.0, 0.0)
                return quantized to true
            }
        }
        return DEFAULT_SAFE_STARTUP_VOLUME_DB to false
    }

    private fun persistVolumeForSession(session: ActiveUsbSession, db: Double) {
        if (!_safeVolumeMemoryEnabled.value) return
        if (!session.profile.hasHardwareVolume) return
        if (!db.isFinite()) return
        val vidPid = "%04X:%04X".format(session.device.vendorId, session.device.productId)
        val quantized = (Math.round(db * 2.0) / 2.0).coerceIn(-80.0, 0.0)
        prefs.edit().putFloat("$KEY_DAC_VOLUME_PREFIX$vidPid", quantized.toFloat()).apply()
    }

    private suspend fun applyHardwareVolumeDb(db: Double) {
        volumeWriteMutex.withLock {
            val session = activeSession ?: return
            if (!session.profile.hasHardwareVolume) return
            if (db == lastAppliedVolumeDb) return
            val res = NativeUsbAudioBridge.setHardwareVolumeDb(db)
            if (res.isSuccess) {
                lastAppliedVolumeDb = db
                persistVolumeForSession(session, db)
            } else {
                appendLog(2, "KT", "硬件音量写入失败: ${res.exceptionOrNull()?.message}")
            }
        }
    }

    fun setPreferredBridgeBitDepth(bits: Int) {
        val target = when {
            bits <= 0 -> 0
            bits >= 32 -> 32
            else -> 24
        }
        if (_preferredBridgeBitDepth.value == target) return
        _preferredBridgeBitDepth.value = target
        val desc = when (target) {
            0 -> "自动原生 (16/24/32-bit)"
            32 -> "32-bit (S32_LE)"
            else -> "24-bit (S24_3LE)"
        }
        appendLog(1, "KT", "切换 DAC 位深模式 -> $desc")

        val state = _bridgeState.value
        if (state.active) {
            scope.launch {
                if (state.engineMode == RootCaptureEngineMode.LSPOSED_DIRECT) {
                    val activeEvt = lspDirectServer.status.value.activeFormat
                    if (activeEvt != null) {
                        lspDirectServer.resetConfiguredFormat()
                        reconfigureLspDirectForEvent(activeEvt)
                    }
                } else {
                    val curSpec = state.sourceSpec
                    if (curSpec != null) {
                        reconfigureMutex.withLock {
                            reconfigureRootSubmixLocked(curSpec)
                        }
                    }
                }
            }
            RootQsTileHelper.requestUpdates(appContext)
        }
    }

    fun setBufferDurationMs(ms: Int) {
        val clamped = ms.coerceIn(40, 600)
        val prevLowLat = _bufferDurationMs.value <= LOW_LATENCY_THRESHOLD_MS
        val nextLowLat = clamped <= LOW_LATENCY_THRESHOLD_MS
        if (_engineMode.value == RootCaptureEngineMode.LSPOSED_DIRECT) {
            lspBufferDurationMs = clamped
        } else {
            loopbackBufferDurationMs = clamped
        }
        _bufferDurationMs.value = clamped
        scope.launch {
            NativeUsbAudioBridge.setBufferDurationMs(clamped)
            _telemetry.value = NativeUsbAudioBridge.getTelemetry()

            val state = _bridgeState.value
            if (state.active && prevLowLat != nextLowLat) {
                appendLog(
                    1,
                    "KT",
                    if (nextLowLat) "已切换至 ${clamped}ms 恒定低延迟模式，正在重配置管线..."
                    else "已切回 ${clamped}ms Hi-Fi 抗抖动模式，正在重配置管线..."
                )
                if (state.engineMode == RootCaptureEngineMode.LSPOSED_DIRECT) {
                    val activeEvt = lspDirectServer.status.value.activeFormat
                    if (activeEvt != null) {
                        lspDirectServer.resetConfiguredFormat()
                        reconfigureLspDirectForEvent(activeEvt)
                    }
                } else {
                    val curSpec = state.sourceSpec
                    if (curSpec != null) {
                        reconfigureMutex.withLock {
                            reconfigureRootSubmixLocked(curSpec)
                        }
                    }
                }
            }
            RootQsTileHelper.requestUpdates(appContext)
        }
    }

    // -------------------------------------------------------------------------
    // Exclusive USB DAC Connection Lifecycle (SoC-Aware Safe Takeover)
    // -------------------------------------------------------------------------

    private fun connectWithPermission(
        device: UsbDevice,
        autoStartBridgeAfterConnect: Boolean = false,
        triggeredByUsbAttach: Boolean = false
    ) {
        scope.launch {
            disconnectInternal("切换/重新接管 USB DAC", restoreXringStockAdsp = false)

            val name = deviceDisplayName(device)
            _connectionState.value = DacConnectionState.Connecting(name)

            val connection = usbManager.openDevice(device)
            if (connection == null) {
                val msg = "UsbManager.openDevice() 返回 null ($name)"
                appendLog(3, "KT", msg)
                _connectionState.value = DacConnectionState.Error(msg)
                if (triggeredByUsbAttach) {
                    _usbAutoStartOutcomes.tryEmit(UsbAutoStartOutcome.Failed(msg))
                }
                return@launch
            }

            val fd = connection.fileDescriptor
            val claimModeLog = if (socProfile.useQualcommPalPreWarm) {
                "高通两阶段接管 (IF#2 -> IF#0，跳过 IF#1)"
            } else {
                "通用 Offload 安全接管 (先剥离 IF#0 -> 50ms -> 认领 IF#0/IF#2，零预发 ISO、零 clear_halt)"
            }
            appendLog(1, "KT", "正在接管 $name (fd=$fd)，执行 C++ $claimModeLog...")

            val vidPid = "%04X:%04X".format(device.vendorId, device.productId)
            val (desiredVolDb, wasRememberedVol) = resolveStartupVolumeDb(vidPid)
            val result = NativeUsbAudioBridge.openAndInspect(
                fd = fd,
                vendorId = device.vendorId,
                productId = device.productId,
                fallbackName = name,
                initialVolumeDb = desiredVolDb,
                isQualcommPlatform = socProfile.useQualcommPalPreWarm
            )

            when (result) {
                is InspectResult.Success -> {
                    activeSession = ActiveUsbSession(device, connection, result.profile)
                    NativeUsbAudioBridge.setBufferDurationMs(_bufferDurationMs.value)
                    val initialTel = NativeUsbAudioBridge.getTelemetry()
                    _telemetry.value = initialTel
                    if (result.profile.hasHardwareVolume) {
                        val appliedDb = initialTel.volumeDb.coerceIn(
                            result.profile.volumeMinDb ?: -60.0,
                            result.profile.volumeMaxDb ?: 0.0
                        )
                        _volumeDb.value = appliedDb
                        lastAppliedVolumeDb = appliedDb
                        if (_safeVolumeMemoryEnabled.value) {
                            appendLog(
                                1,
                                "KT",
                                if (wasRememberedVol) {
                                    "已恢复小尾巴 [$vidPid] 记忆音量: ${"%.1f".format(appliedDb)} dB"
                                } else {
                                    "首次接入小尾巴 [$vidPid]：已应用防炸耳安全起音 ${"%.1f".format(appliedDb)} dB"
                                }
                            )
                        }
                    } else {
                        _volumeDb.value = 0.0
                        lastAppliedVolumeDb = 0.0
                    }

                    // On XRING, libusb_detach_kernel_driver triggers xr_audio_usb_disconnect which
                    // clears audio_usb back to 0. Re-arm 1 immediately so any future hotplug stays bypassed!
                    if (socProfile.vendor == SocVendor.XRING) {
                        xringBypassHelper.armDirectBypassIfNeeded("接管后重新武装")
                    }

                    appendLog(
                        1,
                        "KT",
                        "✓ 独占接管完成: ${result.profile.productName} [${result.profile.uacVersion}] · 支持采样率=${result.profile.allSupportedSampleRates}"
                    )
                    RootDacService.startConnectedDevice(
                        appContext,
                        "${result.profile.productName} (${result.profile.uacVersion})"
                    )
                    _connectionState.value = DacConnectionState.Connected(
                        device = device,
                        profile = result.profile,
                        fullReport = result.report
                    )
                    syncVolumeKeyController()
                    startTelemetryPolling()
                    refreshDevices()
                    RootQsTileHelper.requestUpdates(appContext)
                    if (autoStartBridgeAfterConnect) {
                        startBridgeWithActiveSessionInternal(triggeredByUsbAttach = triggeredByUsbAttach)
                    }
                }
                is InspectResult.Failure -> {
                    appendLog(3, "KT", "Native openAndInspect 失败: ${result.error}")
                    NativeUsbAudioBridge.close(restoreUnityVolume = false)
                    runCatching { connection.close() }
                    _connectionState.value = DacConnectionState.Error(result.error)
                    if (triggeredByUsbAttach) {
                        _usbAutoStartOutcomes.tryEmit(UsbAutoStartOutcome.Failed(result.error))
                    }
                }
            }
        }
    }

    private fun startTelemetryPolling() {
        telemetryJob?.cancel()
        telemetryJob = scope.launch {
            var lastReportedUnderruns = 0L
            var lastUnderrunLogAt = 0L
            while (isActive && activeSession != null) {
                val tel = NativeUsbAudioBridge.getTelemetry()
                _telemetry.value = tel
                if (!tel.streaming) {
                    lastReportedUnderruns = 0L
                } else if (tel.underruns < lastReportedUnderruns) {
                    lastReportedUnderruns = tel.underruns
                } else if (tel.underruns > lastReportedUnderruns) {
                    val now = System.currentTimeMillis()
                    if (now - lastUnderrunLogAt >= 2000L) {
                        val delta = tel.underruns - lastReportedUnderruns
                        lastReportedUnderruns = tel.underruns
                        lastUnderrunLogAt = now
                        appendLog(
                            2,
                            "C++",
                            "[UNDERRUN] 检测到 SPSC 缓冲耗尽 (+$delta 次 / 累计=${tel.underruns})，已自动触发静默蓄水恢复至安全水位 (当前=${"%.1f".format(tel.bufferedMs)}ms)"
                        )
                    }
                }
                delay(250)
            }
        }
    }

    fun disconnect(
        reason: String = "用户主动释放",
        restoreXringStockAdsp: Boolean = (socProfile.vendor == SocVendor.XRING)
    ) {
        scope.launch {
            disconnectInternal(reason, restoreXringStockAdsp = restoreXringStockAdsp)
            _connectionState.value = DacConnectionState.Disconnected
            _telemetry.value = StreamTelemetry()
            refreshDevices()
            RootQsTileHelper.requestUpdates(appContext)
        }
    }

    private suspend fun disconnectInternal(
        reason: String,
        restoreXringStockAdsp: Boolean = false
    ) {
        stopRootLoopbackBridgeInternal(updateServiceNotification = false, pauseMedia = true)
        telemetryJob?.cancel()
        telemetryJob = null

        val session = activeSession ?: run {
            syncVolumeKeyController()
            volumeHudOverlay.dismiss()
            return
        }
        activeSession = null
        syncVolumeKeyController()
        volumeHudOverlay.dismiss()
        _inAppVolumeHud.value = null
        appendLog(1, "KT", "正在安全释放 USB DAC ($reason): 30ms 总线静默 -> Alt#0 -> 0.00 dB -> 渐进归还系统驱动...")

        if (restoreXringStockAdsp && socProfile.vendor == SocVendor.XRING) {
            xringBypassHelper.restoreStockAdspMode(reason)
        }

        NativeUsbAudioBridge.close(restoreUnityVolume = true)
        runCatching { session.connection.close() }
        RootDacService.stop(appContext)
        appendLog(1, "KT", "✓ USB DAC 已归位 Alt#0 + 恢复 0.00 dB 并交还系统驱动")
    }

    private fun collectUniqueAudioInterfaces(device: UsbDevice): List<UsbInterface> {
        val byId = linkedMapOf<Int, UsbInterface>()
        for (i in 0 until device.interfaceCount) {
            val intf = device.getInterface(i)
            if (intf.interfaceClass == UsbConstants.USB_CLASS_AUDIO &&
                (intf.interfaceSubclass == USB_AUDIO_SUBCLASS_CONTROL ||
                    intf.interfaceSubclass == USB_AUDIO_SUBCLASS_STREAMING)
            ) {
                val existing = byId[intf.id]
                if (existing == null || intf.alternateSetting == 0) {
                    byId[intf.id] = intf
                }
            }
        }
        return byId.values.toList()
    }

    private fun deviceDisplayName(device: UsbDevice): String {
        val product = device.productName?.takeIf { it.isNotBlank() }
        val manufacturer = device.manufacturerName?.takeIf { it.isNotBlank() }
        return when {
            product != null && manufacturer != null && !product.startsWith(manufacturer, ignoreCase = true) ->
                "$manufacturer $product"
            product != null -> product
            else -> "USB DAC (${"%04X:%04X".format(device.vendorId, device.productId)})"
        }
    }

    private fun appendLog(level: Int, source: String, message: String) {
        when (level) {
            0 -> Log.d(TAG, "[$source] $message")
            1 -> Log.i(TAG, "[$source] $message")
            2 -> Log.w(TAG, "[$source] $message")
            else -> Log.e(TAG, "[$source] $message")
        }
        val entry = LogEntry(
            timestamp = timeFormat.format(Date()),
            level = level,
            source = source,
            message = message
        )
        _logs.update { current ->
            if (current.size >= MAX_LOG_LINES) {
                current.drop(current.size - MAX_LOG_LINES + 1) + entry
            } else {
                current + entry
            }
        }
    }
}
