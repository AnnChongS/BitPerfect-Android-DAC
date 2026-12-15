package com.bitperfect.rootdac.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.bitperfect.rootdac.BuildConfig
import com.bitperfect.rootdac.capture.InstalledAudioApp
import com.bitperfect.rootdac.capture.LspConnectionStatus
import com.bitperfect.rootdac.capture.ResolvedUidApp
import com.bitperfect.rootdac.i18n.LanguagePref
import com.bitperfect.rootdac.i18n.RootDacStrings
import com.bitperfect.rootdac.nativebridge.StreamTelemetry
import com.bitperfect.rootdac.platform.SocCompatibilityProfile
import com.bitperfect.rootdac.platform.SocVendor
import com.bitperfect.rootdac.root.RemoteSubmixProfile
import com.bitperfect.rootdac.root.RootVolumeKeyStatus
import com.bitperfect.rootdac.root.SnifferStatus
import com.bitperfect.rootdac.root.XringBypassState
import com.bitperfect.rootdac.root.XringBypassStatus
import com.bitperfect.rootdac.usb.CaptureScopeMode
import com.bitperfect.rootdac.usb.DacConnectionState
import com.bitperfect.rootdac.usb.DiscoveredUsbAudioDevice
import com.bitperfect.rootdac.usb.LogEntry
import com.bitperfect.rootdac.usb.RootCaptureEngineMode
import com.bitperfect.rootdac.usb.RootLoopbackBridgeState
import com.bitperfect.rootdac.usb.SineTestPreset
import com.bitperfect.rootdac.usb.VolumeHudState
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

// Unified Deep Ocean Obsidian + Glacier Cyan + Mint Emerald Hi-Fi Palette
private val BgObsidian = Color(0xFF070B12)
private val CardBg = Color(0xFF0E1522)
private val CardBorder = Color(0xFF1C293D)
private val TileBg = Color(0xFF090F19)
private val TileBorder = Color(0xFF162234)
private val CyanPrimary = Color(0xFF22D3EE)
private val CyanDimBg = Color(0xFF0B2938)
private val CyanBorder = Color(0xFF196880)
private val EmeraldLive = Color(0xFF2AD6A5)
private val EmeraldDimBg = Color(0xFF0A2A24)
private val EmeraldBorder = Color(0xFF176653)
private val AmberWarn = Color(0xFFFBBF24)
private val AmberDimBg = Color(0xFF2B200B)
private val AmberBorder = Color(0xFF6E5015)
private val CoralDanger = Color(0xFFFB7185)
private val CoralDimBg = Color(0xFF2D121B)
private val CoralBorder = Color(0xFF73263A)
private val TextPrimary = Color(0xFFF1F5F9)
private val TextSecondary = Color(0xFF94A3B8)
private val TextMuted = Color(0xFF64748B)

private val TightTextStyle = TextStyle(
    platformStyle = PlatformTextStyle(includeFontPadding = false)
)

private val SINE_PRESETS = listOf(
    SineTestPreset(44100, 24, "44.1 kHz"),
    SineTestPreset(48000, 24, "48 kHz"),
    SineTestPreset(96000, 24, "96 kHz"),
    SineTestPreset(192000, 24, "192 kHz")
)

private val BUFFER_PRESETS_MS = listOf(40, 60, 150, 300, 400)
private val VOLUME_STEP_PRESETS_DB = listOf(0.5, 1.0, 1.5, 2.0, 3.0)

private enum class AppPickerPurpose {
    SINGLE_APP_SCOPE,
    AUTO_LAUNCH_APP
}

