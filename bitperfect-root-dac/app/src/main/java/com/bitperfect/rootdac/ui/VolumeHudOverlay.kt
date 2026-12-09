package com.bitperfect.rootdac.ui

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Ultra-lightweight 1.5s auto-fading Glacier Cyan floating DAC Volume HUD pill.
 * Uses TYPE_APPLICATION_OVERLAY when optional overlay permission is granted (zero touch/focus theft),
 * and skips rendering automatically when the screen is OFF (pocket blind operation).
 */
class VolumeHudOverlay(
    private val context: Context
) {
    companion object {
        private const val AUTO_HIDE_MS = 1500L
        private const val FADE_IN_MS = 140L
        private const val FADE_OUT_MS = 240L
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val windowManager = context.getSystemService(WindowManager::class.java)
    private val powerManager = context.getSystemService(PowerManager::class.java)

    private var rootView: View? = null
    private var directionView: TextView? = null
    private var dbTextView: TextView? = null
    private var trackBgView: FrameLayout? = null
    private var trackFillView: View? = null
    private var attached = false

    private val hideRunnable = Runnable {
        val v = rootView ?: return@Runnable
        if (!attached) return@Runnable
        v.animate().cancel()
        v.animate()
            .alpha(0f)
            .setDuration(FADE_OUT_MS)
            .withEndAction { detachImmediate() }
            .start()
    }

    fun show(volumeDb: Double, minDb: Double, maxDb: Double, direction: Int) {
        if (!Settings.canDrawOverlays(context)) return
        val isInteractive = runCatching { powerManager?.isInteractive != false }.getOrDefault(true)
        if (!isInteractive) return

        mainHandler.post {
            showOnMain(volumeDb, minDb, maxDb, direction)
        }
    }

    fun dismiss() {
        mainHandler.post {
            mainHandler.removeCallbacks(hideRunnable)
            detachImmediate()
        }
    }

    private fun showOnMain(volumeDb: Double, minDb: Double, maxDb: Double, direction: Int) {
        if (!Settings.canDrawOverlays(context)) {
            detachImmediate()
            return
        }
        val container = rootView ?: buildPillView().also { rootView = it }

        val formattedDb = "%+.1f".format(volumeDb).replace("+0.0", "0.0").replace("-0.0", "0.0")
        directionView?.text = when {
            direction > 0 -> "▲"
            direction < 0 -> "▼"
            else -> "●"
        }
        dbTextView?.text = "DAC  $formattedDb dB"

        val span = (maxDb - minDb).coerceAtLeast(1.0)
        val frac = ((volumeDb - minDb) / span).coerceIn(0.0, 1.0).toFloat()
        val trackW = dp(188)
        val fillLp = trackFillView?.layoutParams
        if (fillLp != null) {
            fillLp.width = (trackW * frac).toInt().coerceAtLeast(if (frac > 0.01f) dp(4) else 0)
            trackFillView?.layoutParams = fillLp
        }

        if (!attached) {
            val lp = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                y = dp(56)
            }
            try {
                container.alpha = 0f
                windowManager.addView(container, lp)
                attached = true
            } catch (_: Throwable) {
                attached = false
                return
            }
        }

        container.animate().cancel()
        container.animate()
            .alpha(1f)
            .setDuration(FADE_IN_MS)
            .start()

        mainHandler.removeCallbacks(hideRunnable)
        mainHandler.postDelayed(hideRunnable, AUTO_HIDE_MS)
    }

    private fun detachImmediate() {
        val v = rootView ?: return
        if (!attached) return
        runCatching { windowManager.removeViewImmediate(v) }
        attached = false
    }

    private fun buildPillView(): View {
        val bg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(20).toFloat()
            setColor(Color.argb(236, 10, 17, 30))
            setStroke(dp(1), Color.argb(200, 34, 211, 238))
        }

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = bg
            setPadding(dp(16), dp(10), dp(16), dp(11))
            elevation = dp(10).toFloat()
        }

        val headerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val dirTv = TextView(context).apply {
            setTextColor(Color.rgb(34, 211, 238))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.MONOSPACE
            setPadding(0, 0, dp(6), 0)
        }
        directionView = dirTv

        val valTv = TextView(context).apply {
            setTextColor(Color.rgb(241, 245, 249))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        }
        dbTextView = valTv

        headerRow.addView(dirTv)
        headerRow.addView(valTv)
        root.addView(headerRow)

        val trackBgDrawable = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(3).toFloat()
            setColor(Color.argb(180, 30, 48, 72))
        }
        val trackFillDrawable = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(3).toFloat()
            setColor(Color.rgb(34, 211, 238))
        }

        val trackBg = FrameLayout(context).apply {
            background = trackBgDrawable
        }
        val fill = View(context).apply {
            background = trackFillDrawable
        }
        trackBg.addView(fill, FrameLayout.LayoutParams(dp(94), dp(5)))
        trackBgView = trackBg
        trackFillView = fill

        val trackLp = LinearLayout.LayoutParams(dp(188), dp(5)).apply {
            topMargin = dp(7)
        }
        root.addView(trackBg, trackLp)
        return root
    }

    private fun dp(value: Int): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            context.resources.displayMetrics
        ).toInt()
    }
}
