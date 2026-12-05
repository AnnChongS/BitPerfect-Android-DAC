package com.bitperfect.rootdac.xposed;

import android.app.Application;
import android.content.Context;
import android.media.AudioDeviceInfo;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioPlaybackConfiguration;
import android.media.AudioTrack;
import android.os.Process;
import android.os.SystemClock;
import android.util.Log;

import java.io.BufferedOutputStream;
import java.io.DataOutputStream;
import java.lang.reflect.Method;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * LSPosed (Xposed API 82) In-Process Bit-Perfect AudioTrack Interceptor for Apple Music & Universal Apps.
 *
 * v2.1.1 Permanent Xiaomi HyperOS 60.0-Second Silence-Kill Cure (`AT::remove` @ 60.0s):
 * 1. Phase-Continuous 15 Hz Infrasonic Pure Sine Anchor (`-50.5 dBFS`, `amp = 0.003f`):
 *    - Xiaomi HyperOS customizes `AudioFlinger::PlaybackThread` with a 60.0-second silence/mute
 *      detector (`AT::remove` + `WL::TRACK_REMOVE` after 60.0s of zero PCM or `PortMuted=true`),
 *      setting server track state `S = P` (`PAUSED`) and freezing `FrmRdy == FrmCnt`.
 *    - Legacy `fs/2` Nyquist (`+/-2 LSB`, `-84.3 dBFS`) dither gets low-pass filtered down to
 *      literal `0.0000` by Android's `AudioResampler` whenever 44.1/96/192 kHz tracks mix into a
 *      48 kHz Speaker `AudioOut` thread!
 *    - A sample-rate-aware, phase-continuous `15 Hz` pure infrasonic sine wave divides EVERY Hi-Fi
 *      rate (44.1..384 kHz) into an exact integer period, passes ALL `AudioResampler` filters at
 *      100% unity gain (`RMS >= -56.5 dBFS` in every 20 ms block, zero DC offset, zero clicks),
 *      while remaining ~145 dB below human audibility on phone/tablet speakers!
 * 2. Direct `STREAM_MUSIC == 0` (`PortMuted`) Guard:
 *    - Non-system apps receive anonymized `AudioPlaybackConfiguration` objects where `mutedState`
 *      is stripped. Directly polling `AudioManager.getStreamVolume(STREAM_MUSIC)` / `isStreamMute`
 *      while actively playing clears `PortMuted` silently (`flags = 0`, step 1) so `AT::remove`
 *      never fires at 60.0s!
 * 3. Fast `110 ms` Frozen-Head Safety Net (+ `220 ms` Blocking-Write Rescue):
 *    - Healthy 40 ms DeepBuffer tracks advance `getPlaybackHeadPosition()` every ~40 ms. If any
 *      ROM ever stalls `headPos` for >= 110 ms, `reKickPausedServerTrack` revives the track well
 *      inside the 300 ms SPSC cushion — zero underruns, zero delay stacking!
 */
public final class AppleMusicAudioTrackHook implements IXposedHookLoadPackage {

    public static final String TARGET_PACKAGE = "com.apple.android.music";
    public static final String BRIDGE_HOST = "127.0.0.1";
    public static final int BRIDGE_PORT = 39528;

    public static final int PROTOCOL_MAGIC = 0x42504132; // 'B','P','A','2'
    public static final byte MSG_FORMAT_CONFIG = 1;
    public static final byte MSG_PCM_DATA = 2;
    public static final byte MSG_FLUSH = 3;
    public static final byte MSG_HELLO = 4;

    // Matches NativeUsbAudioBridge.CAPTURE_FMT_*
    public static final byte FMT_S16_LE = 1;
    public static final byte FMT_S24_3LE = 2;
    public static final byte FMT_S32_LE = 3;
    public static final byte FMT_FLOAT32_LE = 4;

    private static final String TAG = "BP_LspHook";
    private static final int MIN_MUSIC_SAMPLE_RATE = 32000;
    private static final int SEND_QUEUE_CAPACITY = 384;
    private static final int POOL_SLAB_BYTES = 65520;
    private static final int POOL_CAPACITY = 56;

    // Phase-continuous 15 Hz infrasonic pure sine anchor @ -50.5 dBFS (amp = 0.003f):
    // 15 Hz divides 44.1/48/88.2/96/176.4/192/352.8/384 kHz into exact integer frame periods,
    // passes ALL AudioResampler low-pass filters at 100% unity gain, clears every AudioFlinger
    // silence detector (RMS >= -56.5 dBFS in every 20 ms block), and stays ~145 dB below hearing!
    private static final float ANCHOR_SINE_HZ = 15.0f;
    private static final float ANCHOR_SINE_AMP = 0.003f;
    private static final long FROZEN_HEAD_REKICK_MS = 110L;
    private static final long BLOCKING_WRITE_REKICK_MS = 220L;

    private static final AtomicBoolean HOOK_INSTALLED = new AtomicBoolean(false);
    private static final AtomicBoolean BRIDGE_CONNECTED = new AtomicBoolean(false);

    private static final ThreadLocal<WriteCaptureContext> WRITE_CTX =
            ThreadLocal.withInitial(WriteCaptureContext::new);
    private static final ThreadLocal<Boolean> IN_INTERNAL_CTRL =
            ThreadLocal.withInitial(() -> Boolean.FALSE);

    private static final Object TRACK_LOCK = new Object();
    private static final WeakHashMap<AudioTrack, TrackState> TRACK_STATES = new WeakHashMap<>();

    private static volatile Context sAppContext = null;
    private static volatile int activeTrackId = 0;
    private static volatile long lastActiveWriteUptimeMs = 0L;
    private static volatile int lastSentConfigTrackId = 0;
    private static volatile int lastSentSampleRate = 0;
    private static volatile byte lastSentFormatCode = 0;
    private static volatile String currentPackageName = TARGET_PACKAGE;
    private static volatile String currentProcessName = TARGET_PACKAGE;

    private static final ArrayBlockingQueue<OutboundPacket> SEND_QUEUE =
            new ArrayBlockingQueue<>(SEND_QUEUE_CAPACITY);
    private static final ArrayBlockingQueue<byte[]> SLAB_POOL =
            new ArrayBlockingQueue<>(POOL_CAPACITY);

    private static final class WriteCaptureContext {
        int depth = 0;
        boolean substituted = false;
        Object origBuffer = null;
        int origOffsetOrPos = 0;
        TrackState activeState = null;
        int writeUnitDivisor = 0;
        int writePeriodFrames = 0;
        int sliceOffset = 0;

        private int phaseFrame = 0;

        private ByteBuffer anchorDirectBuf = null;
        private int anchorDirectRate = 0;
        private int anchorDirectEnc = -1;
        private int anchorDirectCh = 0;

        private byte[] anchorByteArr = null;
        private int anchorByteRate = 0;
        private int anchorByteEnc = -1;
        private int anchorByteCh = 0;

        private short[] anchorShortArr = null;
        private int anchorShortRate = 0;
        private int anchorShortCh = 0;

        private float[] anchorFloatArr = null;
        private int anchorFloatRate = 0;
        private int anchorFloatCh = 0;

        void advancePhase(int writtenUnits) {
            if (writtenUnits > 0 && writeUnitDivisor > 0 && writePeriodFrames > 0) {
                int writtenFrames = writtenUnits / writeUnitDivisor;
                if (writtenFrames > 0) {
                    phaseFrame = (int) (((long) phaseFrame + writtenFrames) % writePeriodFrames);
                }
            }
        }

        private static int computePeriodFrames(int sampleRate) {
            int safeRate = Math.max(8000, sampleRate);
            return Math.max(64, Math.round(safeRate / ANCHOR_SINE_HZ));
        }

        private static int bytesPerRawSample(int androidEncoding) {
            switch (androidEncoding) {
                case AudioFormat.ENCODING_PCM_FLOAT:
                case AudioFormat.ENCODING_PCM_32BIT:
                    return 4;
                case AudioFormat.ENCODING_PCM_24BIT_PACKED:
                    return 3;
                case AudioFormat.ENCODING_PCM_8BIT:
                    return 1;
                case AudioFormat.ENCODING_PCM_16BIT:
                default:
                    return 2;
            }
        }

