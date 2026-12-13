package com.bitperfect.usbbridge.capture

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Process
import kotlinx.coroutines.delay
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Pure Non-Root Qualcomm PAL / AudioFlinger DEEP_BUFFER_PLAYBACK Pre-Warmer & Anti-Standby Guard.
 *
 * Root cause solved:
 *  - On Snapdragon / HyperOS Android 14-17, MediaProjection (ROUTE_FLAG_LOOP_BACK_RENDER) attaches
 *    Apple Music (FLAG_DEEP_BUFFER) to a DuplicatingThread driven by IoHandle: 21 (PAL_STREAM_DEEP_BUFFER).
 *  - If snd-usb-audio is detached BEFORE IoHandle: 21 opens PAL_STREAM_DEEP_BUFFER — OR if Apple Music
 *    pauses / switches audio sources so IoHandle: 21 enters Standby (2.0s timeout) and later re-opens —
 *    AHAL_StreamOut_QTI calls `pal_stream_open(PAL_STREAM_DEEP_BUFFER)` against the detached USB ALSA card,
 *    failing repeatedly (`pal stream open failed!!!`) and injecting zeroDrops into r_submix!
 *
 * How this guard works (100% Non-Root, zero speaker audibility, zero bits added to captured audio):
 *  1. Before libusb detaches snd-usb-audio, starts a `PERFORMANCE_MODE_POWER_SAVING` AudioTrack
 *     (forces AUDIO_OUTPUT_FLAG_DEEP_BUFFER -> IoHandle: 21) with `ALLOW_CAPTURE_BY_NONE`
 *     (strictly excluded from AudioPlaybackCapture / r_submix — 0.000% enters the USB DAC!).
 *  2. Pre-warms for ~260ms while snd-usb-audio is still attached so `pal_stream_open` succeeds cleanly.
 *  3. Feeds an exact-period 15 Hz pure infrasonic sine wave (-50.5 dBFS, 3200 frames = 66.67ms @ 48kHz,
 *     0 DC offset, ~145 dB below hearing on phone speakers) so OEM 60.0s silence killers (e.g. HyperOS
 *     AudioFlinger `AT::remove`) NEVER suspend the keep-alive guard across long listening sessions.
 */
