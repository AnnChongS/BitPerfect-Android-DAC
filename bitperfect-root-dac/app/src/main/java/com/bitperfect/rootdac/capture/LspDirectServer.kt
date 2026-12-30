package com.bitperfect.rootdac.capture

import android.os.Process
import android.os.SystemClock
import com.bitperfect.rootdac.nativebridge.NativeUsbAudioBridge
import com.bitperfect.rootdac.xposed.AppleMusicAudioTrackHook
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

data class LspSourceFormatEvent(
    val sampleRate: Int,
    val formatCode: Int,
    val sourceBitDepth: Int,
    val encodingName: String,
    val rawChannels: Int,
    val trackId: Int,
    val pid: Int,
    val uid: Int = -1,
    val packageName: String = AppleMusicAudioTrackHook.TARGET_PACKAGE,
    val routeSummary: String = ""
) {
    fun sameHardwareSpec(other: LspSourceFormatEvent?): Boolean {
        return other != null &&
            sampleRate == other.sampleRate &&
            formatCode == other.formatCode &&
            sourceBitDepth == other.sourceBitDepth
    }
}

data class LspClientInfo(
    val pid: Int = 0,
    val uid: Int = -1,
    val packageName: String = "",
    val processName: String = ""
)

data class LspConnectionStatus(
    val listening: Boolean = false,
    val clientConnected: Boolean = false,
    val connectedPids: Set<Int> = emptySet(),
    val connectedPackages: Set<String> = emptySet(),
    val connectedProcess: String = "",
    val activePackageName: String = "",
    val activeUid: Int = -1,
    val activeFormat: LspSourceFormatEvent? = null,
    val totalFramesReceived: Long = 0L
)

/**
 * Localhost (`127.0.0.1:29528`) Universal Multi-App Bit-Perfect TCP Receiver
 * for [AppleMusicAudioTrackHook].
 *
 * Supports multiple simultaneously hooked LSPosed music/audio apps:
 * - In Global mode (`targetUidFilter == null`), whichever hooked app actively streams audio
 *   seamlessly owns the DAC hardware clock and updates the live tracked app telemetry.
 * - In Single-App Lock mode (`targetUidFilter > 0`), only PCM from the locked UID is accepted.
 */