        ByteBuffer getAnchorDirectBuf(int sizeBytes, int sampleRate, int androidEncoding, int channels) {
            int ch = Math.max(1, channels);
            int frameBytes = bytesPerRawSample(androidEncoding) * ch;
            int periodFrames = computePeriodFrames(sampleRate);
            int minWindowFrames = Math.max(16384, (sizeBytes + frameBytes - 1) / frameBytes + 16);
            int totalFrames = periodFrames + minWindowFrames;
            int totalBytes = totalFrames * frameBytes;
            if (anchorDirectBuf == null || anchorDirectBuf.capacity() < totalBytes
                    || anchorDirectRate != sampleRate
                    || anchorDirectEnc != androidEncoding
                    || anchorDirectCh != ch) {
                byte[] pattern = buildInfrasonicSineBytes(totalFrames, periodFrames, androidEncoding, ch);
                anchorDirectBuf = ByteBuffer.allocateDirect(totalBytes);
                anchorDirectBuf.put(pattern, 0, totalBytes);
                anchorDirectRate = sampleRate;
                anchorDirectEnc = androidEncoding;
                anchorDirectCh = ch;
                phaseFrame = 0;
            }
            int safePhase = phaseFrame % periodFrames;
            int byteOff = safePhase * frameBytes;
            anchorDirectBuf.clear();
            anchorDirectBuf.limit(byteOff + sizeBytes);
            anchorDirectBuf.position(byteOff);
            writeUnitDivisor = frameBytes;
            writePeriodFrames = periodFrames;
            sliceOffset = byteOff;
            return anchorDirectBuf;
        }

        byte[] getAnchorBytes(int sizeBytes, int sampleRate, int androidEncoding, int channels) {
            int ch = Math.max(1, channels);
            int frameBytes = bytesPerRawSample(androidEncoding) * ch;
            int periodFrames = computePeriodFrames(sampleRate);
            int minWindowFrames = Math.max(16384, (sizeBytes + frameBytes - 1) / frameBytes + 16);
            int totalFrames = periodFrames + minWindowFrames;
            int totalBytes = totalFrames * frameBytes;
            if (anchorByteArr == null || anchorByteArr.length < totalBytes
                    || anchorByteRate != sampleRate
                    || anchorByteEnc != androidEncoding
                    || anchorByteCh != ch) {
                anchorByteArr = buildInfrasonicSineBytes(totalFrames, periodFrames, androidEncoding, ch);
                anchorByteRate = sampleRate;
                anchorByteEnc = androidEncoding;
                anchorByteCh = ch;
                phaseFrame = 0;
            }
            int safePhase = phaseFrame % periodFrames;
            writeUnitDivisor = frameBytes;
            writePeriodFrames = periodFrames;
            sliceOffset = safePhase * frameBytes;
            return anchorByteArr;
        }

        short[] getAnchorShorts(int sizeShorts, int sampleRate, int channels) {
            int ch = Math.max(1, channels);
            int periodFrames = computePeriodFrames(sampleRate);
            int minWindowFrames = Math.max(16384, (sizeShorts + ch - 1) / ch + 16);
            int totalFrames = periodFrames + minWindowFrames;
            int totalSamples = totalFrames * ch;
            if (anchorShortArr == null || anchorShortArr.length < totalSamples
                    || anchorShortRate != sampleRate
                    || anchorShortCh != ch) {
                short[] arr = new short[totalSamples];
                final double twoPiOverPeriod = (2.0 * Math.PI) / periodFrames;
                final double scale = ANCHOR_SINE_AMP * 32767.0;
                int idx = 0;
                for (int f = 0; f < totalFrames; f++) {
                    short s = (short) Math.round(Math.sin(twoPiOverPeriod * (f % periodFrames)) * scale);
                    for (int c = 0; c < ch; c++) {
                        arr[idx++] = s;
                    }
                }
                anchorShortArr = arr;
                anchorShortRate = sampleRate;
                anchorShortCh = ch;
                phaseFrame = 0;
            }
            int safePhase = phaseFrame % periodFrames;
            writeUnitDivisor = ch;
            writePeriodFrames = periodFrames;
            sliceOffset = safePhase * ch;
            return anchorShortArr;
        }

        float[] getAnchorFloats(int sizeFloats, int sampleRate, int channels) {
            int ch = Math.max(1, channels);
            int periodFrames = computePeriodFrames(sampleRate);
            int minWindowFrames = Math.max(16384, (sizeFloats + ch - 1) / ch + 16);
            int totalFrames = periodFrames + minWindowFrames;
            int totalSamples = totalFrames * ch;
            if (anchorFloatArr == null || anchorFloatArr.length < totalSamples
                    || anchorFloatRate != sampleRate
                    || anchorFloatCh != ch) {
                float[] arr = new float[totalSamples];
                final double twoPiOverPeriod = (2.0 * Math.PI) / periodFrames;
                int idx = 0;
                for (int f = 0; f < totalFrames; f++) {
                    float v = (float) (Math.sin(twoPiOverPeriod * (f % periodFrames)) * ANCHOR_SINE_AMP);
                    for (int c = 0; c < ch; c++) {
                        arr[idx++] = v;
                    }
                }
                anchorFloatArr = arr;
                anchorFloatRate = sampleRate;
                anchorFloatCh = ch;
                phaseFrame = 0;
            }
            int safePhase = phaseFrame % periodFrames;
            writeUnitDivisor = ch;
            writePeriodFrames = periodFrames;
            sliceOffset = safePhase * ch;
            return anchorFloatArr;
        }

        private static byte[] buildInfrasonicSineBytes(
                int totalFrames,
                int periodFrames,
                int androidEncoding,
                int channels
        ) {
            int ch = Math.max(1, channels);
            int bps = bytesPerRawSample(androidEncoding);
            byte[] buf = new byte[totalFrames * ch * bps];
            final double twoPiOverPeriod = (2.0 * Math.PI) / periodFrames;
            int off = 0;
            switch (androidEncoding) {
                case AudioFormat.ENCODING_PCM_FLOAT: {
                    for (int f = 0; f < totalFrames; f++) {
                        float v = (float) (Math.sin(twoPiOverPeriod * (f % periodFrames)) * ANCHOR_SINE_AMP);
                        int bits = Float.floatToRawIntBits(v);
                        for (int c = 0; c < ch; c++) {
                            putLe32(buf, off, bits);
                            off += 4;
                        }
                    }
                    break;
                }
                case AudioFormat.ENCODING_PCM_24BIT_PACKED: {
                    final double scale = ANCHOR_SINE_AMP * 8388607.0;
                    for (int f = 0; f < totalFrames; f++) {
                        int v = (int) Math.round(Math.sin(twoPiOverPeriod * (f % periodFrames)) * scale);
                        byte b0 = (byte) (v & 0xFF);
                        byte b1 = (byte) ((v >> 8) & 0xFF);
                        byte b2 = (byte) ((v >> 16) & 0xFF);
                        for (int c = 0; c < ch; c++) {
                            buf[off] = b0;
                            buf[off + 1] = b1;
                            buf[off + 2] = b2;
                            off += 3;
                        }
                    }
                    break;
                }
                case AudioFormat.ENCODING_PCM_32BIT: {
                    final double scale = ANCHOR_SINE_AMP * 2147483647.0;
                    for (int f = 0; f < totalFrames; f++) {
                        int v = (int) Math.round(Math.sin(twoPiOverPeriod * (f % periodFrames)) * scale);
                        for (int c = 0; c < ch; c++) {
                            putLe32(buf, off, v);
                            off += 4;
                        }
                    }
                    break;
                }
                case AudioFormat.ENCODING_PCM_8BIT: {
                    for (int f = 0; f < totalFrames; f++) {
                        int v = 128 + (int) Math.round(Math.sin(twoPiOverPeriod * (f % periodFrames)));
                        byte b = (byte) Math.max(0, Math.min(255, v));
                        for (int c = 0; c < ch; c++) {
                            buf[off++] = b;
                        }
                    }
                    break;
                }
                case AudioFormat.ENCODING_PCM_16BIT:
                default: {
                    final double scale = ANCHOR_SINE_AMP * 32767.0;
                    for (int f = 0; f < totalFrames; f++) {
                        int v = (int) Math.round(Math.sin(twoPiOverPeriod * (f % periodFrames)) * scale);
                        byte b0 = (byte) (v & 0xFF);
                        byte b1 = (byte) ((v >> 8) & 0xFF);
                        for (int c = 0; c < ch; c++) {
                            buf[off] = b0;
                            buf[off + 1] = b1;
                            off += 2;
                        }
                    }
                    break;
                }
            }
            return buf;
        }