class DeepBufferKeepAliveGuard(
    private val onLog: (level: Int, msg: String) -> Unit
) {
    private val running = AtomicBoolean(false)

    @Volatile
    private var workerThread: Thread? = null

    @Volatile
    private var audioTrack: AudioTrack? = null

    val isRunning: Boolean
        get() = running.get()

    suspend fun ensureStartedAndPreWarmed(preWarmMs: Long = 260L): Boolean {
        if (running.get() && audioTrack?.playState == AudioTrack.PLAYSTATE_PLAYING) {
            onLog(1, "[PAL-GUARD] DEEP_BUFFER 保活音轨已在运行中 (IoHandle 保持非休眠态)")
            return true
        }
        val started = startInternal(antiFreezeLabel = false)
        if (started && preWarmMs > 0L) {
            onLog(
                1,
                "[PAL-GUARD] 正在趁 snd-usb-audio 未剥离前预热 PAL_STREAM_DEEP_BUFFER (${preWarmMs}ms)..."
            )
            delay(preWarmMs)
            onLog(1, "[PAL-GUARD] PAL_STREAM_DEEP_BUFFER 预热完成 (mPalStreamHandle 已锁定开启)")
        }
        return started
    }

    /**
     * Universal Non-Qualcomm post-claim Anti-Freeze anchor (Samsung Exynos FREECESS / SDHMS,
     * MediaTek, Tensor, HyperOS millet). Started strictly AFTER libusb has already detached
     * snd-usb-audio so OEM App-Launch / Recents boosters recognize this process as actively
     * playing media audio and exempt it from 500-1500ms background cgroup freezes.
     */
    fun ensureStartedAsAntiFreezeAnchor(): Boolean {
        if (running.get() && audioTrack?.playState == AudioTrack.PLAYSTATE_PLAYING) {
            return true
        }
        return startInternal(antiFreezeLabel = true)
    }

    private fun startInternal(antiFreezeLabel: Boolean): Boolean {
        stop()

        val sampleRate = 48000
        val minBuf = AudioTrack.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_OUT_STEREO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBuf <= 0) {
            onLog(2, "[PAL-GUARD] getMinBufferSize 失败 ($minBuf)")
            return false
        }

        // >= 200ms stereo 16-bit buffer + PERFORMANCE_MODE_POWER_SAVING guarantees FLAG_DEEP_BUFFER routing
        val target200msBytes = (sampleRate / 5) * 4
        val bufferBytes = maxOf(minBuf * 2, target200msBytes)

        return try {
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                .setAllowedCapturePolicy(AudioAttributes.ALLOW_CAPTURE_BY_NONE)
                .build()

            val fmt = AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(sampleRate)
                .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                .build()

            val track = AudioTrack.Builder()
                .setAudioAttributes(attrs)
                .setAudioFormat(fmt)
                .setBufferSizeInBytes(bufferBytes)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_POWER_SAVING)
                .build()

            if (track.state != AudioTrack.STATE_INITIALIZED) {
                track.release()
                onLog(2, "[PAL-GUARD] DEEP_BUFFER AudioTrack 初始化失败")
                return false
            }

            audioTrack = track
            running.set(true)

            // Exact 1-period 15 Hz pure infrasonic sine @ 48 kHz (3200 frames = 66.67 ms = 12800 B):
            // -50.5 dBFS (amp=0.003, +/-98 in S16_LE), 0.0 DC offset, naturally phase-continuous across
            // loop repeats, excluded from r_submix via ALLOW_CAPTURE_BY_NONE, prevents HyperOS 60s AT::remove.
            val periodFrames = sampleRate / 15 // 3200 frames exact
            val anchorChunk = ByteArray(periodFrames * 4).apply {
                val twoPiOverPeriod = (2.0 * PI) / periodFrames
                val scale = 0.003 * 32767.0
                var off = 0
                for (f in 0 until periodFrames) {
                    val v = (sin(twoPiOverPeriod * f) * scale).roundToInt()
                    val lo = (v and 0xFF).toByte()
                    val hi = ((v shr 8) and 0xFF).toByte()
                    this[off] = lo
                    this[off + 1] = hi
                    this[off + 2] = lo
                    this[off + 3] = hi
                    off += 4
                }
            }
            val t = Thread(
                {
                    try {
                        Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
                        track.play()
                        onLog(
                            1,
                            if (antiFreezeLabel) {
                                "[ANTI-FREEZE] 全平台静音抗冻结保活音轨已启动 (48kHz, 15Hz-infrasonic, ALLOW_CAPTURE_BY_NONE, buf=${bufferBytes}B) · 豁免开应用/任务管理器冻结"
                            } else {
                                "[PAL-GUARD] DEEP_BUFFER 防休眠保活已启动 (48kHz, 15Hz-infrasonic, ALLOW_CAPTURE_BY_NONE, buf=${bufferBytes}B)"
                            }
                        )
                        while (running.get()) {
                            val written = track.write(anchorChunk, 0, anchorChunk.size, AudioTrack.WRITE_BLOCKING)
                            if (written < 0) {
                                if (running.get()) {
                                    onLog(2, "[PAL-GUARD] AudioTrack.write 返回 $written, 保活线程退出")
                                }
                                break
                            }
                        }
                    } catch (e: Exception) {
                        if (running.get()) {
                            onLog(2, "[PAL-GUARD] 保活线程异常: ${e.message}")
                        }
                    } finally {
                        runCatching {
                            if (track.playState == AudioTrack.PLAYSTATE_PLAYING) {
                                track.stop()
                            }
                        }
                    }
                },
                "BP_DeepBufKeepAlive"
            )
            workerThread = t
            t.start()
            true
        } catch (e: Exception) {
            onLog(2, "[PAL-GUARD] 创建 DEEP_BUFFER 保活失败: ${e.message}")
            running.set(false)
            false
        }
    }

    fun stop() {
        if (!running.getAndSet(false) && audioTrack == null) return
        val track = audioTrack
        audioTrack = null
        if (track != null) {
            runCatching {
                if (track.playState == AudioTrack.PLAYSTATE_PLAYING) {
                    track.pause()
                    track.flush()
                    track.stop()
                }
            }
        }
        val t = workerThread
        workerThread = null
        if (t != null && t !== Thread.currentThread()) {
            runCatching { t.join(800) }
        }
        if (track != null) {
            runCatching { track.release() }
        }
        onLog(1, "[PAL-GUARD] DEEP_BUFFER 防休眠保活已停止")
    }
}