class LspDirectServer(
    private val onLog: (level: Int, msg: String) -> Unit
) {
    companion object {
        private const val DIRECT_BUF_BYTES = 262144 // 256 KB DirectByteBuffer
        private const val MAX_PACKET_BYTES = 524288 // 512 KB sanity cap
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val running = AtomicBoolean(false)
    private val activeClients = ConcurrentHashMap<Socket, LspClientInfo>()

    @Volatile
    private var serverSocket: ServerSocket? = null
    private var acceptJob: Job? = null

    @Volatile
    private var configuredFormat: LspSourceFormatEvent? = null

    @Volatile
    private var activeStreamSocket: Socket? = null

    @Volatile
    private var activeStreamLastPcmMs: Long = 0L

    @Volatile
    private var lastStreamSwitchMs: Long = 0L

    private val streamSwitchMutex = Mutex()

    @Volatile
    private var targetUidFilter: Int? = null

    private val _status = MutableStateFlow(LspConnectionStatus())
    val status: StateFlow<LspConnectionStatus> = _status.asStateFlow()

    val isRunning: Boolean
        get() = running.get()

    fun setTargetUidFilter(uid: Int?) {
        targetUidFilter = uid?.takeIf { it > 0 }
        configuredFormat = null
        activeStreamSocket = null
        activeStreamLastPcmMs = 0L
        lastStreamSwitchMs = 0L
    }

    fun start(
        targetUid: Int? = null,
        onPrepareHardwareForFormat: suspend (LspSourceFormatEvent) -> Boolean,
        onFlushRequested: suspend (String) -> Unit
    ): Result<Unit> {
        stop()
        targetUidFilter = targetUid?.takeIf { it > 0 }

        var srv: ServerSocket? = null
        return try {
            val bindAddr = InetAddress.getByName(AppleMusicAudioTrackHook.BRIDGE_HOST)
            // IMPORTANT: reuseAddress MUST be set on an unbound ServerSocket BEFORE bind(),
            // otherwise Linux TIME_WAIT sockets after an app update/restart cause EADDRINUSE for 60s!
            val boundSrv = ServerSocket().apply {
                reuseAddress = true
                bind(InetSocketAddress(bindAddr, AppleMusicAudioTrackHook.BRIDGE_PORT), 8)
            }
            srv = boundSrv
            serverSocket = boundSrv
            configuredFormat = null
            activeStreamSocket = null
            activeStreamLastPcmMs = 0L
            lastStreamSwitchMs = 0L
            running.set(true)
            _status.value = LspConnectionStatus(listening = true)

            val scopeDesc = targetUidFilter?.let { "单应用锁定 UID=$it" } ?: "全应用自动追踪"
            onLog(
                1,
                "LSPosed 通用源码直截监听已启动 (127.0.0.1:${AppleMusicAudioTrackHook.BRIDGE_PORT}, $scopeDesc, TCP_NODELAY, 零 r_submix)"
            )

            acceptJob = scope.launch {
                while (isActive && running.get()) {
                    val client = try {
                        boundSrv.accept()
                    } catch (_: Exception) {
                        if (!running.get()) break else continue
                    }
                    launch {
                        handleClientSocket(client, onPrepareHardwareForFormat, onFlushRequested)
                    }
                }
            }
            Result.success(Unit)
        } catch (e: Exception) {
            runCatching { srv?.close() }
            running.set(false)
            _status.value = LspConnectionStatus(listening = false)
            Result.failure(e)
        }
    }

    fun resetConfiguredFormat() {
        configuredFormat = null
    }

    fun stop() {
        val wasRunning = running.getAndSet(false)
        acceptJob?.cancel()
        acceptJob = null

        runCatching { serverSocket?.close() }
        serverSocket = null

        for (sock in activeClients.keys) {
            runCatching { sock.close() }
        }
        activeClients.clear()
        configuredFormat = null
        activeStreamSocket = null
        activeStreamLastPcmMs = 0L
        lastStreamSwitchMs = 0L
        _status.value = LspConnectionStatus(listening = false)

        if (wasRunning) {
            onLog(1, "LSPosed 源码直截 TCP 服务已关闭（已勾选应用将自动恢复原系统路由）")
        }
    }

    private fun isUidAllowed(uid: Int): Boolean {
        val filter = targetUidFilter ?: return true
        return uid <= 0 || uid == filter
    }

    private suspend fun handleClientSocket(
        socket: Socket,
        onPrepareHardwareForFormat: suspend (LspSourceFormatEvent) -> Boolean,
        onFlushRequested: suspend (String) -> Unit
    ) {
        runCatching {
            socket.tcpNoDelay = true
            socket.receiveBufferSize = 524288
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        }

        activeClients[socket] = LspClientInfo()
        refreshConnectionStatus()

        val directBuf = ByteBuffer.allocateDirect(DIRECT_BUF_BYTES).order(ByteOrder.nativeOrder())
        val heapReadBuf = ByteArray(DIRECT_BUF_BYTES)
        var framesCounter = 0L
        var warnedMultichannel = false
        var handshakeAckSent = false
        var lastHealthLogMs = SystemClock.elapsedRealtime()

        try {
            val input = DataInputStream(BufferedInputStream(socket.getInputStream(), 131072))
            val output = DataOutputStream(socket.getOutputStream())
            while (running.get()) {
                val magic = input.readInt()
                if (magic != AppleMusicAudioTrackHook.PROTOCOL_MAGIC) {
                    onLog(2, "LSPosed 协议帧头校验不匹配 (0x${magic.toUInt().toString(16)})，断开重连")
                    break
                }

                val msgType = input.readByte()
                val formatCode = input.readByte().toInt() and 0xFF
                val sourceBitDepth = input.readByte().toInt() and 0xFF
                val channels = input.readByte().toInt() and 0xFF
                val sampleRate = input.readInt()
                val trackIdOrPid = input.readInt()
                val payloadLen = input.readInt()

                if (payloadLen < 0 || payloadLen > MAX_PACKET_BYTES) {
                    onLog(2, "LSPosed 协议负载长度异常 ($payloadLen B)，断开重连")
                    break
                }

                when (msgType) {
                    AppleMusicAudioTrackHook.MSG_HELLO -> {
                        val meta = readStringPayload(input, payloadLen)
                        val pid = parseMetaInt(meta, "pid", trackIdOrPid)
                        val uid = parseMetaInt(meta, "uid", -1)
                        val proc = parseMetaStr(meta, "proc", AppleMusicAudioTrackHook.TARGET_PACKAGE)
                        val pkg = parseMetaStr(meta, "pkg", proc.substringBefore(':'))
                        val hookVer = parseMetaStr(meta, "ver", "legacy")
                        val prev = activeClients.put(
                            socket,
                            LspClientInfo(pid = pid, uid = uid, packageName = pkg, processName = proc)
                        )
                        if (!handshakeAckSent) {
                            output.writeInt(AppleMusicAudioTrackHook.SERVER_ACK_MAGIC)
                            output.flush()
                            handshakeAckSent = true
                        }
                        if (prev == null || prev.pid == 0) {
                            onLog(1, "✓ LSPosed 钩子已握手连接: $pkg (PID=$pid, UID=$uid, hook=v$hookVer)")
                            if (hookVer != AppleMusicAudioTrackHook.HOOK_VERSION) {
                                onLog(
                                    2,
                                    "⚠ 检测到 [$pkg] 仍在运行旧版 LSPosed 钩子 (v$hookVer != 当前 v${AppleMusicAudioTrackHook.HOOK_VERSION})，请强行停止 [$pkg] 或重启设备以加载新版钩子！"
                                )
                            }
                        }
                        refreshConnectionStatus()
                    }

                    AppleMusicAudioTrackHook.MSG_FORMAT_CONFIG -> {
                        val meta = readStringPayload(input, payloadLen)
                        val clientInfo = activeClients[socket] ?: LspClientInfo()
                        val encName = parseMetaStr(meta, "enc", formatCodeToName(formatCode))
                        val rawCh = parseMetaInt(meta, "rawCh", channels)
                        val pid = parseMetaInt(meta, "pid", clientInfo.pid)
                        val uid = parseMetaInt(meta, "uid", clientInfo.uid)
                        val proc = parseMetaStr(meta, "proc", clientInfo.processName.ifBlank { AppleMusicAudioTrackHook.TARGET_PACKAGE })
                        val pkg = parseMetaStr(meta, "pkg", clientInfo.packageName.ifBlank { proc.substringBefore(':') })
                        val routeStr = parseMetaStr(meta, "route", "unknown")

                        activeClients[socket] = LspClientInfo(
                            pid = pid,
                            uid = uid,
                            packageName = pkg,
                            processName = proc
                        )

                        if (!isUidAllowed(uid)) {
                            continue
                        }

                        if (rawCh > 2 && !warnedMultichannel) {
                            warnedMultichannel = true
                            onLog(
                                2,
                                "检测到 [$pkg] 输出 ${rawCh} 声道音频（可能开启了杜比全景声），已自动提取前左/前右双声道；建议关闭全景声以获取纯正双声道 Hi-Res 源码。"
                            )
                        } else if (rawCh <= 2) {
                            warnedMultichannel = false
                        }

                        val evt = LspSourceFormatEvent(
                            sampleRate = sampleRate,
                            formatCode = formatCode,
                            sourceBitDepth = sourceBitDepth,
                            encodingName = encName,
                            rawChannels = rawCh,
                            trackId = trackIdOrPid,
                            pid = pid,
                            uid = uid,
                            packageName = pkg,
                            routeSummary = routeStr
                        )
                        onLog(
                            1,
                            "[LSP] 收到 [$pkg] 音轨配置: ${evt.sourceBitDepth}-bit/${evt.sampleRate}Hz (${evt.encodingName}), 锚定路由=${evt.routeSummary}"
                        )
                        streamSwitchMutex.withLock {
                            val nowMs = SystemClock.elapsedRealtime()
                            val prevSocket = activeStreamSocket
                            val otherOwnerActive = (prevSocket != null && prevSocket !== socket) &&
                                (nowMs - activeStreamLastPcmMs) < 350L
                            if (otherOwnerActive && (nowMs - lastStreamSwitchMs) < 600L) {
                                onLog(1, "[LSP] 检测到多应用并发抢占防抖，保持当前独占音轨 (忽略 [$pkg] 瞬态切换)")
                            } else {
                                activeStreamSocket = socket
                                lastStreamSwitchMs = nowMs
                                activeStreamLastPcmMs = nowMs
                                if (!evt.sameHardwareSpec(configuredFormat) || prevSocket !== socket) {
                                    val ok = onPrepareHardwareForFormat(evt)
                                    if (ok) {
                                        configuredFormat = evt
                                    }
                                } else if (configuredFormat?.trackId != evt.trackId) {
                                    configuredFormat = evt
                                    NativeUsbAudioBridge.flushCaptureBuffer()
                                }
                                refreshConnectionStatus(activeFormat = evt)
                            }
                        }
                    }

                    AppleMusicAudioTrackHook.MSG_FLUSH -> {
                        val reason = readStringPayload(input, payloadLen)
                        streamSwitchMutex.withLock {
                            val ownerSock = activeStreamSocket
                            val cur = configuredFormat
                            if ((ownerSock == null || ownerSock === socket) &&
                                (cur == null || cur.trackId == 0 || cur.trackId == trackIdOrPid)
                            ) {
                                onFlushRequested(reason)
                                if (reason.startsWith("pause") ||
                                    reason.startsWith("stop") ||
                                    reason.startsWith("release")
                                ) {
                                    activeStreamLastPcmMs = 0L
                                }
                            }
                        }
                    }

                    AppleMusicAudioTrackHook.MSG_PCM_DATA -> {
                        if (payloadLen == 0) continue

                        val clientInfo = activeClients[socket] ?: LspClientInfo()
                        if (!isUidAllowed(clientInfo.uid)) {
                            skipFully(input, payloadLen)
                            continue
                        }

                        val nowMs = SystemClock.elapsedRealtime()
                        val curOwner = activeStreamSocket
                        if (curOwner != null && curOwner !== socket && (nowMs - activeStreamLastPcmMs) < 350L) {
                            // Another LSPosed app is actively streaming: drain cleanly so secondary app
                            // keeps 1.0x smooth video/audio timing with zero DAC ping-pong!
                            skipFully(input, payloadLen)
                            continue
                        }

                        val curCfg = configuredFormat
                        if (curCfg == null ||
                            activeStreamSocket !== socket ||
                            curCfg.sampleRate != sampleRate ||
                            curCfg.formatCode != formatCode
                        ) {
                            val drainedByOther = streamSwitchMutex.withLock {
                                val lockNow = SystemClock.elapsedRealtime()
                                val ownerNow = activeStreamSocket
                                if (ownerNow != null && ownerNow !== socket && (lockNow - activeStreamLastPcmMs) < 350L) {
                                    true
                                } else {
                                    val cfgNow = configuredFormat
                                    val needsPrep = cfgNow == null ||
                                        ownerNow !== socket ||
                                        cfgNow.sampleRate != sampleRate ||
                                        cfgNow.formatCode != formatCode
                                    activeStreamSocket = socket
                                    if (ownerNow !== socket) {
                                        lastStreamSwitchMs = lockNow
                                    }
                                    activeStreamLastPcmMs = lockNow
                                    if (needsPrep) {
                                        val autoEvt = LspSourceFormatEvent(
                                            sampleRate = sampleRate,
                                            formatCode = formatCode,
                                            sourceBitDepth = if (sourceBitDepth > 0) sourceBitDepth else 24,
                                            encodingName = formatCodeToName(formatCode),
                                            rawChannels = channels,
                                            trackId = trackIdOrPid,
                                            pid = clientInfo.pid,
                                            uid = clientInfo.uid,
                                            packageName = clientInfo.packageName.ifBlank { AppleMusicAudioTrackHook.TARGET_PACKAGE }
                                        )
                                        val ok = onPrepareHardwareForFormat(autoEvt)
                                        if (ok) {
                                            configuredFormat = autoEvt
                                            refreshConnectionStatus(activeFormat = autoEvt)
                                        }
                                    }
                                    false
                                }
                            }
                            if (drainedByOther) {
                                skipFully(input, payloadLen)
                                continue
                            }
                        } else {
                            activeStreamLastPcmMs = nowMs
                        }

                        val bps = bytesPerSample(formatCode)
                        val stereoFrameBytes = bps * 2
                        if (stereoFrameBytes <= 0) {
                            skipFully(input, payloadLen)
                            continue
                        }

                        var remaining = payloadLen
                        while (remaining > 0) {
                            val chunkBytes = minOf(remaining, DIRECT_BUF_BYTES)
                            input.readFully(heapReadBuf, 0, chunkBytes)
                            remaining -= chunkBytes

                            val wholeFrames = chunkBytes / stereoFrameBytes
                            if (wholeFrames <= 0) continue
                            val validBytes = wholeFrames * stereoFrameBytes

                            // Zero-allocation 20ns primitive JNI check: dynamic TCP backpressure tied to user buffer preset
                            // Leaves ample headroom above large MediaTek MT6991 / ColorOS DeepBuffer bursts (~550-610ms)
                            // while remaining safely below C++ burstMode hardMax (targetMs + 550ms).
                            val targetMs = NativeUsbAudioBridge.getTargetBufferMs().coerceIn(60, 600)
                            val throttleCeilingMs = (targetMs + 420).coerceIn(520, 920).toDouble()
                            var guardSpins = 0
                            while (running.get() && activeStreamSocket === socket && guardSpins < 30) {
                                val bufMs = NativeUsbAudioBridge.getBufferedDurationMs()
                                if (bufMs < throttleCeilingMs) break
                                Thread.sleep(4L)
                                guardSpins++
                            }

                            if (activeStreamSocket !== socket) {
                                continue
                            }

                            directBuf.clear()
                            directBuf.put(heapReadBuf, 0, validBytes)
                            directBuf.flip()

                            NativeUsbAudioBridge.pushCapturedPcmFrames(
                                directBuffer = directBuf,
                                frameCount = wholeFrames,
                                captureFormatCode = formatCode
                            )
                            framesCounter += wholeFrames
                        }

                        val nowElapMs = SystemClock.elapsedRealtime()
                        if (nowElapMs - lastHealthLogMs >= 60_000L) {
                            lastHealthLogMs = nowElapMs
                            val tel = NativeUsbAudioBridge.getTelemetry()
                            if (tel.streaming) {
                                onLog(
                                    1,
                                    "[LSP-HEALTH] SPSC=${"%.1f".format(tel.bufferedMs)}/${tel.targetBufferMs}ms " +
                                        "(min=${"%.1f".format(tel.minBufferedMs)}ms) | " +
                                        "USB(pkts=${tel.packetsSubmitted}, err=${tel.transferErrors}, underrun=${tel.underruns}, maxGap=${"%.1f".format(tel.maxUsbGapMs)}ms) | " +
                                        "drift(+${tel.driftInsertedFrames}/-${tel.driftDroppedFrames}) | peak=${"%.1f".format(tel.peakDbfs)}dBFS"
                                )
                            }
                        }

                        if ((framesCounter and 0x7FFFL) == 0L) {
                            _status.value = _status.value.copy(totalFramesReceived = framesCounter)
                        }
                    }

                    AppleMusicAudioTrackHook.MSG_DIAG_EVENT -> {
                        val detail = readStringPayload(input, payloadLen)
                        val bufMs = NativeUsbAudioBridge.getBufferedDurationMs()
                        if (detail.startsWith("vclk-")) {
                            onLog(
                                1,
                                "[LSP-VCLK] 已无缝接管为 1.0x 虚拟精密时钟直通 ($detail, SPSC=${"%.1f".format(bufMs)}ms)"
                            )
                        } else if (detail.isNotBlank()) {
                            onLog(
                                1,
                                "[LSP-DIAG] $detail (SPSC=${"%.1f".format(bufMs)}ms)"
                            )
                        }
                    }

                    else -> {
                        skipFully(input, payloadLen)
                    }
                }
            }
        } catch (_: EOFException) {
        } catch (e: Exception) {
            if (running.get()) {
                onLog(2, "LSPosed 客户端连接断开: ${e.message}")
            }
        } finally {
            val removed = activeClients.remove(socket)
            if (activeStreamSocket === socket) {
                activeStreamSocket = null
                activeStreamLastPcmMs = 0L
            }
            runCatching { socket.close() }
            if (running.get() && removed != null && removed.pid > 0) {
                val label = removed.packageName.ifBlank { removed.processName }
                onLog(1, "LSPosed 客户端已断开: $label (PID=${removed.pid})")
            }
            refreshConnectionStatus()
        }
    }

    private fun refreshConnectionStatus(activeFormat: LspSourceFormatEvent? = null) {
        val clients = activeClients.values.toList()
        val pids = clients.mapNotNull { it.pid.takeIf { p -> p > 0 } }.toSet()
        val pkgs = clients.mapNotNull { it.packageName.takeIf { s -> s.isNotBlank() } }.toSet()
        val prev = _status.value
        val connected = activeClients.isNotEmpty()
        val ownerInfo = activeStreamSocket?.let { activeClients[it] } ?: clients.lastOrNull()
        val resolvedFormat = activeFormat ?: if (connected) prev.activeFormat else null
        val resolvedPkg = resolvedFormat?.packageName?.takeIf { it.isNotBlank() }
            ?: ownerInfo?.packageName?.takeIf { it.isNotBlank() }
            ?: ""
        val resolvedUid = resolvedFormat?.uid?.takeIf { it > 0 }
            ?: ownerInfo?.uid?.takeIf { it > 0 }
            ?: -1

        _status.value = prev.copy(
            listening = running.get(),
            clientConnected = connected,
            connectedPids = pids,
            connectedPackages = pkgs,
            connectedProcess = ownerInfo?.processName?.ifBlank { resolvedPkg } ?: "",
            activePackageName = if (connected) resolvedPkg else "",
            activeUid = if (connected) resolvedUid else -1,
            activeFormat = resolvedFormat
        )
    }

    private fun readStringPayload(input: DataInputStream, len: Int): String {
        if (len <= 0) return ""
        val buf = ByteArray(len)
        input.readFully(buf)
        return String(buf, StandardCharsets.UTF_8)
    }

    private fun skipFully(input: DataInputStream, len: Int) {
        var rem = len
        val scratch = ByteArray(minOf(rem, 4096))
        while (rem > 0) {
            val n = minOf(rem, scratch.size)
            input.readFully(scratch, 0, n)
            rem -= n
        }
    }

    private fun parseMetaStr(meta: String, key: String, fallback: String): String {
        val prefix = "$key="
        for (part in meta.split(';')) {
            if (part.startsWith(prefix)) {
                return part.removePrefix(prefix)
            }
        }
        return fallback
    }

    private fun parseMetaInt(meta: String, key: String, fallback: Int): Int {
        return parseMetaStr(meta, key, "").toIntOrNull() ?: fallback
    }

    private fun bytesPerSample(formatCode: Int): Int = when (formatCode) {
        NativeUsbAudioBridge.CAPTURE_FMT_S16_LE -> 2
        NativeUsbAudioBridge.CAPTURE_FMT_S24_3LE -> 3
        NativeUsbAudioBridge.CAPTURE_FMT_S32_LE,
        NativeUsbAudioBridge.CAPTURE_FMT_FLOAT32_LE -> 4
        else -> 0
    }

    private fun formatCodeToName(formatCode: Int): String = when (formatCode) {
        NativeUsbAudioBridge.CAPTURE_FMT_S16_LE -> "PCM_16BIT"
        NativeUsbAudioBridge.CAPTURE_FMT_S24_3LE -> "PCM_24BIT_PACKED"
        NativeUsbAudioBridge.CAPTURE_FMT_S32_LE -> "PCM_32BIT"
        NativeUsbAudioBridge.CAPTURE_FMT_FLOAT32_LE -> "PCM_FLOAT"
        else -> "PCM_$formatCode"
    }
}