@Composable
fun RootDacDashboardScreen(
    strings: RootDacStrings,
    languagePref: LanguagePref,
    socProfile: SocCompatibilityProfile,
    remoteSubmixProfile: RemoteSubmixProfile?,
    xringBypassStatus: XringBypassStatus,
    isRootGranted: Boolean?,
    isBatteryOptIgnored: Boolean,
    devices: List<DiscoveredUsbAudioDevice>,
    connectionState: DacConnectionState,
    telemetry: StreamTelemetry,
    bridgeState: RootLoopbackBridgeState,
    engineMode: RootCaptureEngineMode,
    captureScopeMode: CaptureScopeMode,
    selectedApp: InstalledAudioApp?,
    trackedPlayer: ResolvedUidApp?,
    installedApps: List<InstalledAudioApp>,
    isScanningApps: Boolean,
    preferredLaunchLabel: String?,
    lspStatus: LspConnectionStatus,
    snifferStatus: SnifferStatus,
    selectedPreset: SineTestPreset,
    volumeDb: Double,
    volumeKeyEnabled: Boolean,
    volumeKeyStepDb: Double,
    safeVolumeMemoryEnabled: Boolean,
    volumeKeyStatus: RootVolumeKeyStatus,
    canDrawOverlayHud: Boolean,
    inAppVolumeHud: VolumeHudState?,
    bufferDurationMs: Int,
    preferredBridgeBitDepth: Int,
    autoStartBridgeOnUsbAttach: Boolean,
    autoLaunchAppOnUsbAttach: Boolean,
    autoLaunchApp: InstalledAudioApp?,
    logs: List<LogEntry>,
    onToggleLanguage: () -> Unit,
    onSelectLanguagePref: (LanguagePref) -> Unit,
    onRefreshDevices: () -> Unit,
    onSelectEngineMode: (RootCaptureEngineMode) -> Unit,
    onSelectCaptureScopeMode: (CaptureScopeMode) -> Unit,
    onSelectTargetApp: (InstalledAudioApp) -> Unit,
    onRefreshInstalledApps: () -> Unit,
    onOpenPreferredPlayer: () -> Unit,
    onRequestBatteryOptExemption: () -> Unit,
    onConnectDevice: (DiscoveredUsbAudioDevice) -> Unit,
    onDisconnect: () -> Unit,
    onToggleAutoStartBridge: (Boolean) -> Unit,
    onToggleAutoLaunchApp: (Boolean) -> Unit,
    onSelectAutoLaunchApp: (InstalledAudioApp?) -> Unit,
    onStartRootBridge: () -> Unit,
    onStopRootBridge: () -> Unit,
    onSelectBridgeBitDepth: (Int) -> Unit,
    onDumpSnifferSnapshot: () -> Unit,
    onToggleSineTest: () -> Unit,
    onSelectSinePreset: (SineTestPreset) -> Unit,
    onVolumeChangeDb: (Double) -> Unit,
    onVolumeChangeFinished: () -> Unit,
    onToggleVolumeKeyTakeover: (Boolean) -> Unit,
    onSelectVolumeKeyStepDb: (Double) -> Unit,
    onToggleSafeVolumeMemory: (Boolean) -> Unit,
    onRequestOverlayHudPermission: () -> Unit,
    onBufferMsChange: (Int) -> Unit,
    onClearLogs: () -> Unit,
    onCopySanitizedLogs: () -> Unit,
    onCopyLogs: () -> Unit,
    onCopyReport: (String) -> Unit
) {
    var activeTab by remember { mutableIntStateOf(0) }
    var activeAppPicker by remember { mutableStateOf<AppPickerPurpose?>(null) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(BgObsidian)
            .windowInsetsPadding(WindowInsets.safeDrawing)
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                HeaderSection(
                    s = strings,
                    socProfile = socProfile,
                    remoteSubmixProfile = remoteSubmixProfile,
                    xringBypassStatus = xringBypassStatus,
                    snifferStatus = snifferStatus,
                    isRootGranted = isRootGranted,
                    connectionState = connectionState,
                    bridgeState = bridgeState,
                    telemetry = telemetry,
                    onToggleLanguage = onToggleLanguage
                )
            }

            if (isRootGranted == false) {
                item {
                    NoRootAlertBanner(s = strings)
                }
            }

            if (!isBatteryOptIgnored) {
                item {
                    BatteryGuardBanner(
                        s = strings,
                        onRequestExemption = onRequestBatteryOptExemption
                    )
                }
            }

            item {
                UsbHardwareCard(
                    s = strings,
                    devices = devices,
                    connectionState = connectionState,
                    bridgeActive = bridgeState.active,
                    autoStartBridgeOnUsbAttach = autoStartBridgeOnUsbAttach,
                    autoLaunchAppOnUsbAttach = autoLaunchAppOnUsbAttach,
                    autoLaunchApp = autoLaunchApp,
                    onRefreshDevices = onRefreshDevices,
                    onConnectDevice = onConnectDevice,
                    onDisconnect = onDisconnect,
                    onToggleAutoStartBridge = onToggleAutoStartBridge,
                    onToggleAutoLaunchApp = onToggleAutoLaunchApp,
                    onOpenAutoLaunchAppPicker = {
                        if (installedApps.isEmpty()) onRefreshInstalledApps()
                        activeAppPicker = AppPickerPurpose.AUTO_LAUNCH_APP
                    },
                    onClearAutoLaunchApp = { onSelectAutoLaunchApp(null) }
                )
            }

            item {
                RootSourceBridgeCard(
                    s = strings,
                    devices = devices,
                    connectionState = connectionState,
                    remoteSubmixProfile = remoteSubmixProfile,
                    telemetry = telemetry,
                    bridgeState = bridgeState,
                    engineMode = engineMode,
                    captureScopeMode = captureScopeMode,
                    selectedApp = selectedApp,
                    trackedPlayer = trackedPlayer,
                    preferredLaunchLabel = preferredLaunchLabel,
                    lspStatus = lspStatus,
                    onSelectEngineMode = onSelectEngineMode,
                    onSelectCaptureScopeMode = { nextScope ->
                        onSelectCaptureScopeMode(nextScope)
                        if (nextScope == CaptureScopeMode.SINGLE_APP && selectedApp == null) {
                            if (installedApps.isEmpty()) onRefreshInstalledApps()
                            activeAppPicker = AppPickerPurpose.SINGLE_APP_SCOPE
                        }
                    },
                    onOpenAppPicker = {
                        if (installedApps.isEmpty()) onRefreshInstalledApps()
                        activeAppPicker = AppPickerPurpose.SINGLE_APP_SCOPE
                    },
                    onStartBridge = {
                        if (captureScopeMode == CaptureScopeMode.SINGLE_APP && selectedApp == null) {
                            if (installedApps.isEmpty()) onRefreshInstalledApps()
                            activeAppPicker = AppPickerPurpose.SINGLE_APP_SCOPE
                        } else {
                            onStartRootBridge()
                        }
                    },
                    onStopBridge = onStopRootBridge,
                    onOpenPlayerOrPicker = {
                        if (!preferredLaunchLabel.isNullOrBlank()) {
                            onOpenPreferredPlayer()
                        } else {
                            if (installedApps.isEmpty()) onRefreshInstalledApps()
                            activeAppPicker = AppPickerPurpose.SINGLE_APP_SCOPE
                        }
                    }
                )
            }

            item {
                GainAndBufferCard(
                    s = strings,
                    connectionState = connectionState,
                    volumeDb = volumeDb,
                    volumeKeyEnabled = volumeKeyEnabled,
                    volumeKeyStepDb = volumeKeyStepDb,
                    safeVolumeMemoryEnabled = safeVolumeMemoryEnabled,
                    volumeKeyStatus = volumeKeyStatus,
                    canDrawOverlayHud = canDrawOverlayHud,
                    preferredBitDepth = preferredBridgeBitDepth,
                    bufferDurationMs = bufferDurationMs,
                    onVolumeChangeDb = onVolumeChangeDb,
                    onVolumeChangeFinished = onVolumeChangeFinished,
                    onToggleVolumeKeyTakeover = onToggleVolumeKeyTakeover,
                    onSelectVolumeKeyStepDb = onSelectVolumeKeyStepDb,
                    onToggleSafeVolumeMemory = onToggleSafeVolumeMemory,
                    onRequestOverlayHudPermission = onRequestOverlayHudPermission,
                    onSelectBitDepth = onSelectBridgeBitDepth,
                    onSelectBufferMs = onBufferMsChange
                )
            }

            item {
                WorkbenchCard(
                    s = strings,
                    languagePref = languagePref,
                    socProfile = socProfile,
                    remoteSubmixProfile = remoteSubmixProfile,
                    xringBypassStatus = xringBypassStatus,
                    onSelectLanguagePref = onSelectLanguagePref,
                    activeTab = activeTab,
                    onSelectTab = { activeTab = it },
                    logs = logs,
                    telemetry = telemetry,
                    snifferStatus = snifferStatus,
                    selectedPreset = selectedPreset,
                    connectionState = connectionState,
                    onCopySanitizedLogs = onCopySanitizedLogs,
                    onCopyLogs = onCopyLogs,
                    onDumpSnapshot = onDumpSnifferSnapshot,
                    onClearLogs = onClearLogs,
                    onToggleSineTest = onToggleSineTest,
                    onSelectSinePreset = onSelectSinePreset,
                    onCopyReport = onCopyReport
                )
            }
        }

        // Sleek 1.5s auto-fading Glacier Cyan in-app DAC Volume HUD Pill
        AnimatedVisibility(
            visible = inAppVolumeHud != null,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 12.dp)
        ) {
            inAppVolumeHud?.let { hud ->
                InAppVolumeHudPill(hud = hud)
            }
        }
    }

    activeAppPicker?.let { purpose ->
        val pickerTitle = if (purpose == AppPickerPurpose.AUTO_LAUNCH_APP) {
            strings.pickerTitleAutoLaunch
        } else {
            strings.pickerTitle
        }
        val currentPkg = if (purpose == AppPickerPurpose.AUTO_LAUNCH_APP) {
            autoLaunchApp?.packageName
        } else {
            selectedApp?.packageName
        }
        AppPickerDialog(
            s = strings,
            title = pickerTitle,
            installedApps = installedApps,
            selectedPackageName = currentPkg,
            isScanning = isScanningApps,
            onRefresh = onRefreshInstalledApps,
            onSelectApp = { app ->
                if (purpose == AppPickerPurpose.AUTO_LAUNCH_APP) {
                    onSelectAutoLaunchApp(app)
                } else {
                    onSelectTargetApp(app)
                }
                activeAppPicker = null
            },
            onDismiss = { activeAppPicker = null }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HeaderSection(
    s: RootDacStrings,
    socProfile: SocCompatibilityProfile,
    remoteSubmixProfile: RemoteSubmixProfile?,
    xringBypassStatus: XringBypassStatus,
    snifferStatus: SnifferStatus,
    isRootGranted: Boolean?,
    connectionState: DacConnectionState,
    bridgeState: RootLoopbackBridgeState,
    telemetry: StreamTelemetry,
    onToggleLanguage: () -> Unit
) {
    val (badgeText, badgeDot, badgeBg, badgeBorder) = when {
        isRootGranted == false ->
            Quad(s.badgeNoRoot, CoralDanger, CoralDimBg, CoralBorder)
        bridgeState.active && telemetry.streaming ->
            Quad(s.badgeStreaming, EmeraldLive, EmeraldDimBg, EmeraldBorder)
        bridgeState.active ->
            Quad(s.badgeWaitingPlay, CyanPrimary, CyanDimBg, CyanBorder)
        telemetry.sineRunning ->
            Quad(s.badgeSineTest, CyanPrimary, CyanDimBg, CyanBorder)
        connectionState is DacConnectionState.Connected ->
            Quad(s.badgeClaimed, CyanPrimary, CyanDimBg, CyanBorder)
        else ->
            Quad(s.badgeIdle, TextMuted, TileBg, CardBorder)
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            AutoFitSingleLineText(
                text = "BitPerfect Root DAC",
                color = TextPrimary,
                maxFontSize = 19.sp,
                minFontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Start,
                modifier = Modifier.weight(1f)
            )

            // 1-tap Language Switcher Pill
            Box(
                modifier = Modifier
                    .height(28.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(TileBg)
                    .border(1.dp, CyanBorder.copy(alpha = 0.7f), RoundedCornerShape(14.dp))
                    .clickable(onClick = onToggleLanguage)
                    .padding(horizontal = 10.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = s.langTogglePill,
                    color = CyanPrimary,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    style = TightTextStyle
                )
            }

            // Status Pill
            Row(
                modifier = Modifier
                    .height(28.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(badgeBg)
                    .border(1.dp, badgeBorder, RoundedCornerShape(14.dp))
                    .padding(horizontal = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(6.5.dp)
                        .clip(CircleShape)
                        .background(badgeDot)
                )
                Text(
                    text = badgeText,
                    color = TextPrimary,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    style = TightTextStyle
                )
            }
        }

        Text(
            text = "v${BuildConfig.VERSION_NAME} · ${s.subtitle}",
            color = TextSecondary,
            fontSize = 12.sp,
            lineHeight = 16.sp,
            style = TightTextStyle
        )

        // Wrap-Safe Universal SoC + XRING ADSP Bypass + RT Kernel Capability Pill Row
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(TileBg)
                    .border(1.dp, CardBorder, RoundedCornerShape(8.dp))
                    .padding(horizontal = 8.dp, vertical = 4.dp)
            ) {
                Text(
                    text = socProfile.headerBadge(s.isZh),
                    color = CyanPrimary,
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.Medium,
                    style = TightTextStyle
                )
            }

            if (socProfile.vendor == SocVendor.XRING &&
                (xringBypassStatus.state == XringBypassState.ARMED ||
                    xringBypassStatus.state == XringBypassState.RELEASING_ADSP)
            ) {
                val isArmed = xringBypassStatus.state == XringBypassState.ARMED
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (isArmed) EmeraldDimBg else CyanDimBg)
                        .border(1.dp, if (isArmed) EmeraldBorder else CyanBorder, RoundedCornerShape(8.dp))
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    Text(
                        text = if (isArmed) s.xringBypassArmedPill else s.xringBypassReleasingPill,
                        color = if (isArmed) EmeraldLive else CyanPrimary,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        style = TightTextStyle
                    )
                }
            }

            if (snifferStatus.isoSchedFifoActive) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(EmeraldDimBg)
                        .border(1.dp, EmeraldBorder, RoundedCornerShape(8.dp))
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    Text(
                        text = s.schedFifoPill,
                        color = EmeraldLive,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        style = TightTextStyle
                    )
                }
            } else if (remoteSubmixProfile != null && remoteSubmixProfile.maxRate > 48000) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(EmeraldDimBg)
                        .border(1.dp, EmeraldBorder, RoundedCornerShape(8.dp))
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    Text(
                        text = s.submixHiResBadge(remoteSubmixProfile.maxRate),
                        color = EmeraldLive,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        style = TightTextStyle
                    )
                }
            }
        }
    }
}

@Composable
private fun NoRootAlertBanner(s: RootDacStrings) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(CoralDimBg)
            .border(1.dp, CoralBorder, RoundedCornerShape(14.dp))
            .padding(horizontal = 14.dp, vertical = 10.dp)
    ) {
        Text(
            text = s.noRootBanner,
            color = CoralDanger,
            fontSize = 12.sp,
            lineHeight = 17.sp,
            style = TightTextStyle
        )
    }
}

@Composable
private fun BatteryGuardBanner(
    s: RootDacStrings,
    onRequestExemption: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(AmberDimBg)
            .border(1.dp, AmberBorder, RoundedCornerShape(14.dp))
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Text(
                text = s.batteryTitle,
                color = AmberWarn,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.SemiBold,
                lineHeight = 16.sp,
                style = TightTextStyle
            )
            Text(
                text = s.batterySub,
                color = TextSecondary,
                fontSize = 11.sp,
                lineHeight = 15.sp,
                style = TightTextStyle
            )
        }
        UniformButton(
            text = s.batteryBtn,
            onClick = onRequestExemption,
            height = 34.dp,
            style = BtnStyle.Warning,
            modifier = Modifier.width(76.dp)
        )
    }
}

