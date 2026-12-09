package com.bitperfect.usbbridge.service

import android.accessibilityservice.AccessibilityService
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import com.bitperfect.usbbridge.BitPerfectApp
import com.bitperfect.usbbridge.ui.VolumeHudOverlay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Privacy-first minimal AccessibilityService (canRetrieveWindowContent=false, NO UI event scraping).
 * Intercepts ONLY physical VOLUME_UP / VOLUME_DOWN hardware keys while a HW-volume USB DAC is
 * actively claimed, keeping Android STREAM_MUSIC locked at 100% (0 dB lossless) and rendering a
 * sleek 1.5s Glacier Cyan DAC Volume HUD via TYPE_ACCESSIBILITY_OVERLAY (zero overlay permission).
 */
class VolumeKeyAccessibilityService : AccessibilityService() {

    companion object {
        private val _serviceConnected = MutableStateFlow(false)
        val serviceConnected: StateFlow<Boolean> = _serviceConnected.asStateFlow()

        @Volatile
        private var instance: VolumeKeyAccessibilityService? = null

        fun showOverlayHud(volumeDb: Double, minDb: Double, maxDb: Double, direction: Int) {
            instance?.hudOverlay?.show(volumeDb, minDb, maxDb, direction)
        }

        fun dismissOverlayHud() {
            instance?.hudOverlay?.dismiss()
        }
    }

    private var hudOverlay: VolumeHudOverlay? = null
    private var volUpSwallowed = false
    private var volDownSwallowed = false

    override fun onServiceConnected() {
        super.onServiceConnected()
        hudOverlay = VolumeHudOverlay(this)
        instance = this
        _serviceConnected.value = true
        (application as? BitPerfectApp)?.usbDacManager?.onAccessibilityVolumeServiceChanged(true)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Intentionally empty: zero UI scraping (accessibilityEventTypes="" & canRetrieveWindowContent=false)
    }

    override fun onInterrupt() {
        clearSwallowedState()
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        clearSwallowedState()
        hudOverlay?.dismiss()
        hudOverlay = null
        if (instance === this) {
            instance = null
        }
        _serviceConnected.value = false
        (application as? BitPerfectApp)?.usbDacManager?.onAccessibilityVolumeServiceChanged(false)
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        clearSwallowedState()
        hudOverlay?.dismiss()
        hudOverlay = null
        if (instance === this) {
            instance = null
        }
        _serviceConnected.value = false
        super.onDestroy()
    }

    override fun onKeyEvent(event: KeyEvent): Boolean {
        val code = event.keyCode
        if (code != KeyEvent.KEYCODE_VOLUME_UP && code != KeyEvent.KEYCODE_VOLUME_DOWN) {
            return false
        }

        val manager = (application as? BitPerfectApp)?.usbDacManager ?: return false
        val isUp = (code == KeyEvent.KEYCODE_VOLUME_UP)
        val dir = if (isUp) +1 else -1

        when (event.action) {
            KeyEvent.ACTION_DOWN -> {
                if (event.repeatCount == 0) {
                    if (!manager.shouldInterceptVolumeKeys()) {
                        if (isUp) volUpSwallowed = false else volDownSwallowed = false
                        return false
                    }
                    if (isUp) volUpSwallowed = true else volDownSwallowed = true
                    manager.onVolumeKeyPressed(dir)
                    return true
                } else {
                    // Consume Android key repeats while our uniform 380ms/95ms repeat coroutine runs
                    val swallowed = if (isUp) volUpSwallowed else volDownSwallowed
                    return swallowed
                }
            }
            KeyEvent.ACTION_UP -> {
                val swallowed = if (isUp) volUpSwallowed else volDownSwallowed
                if (swallowed) {
                    if (isUp) volUpSwallowed = false else volDownSwallowed = false
                    manager.onVolumeKeyReleased(dir)
                    return true
                }
                return false
            }
            else -> {
                return if (isUp) volUpSwallowed else volDownSwallowed
            }
        }
    }

    private fun clearSwallowedState() {
        val manager = (application as? BitPerfectApp)?.usbDacManager
        if (volUpSwallowed) {
            volUpSwallowed = false
            manager?.onVolumeKeyReleased(+1)
        }
        if (volDownSwallowed) {
            volDownSwallowed = false
            manager?.onVolumeKeyReleased(-1)
        }
    }
}
