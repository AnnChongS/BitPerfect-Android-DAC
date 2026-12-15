package com.bitperfect.rootdac

import android.Manifest
import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.KeyEvent
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.core.content.ContextCompat
import com.bitperfect.rootdac.i18n.AppLanguageManager
import com.bitperfect.rootdac.i18n.EnRootDacStrings
import com.bitperfect.rootdac.i18n.ZhRootDacStrings
import com.bitperfect.rootdac.ui.RootDacDashboardScreen
import com.bitperfect.rootdac.usb.RootDacManager
import com.topjohnwu.superuser.Shell

private val UnifiedHiFiDarkColors = darkColorScheme(
    primary = Color(0xFF22D3EE),
    onPrimary = Color(0xFF041A24),
    secondary = Color(0xFF2AD6A5),
    onSecondary = Color(0xFF052E1E),
    tertiary = Color(0xFFFBBF24),
    background = Color(0xFF070B12),
    surface = Color(0xFF0E1522),
    surfaceVariant = Color(0xFF162234),
    onBackground = Color(0xFFF1F5F9),
    onSurface = Color(0xFFF1F5F9),
    onSurfaceVariant = Color(0xFF94A3B8),
    error = Color(0xFFFB7185)
)

class MainActivity : ComponentActivity() {

    private lateinit var rootDacManager: RootDacManager
    private var isRootGranted by mutableStateOf<Boolean?>(null)
    private var isBatteryOptIgnored by mutableStateOf(true)
    private var canDrawOverlayHud by mutableStateOf(false)