@Composable
private fun UsbHardwareCard(
    s: RootDacStrings,
    devices: List<DiscoveredUsbAudioDevice>,
    connectionState: DacConnectionState,
    bridgeActive: Boolean,
    autoStartBridgeOnUsbAttach: Boolean,
    autoLaunchAppOnUsbAttach: Boolean,
    autoLaunchApp: InstalledAudioApp?,
    onRefreshDevices: () -> Unit,
    onConnectDevice: (DiscoveredUsbAudioDevice) -> Unit,
    onDisconnect: () -> Unit,
    onToggleAutoStartBridge: (Boolean) -> Unit,
    onToggleAutoLaunchApp: (Boolean) -> Unit,
    onOpenAutoLaunchAppPicker: () -> Unit,
    onClearAutoLaunchApp: () -> Unit
) {
    SectionCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            SectionTitle(s.usbCardTitle)
            val subTag = when (connectionState) {
                is DacConnectionState.Connected ->
                    "${connectionState.profile.uacVersion} · ${connectionState.profile.vidPidHex}"
                else -> s.usbFoundCount(devices.size)
            }
            Text(
                text = subTag,
                color = TextSecondary,
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace,
                style = TightTextStyle
            )
        }

        Spacer(modifier = Modifier.height(10.dp))

        when (connectionState) {
            is DacConnectionState.Connected -> {
                val p = connectionState.profile
                val maxRateKhz = "%.1f".format((p.allSupportedSampleRates.maxOrNull() ?: 192000) / 1000.0)
                val shortSpeed = compactUsbSpeed(p.usbSpeed)
                val fuLabel = if (p.hasHardwareVolume) "FU#${p.featureUnitId}" else s.usbHwVolNone
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(TileBg)
                        .border(1.dp, CyanBorder.copy(alpha = 0.55f), RoundedCornerShape(12.dp))
                        .padding(horizontal = 12.dp, vertical = 10.dp)
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = p.productName.ifBlank { "USB Audio DAC" },
                            color = TextPrimary,
                            fontSize = 14.5.sp,
                            fontWeight = FontWeight.Bold,
                            lineHeight = 19.sp,
                            style = TightTextStyle
                        )
                        Text(
                            text = s.usbSpecLine(shortSpeed, maxRateKhz, fuLabel),
                            color = CyanPrimary,
                            fontSize = 11.5.sp,
                            lineHeight = 16.sp,
                            style = TightTextStyle
                        )
                    }
                }
                Spacer(modifier = Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    UniformButton(
                        text = s.btnRescan,
                        onClick = onRefreshDevices,
                        enabled = !bridgeActive,
                        height = 38.dp,
                        style = BtnStyle.Secondary,
                        modifier = Modifier.weight(1f)
                    )
                    UniformButton(
                        text = s.btnReleaseDac,
                        onClick = onDisconnect,
                        height = 38.dp,
                        style = BtnStyle.Danger,
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            else -> {
                val firstDev = devices.firstOrNull()
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(TileBg)
                        .border(1.dp, TileBorder, RoundedCornerShape(12.dp))
                        .padding(horizontal = 12.dp, vertical = 10.dp)
                ) {
                    if (firstDev != null && connectionState !is DacConnectionState.Connecting &&
                        connectionState !is DacConnectionState.RequestingPermission &&
                        connectionState !is DacConnectionState.Error
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                text = firstDev.displayName,
                                color = TextPrimary,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                                lineHeight = 18.sp,
                                style = TightTextStyle
                            )
                            Text(
                                text = "VID:PID ${firstDev.vidPid} · ${if (firstDev.hasPermission) s.usbPermGranted else s.usbPermNeeded}",
                                color = TextSecondary,
                                fontSize = 11.5.sp,
                                lineHeight = 16.sp,
                                style = TightTextStyle
                            )
                        }
                    } else {
                        val hint = when (connectionState) {
                            is DacConnectionState.RequestingPermission -> s.usbWaitingDialog
                            is DacConnectionState.Connecting -> s.usbConnecting
                            is DacConnectionState.Error -> s.usbConnectErr(connectionState.message)
                            else -> s.usbPlugInHint
                        }
                        Text(
                            text = hint,
                            color = if (connectionState is DacConnectionState.Error) CoralDanger else TextSecondary,
                            fontSize = 12.5.sp,
                            lineHeight = 17.sp,
                            style = TightTextStyle
                        )
                    }
                }
                Spacer(modifier = Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    UniformButton(
                        text = s.btnScanUsb,
                        onClick = onRefreshDevices,
                        height = 38.dp,
                        style = BtnStyle.Secondary,
                        modifier = Modifier.weight(1f)
                    )
                    UniformButton(
                        text = s.btnClaimDac,
                        onClick = { firstDev?.let(onConnectDevice) },
                        enabled = firstDev != null && connectionState !is DacConnectionState.Connecting,
                        height = 38.dp,
                        style = BtnStyle.Primary,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(TileBg)
                .border(1.dp, TileBorder, RoundedCornerShape(12.dp))
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = s.autoStartBridgeTitle,
                    color = TextPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    lineHeight = 17.sp,
                    style = TightTextStyle
                )
                Text(
                    text = s.autoStartBridgeSub,
                    color = TextSecondary,
                    fontSize = 11.sp,
                    lineHeight = 14.sp,
                    style = TightTextStyle
                )
            }
            Switch(
                checked = autoStartBridgeOnUsbAttach,
                onCheckedChange = onToggleAutoStartBridge,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = Color(0xFF041A24),
                    checkedTrackColor = CyanPrimary,
                    uncheckedThumbColor = TextSecondary,
                    uncheckedTrackColor = TileBorder,
                    uncheckedBorderColor = TileBorder
                )
            )
        }

        Spacer(modifier = Modifier.height(8.dp))

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(TileBg)
                .border(1.dp, TileBorder, RoundedCornerShape(12.dp))
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = s.autoLaunchAppTitle,
                        color = if (autoStartBridgeOnUsbAttach) TextPrimary else TextSecondary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        lineHeight = 17.sp,
                        style = TightTextStyle
                    )
                    Text(
                        text = s.autoLaunchAppSub,
                        color = TextSecondary,
                        fontSize = 11.sp,
                        lineHeight = 14.sp,
                        style = TightTextStyle
                    )
                }
                Switch(
                    checked = autoLaunchAppOnUsbAttach,
                    enabled = autoStartBridgeOnUsbAttach,
                    onCheckedChange = { enabled ->
                        onToggleAutoLaunchApp(enabled)
                        if (enabled && autoLaunchApp == null) {
                            onOpenAutoLaunchAppPicker()
                        }
                    },
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = Color(0xFF041A24),
                        checkedTrackColor = CyanPrimary,
                        uncheckedThumbColor = TextSecondary,
                        uncheckedTrackColor = TileBorder,
                        uncheckedBorderColor = TileBorder
                    )
                )
            }

            if (autoLaunchAppOnUsbAttach && autoStartBridgeOnUsbAttach) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    AppIconBadge(
                        icon = autoLaunchApp?.icon,
                        fallbackText = autoLaunchApp?.label?.take(1) ?: "?"
                    )
                    Text(
                        text = autoLaunchApp?.label ?: s.autoLaunchAppUnset,
                        color = if (autoLaunchApp != null) TextPrimary else TextSecondary,
                        fontSize = 12.5.sp,
                        fontWeight = if (autoLaunchApp != null) FontWeight.SemiBold else FontWeight.Normal,
                        style = TightTextStyle,
                        modifier = Modifier.weight(1f)
                    )
                    UniformButton(
                        text = if (autoLaunchApp != null) s.btnChangeApp else s.btnPickApp,
                        onClick = onOpenAutoLaunchAppPicker,
                        height = 30.dp,
                        style = BtnStyle.Secondary,
                        modifier = Modifier.width(82.dp)
                    )
                    if (autoLaunchApp != null) {
                        UniformButton(
                            text = s.btnClear,
                            onClick = onClearAutoLaunchApp,
                            height = 30.dp,
                            style = BtnStyle.Ghost,
                            modifier = Modifier.width(64.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun RootSourceBridgeCard(
    s: RootDacStrings,
    devices: List<DiscoveredUsbAudioDevice>,
    connectionState: DacConnectionState,
    remoteSubmixProfile: RemoteSubmixProfile?,
    telemetry: StreamTelemetry,
    bridgeState: RootLoopbackBridgeState,
    engineMode: RootCaptureEngineMode,
    captureScopeMode: CaptureScopeMode,
    selectedApp: InstalledAudioApp?,
    trackedPlayer: ResolvedUidApp?,
    preferredLaunchLabel: String?,
    lspStatus: LspConnectionStatus,
    onSelectEngineMode: (RootCaptureEngineMode) -> Unit,
    onSelectCaptureScopeMode: (CaptureScopeMode) -> Unit,
    onOpenAppPicker: () -> Unit,
    onStartBridge: () -> Unit,
    onStopBridge: () -> Unit,
    onOpenPlayerOrPicker: () -> Unit
) {
    SectionCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            SectionTitle(s.bridgeCardTitle)
            Text(
                text = if (engineMode == RootCaptureEngineMode.LSPOSED_DIRECT) s.modeBadgeLsp else s.modeBadgeLoopback,
                color = CyanPrimary,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
                style = TightTextStyle
            )
        }

        Spacer(modifier = Modifier.height(10.dp))

        // 1. Capture Scope 2-Way Segmented Bar (Global Auto vs Single App Lock)
        SegmentedRow(
            options = listOf(s.scopeGlobalTab, s.scopeSingleTab),
            selectedIndex = if (captureScopeMode == CaptureScopeMode.SINGLE_APP) 1 else 0,
            onSelect = { idx ->
                onSelectCaptureScopeMode(
                    if (idx == 1) CaptureScopeMode.SINGLE_APP else CaptureScopeMode.GLOBAL_MEDIA
                )
            },
            height = 36.dp
        )

        Spacer(modifier = Modifier.height(8.dp))

        // Active / Locked Player Telemetry & Picker Strip
        PlayerScopeStrip(
            s = s,
            captureScopeMode = captureScopeMode,
            selectedApp = selectedApp,
            trackedPlayer = trackedPlayer,
            bridgeState = bridgeState,
            onOpenAppPicker = onOpenAppPicker
        )

        Spacer(modifier = Modifier.height(10.dp))

        // 2. Equal 2-way Engine Mode Segmented Bar (LSPosed 192kHz Direct vs Root Loopback)
        SegmentedRow(
            options = listOf(s.segLspDirect, s.segRootLoopback),
            selectedIndex = if (engineMode == RootCaptureEngineMode.LSPOSED_DIRECT) 0 else 1,
            onSelect = { idx ->
                onSelectEngineMode(
                    if (idx == 0) RootCaptureEngineMode.LSPOSED_DIRECT
                    else RootCaptureEngineMode.ROOT_SUBMIX_LOOPBACK
                )
            }
        )

        Spacer(modifier = Modifier.height(10.dp))

        // Engine / LSPosed Handshake Status Strip (Wrapping enabled -> zero ellipsis!)
        val isLspHandshaken = engineMode == RootCaptureEngineMode.LSPOSED_DIRECT && lspStatus.clientConnected
        val connectedAppsLabel = when {
            trackedPlayer != null && isLspHandshaken -> trackedPlayer.label
            lspStatus.connectedPackages.isNotEmpty() -> lspStatus.connectedPackages.joinToString(", ") { pkg ->
                pkg.substringAfterLast('.')
            }
            else -> "App"
        }
        val submixMaxHz = remoteSubmixProfile?.maxRate ?: 48000

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(TileBg)
                .border(
                    1.dp,
                    when {
                        isLspHandshaken -> EmeraldBorder.copy(alpha = 0.65f)
                        bridgeState.active -> CyanBorder.copy(alpha = 0.55f)
                        else -> TileBorder
                    },
                    RoundedCornerShape(12.dp)
                )
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(
                        when {
                            isLspHandshaken -> EmeraldLive
                            bridgeState.active -> CyanPrimary
                            else -> TextMuted
                        }
                    )
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                val mainTitle = when {
                    isLspHandshaken ->
                        s.lspHandshakenTitle(connectedAppsLabel, lspStatus.connectedPids.joinToString())
                    engineMode == RootCaptureEngineMode.LSPOSED_DIRECT && bridgeState.active ->
                        s.lspListeningTitle
                    engineMode == RootCaptureEngineMode.LSPOSED_DIRECT ->
                        s.lspIdleTitle
                    bridgeState.active ->
                        s.rootLoopbackActiveTitle
                    else ->
                        s.rootLoopbackIdleTitle
                }
                val subHint = when {
                    isLspHandshaken -> s.lspHandshakenSub
                    engineMode == RootCaptureEngineMode.LSPOSED_DIRECT -> s.lspSetupSub
                    else -> s.rootLoopbackSub(submixMaxHz)
                }
                Text(
                    text = mainTitle,
                    color = if (isLspHandshaken) EmeraldLive else TextPrimary,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    lineHeight = 16.sp,
                    style = TightTextStyle
                )
                Text(
                    text = subHint,
                    color = TextSecondary,
                    fontSize = 11.sp,
                    lineHeight = 15.sp,
                    style = TightTextStyle
                )
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        // 3-Column Dynamic Equal-Height Signal Matrix (IntrinsicSize.Max -> ZERO bottom clipping!)
        val srcRateText = bridgeState.sourceSpec?.let { formatKhz(it.sampleRate) }
            ?: if (telemetry.sineRunning && telemetry.sampleRate > 0) formatKhz(telemetry.sampleRate)
            else "-- kHz"
        val srcSubText = bridgeState.sourceSpec?.let {
            val enc = compactEncodingTag(bridgeState.sourceEncodingTag)
            "${it.bitDepth}b · $enc"
        } ?: if (telemetry.sineRunning) s.tileSourceSine else s.tileSourceWaiting

        val dacRateText = bridgeState.dacHardware?.let { formatKhz(it.dacSampleRate) }
            ?: if (telemetry.streaming && telemetry.sampleRate > 0) formatKhz(telemetry.sampleRate)
            else "-- kHz"
        val dacSubText = bridgeState.dacHardware?.let {
            "${compactDacTag(it.shortFormatTag)} · Alt#${it.altSetting}"
        } ?: if (connectionState is DacConnectionState.Connected) s.tileDacAlt0 else s.tileDacUnclaimed

        var recentUnderrunFlash by remember { mutableStateOf(false) }
        LaunchedEffect(telemetry.underruns, telemetry.streaming) {
            if (!telemetry.streaming || telemetry.underruns == 0L) {
                recentUnderrunFlash = false
            } else {
                recentUnderrunFlash = true
                delay(5000L)
                recentUnderrunFlash = false
            }
        }

        val bufMainText = if (telemetry.streaming || telemetry.captureMode) {
            "${telemetry.bufferedMs.roundToInt()} ms"
        } else {
            "-- ms"
        }
        val bufRecoveredHealthy = telemetry.streaming &&
            telemetry.underruns > 0L &&
            telemetry.transferErrors == 0L &&
            !telemetry.capturePrefilling &&
            !recentUnderrunFlash &&
            telemetry.bufferedMs >= 30.0
        val bufSubText = when {
            telemetry.capturePrefilling -> s.tileBufPrefilling
            telemetry.streaming && telemetry.underruns == 0L && telemetry.transferErrors == 0L ->
                if (bridgeState.submixRateCapped) s.tileBufCapped48k else s.tileBufBitPerfect
            bufRecoveredHealthy -> s.tileBufHealed(telemetry.underruns)
            telemetry.streaming -> s.tileBufUnderrun(telemetry.underruns)
            else -> s.tileBufIdle
        }
        val bufHighlight = telemetry.streaming &&
            telemetry.transferErrors == 0L &&
            !telemetry.capturePrefilling &&
            (telemetry.underruns == 0L || bufRecoveredHealthy)

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(IntrinsicSize.Max),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            MetricTile(
                label = s.tileSourceLabel,
                value = srcRateText,
                sub = srcSubText,
                highlight = bridgeState.sourceSpec != null || telemetry.sineRunning,
                modifier = Modifier.weight(1f)
            )
            MetricTile(
                label = s.tileDacLabel,
                value = dacRateText,
                sub = dacSubText,
                highlight = telemetry.streaming,
                modifier = Modifier.weight(1f)
            )
            MetricTile(
                label = s.tileBufLabel,
                value = bufMainText,
                sub = bufSubText,
                highlight = bufHighlight,
                modifier = Modifier.weight(1f)
            )
        }

        Spacer(modifier = Modifier.height(10.dp))

        // Localized Live Peak dBFS Meter + Wrapping Path Summary
        val localizedStatusLine = when {
            bridgeState.active && bridgeState.sourceSpec != null && bridgeState.dacHardware != null -> {
                val src = bridgeState.sourceSpec
                val dac = bridgeState.dacHardware
                val srcKhz = formatKhz(src.sampleRate)
                val dacKhz = formatKhz(dac.dacSampleRate)
                val appPrefix = src.appLabel?.takeIf { it.isNotBlank() }?.let { "$it · " } ?: ""
                if (bridgeState.submixRateCapped) {
                    s.pathSummaryCapped(appPrefix, src.bitDepth, srcKhz, dac.shortFormatTag, dacKhz)
                } else {
                    s.pathSummaryBitPerfect(appPrefix, src.bitDepth, srcKhz, dac.shortFormatTag, dacKhz)
                }
            }
            bridgeState.active -> s.statusWaitingPlay
            else -> s.statusIdle
        }

        PeakLevelBar(
            peakDbfs = telemetry.peakDbfs,
            active = telemetry.streaming,
            statusLine = localizedStatusLine
        )

        Spacer(modifier = Modifier.height(12.dp))

        // Primary Equal-Height 2-Button Action Row (46.dp)
        val canStart = connectionState is DacConnectionState.Connected || devices.isNotEmpty()
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (bridgeState.active) {
                UniformButton(
                    text = s.btnStopBridge,
                    onClick = onStopBridge,
                    height = 46.dp,
                    style = BtnStyle.Danger,
                    modifier = Modifier.weight(1f)
                )
            } else {
                UniformButton(
                    text = s.btnStartBridge,
                    onClick = onStartBridge,
                    enabled = canStart,
                    height = 46.dp,
                    style = BtnStyle.Primary,
                    modifier = Modifier.weight(1f)
                )
            }

            val launchBtnLabel = if (!preferredLaunchLabel.isNullOrBlank()) {
                s.btnOpenPlayerNamed(preferredLaunchLabel)
            } else {
                s.btnOpenPlayerDefault
            }
            UniformButton(
                text = launchBtnLabel,
                onClick = onOpenPlayerOrPicker,
                height = 46.dp,
                style = BtnStyle.Secondary,
                modifier = Modifier.weight(1f)
            )
        }
    }
}

