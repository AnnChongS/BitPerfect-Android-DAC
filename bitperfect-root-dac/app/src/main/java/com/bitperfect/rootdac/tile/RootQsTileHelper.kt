package com.bitperfect.rootdac.tile

import android.content.ComponentName
import android.content.Context
import android.service.quicksettings.TileService

object RootQsTileHelper {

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
