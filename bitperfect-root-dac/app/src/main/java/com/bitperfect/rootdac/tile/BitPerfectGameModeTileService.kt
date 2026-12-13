package com.bitperfect.rootdac.tile

import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.bitperfect.rootdac.BitPerfectRootApp
import com.bitperfect.rootdac.i18n.AppLanguageManager
import com.bitperfect.rootdac.usb.RootCaptureEngineMode
import com.bitperfect.rootdac.usb.RootDacManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Android 14-17 Quick Settings Tile: One-tap 40 ms Rhythm-Game Low-Latency Mode toggle.
 *  - ON : Root Loopback + 40 ms constant low-latency PLL (zero speaker leak transition guard).
 *  - OFF: Restores Hi-Fi Music mode (LSPosed Direct 300 ms or previous Hi-Fi engine/buffer).
 */
class BitPerfectGameModeTileService : TileService() {

    private var listenScope: CoroutineScope? = null
    private var listenJob: Job? = null

    private fun manager(): RootDacManager = (application as BitPerfectRootApp).rootDacManager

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
                mgr.engineMode,
                mgr.bufferDurationMs,
                mgr.bridgeState
            ) { _, _, _ -> Unit }.collect {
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

    private fun updateTileFromCurrentState(mgr: RootDacManager) {
        val tile = qsTile ?: return
        val isZh = AppLanguageManager.isChinese(this)
        val gameActive = mgr.isRhythmGameModeActive()
        val engine = mgr.engineMode.value
        val bufMs = mgr.bufferDurationMs.value
        val bridgeActive = mgr.bridgeState.value.active

        tile.label = if (isZh) "音游 40ms 模式" else "40ms Game Mode"
        if (gameActive) {
            tile.state = Tile.STATE_ACTIVE
            tile.subtitle = if (bridgeActive) {
                if (isZh) "${bufMs}ms 环回 · 运行中" else "${bufMs}ms · Live"
            } else {
                if (isZh) "${bufMs}ms 环回 · 待机" else "${bufMs}ms · Armed"
            }
        } else {
            tile.state = Tile.STATE_INACTIVE
            tile.subtitle = when (engine) {
                RootCaptureEngineMode.LSPOSED_DIRECT ->
                    if (isZh) "Hi-Fi · LSPosed" else "Hi-Fi · LSPosed"
                RootCaptureEngineMode.ROOT_SUBMIX_LOOPBACK ->
                    "Hi-Fi · ${bufMs}ms"
            }
        }
        tile.updateTile()
    }
}