@Composable
private fun PlayerScopeStrip(
    s: RootDacStrings,
    captureScopeMode: CaptureScopeMode,
    selectedApp: InstalledAudioApp?,
    trackedPlayer: ResolvedUidApp?,
    bridgeState: RootLoopbackBridgeState,
    onOpenAppPicker: () -> Unit
) {
    if (captureScopeMode == CaptureScopeMode.SINGLE_APP) {
        val borderColor = if (selectedApp != null) CyanBorder.copy(alpha = 0.7f) else AmberBorder
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(TileBg)
                .border(1.dp, borderColor, RoundedCornerShape(12.dp))
                .clickable(onClick = onOpenAppPicker)
                .padding(horizontal = 10.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            AppIconBadge(icon = selectedApp?.icon, fallbackText = selectedApp?.label?.take(1) ?: "?")
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                if (selectedApp != null) {
                    Text(
                        text = selectedApp.label,
                        color = TextPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        lineHeight = 17.sp,
                        style = TightTextStyle
                    )
                    Text(
                        text = s.scopeSingleLockedSub(selectedApp.packageName, selectedApp.uid),
                        color = TextSecondary,
                        fontSize = 10.5.sp,
                        lineHeight = 14.sp,
                        style = TightTextStyle
                    )
                } else {
                    Text(
                        text = s.scopeSingleUnsetTitle,
                        color = AmberWarn,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        lineHeight = 16.sp,
                        style = TightTextStyle
                    )
                    Text(
                        text = s.scopeSingleUnsetSub,
                        color = TextSecondary,
                        fontSize = 11.sp,
                        lineHeight = 15.sp,
                        style = TightTextStyle
                    )
                }
            }
            UniformButton(
                text = if (selectedApp != null) s.btnChangeApp else s.btnPickApp,
                onClick = onOpenAppPicker,
                height = 32.dp,
                style = if (selectedApp != null) BtnStyle.Secondary else BtnStyle.Primary,
                modifier = Modifier.width(78.dp)
            )
        }
    } else {
        val activeTracked = trackedPlayer
        val liveRateText = when {
            bridgeState.active && bridgeState.sourceSpec != null && bridgeState.dacHardware != null -> {
                val src = formatKhz(bridgeState.sourceSpec.sampleRate)
                val dac = formatKhz(bridgeState.dacHardware.dacSampleRate)
                if (bridgeState.sourceSpec.sampleRate != bridgeState.dacHardware.dacSampleRate) {
                    "$src -> $dac"
                } else {
                    dac
                }
            }
            else -> bridgeState.sourceSpec?.sampleRate?.takeIf { it > 0 }?.let { formatKhz(it) }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(TileBg)
                .border(
                    1.dp,
                    if (activeTracked != null && bridgeState.active) EmeraldBorder.copy(alpha = 0.65f) else TileBorder,
                    RoundedCornerShape(12.dp)
                )
                .padding(horizontal = 10.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (activeTracked != null) {
                AppIconBadge(icon = activeTracked.icon, fallbackText = activeTracked.label.take(1))
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = s.scopeTrackingTitle(activeTracked.label, liveRateText),
                        color = EmeraldLive,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        lineHeight = 16.sp,
                        style = TightTextStyle
                    )
                    Text(
                        text = s.scopeTrackingSub(activeTracked.packageName),
                        color = TextSecondary,
                        fontSize = 10.5.sp,
                        lineHeight = 14.sp,
                        style = TightTextStyle
                    )
                }
            } else {
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(CyanDimBg)
                        .border(1.dp, CyanBorder.copy(alpha = 0.6f), RoundedCornerShape(8.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "ALL",
                        color = CyanPrimary,
                        fontSize = 9.5.sp,
                        fontWeight = FontWeight.Bold,
                        style = TightTextStyle
                    )
                }
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = s.scopeGlobalIdleTitle,
                        color = TextPrimary,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        lineHeight = 16.sp,
                        style = TightTextStyle
                    )
                    Text(
                        text = s.scopeGlobalIdleSub,
                        color = TextSecondary,
                        fontSize = 10.5.sp,
                        lineHeight = 14.5.sp,
                        style = TightTextStyle
                    )
                }
            }
        }
    }
}