    private fun currentStrings() =
        if (AppLanguageManager.isChinese(this)) ZhRootDacStrings else EnRootDacStrings

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )
        super.onCreate(savedInstanceState)

        AppLanguageManager.init(this)
        requestNotificationPermissionIfNeeded()

        rootDacManager = (application as BitPerfectRootApp).rootDacManager

        Shell.getShell { shell ->
            isRootGranted = shell.isRoot
            if (shell.isRoot) {
                rootDacManager.onRootAccessConfirmed()
            }
        }

        if (savedInstanceState == null) {
            handleIncomingUsbAttachIntent(intent, "activity_onCreate")
            handleQuickSettingsStartIntent(intent)
        }

        refreshBatteryOptStatus()
        canDrawOverlayHud = Settings.canDrawOverlays(this)

        setContent {
            MaterialTheme(colorScheme = UnifiedHiFiDarkColors) {
                val languagePref by AppLanguageManager.pref.collectAsState()
                val isZh = AppLanguageManager.resolveIsChinese(languagePref)
                val strings = if (isZh) ZhRootDacStrings else EnRootDacStrings

                val remoteSubmixProfile by rootDacManager.remoteSubmixProfile.collectAsState()
                val xringBypassStatus by rootDacManager.xringBypassStatus.collectAsState()
                val devices by rootDacManager.discoveredDevices.collectAsState()
                val connectionState by rootDacManager.connectionState.collectAsState()
                val telemetry by rootDacManager.telemetry.collectAsState()
                val bridgeState by rootDacManager.bridgeState.collectAsState()
                val engineMode by rootDacManager.engineMode.collectAsState()
                val captureScopeMode by rootDacManager.captureScopeMode.collectAsState()
                val autoStartBridgeOnUsbAttach by rootDacManager.autoStartBridgeOnUsbAttach.collectAsState()
                val autoLaunchAppOnUsbAttach by rootDacManager.autoLaunchAppOnUsbAttach.collectAsState()
                val autoLaunchApp by rootDacManager.autoLaunchApp.collectAsState()
                val selectedApp by rootDacManager.selectedApp.collectAsState()
                val trackedPlayer by rootDacManager.trackedPlayer.collectAsState()
                val installedApps by rootDacManager.installedApps.collectAsState()
                val isScanningApps by rootDacManager.isScanningApps.collectAsState()
                val lspStatus by rootDacManager.lspStatus.collectAsState()
                val snifferStatus by rootDacManager.snifferStatus.collectAsState()
                val selectedPreset by rootDacManager.selectedPreset.collectAsState()
                val volumeDb by rootDacManager.volumeDb.collectAsState()
                val volumeKeyEnabled by rootDacManager.volumeKeyEnabled.collectAsState()
                val volumeKeyStepDb by rootDacManager.volumeKeyStepDb.collectAsState()
                val safeVolumeMemoryEnabled by rootDacManager.safeVolumeMemoryEnabled.collectAsState()
                val volumeKeyStatus by rootDacManager.volumeKeyStatus.collectAsState()
                val inAppVolumeHud by rootDacManager.inAppVolumeHud.collectAsState()
                val bufferDurationMs by rootDacManager.bufferDurationMs.collectAsState()
                val preferredBridgeBitDepth by rootDacManager.preferredBridgeBitDepth.collectAsState()
                val logs by rootDacManager.logs.collectAsState()

                val preferredLaunchLabel = remember(
                    captureScopeMode,
                    selectedApp,
                    trackedPlayer,
                    bridgeState,
                    installedApps
                ) {
                    rootDacManager.resolvePreferredLaunchTarget()?.second
                }

                RootDacDashboardScreen(
                    strings = strings,
                    languagePref = languagePref,
                    socProfile = rootDacManager.socProfile,
                    remoteSubmixProfile = remoteSubmixProfile,
                    xringBypassStatus = xringBypassStatus,
                    isRootGranted = isRootGranted,
                    isBatteryOptIgnored = isBatteryOptIgnored,
                    devices = devices,
                    connectionState = connectionState,
                    telemetry = telemetry,
                    bridgeState = bridgeState,
                    engineMode = engineMode,
                    captureScopeMode = captureScopeMode,
                    autoStartBridgeOnUsbAttach = autoStartBridgeOnUsbAttach,
                    autoLaunchAppOnUsbAttach = autoLaunchAppOnUsbAttach,
                    autoLaunchApp = autoLaunchApp,
                    selectedApp = selectedApp,
                    trackedPlayer = trackedPlayer,
                    installedApps = installedApps,
                    isScanningApps = isScanningApps,
                    preferredLaunchLabel = preferredLaunchLabel,
                    lspStatus = lspStatus,
                    snifferStatus = snifferStatus,
                    selectedPreset = selectedPreset,
                    volumeDb = volumeDb,
                    volumeKeyEnabled = volumeKeyEnabled,
                    volumeKeyStepDb = volumeKeyStepDb,
                    safeVolumeMemoryEnabled = safeVolumeMemoryEnabled,
                    volumeKeyStatus = volumeKeyStatus,
                    canDrawOverlayHud = canDrawOverlayHud,
                    inAppVolumeHud = inAppVolumeHud,
                    bufferDurationMs = bufferDurationMs,
                    preferredBridgeBitDepth = preferredBridgeBitDepth,
                    logs = logs,
                    onToggleLanguage = { AppLanguageManager.toggleLanguage(this) },
                    onSelectLanguagePref = { pref -> AppLanguageManager.setLanguagePref(this, pref) },
                    onRefreshDevices = { rootDacManager.refreshDevices() },
                    onSelectEngineMode = { mode -> rootDacManager.setEngineMode(mode) },
                    onSelectCaptureScopeMode = { mode -> rootDacManager.setCaptureScopeMode(mode) },
                    onSelectTargetApp = { app -> rootDacManager.selectTargetApp(app) },
                    onRefreshInstalledApps = { rootDacManager.refreshInstalledApps() },
                    onOpenPreferredPlayer = { openPreferredPlayerApp() },
                    onRequestBatteryOptExemption = { requestIgnoreBatteryOptimizations() },
                    onConnectDevice = { rootDacManager.requestConnect(it.device) },
                    onDisconnect = { rootDacManager.disconnect() },
                    onToggleAutoStartBridge = { enabled -> rootDacManager.setAutoStartBridgeOnUsbAttach(enabled) },
                    onToggleAutoLaunchApp = { enabled -> rootDacManager.setAutoLaunchAppOnUsbAttach(enabled) },
                    onSelectAutoLaunchApp = { app -> rootDacManager.setAutoLaunchApp(app) },
                    onStartRootBridge = { rootDacManager.startRootLoopbackBridge() },
                    onStopRootBridge = { rootDacManager.stopRootLoopbackBridge() },
                    onSelectBridgeBitDepth = { bits -> rootDacManager.setPreferredBridgeBitDepth(bits) },
                    onDumpSnifferSnapshot = {
                        rootDacManager.dumpSnifferDiagnosticSnapshot { snapshot ->
                            runOnUiThread {
                                copyToClipboard(
                                    "BitPerfect Root DAC Snapshot",
                                    snapshot,
                                    currentStrings().toastSnapshotCopied
                                )
                            }
                        }
                    },
                    onToggleSineTest = { rootDacManager.toggleSineTest() },
                    onSelectSinePreset = { preset -> rootDacManager.switchSinePreset(preset) },
                    onVolumeChangeDb = { db -> rootDacManager.setHardwareVolumeDb(db) },
                    onVolumeChangeFinished = { rootDacManager.commitHardwareVolumeDb() },
                    onToggleVolumeKeyTakeover = { enabled -> rootDacManager.setVolumeKeyEnabled(enabled) },
                    onSelectVolumeKeyStepDb = { step -> rootDacManager.setVolumeKeyStepDb(step) },
                    onToggleSafeVolumeMemory = { enabled -> rootDacManager.setSafeVolumeMemoryEnabled(enabled) },
                    onRequestOverlayHudPermission = { openOverlayPermissionSettings() },
                    onBufferMsChange = { ms -> rootDacManager.setBufferDurationMs(ms) },
                    onClearLogs = { rootDacManager.clearLogs() },
                    onCopySanitizedLogs = {
                        val sanitized = rootDacManager.formatSanitizedLogsForIssue()
                        copyToClipboard(
                            "BitPerfect Root DAC Issue Logs",
                            sanitized,
                            currentStrings().toastSanitizedLogsCopied
                        )
                    },
                    onCopyLogs = {
                        val allLogs = rootDacManager.formatAllLogs()
                        copyToClipboard("BitPerfect Root DAC Logs", allLogs, currentStrings().toastLogsCopied)
                    },
                    onCopyReport = { report ->
                        copyToClipboard("USB DAC Profile", report, currentStrings().toastReportCopied)
                    }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingUsbAttachIntent(intent, "activity_onNewIntent")
        handleQuickSettingsStartIntent(intent)
    }

    private fun handleIncomingUsbAttachIntent(intent: Intent?, source: String) {
        if (intent?.action != UsbManager.ACTION_USB_DEVICE_ATTACHED) return
        val device = intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
        rootDacManager.handleUsbDeviceAttached(device, source)
    }

    private fun handleQuickSettingsStartIntent(intent: Intent?) {
        if (intent?.getBooleanExtra(EXTRA_QS_START_BRIDGE, false) != true) return
        intent.removeExtra(EXTRA_QS_START_BRIDGE)
        rootDacManager.refreshDevicesQuietly()
        if (!rootDacManager.bridgeState.value.active) {
            rootDacManager.startRootLoopbackBridge()
        }
    }

    companion object {
        const val EXTRA_QS_START_BRIDGE = "com.bitperfect.rootdac.EXTRA_QS_START_BRIDGE"
    }

    override fun onResume() {
        super.onResume()
        rootDacManager.setActivityInForeground(true)
        refreshBatteryOptStatus()
        canDrawOverlayHud = Settings.canDrawOverlays(this)
        if (isRootGranted != true) {
            Shell.getShell { shell ->
                isRootGranted = shell.isRoot
                if (shell.isRoot) {
                    rootDacManager.onRootAccessConfirmed()
                }
            }
        }
    }

    override fun onPause() {
        rootDacManager.setActivityInForeground(false)
        super.onPause()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (rootDacManager.handleForegroundVolumeKeyEvent(event.keyCode, event.action, event.repeatCount)) {
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    private fun openOverlayPermissionSettings() {
        runCatching {
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            startActivity(intent)
        }
    }

    private fun openPreferredPlayerApp() {
        val target = rootDacManager.resolvePreferredLaunchTarget()
        if (target == null) {
            Toast.makeText(this, currentStrings().toastPickAppFirst, Toast.LENGTH_SHORT).show()
            return
        }
        val (pkg, label) = target
        val launchIntent = packageManager.getLaunchIntentForPackage(pkg)
        if (launchIntent != null) {
            launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(launchIntent)
        } else {
            Toast.makeText(this, currentStrings().toastAppMissing(label), Toast.LENGTH_SHORT).show()
        }
    }

    private fun refreshBatteryOptStatus() {
        val pm = getSystemService(PowerManager::class.java)
        isBatteryOptIgnored = pm?.isIgnoringBatteryOptimizations(packageName) == true
    }

    @SuppressLint("BatteryLife")
    private fun requestIgnoreBatteryOptimizations() {
        try {
            val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                data = Uri.parse("package:$packageName")
            }
            startActivity(intent)
        } catch (_: Exception) {
            runCatching {
                startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            }
        }
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    private fun copyToClipboard(label: String, text: String, toastMsg: String) {
        val cm = getSystemService(ClipboardManager::class.java)
        cm.setPrimaryClip(ClipData.newPlainText(label, text))
        Toast.makeText(this, toastMsg, Toast.LENGTH_SHORT).show()
    }
}
