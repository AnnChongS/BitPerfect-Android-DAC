package com.bitperfect.usbbridge.tile

import android.content.ComponentName
import android.content.Context
import android.service.quicksettings.TileService

object BridgeQsTileHelper {

    fun requestUpdates(context: Context) {
        val appCtx = context.applicationContext
        runCatching {
            TileService.requestListeningState(
                appCtx,
                ComponentName(appCtx, BitPerfectBridgeTileService::class.java)
            )
        }
        runCatching {
            TileService.requestListeningState(
                appCtx,
                ComponentName(appCtx, BitPerfectGameModeTileService::class.java)
            )
        }
    }
}