@Composable
private fun AppIconBadge(
    icon: ImageBitmap?,
    fallbackText: String,
    size: Dp = 32.dp
) {
    if (icon != null) {
        Image(
            bitmap = icon,
            contentDescription = null,
            modifier = Modifier
                .size(size)
                .clip(RoundedCornerShape(8.dp))
        )
    } else {
        Box(
            modifier = Modifier
                .size(size)
                .clip(RoundedCornerShape(8.dp))
                .background(CyanDimBg)
                .border(1.dp, CyanBorder.copy(alpha = 0.5f), RoundedCornerShape(8.dp)),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = fallbackText.uppercase(),
                color = CyanPrimary,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                style = TightTextStyle
            )
        }
    }
}

@Composable
private fun AppPickerDialog(
    s: RootDacStrings,
    title: String = s.pickerTitle,
    installedApps: List<InstalledAudioApp>,
    selectedPackageName: String?,
    isScanning: Boolean,
    onRefresh: () -> Unit,
    onSelectApp: (InstalledAudioApp) -> Unit,
    onDismiss: () -> Unit
) {
    var query by remember { mutableStateOf("") }

    val filtered = remember(installedApps, query) {
        val q = query.trim().lowercase()
        if (q.isEmpty()) installedApps
        else installedApps.filter { app ->
            app.label.lowercase().contains(q) || app.packageName.lowercase().contains(q)
        }
    }
    val audioApps = remember(filtered) { filtered.filter { it.isRecommendedAudio } }
    val otherApps = remember(filtered) { filtered.filter { !it.isRecommendedAudio } }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth(0.92f)
                .heightIn(min = 320.dp, max = 600.dp)
                .clip(RoundedCornerShape(18.dp))
                .background(CardBg)
                .border(1.dp, CardBorder, RoundedCornerShape(18.dp))
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = title,
                    color = TextPrimary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    style = TightTextStyle,
                    modifier = Modifier.weight(1f)
                )
                UniformButton(
                    text = s.btnRefresh,
                    onClick = onRefresh,
                    enabled = !isScanning,
                    height = 30.dp,
                    style = BtnStyle.Ghost,
                    modifier = Modifier.width(64.dp)
                )
                UniformButton(
                    text = s.pickerClose,
                    onClick = onDismiss,
                    height = 30.dp,
                    style = BtnStyle.Secondary,
                    modifier = Modifier.width(64.dp)
                )
            }

            // Search box (searches by app name OR package name)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(TileBg)
                    .border(1.dp, CyanBorder.copy(alpha = 0.6f), RoundedCornerShape(10.dp))
                    .padding(horizontal = 12.dp, vertical = 10.dp)
            ) {
                if (query.isEmpty()) {
                    Text(
                        text = s.pickerSearchHint,
                        color = TextMuted,
                        fontSize = 12.sp,
                        style = TightTextStyle
                    )
                }
                BasicTextField(
                    value = query,
                    onValueChange = { query = it },
                    singleLine = true,
                    cursorBrush = SolidColor(CyanPrimary),
                    textStyle = TextStyle(
                        color = TextPrimary,
                        fontSize = 13.sp,
                        platformStyle = PlatformTextStyle(includeFontPadding = false)
                    ),
                    modifier = Modifier.fillMaxWidth()
                )
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .clip(RoundedCornerShape(12.dp))
                    .background(TileBg)
                    .border(1.dp, TileBorder, RoundedCornerShape(12.dp))
                    .padding(6.dp)
            ) {
                when {
                    isScanning && installedApps.isEmpty() -> {
                        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Text(s.pickerScanning, color = TextSecondary, fontSize = 12.5.sp, style = TightTextStyle)
                        }
                    }
                    filtered.isEmpty() -> {
                        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Text(s.pickerEmpty, color = TextMuted, fontSize = 12.5.sp, style = TightTextStyle)
                        }
                    }
                    else -> {
                        LazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            verticalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            if (audioApps.isNotEmpty()) {
                                item(key = "hdr_audio") {
                                    Text(
                                        text = s.pickerSectionAudio(audioApps.size),
                                        color = CyanPrimary,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        style = TightTextStyle,
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp)
                                    )
                                }
                                items(audioApps, key = { "a_${it.packageName}" }) { app ->
                                    AppPickerRow(
                                        app = app,
                                        selected = app.packageName == selectedPackageName,
                                        selectedBadge = s.pickerSelectedBadge,
                                        onClick = { onSelectApp(app) }
                                    )
                                }
                            }
                            if (otherApps.isNotEmpty()) {
                                item(key = "hdr_other") {
                                    Text(
                                        text = s.pickerSectionAll(otherApps.size),
                                        color = TextMuted,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        style = TightTextStyle,
                                        modifier = Modifier.padding(
                                            start = 6.dp,
                                            end = 6.dp,
                                            top = if (audioApps.isNotEmpty()) 8.dp else 4.dp,
                                            bottom = 4.dp
                                        )
                                    )
                                }
                                items(otherApps, key = { "o_${it.packageName}" }) { app ->
                                    AppPickerRow(
                                        app = app,
                                        selected = app.packageName == selectedPackageName,
                                        selectedBadge = s.pickerSelectedBadge,
                                        onClick = { onSelectApp(app) }
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AppPickerRow(
    app: InstalledAudioApp,
    selected: Boolean,
    selectedBadge: String,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(if (selected) CyanDimBg else CardBg)
            .border(1.dp, if (selected) CyanBorder else TileBorder, RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        AppIconBadge(icon = app.icon, fallbackText = app.label.take(1), size = 34.dp)
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = app.label,
                color = if (selected) CyanPrimary else TextPrimary,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                lineHeight = 17.sp,
                style = TightTextStyle
            )
            Text(
                text = app.packageName,
                color = TextMuted,
                fontSize = 10.5.sp,
                lineHeight = 14.sp,
                fontFamily = FontFamily.Monospace,
                style = TightTextStyle
            )
        }
        if (selected) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(EmeraldDimBg)
                    .border(1.dp, EmeraldBorder, RoundedCornerShape(6.dp))
                    .padding(horizontal = 7.dp, vertical = 3.dp)
            ) {
                Text(
                    text = selectedBadge,
                    color = EmeraldLive,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold,
                    style = TightTextStyle
                )
            }
        }
    }
}

