package com.bitperfect.rootdac.xposed;

import android.media.AudioFormat;
import android.media.AudioTimestamp;
import android.media.AudioTrack;
import android.os.Process;
import android.os.SystemClock;
import android.util.Log;

import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * LSPosed (Xposed API 82) In-Process Bit-Perfect AudioTrack Interceptor for Apple Music, YouTube & Universal Apps.
 *
 * v2.2.3 Always-On 1.0000x Virtual-Clock Bypass (Zero Speaker Hijack · Zero Dead-USB Lockup):
 * - When BitPerfect Root DAC is connected (`BRIDGE_CONNECTED == true`), hooked PCM AudioTracks never
 *   open or pin `BUILTIN_SPEAKER` and never write to Android's detached USB `AudioOut` HAL.
 * - Eliminates:
 *   1. Unhooked apps (e.g., YouTube) being dragged onto the physical speaker by `setPreferredDevice(SPEAKER)`.
 *   2. Xiaomi HyperOS 60.0s `AT::remove` silence-kill and XRING O1 `type=22` dead-USB `write-err=-1` lockups.
 *   3. Detached-HAL 2x-10x fast-drain or -8.125% slow drift across all SoCs and Android 14-17 ROMs.
 * - Drives `write()`, `play()`, `pause()`, `flush()`, `stop()`, `getPlaybackHeadPosition()`,
 *   `getTimestamp(AudioTimestamp)`, and `getPlayState()` from a single monotonic `System.nanoTime()`
 *   1.0000x virtual clock while forwarding 100% bit-exact untouched PCM to the exclusive USB DAC.
 * - When BitPerfect Root DAC is disconnected (`BRIDGE_CONNECTED == false`), all hooks are 2 ns no-ops.
 */
public final class AppleMusicAudioTrackHook implements IXposedHookLoadPackage {

    public static final String HOOK_VERSION = "2.2.3";
    public static final String TARGET_PACKAGE = "com.apple.android.music";
    public static final String BRIDGE_HOST = "127.0.0.1";
    // Strictly BELOW Linux's default ephemeral port range (32768-60999) so background connect()
    // retries can NEVER trigger Linux TCP simultaneous self-connect (127.0.0.1:PORT <-> 127.0.0.1:PORT)
    // and lock the port in ESTABLISHED state with permanent EADDRINUSE!
    public static final int BRIDGE_PORT = 29528;

    public static final int PROTOCOL_MAGIC = 0x42504132; // 'B','P','A','2'
    public static final int SERVER_ACK_MAGIC = 0x42504F4B; // 'B','P','O','K'
    public static final byte MSG_FORMAT_CONFIG = 1;
    public static final byte MSG_PCM_DATA = 2;
    public static final byte MSG_FLUSH = 3;
    public static final byte MSG_HELLO = 4;
    public static final byte MSG_DIAG_EVENT = 5;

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

    // Virtual-Clock Bypass headroom: 380 ms sits centered inside C++ SPSC [90 ms, 720 ms] window
    // across all buffer presets (60-600 ms) with >3.5 hours of crystal-drift margin in both directions,
    // while keeping YouTube / video A/V lip-sync around ~90 ms!
    private static final double VIRTUAL_CLOCK_HEADROOM_MS = 380.0;

    private static final AtomicBoolean HOOK_INSTALLED = new AtomicBoolean(false);
    private static final AtomicBoolean BRIDGE_CONNECTED = new AtomicBoolean(false);
    private static final AtomicInteger VIRTUAL_TRACK_COUNT = new AtomicInteger(0);

    private static final ThreadLocal<int[]> WRITE_DEPTH = ThreadLocal.withInitial(() -> new int[]{0});
    private static final ThreadLocal<Boolean> IN_INTERNAL_CTRL =
            ThreadLocal.withInitial(() -> Boolean.FALSE);

    private static final Object TRACK_LOCK = new Object();
    private static final WeakHashMap<AudioTrack, TrackState> TRACK_STATES = new WeakHashMap<>();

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

    private static final class TrackState {
        final int trackId;
        final Object vclkLock = new Object();
        volatile long lastNonZeroWriteUptimeMs = 0L;

        // 1.0000x Virtual-Clock Bypass state
        volatile boolean virtualClockMode = false;
        volatile int virtualPlayState = AudioTrack.PLAYSTATE_STOPPED;
        int virtualSampleRate = 0;
        long virtualHeadAnchorFrames = 0L;
        long virtualLastReportedHeadFrames = 0L;
        long virtualFramesWritten = 0L;
        long virtualClockOriginNs = 0L;
        long virtualPaceOriginNs = 0L;
        long virtualPaceFramesAccepted = 0L;
        int virtualPaceSampleRate = 0;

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
            String banner = "[BitPerfectRootDAC] LSPosed v" + HOOK_VERSION
                    + " Universal Always-On Virtual-Clock Hook active in "
                    + currentProcessName + " (pkg=" + currentPackageName + ", pid=" + myPid
                    + ", uid=" + Process.myUid() + ")";
            XposedBridge.log(banner);
            Log.i(TAG, banner);

