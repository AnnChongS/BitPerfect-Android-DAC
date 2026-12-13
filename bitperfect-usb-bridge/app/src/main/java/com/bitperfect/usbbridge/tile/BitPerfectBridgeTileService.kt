package com.bitperfect.usbbridge.tile

import android.app.PendingIntent
import android.content.Intent
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.bitperfect.usbbridge.BitPerfectApp
import com.bitperfect.usbbridge.MainActivity
import com.bitperfect.usbbridge.i18n.AppLanguageManager
import com.bitperfect.usbbridge.usb.DacConnectionState
import com.bitperfect.usbbridge.usb.UsbDacManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Android 14-17 Quick Settings Tile: One-tap start/stop BitPerfect USB Bridge.
 *  - Active  : Stops bridge & cleanly returns USB DAC to Android immediately in background.
 *  - Standby : Opens MainActivity with EXTRA_QS_AUTO_START_BRIDGE to trigger MediaProjection consent in 1 tap.
 */
class BitPerfectBridgeTileService : TileService() {

    private var listenScope: CoroutineScope? = null
    private var listenJob: Job? = null

    private fun manager(): UsbDacManager = (application as BitPerfectApp).usbDacManager

    override fun onStartListening() {
        super.onStartListening()
        val mgr = manager()
        mgr.refreshDevicesQuietly()
        updateTileFromCurrentState(mgr)

        listenJob?.cancel()
        listenScope?.cancel()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        listenScope = scope
        listenJob = scope.launch {
            combine(
                mgr.connectionState,
                mgr.bridgeState,
                mgr.bufferDurationMs,
                mgr.discoveredDevices
            ) { _, _, _, _ -> Unit }.collect {
                updateTileFromCurrentState(mgr)
            }
        }
    }

    override fun onStopListening() {
        listenJob?.cancel()
        listenJob = null
        listenScope?.cancel()
        listenScope = null
        super.onStopListening()
    }

    override fun onClick() {
        super.onClick()
        val mgr = manager()
        if (mgr.bridgeState.value.active) {
            mgr.stopAudioBridge()
            updateTileFromCurrentState(mgr)
            return
        }
        mgr.refreshDevicesQuietly()
        val hasAnyDac = mgr.connectionState.value is DacConnectionState.Connected ||
            mgr.connectionState.value is DacConnectionState.ArmedStandby ||
            mgr.discoveredDevices.value.isNotEmpty()
        if (!hasAnyDac) {
            updateTileFromCurrentState(mgr)
            return
        }
        val intent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            putExtra(MainActivity.EXTRA_QS_AUTO_START_BRIDGE, true)
        }
        val pi = PendingIntent.getActivity(
            this,
            REQUEST_CODE_OPEN_FOR_BRIDGE,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        runCatching { startActivityAndCollapse(pi) }
    }

    private fun updateTileFromCurrentState(mgr: UsbDacManager) {
        val tile = qsTile ?: return
        val isZh = AppLanguageManager.isChinese(this)
        val conn = mgr.connectionState.value
        val bridge = mgr.bridgeState.value
        val bufMs = mgr.bufferDurationMs.value
        val devices = mgr.discoveredDevices.value

        tile.label = if (isZh) "BitPerfect 直通" else "BitPerfect Bridge"

        when {
            bridge.active -> {
                tile.state = Tile.STATE_ACTIVE
                val hw = bridge.dacHardware
                val rateTag = hw?.let {
                    val r = it.dacSampleRate
                    if (r % 1000 == 0) "${r / 1000}k" else "${"%.1f".format(r / 1000.0)}k"
                }
                tile.subtitle = if (rateTag != null) {
                    "$rateTag · ${bufMs}ms"
                } else {
                    if (isZh) "运行中 · ${bufMs}ms" else "Active · ${bufMs}ms"
                }
            }
            conn is DacConnectionState.Connecting -> {
                tile.state = Tile.STATE_INACTIVE
                tile.subtitle = if (isZh) "接管中..." else "Claiming..."
            }
            conn is DacConnectionState.Connected || conn is DacConnectionState.ArmedStandby -> {
                tile.state = Tile.STATE_INACTIVE
                tile.subtitle = if (isZh) "待命 · 点击直通" else "Armed · Tap"
            }
            devices.isNotEmpty() -> {
                tile.state = Tile.STATE_INACTIVE
                tile.subtitle = if (isZh) "已接入 · 点击直通" else "DAC Ready · Tap"
            }
            else -> {
                tile.state = Tile.STATE_UNAVAILABLE
                tile.subtitle = if (isZh) "未连接 DAC" else "No USB DAC"
            }
        }
        tile.updateTile()
    }

    companion object {
        private const val REQUEST_CODE_OPEN_FOR_BRIDGE = 4201
    }
}