@Composable
private fun InAppVolumeHudPill(hud: VolumeHudState) {
    val formattedDb = "%+.1f".format(hud.volumeDb).replace("+0.0", "0.0").replace("-0.0", "0.0")
    val dirArrow = when {
        hud.direction > 0 -> "▲"
        hud.direction < 0 -> "▼"
        else -> "●"
    }
    val span = (hud.maxDb - hud.minDb).coerceAtLeast(1.0)
    val frac = ((hud.volumeDb - hud.minDb) / span).coerceIn(0.0, 1.0).toFloat()

    Column(
        modifier = Modifier
            .clip(RoundedCornerShape(20.dp))
            .background(Color(0xEC0A111E))
            .border(1.dp, CyanPrimary.copy(alpha = 0.8f), RoundedCornerShape(20.dp))
            .padding(horizontal = 16.dp, vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = dirArrow,
                color = CyanPrimary,
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace,
                style = TightTextStyle
            )
            Text(
                text = "DAC  $formattedDb dB",
                color = TextPrimary,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace,
                style = TightTextStyle
            )
        }
        Spacer(modifier = Modifier.height(7.dp))
        Box(
            modifier = Modifier
                .width(188.dp)
                .height(5.dp)
                .clip(RoundedCornerShape(3.dp))
                .background(CardBorder)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxHeight()
                    .fillMaxWidth(frac.coerceAtLeast(if (frac > 0.01f) 0.02f else 0f))
                    .clip(RoundedCornerShape(3.dp))
                    .background(CyanPrimary)
            )
        }
    }
}

