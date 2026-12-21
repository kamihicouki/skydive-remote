package jp.solutus.skydiveremote.network

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import jp.solutus.skydiveremote.audio.ImaAdpcmCodec
import jp.solutus.skydiveremote.tracking.AnnotationState
import jp.solutus.skydiveremote.video.H264VideoDecoder
import jp.solutus.skydiveremote.voice.MacActiveTarget
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.json.JSONObject
import java.net.InetAddress
import java.net.Socket
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.net.SocketFactory

data class DisplayFrame(
    val bitmap: ImageBitmap,
    val androidBitmap: Bitmap,
    val cursorX: Float, // Normalized 0f..1f
    val cursorY: Float, // Normalized 0f..1f
    val timestampMs: Long
)

enum class ConnectionStatus {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
    ERROR
}

class SkydiveRelayClient(
    private val onRemoteAudioFrame: (data: ByteArray, offset: Int, length: Int) -> Unit
) {
    private class TcpNoDelaySocketFactory : SocketFactory() {
        private val delegate = getDefault()

        private fun configure(socket: Socket): Socket {
            try {
                socket.tcpNoDelay = true
            } catch (_: Exception) {
            }
            return socket
        }

        override fun createSocket(): Socket = configure(delegate.createSocket())
        override fun createSocket(host: String, port: Int): Socket = configure(delegate.createSocket(host, port))
        override fun createSocket(host: String, port: Int, localHost: InetAddress, localPort: Int): Socket =
            configure(delegate.createSocket(host, port, localHost, localPort))
        override fun createSocket(host: InetAddress, port: Int): Socket = configure(delegate.createSocket(host, port))
        override fun createSocket(address: InetAddress, port: Int, localAddress: InetAddress, localPort: Int): Socket =
            configure(delegate.createSocket(address, port, localAddress, localPort))
    }

    private data class RawVideoPacket(
        val bytes: ByteArray,
        val cursorX: Float,
        val cursorY: Float
    )

    private data class RawH264Packet(
        val bytes: ByteArray,
        val isKeyframe: Boolean,
        val cursorX: Float,
        val cursorY: Float
    )

    var onConnected: (() -> Unit)? = null
    var onDisconnected: ((DisconnectReason) -> Unit)? = null
    var onH264HardwareFallback: (() -> Unit)? = null
    var onDisplayCatalogReceived: ((RemoteDisplayCatalog) -> Unit)? = null

    private val clientScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val okHttpClient = OkHttpClient.Builder()
        .socketFactory(TcpNoDelaySocketFactory())
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .pingInterval(10, TimeUnit.SECONDS)
        .build()

    @Volatile
    private var webSocket: WebSocket? = null
    private var pingJob: Job? = null
    private var authToken: String = ""
    @Volatile
    private var desiredQualityMode: StreamQualityMode = StreamQualityMode.AUTO_ADAPTIVE
    @Volatile
    private var zoomDetailWanted: Boolean = false

    private val adpcmEncodeLock = Any()
    private val adpcmDecodeLock = Any()
    private val pttAdpcmEncoder = ImaAdpcmCodec.Encoder()
    private val systemAdpcmDecoder = ImaAdpcmCodec.Decoder()
    private val h264Decoder = H264VideoDecoder(outputConfig = Bitmap.Config.RGB_565) {
        onH264HardwareFallback?.invoke()
    }

    // Conflated channel for independent JPEG frames
    private val videoDecodeChannel = Channel<RawVideoPacket>(Channel.CONFLATED)
    // Ordered bounded queue for H.264 inter-frame P-frames with explicit overflow IDR recovery
    private val h264DecodeChannel = Channel<RawH264Packet>(capacity = 32)
    private val queuedH264Frames = AtomicInteger(0)

    private val _status = MutableStateFlow(ConnectionStatus.DISCONNECTED)
    val status: StateFlow<ConnectionStatus> = _status.asStateFlow()

    private val _statusMessage = MutableStateFlow("未接続")
    val statusMessage: StateFlow<String> = _statusMessage.asStateFlow()

    private val _lastDisconnectReason = MutableStateFlow(DisconnectReason.NONE)
    val lastDisconnectReason: StateFlow<DisconnectReason> = _lastDisconnectReason.asStateFlow()

    private val _remoteHostName = MutableStateFlow("")
    val remoteHostName: StateFlow<String> = _remoteHostName.asStateFlow()

    private val _displayFrame = MutableStateFlow<DisplayFrame?>(null)
    val displayFrame: StateFlow<DisplayFrame?> = _displayFrame.asStateFlow()

    private val _annotationState = MutableStateFlow(AnnotationState.Inactive)
    val annotationState: StateFlow<AnnotationState> = _annotationState.asStateFlow()

    private val _hostSupportsAnnotations = MutableStateFlow(false)
    val hostSupportsAnnotations: StateFlow<Boolean> = _hostSupportsAnnotations.asStateFlow()

    private val _hostSupportsRemoteInput = MutableStateFlow(false)
    val hostSupportsRemoteInput: StateFlow<Boolean> = _hostSupportsRemoteInput.asStateFlow()

    private val _hostSupportsAdpcmAudio = MutableStateFlow(false)
    val hostSupportsAdpcmAudio: StateFlow<Boolean> = _hostSupportsAdpcmAudio.asStateFlow()

    private val _hostSupportsH264 = MutableStateFlow(false)
    val hostSupportsH264: StateFlow<Boolean> = _hostSupportsH264.asStateFlow()

    private val _hostSupportsVoiceTargets = MutableStateFlow(false)
    val hostSupportsVoiceTargets: StateFlow<Boolean> = _hostSupportsVoiceTargets.asStateFlow()

    private val _hostSupportsSkydiveMicCtrl = MutableStateFlow(false)
    val hostSupportsSkydiveMicCtrl: StateFlow<Boolean> = _hostSupportsSkydiveMicCtrl.asStateFlow()

    private val _hostSupportsZoomDetail = MutableStateFlow(false)
    val hostSupportsZoomDetail: StateFlow<Boolean> = _hostSupportsZoomDetail.asStateFlow()

    private val _hostSupportsDisplaySelect = MutableStateFlow(false)
    val hostSupportsDisplaySelect: StateFlow<Boolean> = _hostSupportsDisplaySelect.asStateFlow()

    private val _remoteDisplays = MutableStateFlow<List<RemoteDisplayInfo>>(emptyList())
    val remoteDisplays: StateFlow<List<RemoteDisplayInfo>> = _remoteDisplays.asStateFlow()

    private val _activeDisplayId = MutableStateFlow<Long?>(null)
    val activeDisplayId: StateFlow<Long?> = _activeDisplayId.asStateFlow()

    private val _macActiveTarget = MutableStateFlow(MacActiveTarget.Unknown)
    val macActiveTarget: StateFlow<MacActiveTarget> = _macActiveTarget.asStateFlow()

    private val _fps = MutableStateFlow(0)
    val fps: StateFlow<Int> = _fps.asStateFlow()

    private val _rttMs = MutableStateFlow<Long?>(null)
    val rttMs: StateFlow<Long?> = _rttMs.asStateFlow()

    private var fpsFrameCounter = 0
    private var fpsWindowStartMs = System.currentTimeMillis()

    init {
        clientScope.launch {
            val bitmapOptions = BitmapFactory.Options().apply {
                inPreferredConfig = Bitmap.Config.RGB_565
            }
            for (packet in videoDecodeChannel) {
                val bmp = BitmapFactory.decodeByteArray(
                    packet.bytes,
                    5,
                    packet.bytes.size - 5,
                    bitmapOptions
                ) ?: continue
                publishDecodedBitmap(bmp, packet.cursorX, packet.cursorY)
            }
        }

        clientScope.launch {
            for (packet in h264DecodeChannel) {
                queuedH264Frames.decrementAndGet()
                val bmp = h264Decoder.decodeFrame(
                    annexBData = packet.bytes,
                    offset = 6,
                    length = packet.bytes.size - 6,
                    isKeyframe = packet.isKeyframe
                ) ?: continue
                publishDecodedBitmap(bmp, packet.cursorX, packet.cursorY)
            }
        }
    }

    private fun publishDecodedBitmap(bmp: Bitmap, cursorX: Float, cursorY: Float) {
        val now = System.currentTimeMillis()
        _displayFrame.value = DisplayFrame(
            bitmap = bmp.asImageBitmap(),
            androidBitmap = bmp,
            cursorX = cursorX,
            cursorY = cursorY,
            timestampMs = now
        )
        recordRenderedFrameTick(now)
    }

    private fun recordRenderedFrameTick(now: Long) {
        fpsFrameCounter++
        val elapsed = now - fpsWindowStartMs
        if (elapsed >= 1000L) {
            _fps.value = ((fpsFrameCounter * 1000L) / elapsed).toInt()
            fpsFrameCounter = 0
            fpsWindowStartMs = now
        }
    }

    fun setDesiredQualityMode(mode: StreamQualityMode) {
        desiredQualityMode = mode
        if (!mode.useH264) {
            h264Decoder.reset()
        }
        if (_status.value == ConnectionStatus.CONNECTED) {
            sendNegotiatedStreamConfig()
        }
    }

    fun setZoomDetailWanted(wanted: Boolean) {
        if (zoomDetailWanted == wanted) return
        zoomDetailWanted = wanted
        if (_status.value == ConnectionStatus.CONNECTED && _hostSupportsZoomDetail.value) {
            sendNegotiatedStreamConfig()
        }
    }

    fun updateStatusMessage(message: String) {
        _statusMessage.value = message
    }

    fun connect(endpointInput: String, token: String = "", qualityMode: StreamQualityMode = desiredQualityMode) {
        closeActiveSocketQuietly()
        desiredQualityMode = qualityMode
        authToken = token.trim()
        synchronized(adpcmEncodeLock) { pttAdpcmEncoder.reset() }
        synchronized(adpcmDecodeLock) { systemAdpcmDecoder.reset() }
        h264Decoder.reset()

        val trimmed = endpointInput.trim()
        if (trimmed.isEmpty()) {
            _lastDisconnectReason.value = DisconnectReason.USER_DISCONNECT
            _status.value = ConnectionStatus.ERROR
            _statusMessage.value = "MacBookのIPアドレスを入力してください"
            return
        }

        val wsUrl = when {
            trimmed.startsWith("ws://") || trimmed.startsWith("wss://") -> trimmed
            trimmed.contains(":") -> "ws://$trimmed"
            else -> "ws://$trimmed:8787"
        }

        _lastDisconnectReason.value = DisconnectReason.NONE
        _status.value = ConnectionStatus.CONNECTING
        _statusMessage.value = "接続中: $wsUrl"

        val request = try {
            Request.Builder().url(wsUrl).build()
        } catch (e: Exception) {
            _lastDisconnectReason.value = DisconnectReason.USER_DISCONNECT
            _status.value = ConnectionStatus.ERROR
            _statusMessage.value = "URL形式エラー: ${e.message}"
            return
        }

        webSocket = okHttpClient.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(ws: WebSocket, response: Response) {
                if (ws !== this@SkydiveRelayClient.webSocket) return
                _lastDisconnectReason.value = DisconnectReason.NONE
                _status.value = ConnectionStatus.CONNECTED
                _statusMessage.value = "接続済み"
                _annotationState.value = AnnotationState.Inactive
                _hostSupportsAnnotations.value = false
                _hostSupportsRemoteInput.value = false
                _hostSupportsAdpcmAudio.value = false
                _hostSupportsH264.value = false
                _hostSupportsVoiceTargets.value = false
                _hostSupportsSkydiveMicCtrl.value = false
                _hostSupportsZoomDetail.value = false
                _hostSupportsDisplaySelect.value = false
                _remoteDisplays.value = emptyList()
                _activeDisplayId.value = null
                _macActiveTarget.value = MacActiveTarget.Unknown
                fpsFrameCounter = 0
                fpsWindowStartMs = System.currentTimeMillis()

                if (authToken.isNotEmpty()) {
                    val authMsg = JSONObject().apply {
                        put("type", "auth")
                        put("token", authToken)
                    }
                    ws.send(authMsg.toString())
                }

                startPingLoop()
                onConnected?.invoke()
            }

            override fun onMessage(ws: WebSocket, bytes: ByteString) {
                if (ws !== this@SkydiveRelayClient.webSocket) return
                val raw = bytes.toByteArray()
                if (raw.isEmpty()) return

                when (raw[0].toInt() and 0xFF) {
                    0x01 -> {
                        if (raw.size > 5) {
                            val cxRaw = ((raw[1].toInt() and 0xFF) shl 8) or (raw[2].toInt() and 0xFF)
                            val cyRaw = ((raw[3].toInt() and 0xFF) shl 8) or (raw[4].toInt() and 0xFF)
                            videoDecodeChannel.trySend(
                                RawVideoPacket(
                                    bytes = raw,
                                    cursorX = (cxRaw / 65535f).coerceIn(0f, 1f),
                                    cursorY = (cyRaw / 65535f).coerceIn(0f, 1f)
                                )
                            )
                        }
                    }

                    0x02 -> {
                        if (raw.size > 1) {
                            onRemoteAudioFrame(raw, 1, raw.size - 1)
                        }
                    }

                    0x05 -> {
                        if (raw.size >= 5) {
                            val cxRaw = ((raw[1].toInt() and 0xFF) shl 8) or (raw[2].toInt() and 0xFF)
                            val cyRaw = ((raw[3].toInt() and 0xFF) shl 8) or (raw[4].toInt() and 0xFF)
                            val cur = _displayFrame.value
                            if (cur != null) {
                                val now = System.currentTimeMillis()
                                _displayFrame.value = cur.copy(
                                    cursorX = (cxRaw / 65535f).coerceIn(0f, 1f),
                                    cursorY = (cyRaw / 65535f).coerceIn(0f, 1f),
                                    timestampMs = now
                                )
                            }
                        }
                    }

                    0x06 -> {
                        if (raw.size > 6) {
                            val isKeyframe = (raw[1].toInt() and 0x01) != 0
                            val cxRaw = ((raw[2].toInt() and 0xFF) shl 8) or (raw[3].toInt() and 0xFF)
                            val cyRaw = ((raw[4].toInt() and 0xFF) shl 8) or (raw[5].toInt() and 0xFF)
                            enqueueH264Packet(
                                RawH264Packet(
                                    bytes = raw,
                                    isKeyframe = isKeyframe,
                                    cursorX = (cxRaw / 65535f).coerceIn(0f, 1f),
                                    cursorY = (cyRaw / 65535f).coerceIn(0f, 1f)
                                )
                            )
                        }
                    }

                    0x07 -> {
                        if (raw.size > 1 + ImaAdpcmCodec.BLOCK_HEADER_SIZE) {
                            val pcmBytes = synchronized(adpcmDecodeLock) {
                                systemAdpcmDecoder.decodeToPcmBytes(raw, 1, raw.size - 1)
                            }
                            if (pcmBytes.isNotEmpty()) {
                                onRemoteAudioFrame(pcmBytes, 0, pcmBytes.size)
                            }
                        }
                    }
                }
            }

            override fun onMessage(ws: WebSocket, text: String) {
                if (ws !== this@SkydiveRelayClient.webSocket) return
                try {
                    val json = JSONObject(text)
                    when (json.optString("type")) {
                        "hello" -> {
                            _remoteHostName.value = json.optString("host", "MacBook")
                            val caps = json.optJSONArray("capabilities")
                            var supportsAnn = false
                            var supportsInput = false
                            var supportsAdpcm = false
                            var supportsH264 = false
                            var supportsVoiceTargets = false
                            var supportsSkydiveMicCtrl = false
                            var supportsZoomDetail = false
                            var supportsDisplaySelect = false
                            if (caps != null) {
                                for (i in 0 until caps.length()) {
                                    when (caps.optString(i)) {
                                        "annotation_v1" -> supportsAnn = true
                                        "remote_input_v1" -> supportsInput = true
                                        "adpcm_audio_v1" -> supportsAdpcm = true
                                        "h264_v1" -> supportsH264 = true
                                        "voice_targets_v1" -> supportsVoiceTargets = true
                                        "skydive_mic_ctrl_v1" -> supportsSkydiveMicCtrl = true
                                        "zoom_detail_v1" -> supportsZoomDetail = true
                                        RemoteDisplayProtocol.CAPABILITY_DISPLAY_SELECT_V1 -> supportsDisplaySelect = true
                                    }
                                }
                            }
                            _hostSupportsAnnotations.value = supportsAnn
                            _hostSupportsRemoteInput.value = supportsInput
                            _hostSupportsAdpcmAudio.value = supportsAdpcm
                            _hostSupportsH264.value = supportsH264
                            _hostSupportsVoiceTargets.value = supportsVoiceTargets
                            _hostSupportsSkydiveMicCtrl.value = supportsSkydiveMicCtrl
                            _hostSupportsZoomDetail.value = supportsZoomDetail
                            _hostSupportsDisplaySelect.value = supportsDisplaySelect

                            val authRequired = json.optBoolean("authRequired", false)
                            if (authRequired) {
                                if (authToken.isEmpty()) {
                                    handleAuthFailure(ws, "認証トークンが必要です（接続設定で入力）")
                                } else {
                                    val authMsg = JSONObject().apply {
                                        put("type", "auth")
                                        put("token", authToken)
                                    }
                                    ws.send(authMsg.toString())
                                }
                            } else {
                                sendNegotiatedStreamConfig()
                            }
                        }

                        "auth_ok" -> {
                            _statusMessage.value = "接続済み (認証OK)"
                            sendNegotiatedStreamConfig()
                        }

                        "auth_error" -> {
                            val msg = json.optString("message", "認証トークンが一致しません")
                            handleAuthFailure(ws, msg)
                        }

                        "displays" -> {
                            val catalog = RemoteDisplayProtocol.parseDisplaysMessage(json)
                            if (catalog != null) {
                                val previousActive = _activeDisplayId.value
                                _remoteDisplays.value = catalog.displays
                                _activeDisplayId.value = catalog.activeDisplayId
                                if (previousActive != null && catalog.activeDisplayId != null && previousActive != catalog.activeDisplayId) {
                                    h264Decoder.reset()
                                    requestRemoteKeyframe()
                                }
                                onDisplayCatalogReceived?.invoke(catalog)
                            }
                        }

                        "active_target" -> {
                            _macActiveTarget.value = MacActiveTarget(
                                resolved = json.optString("resolved", "skydive"),
                                route = json.optString("route", "skydive_audio"),
                                appName = json.optString("appName", ""),
                                windowTitle = json.optString("windowTitle", ""),
                                hasTextInput = json.optBoolean("hasTextInput", false),
                                skydiveVisible = json.optBoolean("skydiveVisible", false),
                                skydiveOverlayState = json.optString("skydiveOverlayState", "hidden"),
                                skydiveMicState = json.optString("skydiveMicState", "unknown")
                            )
                        }

                        "annotation" -> {
                            val active = json.optBoolean("active", false)
                            if (active) {
                                _annotationState.value = AnnotationState(
                                    active = true,
                                    centerX = json.optDouble("x", 0.5).toFloat().coerceIn(0f, 1f),
                                    centerY = json.optDouble("y", 0.5).toFloat().coerceIn(0f, 1f),
                                    width = json.optDouble("w", 0.1).toFloat().coerceIn(0f, 1f),
                                    height = json.optDouble("h", 0.1).toFloat().coerceIn(0f, 1f),
                                    source = json.optString("source", "overlay_pixels"),
                                    updatedAtMs = System.currentTimeMillis()
                                )
                            } else {
                                _annotationState.value = AnnotationState.Inactive
                            }
                        }

                        "pong" -> {
                            val sentTs = json.optLong("ts", 0L)
                            if (sentTs > 0L) {
                                _rttMs.value = (System.currentTimeMillis() - sentTs).coerceAtLeast(1L)
                            }
                        }

                        "error" -> {
                            _statusMessage.value = json.optString("message", "サーバーエラー")
                        }
                    }
                } catch (_: Exception) {
                }
            }

            override fun onClosing(ws: WebSocket, code: Int, reason: String) {
                ws.close(1000, null)
            }

            override fun onClosed(ws: WebSocket, code: Int, reason: String) {
                if (ws !== this@SkydiveRelayClient.webSocket) return
                pingJob?.cancel()
                this@SkydiveRelayClient.webSocket = null
                if (_lastDisconnectReason.value == DisconnectReason.AUTH_FAILED) return

                _lastDisconnectReason.value = DisconnectReason.REMOTE_CLOSED
                _status.value = ConnectionStatus.DISCONNECTED
                _statusMessage.value = "切断されました"
                resetStreamMetrics()
                onDisconnected?.invoke(DisconnectReason.REMOTE_CLOSED)
            }

            override fun onFailure(ws: WebSocket, t: Throwable, response: Response?) {
                if (ws !== this@SkydiveRelayClient.webSocket) return
                pingJob?.cancel()
                this@SkydiveRelayClient.webSocket = null
                if (_lastDisconnectReason.value == DisconnectReason.AUTH_FAILED) return

                _lastDisconnectReason.value = DisconnectReason.TRANSIENT_NETWORK_ERROR
                _status.value = ConnectionStatus.ERROR
                _statusMessage.value = "通信エラー: ${t.localizedMessage ?: "接続失敗"}"
                resetStreamMetrics()
                onDisconnected?.invoke(DisconnectReason.TRANSIENT_NETWORK_ERROR)
            }
        })
    }

    private fun enqueueH264Packet(packet: RawH264Packet) {
        if (queuedH264Frames.get() > 20) {
            while (h264DecodeChannel.tryReceive().isSuccess) {
                queuedH264Frames.decrementAndGet()
            }
            h264Decoder.reset()
            requestRemoteKeyframe()
            if (!packet.isKeyframe) return
        }
        if (h264DecodeChannel.trySend(packet).isSuccess) {
            queuedH264Frames.incrementAndGet()
        } else {
            h264Decoder.reset()
            requestRemoteKeyframe()
        }
    }

    fun sendNegotiatedStreamConfig() {
        val ws = webSocket ?: return
        if (_status.value != ConnectionStatus.CONNECTED) return
        val mode = desiredQualityMode
        val enableH264 = mode.useH264 && _hostSupportsH264.value
        if (enableH264) {
            h264Decoder.reset()
        }

        if (_hostSupportsAdpcmAudio.value || _hostSupportsH264.value) {
            val config = JSONObject().apply {
                put("type", "stream_config")
                put("cursorOnly", true)
                put("adpcmAudio", _hostSupportsAdpcmAudio.value)
                put("videoCodec", if (enableH264) "h264" else "jpeg")
                put("preset", mode.wirePreset)
                put("zoomDetail", zoomDetailWanted && mode != StreamQualityMode.MOBILE_SAVER)
                if (authToken.isNotEmpty()) put("token", authToken)
            }
            ws.send(config.toString())
        } else {
            val fallbackPreset = if (mode == StreamQualityMode.MOBILE_SAVER) "mobile" else "lan"
            sendPreset(fallbackPreset)
        }
    }

    fun requestRemoteKeyframe() {
        val payload = JSONObject().apply {
            put("type", "request_keyframe")
            if (authToken.isNotEmpty()) put("token", authToken)
        }
        webSocket?.send(payload.toString())
    }

    fun sendSelectDisplay(displayId: Long) {
        val ws = webSocket ?: return
        if (_status.value != ConnectionStatus.CONNECTED || !_hostSupportsDisplaySelect.value) return
        if (displayId <= 0L) return
        h264Decoder.reset()
        ws.send(RemoteDisplayProtocol.buildSelectDisplayMessage(displayId = displayId, token = authToken))
    }

    fun sendListDisplays() {
        val ws = webSocket ?: return
        if (_status.value != ConnectionStatus.CONNECTED || !_hostSupportsDisplaySelect.value) return
        ws.send(RemoteDisplayProtocol.buildListDisplaysMessage(token = authToken))
    }

    private fun handleAuthFailure(ws: WebSocket, message: String) {
        pingJob?.cancel()
        if (this.webSocket === ws) {
            this.webSocket = null
        }
        _lastDisconnectReason.value = DisconnectReason.AUTH_FAILED
        _status.value = ConnectionStatus.ERROR
        _statusMessage.value = message
        resetStreamMetrics()
        runCatching { ws.close(1008, "Auth failed") }
        onDisconnected?.invoke(DisconnectReason.AUTH_FAILED)
    }

    private fun closeActiveSocketQuietly() {
        pingJob?.cancel()
        pingJob = null
        val old = webSocket
        webSocket = null
        old?.close(1000, "Reconnect")
    }

    private fun resetStreamMetrics() {
        _annotationState.value = AnnotationState.Inactive
        _hostSupportsAnnotations.value = false
        _hostSupportsRemoteInput.value = false
        _hostSupportsAdpcmAudio.value = false
        _hostSupportsH264.value = false
        _hostSupportsVoiceTargets.value = false
        _hostSupportsSkydiveMicCtrl.value = false
        _hostSupportsZoomDetail.value = false
        _hostSupportsDisplaySelect.value = false
        _remoteDisplays.value = emptyList()
        _activeDisplayId.value = null
        _macActiveTarget.value = MacActiveTarget.Unknown
        _fps.value = 0
        _rttMs.value = null
    }

    fun disconnect() {
        closeActiveSocketQuietly()
        h264Decoder.reset()
        _lastDisconnectReason.value = DisconnectReason.USER_DISCONNECT
        _status.value = ConnectionStatus.DISCONNECTED
        _statusMessage.value = "未接続"
        resetStreamMetrics()
    }

    fun sendPttStart(target: String = "skydive", autoSubmit: Boolean = true, autoMute: Boolean = true) {
        val ws = webSocket ?: return
        if (_status.value != ConnectionStatus.CONNECTED) return
        val payload = JSONObject().apply {
            put("type", "ptt_start")
            put("target", target)
            put("autoSubmit", autoSubmit)
            put("autoMute", autoMute)
            if (authToken.isNotEmpty()) put("token", authToken)
        }
        ws.send(payload.toString())
    }

    fun sendVoiceText(target: String, text: String, submit: Boolean) {
        val ws = webSocket ?: return
        if (_status.value != ConnectionStatus.CONNECTED || text.isEmpty()) return
        if (_hostSupportsVoiceTargets.value) {
            val payload = JSONObject().apply {
                put("type", "voice_text")
                put("target", target)
                put("text", text)
                put("submit", submit)
                if (authToken.isNotEmpty()) put("token", authToken)
            }
            ws.send(payload.toString())
        } else {
            sendRemoteText(text, submit)
        }
    }

    fun sendPttAudioPacket(packetWithHeader0x03: ByteArray) {
        val ws = webSocket ?: return
        if (_status.value != ConnectionStatus.CONNECTED) return
        if (ws.queueSize() > 65_536L) return

        if (_hostSupportsAdpcmAudio.value &&
            packetWithHeader0x03.size > 1 &&
            packetWithHeader0x03[0] == 0x03.toByte()
        ) {
            val adpcmPacket = synchronized(adpcmEncodeLock) {
                pttAdpcmEncoder.encodeToWirePacket(
                    pcmS16LE = packetWithHeader0x03,
                    offset = 1,
                    lengthBytes = packetWithHeader0x03.size - 1,
                    packetType = ImaAdpcmCodec.PACKET_TYPE_PTT_AUDIO
                )
            }
            if (adpcmPacket.isNotEmpty()) {
                ws.send(adpcmPacket.toByteString(0, adpcmPacket.size))
                return
            }
        }

        ws.send(packetWithHeader0x03.toByteString(0, packetWithHeader0x03.size))
    }

    fun sendPttReleaseFlush() {
        val ws = webSocket ?: return
        if (_status.value != ConnectionStatus.CONNECTED) return
        synchronized(adpcmEncodeLock) { pttAdpcmEncoder.reset() }
        val flush = byteArrayOf(0x04)
        ws.send(flush.toByteString())
    }

    fun sendShortcut(action: String) {
        val payload = JSONObject().apply {
            put("type", "shortcut")
            put("action", action)
            if (authToken.isNotEmpty()) put("token", authToken)
        }
        webSocket?.send(payload.toString())
    }

    fun sendPreset(mode: String) {
        val payload = JSONObject().apply {
            put("type", "preset")
            put("mode", mode)
            if (authToken.isNotEmpty()) put("token", authToken)
        }
        webSocket?.send(payload.toString())
    }

    fun sendRemoteClick(normX: Float, normY: Float, rightButton: Boolean = false, clicks: Int = 1) {
        val payload = JSONObject().apply {
            put("type", "input")
            put("action", "click")
            put("x", normX.coerceIn(0f, 1f).toDouble())
            put("y", normY.coerceIn(0f, 1f).toDouble())
            put("button", if (rightButton) "right" else "left")
            put("clicks", clicks.coerceIn(1, 3))
            if (authToken.isNotEmpty()) put("token", authToken)
        }
        webSocket?.send(payload.toString())
    }

    fun sendRemoteScroll(dx: Int, dy: Int, normX: Float? = null, normY: Float? = null) {
        val payload = JSONObject().apply {
            put("type", "input")
            put("action", "scroll")
            put("dx", dx)
            put("dy", dy)
            normX?.let { put("x", it.coerceIn(0f, 1f).toDouble()) }
            normY?.let { put("y", it.coerceIn(0f, 1f).toDouble()) }
            if (authToken.isNotEmpty()) put("token", authToken)
        }
        webSocket?.send(payload.toString())
    }

    fun sendRemoteText(text: String, submitReturn: Boolean) {
        if (text.isEmpty()) return
        val payload = JSONObject().apply {
            put("type", "input")
            put("action", "text")
            put("text", text)
            put("submit", submitReturn)
            if (authToken.isNotEmpty()) put("token", authToken)
        }
        webSocket?.send(payload.toString())
    }

    fun sendRemoteKey(keyName: String) {
        if (keyName.isBlank()) return
        val payload = JSONObject().apply {
            put("type", "input")
            put("action", "key")
            put("key", keyName.trim())
            if (authToken.isNotEmpty()) put("token", authToken)
        }
        webSocket?.send(payload.toString())
    }

    private fun startPingLoop() {
        pingJob?.cancel()
        pingJob = clientScope.launch {
            while (isActive && _status.value == ConnectionStatus.CONNECTED) {
                val ping = JSONObject().apply {
                    put("type", "ping")
                    put("ts", System.currentTimeMillis())
                    _rttMs.value?.let { put("rtt", it) }
                }
                webSocket?.send(ping.toString())
                delay(2000L)
            }
        }
    }

    fun destroy() {
        disconnect()
        h264Decoder.release()
        videoDecodeChannel.close()
        h264DecodeChannel.close()
        clientScope.cancel()
    }
}