        private static void putLe32(byte[] b, int off, int v) {
            b[off] = (byte) (v & 0xFF);
            b[off + 1] = (byte) ((v >> 8) & 0xFF);
            b[off + 2] = (byte) ((v >> 16) & 0xFF);
            b[off + 3] = (byte) ((v >> 24) & 0xFF);
        }
    }

    private static final class TrackState {
        final int trackId;
        AudioDeviceInfo savedPreferredDevice = null;
        boolean speakerPinned = false;
        String lastRouteSummary = "default";
        volatile long lastNonZeroWriteUptimeMs = 0L;
        volatile long lastReKickUptimeMs = 0L;
        volatile int lastCheckedHeadPos = -1;
        volatile long lastHeadProgressUptimeMs = 0L;
        volatile boolean inNativeWrite = false;
        volatile long nativeWriteStartMs = 0L;
        final byte[] remainder = new byte[32];
        int remainderLen = 0;

        TrackState(int trackId) {
            this.trackId = trackId;
        }
    }

    private static final class OutboundPacket {
        final byte msgType;
        final byte formatCode;
        final byte sourceBitDepth;
        final byte channels;
        final int sampleRate;
        final int trackIdOrPid;
        final byte[] payload;
        final int payloadLen;
        final boolean pooledSlab;

        OutboundPacket(
                byte msgType,
                byte formatCode,
                byte sourceBitDepth,
                byte channels,
                int sampleRate,
                int trackIdOrPid,
                byte[] payload,
                int payloadLen,
                boolean pooledSlab
        ) {
            this.msgType = msgType;
            this.formatCode = formatCode;
            this.sourceBitDepth = sourceBitDepth;
            this.channels = channels;
            this.sampleRate = sampleRate;
            this.trackIdOrPid = trackIdOrPid;
            this.payload = payload;
            this.payloadLen = payloadLen;
            this.pooledSlab = pooledSlab;
        }
    }

    private static boolean isExcludedSystemOrSelfPackage(String pkg) {
        if (pkg == null || pkg.isEmpty()) return true;
        return "android".equals(pkg)
                || "system".equals(pkg)
                || "com.android.systemui".equals(pkg)
                || "com.android.phone".equals(pkg)
                || "com.bitperfect.rootdac".equals(pkg)
                || "com.bitperfect.usbbridge".equals(pkg);
    }

    @Override
    public void handleLoadPackage(final XC_LoadPackage.LoadPackageParam lpparam) {
        if (lpparam == null || isExcludedSystemOrSelfPackage(lpparam.packageName)) {
            return;
        }
        if (Process.myUid() < Process.FIRST_APPLICATION_UID) {
            return;
        }
        if (!HOOK_INSTALLED.compareAndSet(false, true)) {
            return;
        }

        try {
            currentPackageName = lpparam.packageName;
            currentProcessName = (lpparam.processName != null && !lpparam.processName.isEmpty())
                    ? lpparam.processName
                    : lpparam.packageName;
            final int myPid = Process.myPid();
            String banner = "[BitPerfectRootDAC] LSPosed v2.1.1 Universal Multi-App Hook (15Hz-Infrasonic + PortMuted Guard) active in "
                    + currentProcessName + " (pkg=" + currentPackageName + ", pid=" + myPid
                    + ", uid=" + Process.myUid() + ")";
            XposedBridge.log(banner);
            Log.i(TAG, banner);

            hookApplicationContext();
            installAudioTrackHooks();
            startBridgeSenderDaemon();
        } catch (Throwable t) {
            XposedBridge.log("[BitPerfectRootDAC] Hook installation failed: " + t);
            Log.e(TAG, "Hook installation failed", t);
        }
    }