@Composable
private fun GainAndBufferCard(
    s: RootDacStrings,
    connectionState: DacConnectionState,
    volumeDb: Double,
    volumeKeyEnabled: Boolean,
    volumeKeyStepDb: Double,
    safeVolumeMemoryEnabled: Boolean,
    volumeKeyStatus: RootVolumeKeyStatus,
    canDrawOverlayHud: Boolean,
    preferredBitDepth: Int,
    bufferDurationMs: Int,
    onVolumeChangeDb: (Double) -> Unit,
    onVolumeChangeFinished: () -> Unit,
    onToggleVolumeKeyTakeover: (Boolean) -> Unit,
    onSelectVolumeKeyStepDb: (Double) -> Unit,
    onToggleSafeVolumeMemory: (Boolean) -> Unit,
    onRequestOverlayHudPermission: () -> Unit,
    onSelectBitDepth: (Int) -> Unit,
    onSelectBufferMs: (Int) -> Unit
) {
    val profile = (connectionState as? DacConnectionState.Connected)?.profile
    val minDb = (profile?.volumeMinDb ?: -60.0).coerceAtLeast(-80.0)
    val maxDb = profile?.volumeMaxDb ?: 0.0
    val hwVolAvailable = connectionState is DacConnectionState.Connected && profile?.hasHardwareVolume == true

    SectionCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            SectionTitle(s.gainCardTitle)
            Text(
                text = "${"%+.1f".format(volumeDb).replace("+0.0", "0.0").replace("-0.0", "0.0")} dB",
                color = CyanPrimary,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace,
                style = TightTextStyle
            )
        }

        Spacer(modifier = Modifier.height(8.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            UniformButton(
                text = "-0.5",
                onClick = {
                    onVolumeChangeDb((volumeDb - 0.5).coerceIn(minDb, maxDb))
                    onVolumeChangeFinished()
                },
                enabled = hwVolAvailable,
                height = 36.dp,
                style = BtnStyle.Ghost,
                modifier = Modifier.width(54.dp)
            )

            Slider(
                value = volumeDb.toFloat().coerceIn(minDb.toFloat(), maxDb.toFloat()),
                onValueChange = { v ->
                    val stepped = (v * 2f).roundToInt() / 2.0
                    onVolumeChangeDb(stepped.coerceIn(minDb, maxDb))
                },
                onValueChangeFinished = onVolumeChangeFinished,
                valueRange = minDb.toFloat()..maxDb.toFloat(),
                enabled = hwVolAvailable,
                colors = SliderDefaults.colors(
                    thumbColor = CyanPrimary,
                    activeTrackColor = CyanPrimary,
                    inactiveTrackColor = CardBorder
                ),
                modifier = Modifier
                    .weight(1f)
                    .height(32.dp)
            )

            UniformButton(
                text = "+0.5",
                onClick = {
                    onVolumeChangeDb((volumeDb + 0.5).coerceIn(minDb, maxDb))
                    onVolumeChangeFinished()
                },
                enabled = hwVolAvailable,
                height = 36.dp,
                style = BtnStyle.Ghost,
                modifier = Modifier.width(54.dp)
            )
        }

        Spacer(modifier = Modifier.height(6.dp))

        val volPresets = listOf(-30.0, -20.0, -10.0, 0.0)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            volPresets.forEach { presetDb ->
                val selected = kotlin.math.abs(volumeDb - presetDb) < 0.25
                PillOption(
                    text = if (presetDb == 0.0) s.preset0dB else "${presetDb.toInt()} dB",
                    selected = selected,
                    onClick = {
                        if (hwVolAvailable) {
                            onVolumeChangeDb(presetDb.coerceIn(minDb, maxDb))
                            onVolumeChangeFinished()
                        }
                    },
                    modifier = Modifier.weight(1f)
                )
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        // Physical Volume Key Hardware DAC Control Sub-Panel
        val (vkBadgeText, vkBadgeColor, vkDescText) = when {
            !volumeKeyEnabled -> Triple(s.volKeyBadgeOff, TextMuted, s.volKeyDescOff)
            volumeKeyStatus is RootVolumeKeyStatus.ActiveEvdev ->
                Triple(s.volKeyBadgeEvdev, EmeraldLive, s.volKeyDescEvdev(volumeKeyStatus.devicesSummary))
            volumeKeyStatus is RootVolumeKeyStatus.ForegroundOnly ->
                Triple(s.volKeyBadgeFgOnly, AmberWarn, s.volKeyDescFgOnly(volumeKeyStatus.reason))
            else -> Triple(s.volKeyBadgeStandby, CyanPrimary, s.volKeyDescStandby)
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(TileBg)
                .border(
                    1.dp,
                    if (volumeKeyEnabled) CyanBorder.copy(alpha = 0.55f) else TileBorder,
                    RoundedCornerShape(10.dp)
                )
                .padding(horizontal = 10.dp, vertical = 9.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Text(
                        text = s.volKeyTitle,
                        color = TextPrimary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        style = TightTextStyle
                    )
                    Text(
                        text = vkBadgeText,
                        color = vkBadgeColor,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(vkBadgeColor.copy(alpha = 0.14f))
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                        style = TightTextStyle
                    )
                }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (volumeKeyEnabled) CyanDimBg else CardBg)
                        .border(
                            1.dp,
                            if (volumeKeyEnabled) CyanPrimary.copy(alpha = 0.7f) else CardBorder,
                            RoundedCornerShape(8.dp)
                        )
                        .clickable { onToggleVolumeKeyTakeover(!volumeKeyEnabled) }
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = if (volumeKeyEnabled) s.volKeyOn else s.volKeyOff,
                        color = if (volumeKeyEnabled) CyanPrimary else TextSecondary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        style = TightTextStyle
                    )
                }
            }

            if (volumeKeyEnabled) {
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = s.volKeyStepLabel,
                        color = TextSecondary,
                        fontSize = 11.sp,
                        style = TightTextStyle
                    )
                    if (canDrawOverlayHud) {
                        Text(
                            text = s.volKeyHudGranted,
                            color = EmeraldLive,
                            fontSize = 10.5.sp,
                            style = TightTextStyle
                        )
                    } else {
                        Text(
                            text = s.volKeyHudEnableBtn,
                            color = CyanPrimary,
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(CyanDimBg)
                                .border(1.dp, CyanBorder, RoundedCornerShape(6.dp))
                                .clickable { onRequestOverlayHudPermission() }
                                .padding(horizontal = 7.dp, vertical = 3.dp),
                            style = TightTextStyle
                        )
                    }
                }
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    VOLUME_STEP_PRESETS_DB.forEach { step ->
                        val selected = kotlin.math.abs(volumeKeyStepDb - step) < 0.05
                        val label = if (step % 1.0 == 0.0) "${step.toInt()} dB" else "${"%.1f".format(step)} dB"
                        PillOption(
                            text = label,
                            selected = selected,
                            onClick = { onSelectVolumeKeyStepDb(step) },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = vkDescText,
                color = if (volumeKeyStatus is RootVolumeKeyStatus.ActiveEvdev && volumeKeyEnabled) EmeraldLive.copy(alpha = 0.9f) else TextMuted,
                fontSize = 10.5.sp,
                lineHeight = 14.sp,
                style = TightTextStyle
            )
        }

        Spacer(modifier = Modifier.height(8.dp))

        // Per-DAC (VID:PID) Safe Startup Volume Memory Sub-Panel
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(TileBg)
                .border(
                    1.dp,
                    if (safeVolumeMemoryEnabled) EmeraldLive.copy(alpha = 0.45f) else TileBorder,
                    RoundedCornerShape(10.dp)
                )
                .padding(horizontal = 10.dp, vertical = 9.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Text(
                        text = s.safeVolTitle,
                        color = TextPrimary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        style = TightTextStyle
                    )
                    Text(
                        text = if (safeVolumeMemoryEnabled) s.safeVolBadgeOn else s.safeVolBadgeOff,
                        color = if (safeVolumeMemoryEnabled) EmeraldLive else TextMuted,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background((if (safeVolumeMemoryEnabled) EmeraldLive else TextMuted).copy(alpha = 0.14f))
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                        style = TightTextStyle
                    )
                }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (safeVolumeMemoryEnabled) CyanDimBg else CardBg)
                        .border(
                            1.dp,
                            if (safeVolumeMemoryEnabled) CyanPrimary.copy(alpha = 0.7f) else CardBorder,
                            RoundedCornerShape(8.dp)
                        )
                        .clickable { onToggleSafeVolumeMemory(!safeVolumeMemoryEnabled) }
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = if (safeVolumeMemoryEnabled) s.volKeyOn else s.volKeyOff,
                        color = if (safeVolumeMemoryEnabled) CyanPrimary else TextSecondary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        style = TightTextStyle
                    )
                }
            }
            Spacer(modifier = Modifier.height(5.dp))
            Text(
                text = if (safeVolumeMemoryEnabled) s.safeVolDescOn else s.safeVolDescOff,
                color = if (safeVolumeMemoryEnabled) TextSecondary else TextMuted,
                fontSize = 10.5.sp,
                lineHeight = 14.sp,
                style = TightTextStyle
            )
        }

        Spacer(modifier = Modifier.height(12.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = s.bitDepthLabel,
                color = TextSecondary,
                fontSize = 12.sp,
                style = TightTextStyle
            )
            Text(
                text = when (preferredBitDepth) {
                    0 -> s.bitDepthAutoHint
                    32 -> s.bitDepth32Hint
                    else -> s.bitDepth24Hint
                },
                color = TextMuted,
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace,
                style = TightTextStyle
            )
        }
        Spacer(modifier = Modifier.height(6.dp))
        SegmentedRow(
            options = listOf(s.segBitAuto, s.segBit24, s.segBit32),
            selectedIndex = when (preferredBitDepth) {
                0 -> 0
                24 -> 1
                else -> 2
            },
            onSelect = { idx ->
                val bits = when (idx) {
                    0 -> 0
                    1 -> 24
                    else -> 32
                }
                onSelectBitDepth(bits)
            },
            height = 36.dp
        )

        Spacer(modifier = Modifier.height(12.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = s.spscLabel,
                color = TextSecondary,
                fontSize = 12.sp,
                style = TightTextStyle
            )
            Text(
                text = if (bufferDurationMs <= 85) {
                    s.spscLowLatencyHint(bufferDurationMs)
                } else {
                    s.spscTargetHint(bufferDurationMs)
                },
                color = if (bufferDurationMs <= 85) EmeraldLive else TextMuted,
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace,
                style = TightTextStyle
            )
        }
        Spacer(modifier = Modifier.height(6.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            BUFFER_PRESETS_MS.forEach { ms ->
                PillOption(
                    text = "$ms ms",
                    selected = bufferDurationMs == ms,
                    onClick = { onSelectBufferMs(ms) },
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

@Composable
private fun WorkbenchCard(
    s: RootDacStrings,
    languagePref: LanguagePref,
    socProfile: SocCompatibilityProfile,
    remoteSubmixProfile: RemoteSubmixProfile?,
    xringBypassStatus: XringBypassStatus,
    onSelectLanguagePref: (LanguagePref) -> Unit,
    activeTab: Int,
    onSelectTab: (Int) -> Unit,
    logs: List<LogEntry>,
    telemetry: StreamTelemetry,
    snifferStatus: SnifferStatus,
    selectedPreset: SineTestPreset,
    connectionState: DacConnectionState,
    onCopySanitizedLogs: () -> Unit,
    onCopyLogs: () -> Unit,
    onDumpSnapshot: () -> Unit,
    onClearLogs: () -> Unit,
    onToggleSineTest: () -> Unit,
    onSelectSinePreset: (SineTestPreset) -> Unit,
    onCopyReport: (String) -> Unit
) {
    SectionCard {
        SegmentedRow(
            options = listOf(s.tabLogs(logs.size), s.tabSineTest, s.tabDevice),
            selectedIndex = activeTab,
            onSelect = onSelectTab,
            height = 36.dp
        )

        Spacer(modifier = Modifier.height(10.dp))

        when (activeTab) {
            0 -> {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    UniformButton(
                        text = s.btnCopySanitizedLogs,
                        onClick = onCopySanitizedLogs,
                        height = 36.dp,
                        style = BtnStyle.Primary,
                        modifier = Modifier.weight(1.35f)
                    )
                    UniformButton(
                        text = s.btnCopyLogs,
                        onClick = onCopyLogs,
                        height = 36.dp,
                        style = BtnStyle.Ghost,
                        modifier = Modifier.weight(0.95f)
                    )
                }

                Spacer(modifier = Modifier.height(6.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    UniformButton(
                        text = s.btnSnapshot,
                        onClick = onDumpSnapshot,
                        height = 34.dp,
                        style = BtnStyle.Secondary,
                        modifier = Modifier.weight(1f)
                    )
                    UniformButton(
                        text = s.btnClear,
                        onClick = onClearLogs,
                        height = 34.dp,
                        style = BtnStyle.Ghost,
                        modifier = Modifier.width(76.dp)
                    )
                }

                Spacer(modifier = Modifier.height(6.dp))

                Text(
                    text = s.logPrivacyHint,
                    color = TextMuted,
                    fontSize = 10.5.sp,
                    lineHeight = 14.sp,
                    style = TightTextStyle
                )

                Spacer(modifier = Modifier.height(8.dp))

                val listState = rememberLazyListState()
                val visibleLogs = remember(logs) { logs.takeLast(180) }
                LaunchedEffect(visibleLogs.size) {
                    if (visibleLogs.isNotEmpty()) {
                        listState.scrollToItem(visibleLogs.lastIndex)
                    }
                }

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(220.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(TileBg)
                        .border(1.dp, TileBorder, RoundedCornerShape(10.dp))
                        .padding(8.dp)
                ) {
                    if (visibleLogs.isEmpty()) {
                        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Text(s.emptyLogs, color = TextMuted, fontSize = 12.sp, style = TightTextStyle)
                        }
                    } else {
                        LazyColumn(
                            state = listState,
                            verticalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            items(visibleLogs) { entry ->
                                val color = when (entry.level) {
                                    3 -> CoralDanger
                                    2 -> AmberWarn
                                    0 -> TextMuted
                                    else -> TextSecondary
                                }
                                Text(
                                    text = "${entry.timestamp} [${entry.source}] ${entry.message}",
                                    color = color,
                                    fontSize = 10.5.sp,
                                    lineHeight = 14.sp,
                                    fontFamily = FontFamily.Monospace
                                )
                            }
                        }
                    }
                }
            }

            1 -> {
                Text(
                    text = s.sineDesc,
                    color = TextSecondary,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                    style = TightTextStyle
                )
                Spacer(modifier = Modifier.height(10.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    SINE_PRESETS.forEach { preset ->
                        PillOption(
                            text = preset.label,
                            selected = selectedPreset.sampleRate == preset.sampleRate,
                            onClick = { onSelectSinePreset(preset) },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                UniformButton(
                    text = if (telemetry.sineRunning) s.btnStopSine else s.btnStartSine,
                    onClick = onToggleSineTest,
                    enabled = connectionState is DacConnectionState.Connected,
                    height = 42.dp,
                    style = if (telemetry.sineRunning) BtnStyle.Danger else BtnStyle.Primary,
                    modifier = Modifier.fillMaxWidth()
                )
            }

            2 -> {
                Text(
                    text = s.langSettingLabel,
                    color = TextSecondary,
                    fontSize = 12.sp,
                    style = TightTextStyle
                )
                Spacer(modifier = Modifier.height(6.dp))
                SegmentedRow(
                    options = listOf(s.langAuto, "中文", "English"),
                    selectedIndex = when (languagePref) {
                        LanguagePref.AUTO -> 0
                        LanguagePref.ZH -> 1
                        LanguagePref.EN -> 2
                    },
                    onSelect = { idx ->
                        onSelectLanguagePref(
                            when (idx) {
                                1 -> LanguagePref.ZH
                                2 -> LanguagePref.EN
                                else -> LanguagePref.AUTO
                            }
                        )
                    },
                    height = 36.dp
                )

                Spacer(modifier = Modifier.height(12.dp))

                // Detected SoC & Audio HAL Strategy Box
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(TileBg)
                        .border(1.dp, TileBorder, RoundedCornerShape(10.dp))
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = s.socCardLabel,
                        color = TextMuted,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        style = TightTextStyle
                    )
                    Text(
                        text = "${socProfile.deviceModel} · ${socProfile.socDisplayName} (${socProfile.rawBoardPlatform})",
                        color = CyanPrimary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        lineHeight = 16.sp,
                        style = TightTextStyle
                    )
                    Text(
                        text = socProfile.strategyDescription(s.isZh),
                        color = TextSecondary,
                        fontSize = 11.sp,
                        lineHeight = 15.sp,
                        style = TightTextStyle
                    )
                    Text(
                        text = if (remoteSubmixProfile != null) {
                            s.socSubmixLine(remoteSubmixProfile.rawSummary)
                        } else {
                            s.socSubmixDefault
                        },
                        color = TextMuted,
                        fontSize = 10.5.sp,
                        lineHeight = 14.5.sp,
                        style = TightTextStyle
                    )
                    if (socProfile.vendor == SocVendor.XRING) {
                        val bypassDesc = when (xringBypassStatus.state) {
                            XringBypassState.ARMED -> s.xringBypassStateArmed
                            XringBypassState.RELEASING_ADSP -> s.xringBypassStateReleasing
                            XringBypassState.RESTORED_STOCK -> s.xringBypassStateRestored
                            XringBypassState.NO_ROOT -> s.xringBypassStateNoRoot
                            XringBypassState.UNSUPPORTED -> s.xringBypassStateUnsupported
                            else -> s.xringBypassStateChecking
                        }
                        Text(
                            text = s.xringBypassDeviceLine(bypassDesc),
                            color = if (xringBypassStatus.state == XringBypassState.ARMED) EmeraldLive else CyanPrimary,
                            fontSize = 10.5.sp,
                            lineHeight = 14.5.sp,
                            style = TightTextStyle
                        )
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                when (connectionState) {
                    is DacConnectionState.Connected -> {
                        val profile = connectionState.profile
                        val report = connectionState.fullReport
                        val maxKhz = "%.1f".format((profile.allSupportedSampleRates.maxOrNull() ?: 192000) / 1000.0)
                        val schedStr = if (snifferStatus.isoSchedFifoActive) {
                            s.schedFifoActive(snifferStatus.isoSchedTid)
                        } else {
                            s.schedIsoSummary(maxKhz)
                        }
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(TileBg)
                                .border(1.dp, CyanBorder.copy(alpha = 0.45f), RoundedCornerShape(10.dp))
                                .padding(horizontal = 10.dp, vertical = 8.dp)
                        ) {
                            Text(
                                text = schedStr,
                                color = CyanPrimary,
                                fontSize = 11.5.sp,
                                lineHeight = 16.sp,
                                style = TightTextStyle
                            )
                        }
                        Spacer(modifier = Modifier.height(8.dp))
                        UniformButton(
                            text = s.btnCopyReport,
                            onClick = { onCopyReport(report) },
                            height = 36.dp,
                            style = BtnStyle.Secondary,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(200.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(TileBg)
                                .border(1.dp, TileBorder, RoundedCornerShape(10.dp))
                                .padding(8.dp)
                        ) {
                            val lines = remember(report) { report.lines() }
                            LazyColumn(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                items(lines) { line ->
                                    Text(
                                        text = line,
                                        color = TextSecondary,
                                        fontSize = 10.5.sp,
                                        lineHeight = 14.sp,
                                        fontFamily = FontFamily.Monospace
                                    )
                                }
                            }
                        }
                    }

                    else -> {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 84.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(TileBg)
                                .border(1.dp, TileBorder, RoundedCornerShape(10.dp))
                                .padding(12.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = s.connectToViewTopology,
                                color = TextMuted,
                                fontSize = 12.sp,
                                textAlign = TextAlign.Center,
                                style = TightTextStyle
                            )
                        }
                    }
                }
            }
        }
    }
}

// ============================================================================
// Reusable Zero-Clipping & Zero-Ellipsis Atomic UI Components
// ============================================================================

private enum class BtnStyle { Primary, Secondary, Ghost, Warning, Danger }

private data class Quad<A, B, C, D>(val a: A, val b: B, val c: C, val d: D)

@Composable
private fun AutoFitSingleLineText(
    text: String,
    color: Color,
    maxFontSize: TextUnit,
    minFontSize: TextUnit = 9.sp,
    fontWeight: FontWeight = FontWeight.SemiBold,
    fontFamily: FontFamily? = null,
    textAlign: TextAlign = TextAlign.Center,
    modifier: Modifier = Modifier
) {
    var fontSizeSp by remember(text, maxFontSize) { mutableFloatStateOf(maxFontSize.value) }
    Text(
        text = text,
        color = color,
        fontSize = fontSizeSp.sp,
        fontWeight = fontWeight,
        fontFamily = fontFamily,
        textAlign = textAlign,
        maxLines = 1,
        softWrap = false,
        style = TightTextStyle,
        onTextLayout = { result ->
            if (result.hasVisualOverflow && fontSizeSp > minFontSize.value) {
                fontSizeSp = (fontSizeSp * 0.92f).coerceAtLeast(minFontSize.value)
            }
        },
        modifier = modifier
    )
}

@Composable
private fun SectionCard(content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(CardBg)
            .border(1.dp, CardBorder, RoundedCornerShape(16.dp))
            .padding(14.dp),
        content = content
    )
}

@Composable
private fun SectionTitle(title: String) {
    Text(
        text = title,
        color = TextPrimary,
        fontSize = 14.sp,
        fontWeight = FontWeight.Bold,
        style = TightTextStyle
    )
}

@Composable
private fun UniformButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    height: Dp = 42.dp,
    style: BtnStyle = BtnStyle.Primary
) {
    val (bg, border, fg) = if (!enabled) {
        Triple(TileBg, TileBorder, TextMuted)
    } else {
        when (style) {
            BtnStyle.Primary -> Triple(CyanPrimary, CyanPrimary, Color(0xFF041A24))
            BtnStyle.Secondary -> Triple(CyanDimBg, CyanBorder, CyanPrimary)
            BtnStyle.Ghost -> Triple(TileBg, CardBorder, TextSecondary)
            BtnStyle.Warning -> Triple(AmberWarn, AmberWarn, Color(0xFF1F1503))
            BtnStyle.Danger -> Triple(CoralDimBg, CoralBorder, CoralDanger)
        }
    }

    Box(
        modifier = modifier
            .defaultMinSize(minHeight = height)
            .clip(RoundedCornerShape(11.dp))
            .background(bg)
            .border(1.dp, border, RoundedCornerShape(11.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 4.dp),
        contentAlignment = Alignment.Center
    ) {
        AutoFitSingleLineText(
            text = text,
            color = fg,
            maxFontSize = 13.sp,
            minFontSize = 9.5.sp,
            fontWeight = FontWeight.SemiBold
        )
    }
}

@Composable
private fun SegmentedRow(
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    height: Dp = 38.dp
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = height)
            .height(IntrinsicSize.Max)
            .clip(RoundedCornerShape(11.dp))
            .background(TileBg)
            .border(1.dp, TileBorder, RoundedCornerShape(11.dp))
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        options.forEachIndexed { idx, label ->
            val selected = idx == selectedIndex
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .defaultMinSize(minHeight = height - 6.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(if (selected) CyanDimBg else Color.Transparent)
                    .border(
                        width = if (selected) 1.dp else 0.dp,
                        color = if (selected) CyanBorder else Color.Transparent,
                        shape = RoundedCornerShape(8.dp)
                    )
                    .clickable { onSelect(idx) }
                    .padding(horizontal = 5.dp, vertical = 4.dp),
                contentAlignment = Alignment.Center
            ) {
                AutoFitSingleLineText(
                    text = label,
                    color = if (selected) CyanPrimary else TextSecondary,
                    maxFontSize = 12.sp,
                    minFontSize = 9.sp,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
                )
            }
        }
    }
}

@Composable
private fun PillOption(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .defaultMinSize(minHeight = 34.dp)
            .clip(RoundedCornerShape(9.dp))
            .background(if (selected) CyanDimBg else TileBg)
            .border(1.dp, if (selected) CyanBorder else TileBorder, RoundedCornerShape(9.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 5.dp, vertical = 4.dp),
        contentAlignment = Alignment.Center
    ) {
        AutoFitSingleLineText(
            text = text,
            color = if (selected) CyanPrimary else TextSecondary,
            maxFontSize = 11.5.sp,
            minFontSize = 9.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal
        )
    }
}

@Composable
private fun MetricTile(
    label: String,
    value: String,
    sub: String,
    highlight: Boolean,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxHeight()
            .defaultMinSize(minHeight = 86.dp)
            .clip(RoundedCornerShape(11.dp))
            .background(TileBg)
            .border(
                1.dp,
                if (highlight) EmeraldBorder.copy(alpha = 0.65f) else TileBorder,
                RoundedCornerShape(11.dp)
            )
            .padding(horizontal = 6.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        AutoFitSingleLineText(
            text = label,
            color = TextMuted,
            maxFontSize = 11.sp,
            minFontSize = 9.sp,
            fontWeight = FontWeight.Medium
        )
        AutoFitSingleLineText(
            text = value,
            color = if (highlight) EmeraldLive else TextPrimary,
            maxFontSize = 14.5.sp,
            minFontSize = 10.5.sp,
            fontWeight = FontWeight.Bold,
            fontFamily = FontFamily.Monospace
        )
        AutoFitSingleLineText(
            text = sub,
            color = TextSecondary,
            maxFontSize = 10.5.sp,
            minFontSize = 8.5.sp,
            fontWeight = FontWeight.Normal
        )
    }
}

@Composable
private fun PeakLevelBar(
    peakDbfs: Double,
    active: Boolean,
    statusLine: String
) {
    val norm = if (!active || peakDbfs <= -72.0) {
        0f
    } else {
        ((peakDbfs + 72.0) / 72.0).toFloat().coerceIn(0.02f, 1f)
    }
    val dbLabel = if (!active || peakDbfs <= -115.0) "-∞ dBFS" else "${"%.1f".format(peakDbfs)} dBFS"

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(11.dp))
            .background(TileBg)
            .border(1.dp, TileBorder, RoundedCornerShape(11.dp))
            .padding(horizontal = 10.dp, vertical = 9.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = statusLine,
                color = TextSecondary,
                fontSize = 11.sp,
                lineHeight = 15.sp,
                style = TightTextStyle,
                modifier = Modifier.weight(1f)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = dbLabel,
                color = if (active && peakDbfs > -60.0) CyanPrimary else TextMuted,
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace,
                style = TightTextStyle
            )
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(6.dp)
                .clip(RoundedCornerShape(3.dp))
                .background(CardBorder)
        ) {
            if (norm > 0f) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(norm)
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(3.dp))
                        .background(
                            Brush.horizontalGradient(
                                listOf(CyanPrimary, EmeraldLive)
                            )
                        )
                )
            }
        }
    }
}

