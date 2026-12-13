package com.bitperfect.usbbridge.tile

import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.bitperfect.usbbridge.BitPerfectApp
import com.bitperfect.usbbridge.i18n.AppLanguageManager
import com.bitperfect.usbbridge.usb.UsbDacManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Android 14-17 Quick Settings Tile: One-tap 60 ms Rhythm-Game Low-Latency Mode toggle
 * for Zero-Root BitPerfect USB Bridge (toggles 60 ms low-latency <-> 250 ms Hi-Fi live).
 */
class BitPerfectGameModeTileService : TileService() {

    private var listenScope: CoroutineScope? = null
    private var listenJob: Job? = null

    private fun manager(): UsbDacManager = (application as BitPerfectApp).usbDacManager

    override fun onStartListening() {
        super.onStartListening()
        val mgr = manager()
        updateTileFromCurrentState(mgr)

        listenJob?.cancel()
        listenScope?.cancel()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        listenScope = scope
        listenJob = scope.launch {
            combine(
                mgr.bufferDurationMs,
                mgr.bridgeState
            ) { _, _ -> Unit }.collect {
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
        mgr.toggleRhythmGameMode()
        updateTileFromCurrentState(mgr)
    }

    private fun updateTileFromCurrentState(mgr: UsbDacManager) {
        val tile = qsTile ?: return
        val isZh = AppLanguageManager.isChinese(this)
        val gameActive = mgr.isRhythmGameModeActive()
        val bufMs = mgr.bufferDurationMs.value
        val bridgeActive = mgr.bridgeState.value.active

        tile.label = if (isZh) "音游 60ms 模式" else "60ms Game Mode"
        if (gameActive) {
            tile.state = Tile.STATE_ACTIVE
            tile.subtitle = if (bridgeActive) {
                if (isZh) "${bufMs}ms 低延迟 · 运行中" else "${bufMs}ms · Live"
            } else {
                if (isZh) "${bufMs}ms 低延迟 · 待机" else "${bufMs}ms · Armed"
            }
        } else {
            tile.state = Tile.STATE_INACTIVE
            tile.subtitle = "${bufMs}ms · Hi-Fi"
        }
        tile.updateTile()
    }
}