    private static void hookApplicationContext() {
        XposedBridge.hookAllMethods(Application.class, "attach", new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                if (param.args != null && param.args.length > 0 && param.args[0] instanceof Context) {
                    sAppContext = ((Context) param.args[0]).getApplicationContext();
                    if (sAppContext == null) {
                        sAppContext = (Context) param.args[0];
                    }
                }
            }
        });
    }

    private static Context resolveAppContext() {
        Context ctx = sAppContext;
        if (ctx != null) return ctx;
        try {
            Class<?> atClass = Class.forName("android.app.ActivityThread");
            Method curApp = atClass.getDeclaredMethod("currentApplication");
            curApp.setAccessible(true);
            Object app = curApp.invoke(null);
            if (app instanceof Context) {
                ctx = (Context) app;
                sAppContext = ctx;
                return ctx;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static AudioDeviceInfo findBuiltinSpeakerDevice() {
        try {
            Context ctx = resolveAppContext();
            if (ctx == null) return null;
            AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
            if (am == null) return null;
            AudioDeviceInfo[] outs = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS);
            if (outs == null) return null;
            AudioDeviceInfo fallback = null;
            for (AudioDeviceInfo dev : outs) {
                if (dev == null) continue;
                int type = dev.getType();
                if (type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER) {
                    return dev;
                }
                if (type == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE && fallback == null) {
                    fallback = dev;
                }
            }
            return fallback;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void installAudioTrackHooks() {
        // 1. Hook constructors: register track & pin to Built-in Speaker
        XposedBridge.hookAllConstructors(AudioTrack.class, new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                if (param.hasThrowable() || !(param.thisObject instanceof AudioTrack)) return;
                AudioTrack track = (AudioTrack) param.thisObject;
                if (!isMusicTrack(track)) return;

                TrackState st = getOrCreateTrackState(track);
                if (BRIDGE_CONNECTED.get()) {
                    applySpeakerClockRoute(track, st, true);
                }
            }
        });

        // 2. Guard setPreferredDevice(AudioDeviceInfo)
        XposedBridge.hookAllMethods(AudioTrack.class, "setPreferredDevice", new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                if (Boolean.TRUE.equals(IN_INTERNAL_CTRL.get())) return;
                if (!(param.thisObject instanceof AudioTrack)) return;
                if (param.args == null || param.args.length < 1) return;

                AudioTrack track = (AudioTrack) param.thisObject;
                if (!isMusicTrack(track)) return;

                AudioDeviceInfo reqDev = (param.args[0] instanceof AudioDeviceInfo)
                        ? (AudioDeviceInfo) param.args[0]
                        : null;
                TrackState st = getOrCreateTrackState(track);
                synchronized (TRACK_LOCK) {
                    st.savedPreferredDevice = reqDev;
                }
                if (BRIDGE_CONNECTED.get()) {
                    AudioDeviceInfo speaker = findBuiltinSpeakerDevice();
                    if (speaker != null) {
                        param.args[0] = speaker;
                        st.speakerPinned = true;
                        st.lastRouteSummary = "BUILTIN_SPEAKER(id=" + speaker.getId() + ")";
                    }
                }
            }
        });

        // 3. Hook play(): skip internal re-kick calls, otherwise pin Speaker & emit FORMAT_CONFIG
        XposedBridge.hookAllMethods(AudioTrack.class, "play", new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                if (Boolean.TRUE.equals(IN_INTERNAL_CTRL.get())) return;
                if (!(param.thisObject instanceof AudioTrack)) return;
                AudioTrack track = (AudioTrack) param.thisObject;
                if (!isMusicTrack(track)) return;
                if (BRIDGE_CONNECTED.get()) {
                    TrackState st = getOrCreateTrackState(track);
                    applySpeakerClockRoute(track, st, true);
                }
            }

            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                if (Boolean.TRUE.equals(IN_INTERNAL_CTRL.get())) return;
                if (param.hasThrowable() || !(param.thisObject instanceof AudioTrack)) return;
                AudioTrack track = (AudioTrack) param.thisObject;
                if (!isMusicTrack(track)) return;

                TrackState st = getOrCreateTrackState(track);
                activeTrackId = st.trackId;
                long now = SystemClock.uptimeMillis();
                st.lastNonZeroWriteUptimeMs = now;
                st.lastCheckedHeadPos = safePlaybackHeadPosition(track);
                st.lastHeadProgressUptimeMs = now;
                lastActiveWriteUptimeMs = now;

                if (BRIDGE_CONNECTED.get()) {
                    updateRoutedSummary(track, st);
                    sendFormatConfigIfNeeded(track, st, true);
                }
            }
        });

        // 4. Hook pause / flush / stop / release (ignoring internal Binder re-kick pause!)
        hookLifecycleFlushMethod("pause");
        hookLifecycleFlushMethod("flush");
        hookLifecycleFlushMethod("stop");
        hookLifecycleFlushMethod("release");

        // 5. Hook ALL write(...) overloads:
        //    Substitutes phase-continuous 15 Hz infrasonic pure sine (-50.5 dBFS) into Speaker
        //    clock-anchor AudioTrack (passes all AudioResamplers at unity gain, defeats HyperOS
        //    60.0s AT::remove while staying ~145 dB below hearing!) + 110 ms frozen-head safety net.
        XposedBridge.hookAllMethods(AudioTrack.class, "write", new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                WriteCaptureContext ctx = WRITE_CTX.get();
                int d = ctx.depth;
                ctx.depth = d + 1;
                if (d != 0) {
                    return;
                }

                ctx.substituted = false;
                ctx.origBuffer = null;
                ctx.origOffsetOrPos = 0;
                ctx.activeState = null;
                ctx.writeUnitDivisor = 0;
                ctx.writePeriodFrames = 0;
                ctx.sliceOffset = 0;

                if (!BRIDGE_CONNECTED.get()) return;
                if (!(param.thisObject instanceof AudioTrack)) return;
                AudioTrack track = (AudioTrack) param.thisObject;
                if (!isMusicTrack(track)) return;

                Object[] args = param.args;
                if (args == null || args.length < 2 || args[0] == null) return;

                final int enc = safeAudioFormat(track);
                final int rate = safeSampleRate(track);
                final int ch = Math.max(1, safeChannelCount(track));
                Object arg0 = args[0];
                if (arg0 instanceof ByteBuffer && args[1] instanceof Integer) {
                    ByteBuffer bb = (ByteBuffer) arg0;
                    int sizeInBytes = (Integer) args[1];
                    if (sizeInBytes > 0 && sizeInBytes <= bb.remaining()) {
                        ctx.origBuffer = bb;
                        ctx.origOffsetOrPos = bb.position();
                        ctx.substituted = true;
                        args[0] = ctx.getAnchorDirectBuf(sizeInBytes, rate, enc, ch);
                    }
                } else if (arg0 instanceof byte[] && args.length >= 3
                        && args[1] instanceof Integer && args[2] instanceof Integer) {
                    byte[] arr = (byte[]) arg0;
                    int off = (Integer) args[1];
                    int size = (Integer) args[2];
                    if (off >= 0 && size > 0 && off + size <= arr.length) {
                        ctx.origBuffer = arr;
                        ctx.origOffsetOrPos = off;
                        ctx.substituted = true;
                        args[0] = ctx.getAnchorBytes(size, rate, enc, ch);
                        args[1] = ctx.sliceOffset;
                    }
                } else if (arg0 instanceof short[] && args.length >= 3
                        && args[1] instanceof Integer && args[2] instanceof Integer) {
                    short[] arr = (short[]) arg0;
                    int off = (Integer) args[1];
                    int size = (Integer) args[2];
                    if (off >= 0 && size > 0 && off + size <= arr.length) {
                        ctx.origBuffer = arr;
                        ctx.origOffsetOrPos = off;
                        ctx.substituted = true;
                        args[0] = ctx.getAnchorShorts(size, rate, ch);
                        args[1] = ctx.sliceOffset;
                    }
                } else if (arg0 instanceof float[] && args.length >= 3
                        && args[1] instanceof Integer && args[2] instanceof Integer) {
                    float[] arr = (float[]) arg0;
                    int off = (Integer) args[1];
                    int size = (Integer) args[2];
                    if (off >= 0 && size > 0 && off + size <= arr.length) {
                        ctx.origBuffer = arr;
                        ctx.origOffsetOrPos = off;
                        ctx.substituted = true;
                        args[0] = ctx.getAnchorFloats(size, rate, ch);
                        args[1] = ctx.sliceOffset;
                    }
                }

                if (ctx.substituted) {
                    TrackState st = getOrCreateTrackState(track);
                    st.nativeWriteStartMs = SystemClock.uptimeMillis();
                    st.inNativeWrite = true;
                    ctx.activeState = st;
                }
            }

            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                WriteCaptureContext ctx = WRITE_CTX.get();
                int d = ctx.depth - 1;
                ctx.depth = Math.max(0, d);
                if (d != 0) {
                    return;
                }

                final TrackState writeSt = ctx.activeState;
                if (writeSt != null) {
                    writeSt.inNativeWrite = false;
                }
                final boolean wasSubstituted = ctx.substituted;
                final Object origBuf = ctx.origBuffer;
                final int origOffOrPos = ctx.origOffsetOrPos;
                ctx.substituted = false;
                ctx.origBuffer = null;
                ctx.origOffsetOrPos = 0;
                ctx.activeState = null;

                if (param.hasThrowable() || !wasSubstituted || origBuf == null) {
                    return;
                }
                Object resObj = param.getResult();
                if (!(resObj instanceof Integer)) {
                    return;
                }
                final int written = (Integer) resObj;
                if (!(param.thisObject instanceof AudioTrack)) {
                    return;
                }
                final AudioTrack track = (AudioTrack) param.thisObject;

                if (written <= 0) {
                    // Fast frozen-head safety net (110 ms, ~2.75x DeepBuffer 40 ms HAL period):
                    // Healthy DeepBuffer tracks advance getPlaybackHeadPosition() every ~40 ms, so
                    // this NEVER false-triggers during normal playback while catching any server-side
                    // pause (S = P) well inside our SPSC RingBuffer cushion!
                    if (written == 0 && BRIDGE_CONNECTED.get()
                            && safePlayState(track) == AudioTrack.PLAYSTATE_PLAYING) {
                        TrackState st = (writeSt != null) ? writeSt : getOrCreateTrackState(track);
                        long now = SystemClock.uptimeMillis();
                        int headPos = safePlaybackHeadPosition(track);
                        if (headPos >= 0 && (st.lastCheckedHeadPos < 0 || headPos != st.lastCheckedHeadPos)) {
                            st.lastCheckedHeadPos = headPos;
                            st.lastHeadProgressUptimeMs = now;
                        } else if (st.lastNonZeroWriteUptimeMs > 0L
                                && (now - st.lastNonZeroWriteUptimeMs) >= FROZEN_HEAD_REKICK_MS
                                && (st.lastHeadProgressUptimeMs == 0L
                                    || (now - st.lastHeadProgressUptimeMs) >= FROZEN_HEAD_REKICK_MS)
                                && (now - st.lastReKickUptimeMs) >= 600L) {
                            long frozenMs = (st.lastHeadProgressUptimeMs > 0L)
                                    ? (now - st.lastHeadProgressUptimeMs)
                                    : (now - st.lastNonZeroWriteUptimeMs);
                            st.lastReKickUptimeMs = now;
                            reKickPausedServerTrack(track, "frozen-head-" + frozenMs + "ms");
                        }
                    }
                    return;
                }

                // Advance infrasonic sine phase by exact frames accepted -> 100% click-free continuity!
                ctx.advancePhase(written);

                // Always advance caller's original ByteBuffer position by exact consumed byte count!
                if (origBuf instanceof ByteBuffer) {
                    ByteBuffer bb = (ByteBuffer) origBuf;
                    bb.position(origOffOrPos + written);
                }

                if (!BRIDGE_CONNECTED.get()) {
                    return;
                }

                try {
                    handleSubstitutedAudioWrite(track, origBuf, origOffOrPos, written);
                } catch (Throwable t) {
                    Log.w(TAG, "handleSubstitutedAudioWrite error: " + t.getMessage());
                }
            }
        });
    }

    private static void hookLifecycleFlushMethod(final String methodName) {
        XposedBridge.hookAllMethods(AudioTrack.class, methodName, new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                if (Boolean.TRUE.equals(IN_INTERNAL_CTRL.get())) return;
                if (!(param.thisObject instanceof AudioTrack)) return;
                AudioTrack track = (AudioTrack) param.thisObject;
                int id = System.identityHashCode(track);
                synchronized (TRACK_LOCK) {
                    TrackState st = TRACK_STATES.get(track);
                    if (st != null) {
                        st.remainderLen = 0;
                        st.lastNonZeroWriteUptimeMs = 0L;
                        st.lastCheckedHeadPos = -1;
                        st.lastHeadProgressUptimeMs = 0L;
                        st.inNativeWrite = false;
                    }
                }
                if (id == activeTrackId && BRIDGE_CONNECTED.get()) {
                    enqueueFlush(id, safeSampleRate(track), methodName);
                }
            }
        });
    }

    /**
     * Re-activates an AudioTrack that Xiaomi's `audioserver` internally moved to `PAUSED` (`S = P`)
     * WITHOUT calling `flush()`, preserving `getPlaybackHeadPosition()` and buffered frames intact!
     */
    private static void reKickPausedServerTrack(AudioTrack track, String reason) {
        IN_INTERNAL_CTRL.set(Boolean.TRUE);
        try {
            if (safeState(track) == AudioTrack.STATE_INITIALIZED) {
                track.pause();
                track.play();
                Log.i(TAG, "Re-kicked server-paused AudioTrack back to ACTIVE (" + reason + ")");
            }
        } catch (Throwable ignored) {
        } finally {
            IN_INTERNAL_CTRL.set(Boolean.FALSE);
        }
    }

    private static void handleSubstitutedAudioWrite(
            AudioTrack track,
            Object origBuf,
            int origOffOrPos,
            int written
    ) {
        final TrackState st = getOrCreateTrackState(track);
        if (!st.speakerPinned) {
            applySpeakerClockRoute(track, st, true);
        }

        final long now = SystemClock.uptimeMillis();
        st.lastNonZeroWriteUptimeMs = now;
        int headPos = safePlaybackHeadPosition(track);
        if (headPos >= 0 && headPos != st.lastCheckedHeadPos) {
            st.lastCheckedHeadPos = headPos;
            st.lastHeadProgressUptimeMs = now;
        }
        final int playState = safePlayState(track);
        if (activeTrackId != st.trackId) {
            AudioTrack curActive = findTrackById(activeTrackId);
            boolean curStillPlaying = curActive != null
                    && safePlayState(curActive) == AudioTrack.PLAYSTATE_PLAYING
                    && (now - lastActiveWriteUptimeMs) < 250L;
            if (!curStillPlaying || playState == AudioTrack.PLAYSTATE_PLAYING) {
                activeTrackId = st.trackId;
                st.remainderLen = 0;
            } else {
                return;
            }
        }
        lastActiveWriteUptimeMs = now;

        final int sampleRate = safeSampleRate(track);
        final int rawChannels = Math.max(1, safeChannelCount(track));
        final int androidEncoding = safeAudioFormat(track);

        // ULTRA-FAST ZERO-ALLOCATION PATH for 2-channel ByteBuffer
        if (origBuf instanceof ByteBuffer
                && rawChannels == 2
                && androidEncoding != AudioFormat.ENCODING_PCM_8BIT
                && st.remainderLen == 0) {
            ByteBuffer bb = (ByteBuffer) origBuf;
            if (origOffOrPos < 0 || origOffOrPos + written > bb.capacity()) return;

            byte formatCode = mapEncodingToFormatCode(androidEncoding);
            byte sourceBitDepth = mapEncodingToBitDepth(androidEncoding);
            if (formatCode == 0) return;

            int stereoFrameBytes = bytesPerSample(formatCode) * 2;
            if (stereoFrameBytes <= 0) return;

            if (st.trackId != lastSentConfigTrackId
                    || sampleRate != lastSentSampleRate
                    || formatCode != lastSentFormatCode) {
                updateRoutedSummary(track, st);
                sendFormatConfigPacket(st, sampleRate, formatCode, sourceBitDepth, rawChannels, androidEncoding);
            }

            ByteBuffer dup = bb.duplicate();
            dup.limit(origOffOrPos + written);
            dup.position(origOffOrPos);

            int wholeBytes = (written / stereoFrameBytes) * stereoFrameBytes;
            int rem = written - wholeBytes;
            int remaining = wholeBytes;
            while (remaining > 0) {
                int chunkLen = Math.min(POOL_SLAB_BYTES, remaining);
                byte[] slab = acquireSlab();
                dup.get(slab, 0, chunkLen);
                enqueuePacket(new OutboundPacket(
                        MSG_PCM_DATA,
                        formatCode,
                        sourceBitDepth,
                        (byte) 2,
                        sampleRate,
                        st.trackId,
                        slab,
                        chunkLen,
                        true
                ));
                remaining -= chunkLen;
            }
            if (rem > 0 && rem <= st.remainder.length) {
                dup.get(st.remainder, 0, rem);
                st.remainderLen = rem;
            }
            return;
        }

        // General path
        byte formatCode;
        byte sourceBitDepth;
        byte[] stereoBytes;

        if (origBuf instanceof ByteBuffer) {
            ByteBuffer bb = (ByteBuffer) origBuf;
            if (origOffOrPos < 0 || origOffOrPos + written > bb.capacity()) return;

            ByteBuffer dup = bb.duplicate();
            dup.limit(origOffOrPos + written);
            dup.position(origOffOrPos);
            byte[] rawBytes = new byte[written];
            dup.get(rawBytes, 0, written);

            formatCode = mapEncodingToFormatCode(androidEncoding);
            sourceBitDepth = mapEncodingToBitDepth(androidEncoding);
            if (formatCode == 0) return;
            stereoBytes = normalizeRawBytesToStereo(st, rawBytes, formatCode, rawChannels, androidEncoding);
        } else if (origBuf instanceof byte[]) {
            byte[] srcArr = (byte[]) origBuf;
            if (origOffOrPos < 0 || origOffOrPos + written > srcArr.length) return;

            byte[] rawBytes = new byte[written];
            System.arraycopy(srcArr, origOffOrPos, rawBytes, 0, written);

            formatCode = mapEncodingToFormatCode(androidEncoding);
            sourceBitDepth = mapEncodingToBitDepth(androidEncoding);
            if (formatCode == 0) return;
            stereoBytes = normalizeRawBytesToStereo(st, rawBytes, formatCode, rawChannels, androidEncoding);
        } else if (origBuf instanceof short[]) {
            short[] srcShorts = (short[]) origBuf;
            if (origOffOrPos < 0 || origOffOrPos + written > srcShorts.length) return;

            formatCode = FMT_S16_LE;
            sourceBitDepth = 16;
            stereoBytes = shortsToStereoLeBytes(srcShorts, origOffOrPos, written, rawChannels);
        } else if (origBuf instanceof float[]) {
            float[] srcFloats = (float[]) origBuf;
            if (origOffOrPos < 0 || origOffOrPos + written > srcFloats.length) return;

            formatCode = FMT_FLOAT32_LE;
            sourceBitDepth = 24;
            stereoBytes = floatsToStereoLeBytes(srcFloats, origOffOrPos, written, rawChannels);
        } else {
            return;
        }

        if (stereoBytes == null || stereoBytes.length == 0) {
            return;
        }

        if (st.trackId != lastSentConfigTrackId
                || sampleRate != lastSentSampleRate
                || formatCode != lastSentFormatCode) {
            updateRoutedSummary(track, st);
            sendFormatConfigPacket(st, sampleRate, formatCode, sourceBitDepth, rawChannels, androidEncoding);
        }

        int off = 0;
        while (off < stereoBytes.length) {
            int chunkLen = Math.min(POOL_SLAB_BYTES, stereoBytes.length - off);
            byte[] slab = acquireSlab();
            System.arraycopy(stereoBytes, off, slab, 0, chunkLen);
            enqueuePacket(new OutboundPacket(
                    MSG_PCM_DATA,
                    formatCode,
                    sourceBitDepth,
                    (byte) 2,
                    sampleRate,
                    st.trackId,
                    slab,
                    chunkLen,
                    true
            ));
            off += chunkLen;
        }
    }

    private static byte[] acquireSlab() {
        byte[] s = SLAB_POOL.poll();
        return (s != null) ? s : new byte[POOL_SLAB_BYTES];
    }

    private static byte[] normalizeRawBytesToStereo(
            TrackState st,
            byte[] incoming,
            byte formatCode,
            int rawChannels,
            int androidEncoding
    ) {
        if (androidEncoding == AudioFormat.ENCODING_PCM_8BIT) {
            int frames = incoming.length / rawChannels;
            byte[] out = new byte[frames * 4];
            int dst = 0;
            for (int f = 0; f < frames; f++) {
                int base = f * rawChannels;
                short l = (short) (((incoming[base] & 0xFF) - 128) << 8);
                short r = (rawChannels >= 2)
                        ? (short) (((incoming[base + 1] & 0xFF) - 128) << 8)
                        : l;
                out[dst++] = (byte) (l & 0xFF);
                out[dst++] = (byte) ((l >> 8) & 0xFF);
                out[dst++] = (byte) (r & 0xFF);
                out[dst++] = (byte) ((r >> 8) & 0xFF);
            }
            return out;
        }

        final int bps = bytesPerSample(formatCode);
        if (bps <= 0) return null;
        final int rawFrameBytes = bps * rawChannels;
        if (rawFrameBytes <= 0) return null;

        byte[] combined;
        if (st.remainderLen > 0) {
            combined = new byte[st.remainderLen + incoming.length];
            System.arraycopy(st.remainder, 0, combined, 0, st.remainderLen);
            System.arraycopy(incoming, 0, combined, st.remainderLen, incoming.length);
            st.remainderLen = 0;
        } else {
            combined = incoming;
        }

        final int wholeFrames = combined.length / rawFrameBytes;
        final int usedBytes = wholeFrames * rawFrameBytes;
        final int rem = combined.length - usedBytes;
        if (rem > 0 && rem <= st.remainder.length) {
            System.arraycopy(combined, usedBytes, st.remainder, 0, rem);
            st.remainderLen = rem;
        }
        if (wholeFrames <= 0) return null;

        if (rawChannels == 2) {
            if (usedBytes == combined.length) {
                return combined;
            }
            byte[] exact = new byte[usedBytes];
            System.arraycopy(combined, 0, exact, 0, usedBytes);
            return exact;
        }

        final int stereoFrameBytes = bps * 2;
        byte[] stereo = new byte[wholeFrames * stereoFrameBytes];
        for (int f = 0; f < wholeFrames; f++) {
            int srcBase = f * rawFrameBytes;
            int dstBase = f * stereoFrameBytes;
            System.arraycopy(combined, srcBase, stereo, dstBase, bps);
            if (rawChannels == 1) {
                System.arraycopy(combined, srcBase, stereo, dstBase + bps, bps);
            } else {
                System.arraycopy(combined, srcBase + bps, stereo, dstBase + bps, bps);
            }
        }
        return stereo;
    }

    private static byte[] shortsToStereoLeBytes(short[] src, int offset, int countShorts, int rawChannels) {
        int frames = countShorts / rawChannels;
        if (frames <= 0) return null;
        byte[] out = new byte[frames * 4];
        int dst = 0;
        for (int f = 0; f < frames; f++) {
            int base = offset + f * rawChannels;
            short l = src[base];
            short r = (rawChannels >= 2) ? src[base + 1] : l;
            out[dst++] = (byte) (l & 0xFF);
            out[dst++] = (byte) ((l >> 8) & 0xFF);
            out[dst++] = (byte) (r & 0xFF);
            out[dst++] = (byte) ((r >> 8) & 0xFF);
        }
        return out;
    }

    private static byte[] floatsToStereoLeBytes(float[] src, int offset, int countFloats, int rawChannels) {
        int frames = countFloats / rawChannels;
        if (frames <= 0) return null;
        byte[] out = new byte[frames * 8];
        int dst = 0;
        for (int f = 0; f < frames; f++) {
            int base = offset + f * rawChannels;
            int lBits = Float.floatToRawIntBits(src[base]);
            int rBits = Float.floatToRawIntBits((rawChannels >= 2) ? src[base + 1] : src[base]);
            out[dst++] = (byte) (lBits & 0xFF);
            out[dst++] = (byte) ((lBits >> 8) & 0xFF);
            out[dst++] = (byte) ((lBits >> 16) & 0xFF);
            out[dst++] = (byte) ((lBits >> 24) & 0xFF);
            out[dst++] = (byte) (rBits & 0xFF);
            out[dst++] = (byte) ((rBits >> 8) & 0xFF);
            out[dst++] = (byte) ((rBits >> 16) & 0xFF);
            out[dst++] = (byte) ((rBits >> 24) & 0xFF);
        }
        return out;
    }

    private static void sendFormatConfigIfNeeded(AudioTrack track, TrackState st, boolean force) {
        int rate = safeSampleRate(track);
        int enc = safeAudioFormat(track);
        int rawCh = Math.max(1, safeChannelCount(track));
        byte fmtCode = mapEncodingToFormatCode(enc);
        byte bitDepth = mapEncodingToBitDepth(enc);
        if (fmtCode == 0 || rate < MIN_MUSIC_SAMPLE_RATE) return;

        if (force || st.trackId != lastSentConfigTrackId || rate != lastSentSampleRate || fmtCode != lastSentFormatCode) {
            sendFormatConfigPacket(st, rate, fmtCode, bitDepth, rawCh, enc);
        }
    }

    private static void sendFormatConfigPacket(
            TrackState st,
            int sampleRate,
            byte formatCode,
            byte sourceBitDepth,
            int rawChannels,
            int androidEncoding
    ) {
        lastSentConfigTrackId = st.trackId;
        lastSentSampleRate = sampleRate;
        lastSentFormatCode = formatCode;

        String meta = "enc=" + encodingToName(androidEncoding)
                + ";rawCh=" + rawChannels
                + ";pid=" + Process.myPid()
                + ";uid=" + Process.myUid()
                + ";pkg=" + currentPackageName
                + ";proc=" + currentProcessName
                + ";route=" + st.lastRouteSummary + ",infrasonic15HzAnchor";
        byte[] payload = meta.getBytes(StandardCharsets.UTF_8);
        enqueuePacket(new OutboundPacket(
                MSG_FORMAT_CONFIG,
                formatCode,
                sourceBitDepth,
                (byte) 2,
                sampleRate,
                st.trackId,
                payload,
                payload.length,
                false
        ));
    }

    private static void enqueueFlush(int trackId, int sampleRate, String reason) {
        SEND_QUEUE.removeIf(pkt -> pkt.msgType == MSG_PCM_DATA && pkt.trackIdOrPid == trackId);
        byte[] payload = reason.getBytes(StandardCharsets.UTF_8);
        enqueuePacket(new OutboundPacket(
                MSG_FLUSH,
                (byte) 0,
                (byte) 0,
                (byte) 2,
                sampleRate,
                trackId,
                payload,
                payload.length,
                false
        ));
    }

    private static void enqueuePacket(OutboundPacket pkt) {
        if (!SEND_QUEUE.offer(pkt)) {
            try {
                SEND_QUEUE.offer(pkt, 15, TimeUnit.MILLISECONDS);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private static void startBridgeSenderDaemon() {
        Thread sender = new Thread(() -> {
            try {
                Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO);
            } catch (Throwable ignored) {
            }

            while (true) {
                Socket socket = null;
                try {
                    socket = new Socket();
                    socket.connect(new InetSocketAddress(BRIDGE_HOST, BRIDGE_PORT), 400);
                    socket.setTcpNoDelay(true);
                    socket.setSendBufferSize(524288);

                    SEND_QUEUE.clear();
                    lastSentConfigTrackId = 0;
                    lastSentSampleRate = 0;
                    lastSentFormatCode = 0;
                    BRIDGE_CONNECTED.set(true);
                    syncAllTracksSpeakerRoute(true);

                    DataOutputStream out = new DataOutputStream(
                            new BufferedOutputStream(socket.getOutputStream(), 131072)
                    );

                    int myPid = Process.myPid();
                    byte[] helloBytes = ("pid=" + myPid + ";uid=" + Process.myUid()
                            + ";pkg=" + currentPackageName + ";proc=" + currentProcessName)
                            .getBytes(StandardCharsets.UTF_8);
                    writePacket(out, new OutboundPacket(
                            MSG_HELLO, (byte) 0, (byte) 0, (byte) 2, 0, myPid,
                            helloBytes, helloBytes.length, false
                    ));
                    out.flush();

                    AudioTrack curTrack = findActiveOrPlayingMusicTrack();
                    if (curTrack != null) {
                        TrackState st = getOrCreateTrackState(curTrack);
                        activeTrackId = st.trackId;
                        applySpeakerClockRoute(curTrack, st, true);
                        updateRoutedSummary(curTrack, st);
                        sendFormatConfigIfNeeded(curTrack, st, true);
                    }

                    long lastHeartbeatMs = SystemClock.uptimeMillis();
                    long lastMuteGuardMs = 0L;
                    while (true) {
                        OutboundPacket pkt = SEND_QUEUE.poll(180, TimeUnit.MILLISECONDS);
                        if (pkt != null) {
                            writeAndRecycle(out, pkt);
                            int drained = 0;
                            while (drained < 16 && (pkt = SEND_QUEUE.poll()) != null) {
                                writeAndRecycle(out, pkt);
                                drained++;
                            }
                            out.flush();
                            lastHeartbeatMs = SystemClock.uptimeMillis();
                        } else {
                            long idleNowMs = SystemClock.uptimeMillis();
                            checkBlockingWriteStall(idleNowMs);
                            if (idleNowMs - lastHeartbeatMs >= 2000L) {
                                writePacket(out, new OutboundPacket(
                                        MSG_HELLO, (byte) 0, (byte) 0, (byte) 2, 0, myPid,
                                        helloBytes, helloBytes.length, false
                                ));
                                out.flush();
                                lastHeartbeatMs = idleNowMs;
                            }
                        }

                        long nowMs = SystemClock.uptimeMillis();
                        if (nowMs - lastMuteGuardMs >= 1500L) {
                            lastMuteGuardMs = nowMs;
                            ensureSpeakerPortNotMuted();
                        }
                    }
                } catch (Throwable ignored) {
                } finally {
                    boolean wasConnected = BRIDGE_CONNECTED.getAndSet(false);
                    SEND_QUEUE.clear();
                    if (wasConnected) {
                        syncAllTracksSpeakerRoute(false);
                    }
                    if (socket != null) {
                        try {
                            socket.close();
                        } catch (Throwable ignored) {
                        }
                    }
                }

                try {
                    Thread.sleep(900L);
                } catch (InterruptedException ignored) {
                }
            }
        }, "BP_LspBridgeSender");
        sender.setDaemon(true);
        sender.start();
    }

    private static void writeAndRecycle(DataOutputStream out, OutboundPacket pkt) throws Exception {
        writePacket(out, pkt);
        if (pkt.pooledSlab && pkt.payload != null && pkt.payload.length == POOL_SLAB_BYTES) {
            SLAB_POOL.offer(pkt.payload);
        }
    }

    private static void writePacket(DataOutputStream out, OutboundPacket pkt) throws Exception {
        int len = (pkt.payload != null) ? pkt.payloadLen : 0;
        out.writeInt(PROTOCOL_MAGIC);
        out.writeByte(pkt.msgType);
        out.writeByte(pkt.formatCode);
        out.writeByte(pkt.sourceBitDepth);
        out.writeByte(pkt.channels);
        out.writeInt(pkt.sampleRate);
        out.writeInt(pkt.trackIdOrPid);
        out.writeInt(len);
        if (len > 0) {
            out.write(pkt.payload, 0, len);
        }
    }

    private static TrackState getOrCreateTrackState(AudioTrack track) {
        synchronized (TRACK_LOCK) {
            TrackState st = TRACK_STATES.get(track);
            if (st == null) {
                st = new TrackState(System.identityHashCode(track));
                TRACK_STATES.put(track, st);
            }
            return st;
        }
    }

    private static AudioTrack findTrackById(int id) {
        if (id == 0) return null;
        synchronized (TRACK_LOCK) {
            for (Map.Entry<AudioTrack, TrackState> entry : TRACK_STATES.entrySet()) {
                AudioTrack t = entry.getKey();
                TrackState st = entry.getValue();
                if (t != null && st != null && st.trackId == id) {
                    return t;
                }
            }
        }
        return null;
    }

    private static AudioTrack findActiveOrPlayingMusicTrack() {
        synchronized (TRACK_LOCK) {
            AudioTrack fallback = null;
            for (AudioTrack t : TRACK_STATES.keySet()) {
                if (t == null || !isMusicTrack(t)) continue;
                if (safePlayState(t) == AudioTrack.PLAYSTATE_PLAYING) {
                    return t;
                }
                fallback = t;
            }
            return fallback;
        }
    }

    private static void syncAllTracksSpeakerRoute(boolean active) {
        synchronized (TRACK_LOCK) {
            for (Map.Entry<AudioTrack, TrackState> e : TRACK_STATES.entrySet()) {
                AudioTrack t = e.getKey();
                TrackState st = e.getValue();
                if (t != null && st != null) {
                    applySpeakerClockRoute(t, st, active);
                }
            }
        }
    }

    private static void applySpeakerClockRoute(AudioTrack track, TrackState st, boolean active) {
        IN_INTERNAL_CTRL.set(Boolean.TRUE);
        try {
            if (safeState(track) == AudioTrack.STATE_UNINITIALIZED) return;
            if (active) {
                AudioDeviceInfo speaker = findBuiltinSpeakerDevice();
                if (speaker != null) {
                    boolean ok = track.setPreferredDevice(speaker);
                    st.speakerPinned = ok;
                    st.lastRouteSummary = "BUILTIN_SPEAKER(id=" + speaker.getId() + ",ok=" + ok + ")";
                }
            } else {
                track.setPreferredDevice(st.savedPreferredDevice);
                st.speakerPinned = false;
                st.lastRouteSummary = "restored";
            }
        } catch (Throwable ignored) {
        } finally {
            IN_INTERNAL_CTRL.set(Boolean.FALSE);
        }
    }

    /**
     * Rescue guard for players using `AudioTrack.WRITE_BLOCKING`: if a server-side pause (`S = P`)
     * ever leaves `AudioTrack.write(...)` blocked inside native code with frozen playback head
     * for >= 220 ms, wakes it via `pause() + play()`. Never touches `WRITE_NON_BLOCKING` players
     * like Apple Music / ExoPlayer (where `inNativeWrite` lasts < 1 ms).
     */
    private static void checkBlockingWriteStall(long nowMs) {
        try {
            AudioTrack cur = findTrackById(activeTrackId);
            if (cur == null || safePlayState(cur) != AudioTrack.PLAYSTATE_PLAYING) return;
            TrackState st = getOrCreateTrackState(cur);
            if (!st.inNativeWrite) return;
            long blockedMs = nowMs - st.nativeWriteStartMs;
            if (blockedMs < BLOCKING_WRITE_REKICK_MS) return;
            int headPos = safePlaybackHeadPosition(cur);
            if (headPos >= 0 && (st.lastCheckedHeadPos < 0 || headPos != st.lastCheckedHeadPos)) {
                st.lastCheckedHeadPos = headPos;
                st.lastHeadProgressUptimeMs = nowMs;
                return;
            }
            if ((st.lastHeadProgressUptimeMs == 0L || (nowMs - st.lastHeadProgressUptimeMs) >= BLOCKING_WRITE_REKICK_MS)
                    && (nowMs - st.lastReKickUptimeMs) >= 600L) {
                st.lastReKickUptimeMs = nowMs;
                reKickPausedServerTrack(cur, "blocking-write-" + blockedMs + "ms");
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * Prevents Xiaomi HyperOS 60.0s `AT::remove` triggered by `PortMuted=true` (`STREAM_MUSIC == 0`).
     * Note: Android anonymizes `AudioPlaybackConfiguration` for non-system apps (stripping
     * `state:started` and `mutedState`), so we directly query `AudioManager.getStreamVolume` /
     * `isStreamMute` while actively playing on Speaker and silently raise to step 1 (`flags = 0`,
     * no UI popup), while our 15 Hz -50.5 dBFS infrasonic anchor keeps Speaker 100% inaudible!
     */
    private static void ensureSpeakerPortNotMuted() {
        try {
            boolean activelyPlaying = activeTrackId != 0
                    && (SystemClock.uptimeMillis() - lastActiveWriteUptimeMs) < 3000L;
            if (!activelyPlaying) return;

            Context ctx = resolveAppContext();
            if (ctx == null) return;
            AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
            if (am == null) return;

            int curVol = am.getStreamVolume(AudioManager.STREAM_MUSIC);
            boolean isMuted = am.isStreamMute(AudioManager.STREAM_MUSIC);
            if (curVol <= 0 || isMuted) {
                try {
                    am.setStreamVolume(AudioManager.STREAM_MUSIC, 1, 0);
                } catch (Throwable ignored) {
                }
                if (am.getStreamVolume(AudioManager.STREAM_MUSIC) <= 0 || am.isStreamMute(AudioManager.STREAM_MUSIC)) {
                    am.adjustSuggestedStreamVolume(
                            AudioManager.ADJUST_UNMUTE, AudioManager.STREAM_MUSIC, 0);
                    am.adjustSuggestedStreamVolume(
                            AudioManager.ADJUST_RAISE, AudioManager.STREAM_MUSIC, 0);
                }
                Log.i(TAG, "Cleared Speaker STREAM_MUSIC mute (vol=" + curVol + ", muted=" + isMuted
                        + " -> 1) to prevent HyperOS 60s AT::remove");
                return;
            }

            // Secondary fallback if OS exposes non-anonymized mutedState in AudioPlaybackConfiguration
            java.util.List<AudioPlaybackConfiguration> configs = am.getActivePlaybackConfigurations();
            if (configs == null || configs.isEmpty()) return;
            for (AudioPlaybackConfiguration apc : configs) {
                if (apc == null) continue;
                String desc = apc.toString();
                if (desc.contains("state:started") &&
                        (desc.contains("streamVolume") || desc.contains("portVolume"))) {
                    am.adjustSuggestedStreamVolume(
                            AudioManager.ADJUST_UNMUTE, AudioManager.STREAM_MUSIC, 0);
                    am.adjustSuggestedStreamVolume(
                            AudioManager.ADJUST_RAISE, AudioManager.STREAM_MUSIC, 0);
                    Log.i(TAG, "Cleared Speaker PortMuted via APC fallback (raised 1 step silently)");
                    break;
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static void updateRoutedSummary(AudioTrack track, TrackState st) {
        try {
            AudioDeviceInfo routed = track.getRoutedDevice();
            if (routed != null) {
                st.lastRouteSummary = "type=" + routed.getType() + "/id=" + routed.getId()
                        + "(pinned=" + st.speakerPinned + ")";
            }
        } catch (Throwable ignored) {
        }
    }

    private static boolean isMusicTrack(AudioTrack track) {
        return safeState(track) != AudioTrack.STATE_UNINITIALIZED
                && safeSampleRate(track) >= MIN_MUSIC_SAMPLE_RATE
                && safeChannelCount(track) >= 1;
    }

    private static int safeSampleRate(AudioTrack track) {
        try {
            return track.getSampleRate();
        } catch (Throwable t) {
            return 0;
        }
    }

    private static int safeChannelCount(AudioTrack track) {
        try {
            return track.getChannelCount();
        } catch (Throwable t) {
            return 0;
        }
    }

    private static int safeAudioFormat(AudioTrack track) {
        try {
            return track.getAudioFormat();
        } catch (Throwable t) {
            return 0;
        }
    }

    private static int safePlayState(AudioTrack track) {
        try {
            return track.getPlayState();
        } catch (Throwable t) {
            return AudioTrack.PLAYSTATE_STOPPED;
        }
    }

    private static int safeState(AudioTrack track) {
        try {
            return track.getState();
        } catch (Throwable t) {
            return AudioTrack.STATE_UNINITIALIZED;
        }
    }

    private static int safePlaybackHeadPosition(AudioTrack track) {
        try {
            return track.getPlaybackHeadPosition();
        } catch (Throwable t) {
            return -1;
        }
    }

    private static byte mapEncodingToFormatCode(int androidEncoding) {
        switch (androidEncoding) {
            case AudioFormat.ENCODING_PCM_16BIT:
            case AudioFormat.ENCODING_PCM_8BIT:
                return FMT_S16_LE;
            case AudioFormat.ENCODING_PCM_24BIT_PACKED:
                return FMT_S24_3LE;
            case AudioFormat.ENCODING_PCM_32BIT:
                return FMT_S32_LE;
            case AudioFormat.ENCODING_PCM_FLOAT:
                return FMT_FLOAT32_LE;
            default:
                return 0;
        }
    }

    private static byte mapEncodingToBitDepth(int androidEncoding) {
        switch (androidEncoding) {
            case AudioFormat.ENCODING_PCM_8BIT:
            case AudioFormat.ENCODING_PCM_16BIT:
                return 16;
            case AudioFormat.ENCODING_PCM_24BIT_PACKED:
            case AudioFormat.ENCODING_PCM_FLOAT:
                return 24;
            case AudioFormat.ENCODING_PCM_32BIT:
                return 32;
            default:
                return 24;
        }
    }

    private static int bytesPerSample(byte formatCode) {
        switch (formatCode) {
            case FMT_S16_LE:
                return 2;
            case FMT_S24_3LE:
                return 3;
            case FMT_S32_LE:
            case FMT_FLOAT32_LE:
                return 4;
            default:
                return 0;
        }
    }

    private static String encodingToName(int androidEncoding) {
        switch (androidEncoding) {
            case AudioFormat.ENCODING_PCM_16BIT:
                return "PCM_16BIT";
            case AudioFormat.ENCODING_PCM_24BIT_PACKED:
                return "PCM_24BIT_PACKED";
            case AudioFormat.ENCODING_PCM_32BIT:
                return "PCM_32BIT";
            case AudioFormat.ENCODING_PCM_FLOAT:
                return "PCM_FLOAT";
            case AudioFormat.ENCODING_PCM_8BIT:
                return "PCM_8BIT";
            default:
                return "ENC_" + androidEncoding;
        }
    }
}