private fun formatKhz(rateHz: Int): String {
    if (rateHz <= 0) return "-- kHz"
    return if (rateHz % 1000 == 0) {
        "${rateHz / 1000}.0 kHz"
    } else {
        "${"%.1f".format(rateHz / 1000.0)} kHz"
    }
}

private fun compactUsbSpeed(rawSpeed: String): String {
    return when {
        rawSpeed.contains("High", ignoreCase = true) -> "HS 480M"
        rawSpeed.contains("Super", ignoreCase = true) -> "SS 5G"
        rawSpeed.contains("Full", ignoreCase = true) -> "FS 12M"
        else -> rawSpeed
    }
}

private fun compactEncodingTag(rawTag: String): String {
    val clean = rawTag.removePrefix("PCM_")
    return when {
        clean.contains("24BIT", ignoreCase = true) -> "S24"
        clean.contains("32BIT", ignoreCase = true) -> "S32"
        clean.contains("16BIT", ignoreCase = true) -> "S16"
        clean.contains("FLOAT", ignoreCase = true) -> "FLOAT"
        clean.isBlank() -> "PCM"
        else -> clean
    }
}

private fun compactDacTag(shortFormatTag: String): String {
    return when {
        shortFormatTag.startsWith("S24") -> "S24"
        shortFormatTag.startsWith("S32") -> "S32"
        shortFormatTag.startsWith("S16") -> "S16"
        else -> shortFormatTag
    }
}