            installAudioTrackHooks();
            startBridgeSenderDaemon();
        } catch (Throwable t) {
            XposedBridge.log("[BitPerfectRootDAC] Hook installation failed: " + t);
            Log.e(TAG, "Hook installation failed", t);
        }
    }

    private static void installAudioTrackHooks() {
        // 1. Register PCM music/video AudioTracks (never calls setPreferredDevice(SPEAKER)!)
        XposedBridge.hookAllConstructors(AudioTrack.class, new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                if (param.hasThrowable() || !(param.thisObject instanceof AudioTrack)) return;
                AudioTrack track = (AudioTrack) param.thisObject;
                if (!isMusicTrack(track)) return;
                getOrCreateTrackState(track);
            }
        });

        // 2. Hook play(): when connected to BitPerfect, engage 1.0000x Virtual-Clock Bypass directly
        //    and skip native AudioTrack.play() so AudioFlinger never opens BUILTIN_SPEAKER or dead USB!
        XposedBridge.hookAllMethods(AudioTrack.class, "play", new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                if (Boolean.TRUE.equals(IN_INTERNAL_CTRL.get())) return;
                if (!BRIDGE_CONNECTED.get()) return;
                if (!(param.thisObject instanceof AudioTrack)) return;
                AudioTrack track = (AudioTrack) param.thisObject;
                if (!isMusicTrack(track)) return;

                TrackState st = getOrCreateTrackState(track);
                int rate = safeSampleRate(track);
                boolean redundantWhilePlaying = false;
                if (!st.virtualClockMode) {
                    enterVirtualClockMode(track, st, "play-direct", rate, AudioTrack.PLAYSTATE_PLAYING, false);
                } else {
                    long nowNs = System.nanoTime();
                    synchronized (st.vclkLock) {
                        if (rate >= MIN_MUSIC_SAMPLE_RATE) {
                            st.virtualSampleRate = rate;
                        }
                        if (st.virtualPlayState == AudioTrack.PLAYSTATE_PLAYING) {
                            // Exact AOSP no-op: never reset virtualPaceOriginNs while already playing!
                            redundantWhilePlaying = true;
                        } else {
                            boolean wasPaused = (st.virtualPlayState == AudioTrack.PLAYSTATE_PAUSED);
                            st.virtualPlayState = AudioTrack.PLAYSTATE_PLAYING;
                            if (wasPaused) {
                                // Previous pause() flushed the DAC SPSC buffer, so resume plays from
                                // virtualFramesWritten -> align head cleanly and allow a fresh 380ms burst!
                                st.virtualHeadAnchorFrames = st.virtualFramesWritten;
                                st.virtualLastReportedHeadFrames = st.virtualFramesWritten;
                                st.virtualClockOriginNs = 0L;
                                st.virtualPaceOriginNs = 0L;
                                st.virtualPaceFramesAccepted = 0L;
                                st.virtualPaceSampleRate = 0;
                            } else if (st.virtualFramesWritten > st.virtualHeadAnchorFrames) {
                                // Track was pre-filled while STOPPED before initial play(): keep pre-filled
                                // frames intact and start head + pacer clock from right now!
                                st.virtualClockOriginNs = nowNs;
                                st.virtualPaceOriginNs = nowNs;
                                st.virtualPaceSampleRate = rate;
                            } else {
                                st.virtualClockOriginNs = 0L;
                                st.virtualPaceOriginNs = 0L;
                                st.virtualPaceFramesAccepted = 0L;
                                st.virtualPaceSampleRate = 0;
                            }
                        }
                    }
                }

                if (!redundantWhilePlaying) {
                    long nowUp = SystemClock.uptimeMillis();
                    activeTrackId = st.trackId;
                    st.lastNonZeroWriteUptimeMs = nowUp;
                    lastActiveWriteUptimeMs = nowUp;
                    sendFormatConfigIfNeeded(track, st, true);
                }
                param.setResult(null);
            }
        });

        // 3. Hook pause / flush / stop / release
        hookLifecycleFlushMethod("pause");
        hookLifecycleFlushMethod("flush");
        hookLifecycleFlushMethod("stop");
        hookLifecycleFlushMethod("release");

        // 4. Virtual-Clock timing getters (2 ns fast-path no-op when disconnected / no virtual tracks!)
        XposedBridge.hookAllMethods(AudioTrack.class, "getPlaybackHeadPosition", new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                if (VIRTUAL_TRACK_COUNT.get() <= 0 || !BRIDGE_CONNECTED.get()) return;
                if (Boolean.TRUE.equals(IN_INTERNAL_CTRL.get())) return;
                if (!(param.thisObject instanceof AudioTrack)) return;
                TrackState st = getExistingTrackState((AudioTrack) param.thisObject);
                if (st == null || !st.virtualClockMode) return;
                long head = computeVirtualHeadFrames(st, System.nanoTime());
                param.setResult((int) (head & 0xFFFFFFFFL));
            }
        });

        XposedBridge.hookAllMethods(AudioTrack.class, "getTimestamp", new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                if (VIRTUAL_TRACK_COUNT.get() <= 0 || !BRIDGE_CONNECTED.get()) return;
                if (Boolean.TRUE.equals(IN_INTERNAL_CTRL.get())) return;
                if (!(param.thisObject instanceof AudioTrack)) return;
                if (param.args == null || param.args.length < 1 || !(param.args[0] instanceof AudioTimestamp)) return;
                TrackState st = getExistingTrackState((AudioTrack) param.thisObject);
                if (st == null || !st.virtualClockMode) return;
                long nowNs = System.nanoTime();
                long head;
                boolean valid;
                synchronized (st.vclkLock) {
                    valid = (st.virtualPlayState == AudioTrack.PLAYSTATE_PLAYING && st.virtualFramesWritten > 0L);
                    head = valid ? computeVirtualHeadFramesLocked(st, nowNs) : st.virtualLastReportedHeadFrames;
                }
                if (!valid) {
                    param.setResult(Boolean.FALSE);
                    return;
                }
                AudioTimestamp ts = (AudioTimestamp) param.args[0];
                ts.framePosition = head;
                ts.nanoTime = nowNs;
                param.setResult(Boolean.TRUE);
            }
        });

        XposedBridge.hookAllMethods(AudioTrack.class, "getPlayState", new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                if (VIRTUAL_TRACK_COUNT.get() <= 0 || !BRIDGE_CONNECTED.get()) return;
                if (Boolean.TRUE.equals(IN_INTERNAL_CTRL.get())) return;
                if (!(param.thisObject instanceof AudioTrack)) return;
                TrackState st = getExistingTrackState((AudioTrack) param.thisObject);
                if (st == null || !st.virtualClockMode) return;
                param.setResult(st.virtualPlayState);
            }
        });

        // 5. Hook ALL write(...) overloads:
        //    When connected to BitPerfect, intercepts at depth 0, bypasses Android AudioOut completely,
        //    paces strictly at 1.0000x System.nanoTime(), and forwards 100% untouched PCM to USB DAC!
        XposedBridge.hookAllMethods(AudioTrack.class, "write", new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                int[] depthBox = WRITE_DEPTH.get();
                int d = depthBox[0];
                depthBox[0] = d + 1;
                if (d != 0) {
                    return;
                }

                if (!BRIDGE_CONNECTED.get()) return;
                if (!(param.thisObject instanceof AudioTrack)) return;
                AudioTrack track = (AudioTrack) param.thisObject;
                if (!isMusicTrack(track)) return;

                Object[] args = param.args;
                if (args == null || args.length < 2 || args[0] == null) return;

                final int enc = safeAudioFormat(track);
                final int rate = safeSampleRate(track);
                final int ch = Math.max(1, safeChannelCount(track));
                final Object arg0 = args[0];
                final boolean nonBlocking = isNonBlockingWriteCall(arg0, args);
                final TrackState st = getOrCreateTrackState(track);

                if (!st.virtualClockMode) {
                    int nativePs;
                    IN_INTERNAL_CTRL.set(Boolean.TRUE);
                    try {
                        nativePs = safePlayState(track);
                    } finally {
                        IN_INTERNAL_CTRL.set(Boolean.FALSE);
                    }
                    boolean alreadyPlaying = (nativePs == AudioTrack.PLAYSTATE_PLAYING);
                    enterVirtualClockMode(
                            track,
                            st,
                            alreadyPlaying ? "write-takeover" : "write-prefill",
                            rate,
                            nativePs,
                            alreadyPlaying
                    );
                }

                int origOff = -1;
                int reqUnits = -1;
                if (arg0 instanceof ByteBuffer && args[1] instanceof Integer) {
                    ByteBuffer bb = (ByteBuffer) arg0;
                    int sz = (Integer) args[1];
                    if (sz == 0) {
                        param.setResult(0);
                        return;
                    }
                    if (sz > 0 && sz <= bb.remaining()) {
                        origOff = bb.position();
                        reqUnits = sz;
                    }
                } else if (arg0 instanceof byte[] && args.length >= 3
                        && args[1] instanceof Integer && args[2] instanceof Integer) {
                    byte[] arr = (byte[]) arg0;
                    int off = (Integer) args[1];
                    int sz = (Integer) args[2];
                    if (sz == 0 && off >= 0 && off <= arr.length) {
                        param.setResult(0);
                        return;
                    }
                    if (off >= 0 && sz > 0 && off + sz <= arr.length) {
                        origOff = off;
                        reqUnits = sz;
                    }
                } else if (arg0 instanceof short[] && args.length >= 3
                        && args[1] instanceof Integer && args[2] instanceof Integer) {
                    short[] arr = (short[]) arg0;
                    int off = (Integer) args[1];
                    int sz = (Integer) args[2];
                    if (sz == 0 && off >= 0 && off <= arr.length) {
                        param.setResult(0);
                        return;
                    }
                    if (off >= 0 && sz > 0 && off + sz <= arr.length) {
                        origOff = off;
                        reqUnits = sz;
                    }
                } else if (arg0 instanceof float[] && args.length >= 3
                        && args[1] instanceof Integer && args[2] instanceof Integer) {
                    float[] arr = (float[]) arg0;
                    int off = (Integer) args[1];
                    int sz = (Integer) args[2];
                    if (sz == 0 && off >= 0 && off <= arr.length) {
                        param.setResult(0);
                        return;
                    }
                    if (off >= 0 && sz > 0 && off + sz <= arr.length) {
                        origOff = off;
                        reqUnits = sz;
                    }
                }

                if (origOff >= 0 && reqUnits > 0) {
                    handleVirtualClockWrite(track, st, arg0, origOff, reqUnits, rate, enc, ch, nonBlocking, param);
                    return;
                }
                param.setResult(AudioTrack.ERROR_BAD_VALUE);
            }

            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                int[] depthBox = WRITE_DEPTH.get();
                int d = depthBox[0] - 1;
                depthBox[0] = Math.max(0, d);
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
                long sinceWriteMs = -1L;
                TrackState st;
                synchronized (TRACK_LOCK) {
                    st = TRACK_STATES.get(track);
                    if (st != null) {
                        if (st.lastNonZeroWriteUptimeMs > 0L) {
                            sinceWriteMs = Math.max(0L, SystemClock.uptimeMillis() - st.lastNonZeroWriteUptimeMs);
                        }
                        st.remainderLen = 0;
                        st.lastNonZeroWriteUptimeMs = 0L;
                    }
                }

                final boolean wasVirtual = (st != null && st.virtualClockMode);
                final int diagPlayState = wasVirtual ? st.virtualPlayState : safePlayState(track);
                final long diagHead = wasVirtual
                        ? computeVirtualHeadFrames(st, System.nanoTime())
                        : safePlaybackHeadFrames(track);

                if (wasVirtual) {
                    if ("pause".equals(methodName)) {
                        synchronized (st.vclkLock) {
                            long frozen = computeVirtualHeadFramesLocked(st, System.nanoTime());
                            st.virtualHeadAnchorFrames = frozen;
                            st.virtualLastReportedHeadFrames = frozen;
                            st.virtualClockOriginNs = 0L;
                            st.virtualPaceOriginNs = 0L;
                            st.virtualPaceFramesAccepted = 0L;
                            st.virtualPaceSampleRate = 0;
                            st.virtualPlayState = AudioTrack.PLAYSTATE_PAUSED;
                        }
                        if (BRIDGE_CONNECTED.get()) {
                            param.setResult(null);
                        }
                    } else if ("flush".equals(methodName)) {
                        synchronized (st.vclkLock) {
                            if (st.virtualPlayState != AudioTrack.PLAYSTATE_PLAYING) {
                                st.virtualHeadAnchorFrames = 0L;
                                st.virtualLastReportedHeadFrames = 0L;
                                st.virtualFramesWritten = 0L;
                                st.virtualClockOriginNs = 0L;
                            }
                            st.virtualPaceOriginNs = 0L;
                            st.virtualPaceFramesAccepted = 0L;
                            st.virtualPaceSampleRate = 0;
                        }
                        if (BRIDGE_CONNECTED.get()) {
                            param.setResult(null);
                        }
                    } else if ("stop".equals(methodName)) {
                        synchronized (st.vclkLock) {
                            st.virtualHeadAnchorFrames = 0L;
                            st.virtualLastReportedHeadFrames = 0L;
                            st.virtualFramesWritten = 0L;
                            st.virtualClockOriginNs = 0L;
                            st.virtualPaceOriginNs = 0L;
                            st.virtualPaceFramesAccepted = 0L;
                            st.virtualPaceSampleRate = 0;
                            st.virtualPlayState = AudioTrack.PLAYSTATE_STOPPED;
                        }
                        if (BRIDGE_CONNECTED.get()) {
                            param.setResult(null);
                        }
                    } else if ("release".equals(methodName)) {
                        // Always allow native release() to free Android AudioTrack C++ resources
                        exitVirtualClockMode(st);
                    }
                }

                if (id == activeTrackId && BRIDGE_CONNECTED.get()) {
                    String detail = methodName
                            + "(playState=" + diagPlayState
                            + ",head=" + diagHead
                            + ",sinceWrite=" + sinceWriteMs + "ms"
                            + ",routed=VIRTUAL_CLOCK)";
                    enqueueFlush(id, safeSampleRate(track), detail);
                }
            }
        });
    }

    private static void enqueueDiagEvent(int trackId, int sampleRate, String detail) {
        if (!BRIDGE_CONNECTED.get() || detail == null) return;
        byte[] payload = detail.getBytes(StandardCharsets.UTF_8);
        enqueuePacket(new OutboundPacket(
                MSG_DIAG_EVENT,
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

    private static void forwardOriginalAudioToBridge(
            AudioTrack track,
            TrackState st,
            Object origBuf,
            int origOffOrPos,
            int written
    ) {
        final long now = SystemClock.uptimeMillis();
        st.lastNonZeroWriteUptimeMs = now;
        final int playState = effectivePlayState(track, st);
        if (activeTrackId != st.trackId) {
            AudioTrack curActive = findTrackById(activeTrackId);
            TrackState curSt = (curActive != null) ? getExistingTrackState(curActive) : null;
            boolean curStillPlaying = curActive != null
                    && effectivePlayState(curActive, curSt) == AudioTrack.PLAYSTATE_PLAYING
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
                + ";route=VIRTUAL_CLOCK(1.0x·零扬声器劫持)";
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
                    // Triple-lock guard against Linux TCP simultaneous self-connect:
                    // 1) Non-ephemeral port 29528 (< 32768)
                    // 2) Explicit localPort != BRIDGE_PORT rejection
                    // 3) Distinct 4-byte SERVER_ACK_MAGIC ('BPOK') before BRIDGE_CONNECTED = true
                    if (socket.getLocalPort() == BRIDGE_PORT) {
                        socket.close();
                        continue;
                    }
                    socket.setTcpNoDelay(true);
                    socket.setSendBufferSize(524288);
                    socket.setSoTimeout(1500);

                    DataOutputStream out = new DataOutputStream(
                            new BufferedOutputStream(socket.getOutputStream(), 131072)
                    );
                    DataInputStream in = new DataInputStream(socket.getInputStream());

                    int myPid = Process.myPid();
                    byte[] helloBytes = ("pid=" + myPid
                            + ";uid=" + Process.myUid()
                            + ";pkg=" + currentPackageName
                            + ";proc=" + currentProcessName
                            + ";ver=" + HOOK_VERSION)
                            .getBytes(StandardCharsets.UTF_8);
                    writePacket(out, new OutboundPacket(
                            MSG_HELLO, (byte) 0, (byte) 0, (byte) 2, 0, myPid,
                            helloBytes, helloBytes.length, false
                    ));
                    out.flush();

                    int ack = in.readInt();
                    if (ack != SERVER_ACK_MAGIC) {
                        socket.close();
                        continue;
                    }
                    socket.setSoTimeout(0);

                    SEND_QUEUE.clear();
                    lastSentConfigTrackId = 0;
                    lastSentSampleRate = 0;
                    lastSentFormatCode = 0;
                    BRIDGE_CONNECTED.set(true);
                    syncAllTracksVirtualClock(true);

                    AudioTrack curTrack = findActiveOrPlayingMusicTrack();
                    if (curTrack != null) {
                        TrackState st = getOrCreateTrackState(curTrack);
                        if (effectivePlayState(curTrack, st) == AudioTrack.PLAYSTATE_PLAYING) {
                            activeTrackId = st.trackId;
                            sendFormatConfigIfNeeded(curTrack, st, true);
                        }
                    }

                    long lastHeartbeatMs = SystemClock.uptimeMillis();
                    while (true) {
                        OutboundPacket pkt = SEND_QUEUE.poll(1000L, TimeUnit.MILLISECONDS);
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
                            if (idleNowMs - lastHeartbeatMs >= 2000L) {
                                writePacket(out, new OutboundPacket(
                                        MSG_HELLO, (byte) 0, (byte) 0, (byte) 2, 0, myPid,
                                        helloBytes, helloBytes.length, false
                                ));
                                out.flush();
                                lastHeartbeatMs = idleNowMs;
                            }
                        }
                    }
                } catch (Throwable ignored) {
                } finally {
                    boolean wasConnected = BRIDGE_CONNECTED.getAndSet(false);
                    SEND_QUEUE.clear();
                    if (wasConnected) {
                        syncAllTracksVirtualClock(false);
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

    private static TrackState getExistingTrackState(AudioTrack track) {
        synchronized (TRACK_LOCK) {
            return TRACK_STATES.get(track);
        }
    }

    private static int effectivePlayState(AudioTrack track, TrackState st) {
        if (st != null && st.virtualClockMode) {
            return st.virtualPlayState;
        }
        return safePlayState(track);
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
            for (Map.Entry<AudioTrack, TrackState> e : TRACK_STATES.entrySet()) {
                AudioTrack t = e.getKey();
                if (t == null || !isMusicTrack(t)) continue;
                if (effectivePlayState(t, e.getValue()) == AudioTrack.PLAYSTATE_PLAYING) {
                    return t;
                }
                fallback = t;
            }
            return fallback;
        }
    }

    /**
     * Synchronizes existing AudioTracks on bridge connect/disconnect:
     * - On connect: seamlessly takes over any already-playing music track into Virtual-Clock Bypass
     *   and pauses its native speaker/USB output ONCE (zero speaker tail).
     * - On disconnect: exits Virtual-Clock cleanly WITHOUT auto-resuming native speaker playback
     *   (zero speaker leakage on stop or USB unplug).
     */
    private static void syncAllTracksVirtualClock(boolean active) {
        if (active) {
            Map<AudioTrack, TrackState> snapshot;
            synchronized (TRACK_LOCK) {
                snapshot = new WeakHashMap<>(TRACK_STATES);
            }
            for (Map.Entry<AudioTrack, TrackState> e : snapshot.entrySet()) {
                AudioTrack t = e.getKey();
                TrackState st = e.getValue();
                if (t == null || st == null || !isMusicTrack(t)) continue;
                int nativePs;
                IN_INTERNAL_CTRL.set(Boolean.TRUE);
                try {
                    nativePs = safePlayState(t);
                } finally {
                    IN_INTERNAL_CTRL.set(Boolean.FALSE);
                }
                if (nativePs == AudioTrack.PLAYSTATE_PLAYING && !st.virtualClockMode) {
                    enterVirtualClockMode(t, st, "bridge-connect", safeSampleRate(t), AudioTrack.PLAYSTATE_PLAYING, true);
                }
            }
        } else {
            synchronized (TRACK_LOCK) {
                for (TrackState st : TRACK_STATES.values()) {
                    if (st != null) {
                        exitVirtualClockMode(st);
                    }
                }
                VIRTUAL_TRACK_COUNT.set(0);
            }
        }
    }

    private static void enterVirtualClockMode(
            AudioTrack track,
            TrackState st,
            String reason,
            int sampleRate,
            int targetPlayState,
            boolean emitDiag
    ) {
        final int rate = (sampleRate >= MIN_MUSIC_SAMPLE_RATE) ? sampleRate : safeSampleRate(track);
        if (rate < MIN_MUSIC_SAMPLE_RATE) return;

        final long nativeHead;
        final boolean nativeWasPlaying;
        IN_INTERNAL_CTRL.set(Boolean.TRUE);
        try {
            nativeHead = safePlaybackHeadFrames(track);
            nativeWasPlaying = (safePlayState(track) == AudioTrack.PLAYSTATE_PLAYING);
        } finally {
            IN_INTERNAL_CTRL.set(Boolean.FALSE);
        }

        final boolean newlyEngaged;
        synchronized (st.vclkLock) {
            if (st.virtualClockMode) {
                st.virtualSampleRate = rate;
                st.virtualPlayState = targetPlayState;
                return;
            }
            st.virtualSampleRate = rate;
            st.virtualHeadAnchorFrames = nativeHead;
            st.virtualLastReportedHeadFrames = nativeHead;
            st.virtualFramesWritten = nativeHead;
            st.virtualPlayState = targetPlayState;
            st.virtualClockOriginNs = (nativeHead > 0L && targetPlayState == AudioTrack.PLAYSTATE_PLAYING)
                    ? System.nanoTime() : 0L;
            st.virtualPaceOriginNs = 0L;
            st.virtualPaceFramesAccepted = 0L;
            st.virtualPaceSampleRate = 0;
            st.virtualClockMode = true;
            newlyEngaged = true;
        }

        if (newlyEngaged) {
            VIRTUAL_TRACK_COUNT.incrementAndGet();
            if (nativeWasPlaying) {
                IN_INTERNAL_CTRL.set(Boolean.TRUE);
                try {
                    if (safeState(track) == AudioTrack.STATE_INITIALIZED) {
                        track.pause();
                    }
                } catch (Throwable ignored) {
                } finally {
                    IN_INTERNAL_CTRL.set(Boolean.FALSE);
                }
            }
            if (emitDiag) {
                String diag = "vclk-engaged(reason=" + reason + ",head=" + nativeHead + ")";
                Log.i(TAG, "Engaged Virtual-Clock Bypass: " + diag);
                enqueueDiagEvent(st.trackId, rate, diag);
            }
        }
    }

    private static void exitVirtualClockMode(TrackState st) {
        final boolean wasVirtual;
        synchronized (st.vclkLock) {
            wasVirtual = st.virtualClockMode;
            st.virtualClockMode = false;
            st.virtualClockOriginNs = 0L;
            st.virtualPaceOriginNs = 0L;
            st.virtualPaceFramesAccepted = 0L;
            st.virtualPaceSampleRate = 0;
        }
        if (wasVirtual) {
            int rem = VIRTUAL_TRACK_COUNT.decrementAndGet();
            if (rem < 0) {
                VIRTUAL_TRACK_COUNT.compareAndSet(rem, 0);
            }
        }
    }

    private static long computeVirtualHeadFrames(TrackState st, long nowNs) {
        synchronized (st.vclkLock) {
            return computeVirtualHeadFramesLocked(st, nowNs);
        }
    }

    private static long computeVirtualHeadFramesLocked(TrackState st, long nowNs) {
        if (st.virtualPlayState != AudioTrack.PLAYSTATE_PLAYING
                || st.virtualClockOriginNs <= 0L
                || st.virtualSampleRate < MIN_MUSIC_SAMPLE_RATE) {
            return st.virtualLastReportedHeadFrames;
        }
        long elapsedNs = Math.max(0L, nowNs - st.virtualClockOriginNs);
        long elapsedFrames = (long) ((elapsedNs * (double) st.virtualSampleRate) / 1_000_000_000.0);
        long rawHead = st.virtualHeadAnchorFrames + elapsedFrames;
        if (rawHead > st.virtualFramesWritten) {
            // Re-anchor smoothly if player stalled on network buffering so recovery never jumps ahead
            rawHead = st.virtualFramesWritten;
            st.virtualHeadAnchorFrames = rawHead;
            st.virtualClockOriginNs = nowNs;
        }
        if (rawHead < st.virtualLastReportedHeadFrames) {
            rawHead = st.virtualLastReportedHeadFrames;
        }
        st.virtualLastReportedHeadFrames = rawHead;
        return rawHead;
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

    private static int unitDivisorForWrite(Object origBuf, int androidEncoding, int channels) {
        int ch = Math.max(1, channels);
        if (origBuf instanceof ByteBuffer || origBuf instanceof byte[]) {
            return bytesPerRawSample(androidEncoding) * ch;
        }
        if (origBuf instanceof short[] || origBuf instanceof float[]) {
            return ch;
        }
        return 0;
    }

    private static void handleVirtualClockWrite(
            AudioTrack track,
            TrackState st,
            Object origBuf,
            int origOffOrPos,
            int requestedUnits,
            int rate,
            int enc,
            int ch,
            boolean nonBlocking,
            XC_MethodHook.MethodHookParam param
    ) {
        final int unitDivisor = unitDivisorForWrite(origBuf, enc, ch);
        if (unitDivisor <= 0 || rate < MIN_MUSIC_SAMPLE_RATE || requestedUnits <= 0) {
            param.setResult(0);
            return;
        }

        final long headroomFrames = Math.max(256L, (long) Math.floor((VIRTUAL_CLOCK_HEADROOM_MS * (double) rate) / 1000.0));
        final long maxBurstCapFrames = headroomFrames + Math.max(256L, (rate * 120L) / 1000L);
        final long requestedFrames = (requestedUnits >= unitDivisor) ? (requestedUnits / unitDivisor) : 1L;

        int acceptedUnits = 0;

        if (nonBlocking) {
            long nowNs = System.nanoTime();
            synchronized (st.vclkLock) {
                if (st.virtualSampleRate != rate) {
                    st.virtualSampleRate = rate;
                }
                long budgetFrames;
                if (st.virtualPlayState == AudioTrack.PLAYSTATE_PAUSED) {
                    // Never accept or push audio into the DAC while PAUSED (prevents phantom 350ms
                    // playback + SPSC underrun when ExoPlayer probes write() while paused).
                    param.setResult(0);
                    return;
                } else if (st.virtualPlayState != AudioTrack.PLAYSTATE_PLAYING) {
                    budgetFrames = Math.max(0L, headroomFrames - st.virtualPaceFramesAccepted);
                } else {
                    if (st.virtualPaceOriginNs == 0L || st.virtualPaceSampleRate != rate) {
                        st.virtualPaceOriginNs = nowNs;
                        st.virtualPaceFramesAccepted = 0L;
                        st.virtualPaceSampleRate = rate;
                    }
                    if (st.virtualClockOriginNs == 0L) {
                        st.virtualClockOriginNs = nowNs;
                    }
                    double elapsedFrames = (Math.max(0L, nowNs - st.virtualPaceOriginNs) * (double) rate) / 1_000_000_000.0;
                    budgetFrames = (long) Math.floor(elapsedFrames + headroomFrames) - st.virtualPaceFramesAccepted;
                    if (budgetFrames > maxBurstCapFrames) {
                        // Player was idle/network-buffering -> re-anchor so we never bank huge credit
                        st.virtualPaceOriginNs = nowNs;
                        st.virtualPaceFramesAccepted = 0L;
                        budgetFrames = headroomFrames;
                    }
                }

                if (budgetFrames <= 0L) {
                    param.setResult(0);
                    return;
                }

                if (requestedUnits < unitDivisor) {
                    acceptedUnits = requestedUnits;
                } else {
                    long acceptF = Math.min(requestedFrames, budgetFrames);
                    acceptedUnits = (int) (acceptF * unitDivisor);
                    st.virtualPaceFramesAccepted += acceptF;
                    st.virtualFramesWritten += acceptF;
                }
            }
        } else {
            // WRITE_BLOCKING: wait in short responsive slices until virtual 1.0000x clock has room
            long deadlineMs = SystemClock.uptimeMillis() + 450L;
            while (BRIDGE_CONNECTED.get() && st.virtualClockMode) {
                long nowNs = System.nanoTime();
                long waitMs = 0L;
                synchronized (st.vclkLock) {
                    if (st.virtualSampleRate != rate) {
                        st.virtualSampleRate = rate;
                    }
                    long budgetFrames;
                    if (st.virtualPlayState == AudioTrack.PLAYSTATE_PAUSED) {
                        // Do not feed paused DAC; wait briefly for resume or return 0
                        if (SystemClock.uptimeMillis() >= deadlineMs) {
                            param.setResult(0);
                            return;
                        }
                        waitMs = 10L;
                    } else if (st.virtualPlayState != AudioTrack.PLAYSTATE_PLAYING) {
                        budgetFrames = Math.max(0L, headroomFrames - st.virtualPaceFramesAccepted);
                        if (budgetFrames >= requestedFrames || SystemClock.uptimeMillis() >= deadlineMs) {
                            if (budgetFrames <= 0L) {
                                param.setResult(0);
                                return;
                            }
                            acceptedUnits = requestedUnits;
                            long addF = (requestedUnits >= unitDivisor) ? requestedFrames : 0L;
                            st.virtualPaceFramesAccepted += addF;
                            st.virtualFramesWritten += addF;
                            break;
                        }
                        waitMs = 10L;
                    } else {
                        if (st.virtualPaceOriginNs == 0L || st.virtualPaceSampleRate != rate) {
                            st.virtualPaceOriginNs = nowNs;
                            st.virtualPaceFramesAccepted = 0L;
                            st.virtualPaceSampleRate = rate;
                        }
                        if (st.virtualClockOriginNs == 0L) {
                            st.virtualClockOriginNs = nowNs;
                        }
                        double elapsedFrames = (Math.max(0L, nowNs - st.virtualPaceOriginNs) * (double) rate) / 1_000_000_000.0;
                        budgetFrames = (long) Math.floor(elapsedFrames + headroomFrames) - st.virtualPaceFramesAccepted;
                        if (budgetFrames > maxBurstCapFrames) {
                            st.virtualPaceOriginNs = nowNs;
                            st.virtualPaceFramesAccepted = 0L;
                            budgetFrames = headroomFrames;
                        }
                        if (budgetFrames >= requestedFrames || SystemClock.uptimeMillis() >= deadlineMs) {
                            acceptedUnits = requestedUnits;
                            long addF = (requestedUnits >= unitDivisor) ? requestedFrames : 0L;
                            st.virtualPaceFramesAccepted += addF;
                            st.virtualFramesWritten += addF;
                            break;
                        }
                        long deficitFrames = Math.max(1L, requestedFrames - budgetFrames);
                        waitMs = Math.max(1L, Math.min(12L, (long) Math.ceil((deficitFrames * 1000.0) / (double) rate)));
                    }
                }
                if (waitMs > 0L) {
                    try {
                        Thread.sleep(waitMs);
                    } catch (InterruptedException ignored) {
                        Thread.currentThread().interrupt();
                        param.setResult(0);
                        return;
                    }
                }
            }
            if (acceptedUnits <= 0) {
                param.setResult(0);
                return;
            }
        }

        if (origBuf instanceof ByteBuffer) {
            ByteBuffer bb = (ByteBuffer) origBuf;
            bb.position(origOffOrPos + acceptedUnits);
        }

        if (BRIDGE_CONNECTED.get()) {
            try {
                forwardOriginalAudioToBridge(track, st, origBuf, origOffOrPos, acceptedUnits);
            } catch (Throwable t) {
                Log.w(TAG, "Virtual-clock forwardOriginalAudioToBridge error: " + t.getMessage());
            }
        }
        param.setResult(acceptedUnits);
    }

    private static boolean isNonBlockingWriteCall(Object arg0, Object[] args) {
        if (arg0 instanceof ByteBuffer) {
            return args.length >= 3
                    && args[2] instanceof Integer
                    && ((Integer) args[2]) == AudioTrack.WRITE_NON_BLOCKING;
        }
        return args.length >= 4
                && args[3] instanceof Integer
                && ((Integer) args[3]) == AudioTrack.WRITE_NON_BLOCKING;
    }

    private static boolean isMusicTrack(AudioTrack track) {
        return safeState(track) != AudioTrack.STATE_UNINITIALIZED
                && safeSampleRate(track) >= MIN_MUSIC_SAMPLE_RATE
                && safeChannelCount(track) >= 1
                && mapEncodingToFormatCode(safeAudioFormat(track)) != 0;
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

    private static long safePlaybackHeadFrames(AudioTrack track) {
        try {
            return ((long) track.getPlaybackHeadPosition()) & 0xFFFFFFFFL;
        } catch (Throwable t) {
            return 0L;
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
