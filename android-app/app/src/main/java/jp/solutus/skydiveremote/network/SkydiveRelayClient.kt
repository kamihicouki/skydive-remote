package jp.solutus.skydiveremote.network

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import jp.solutus.skydiveremote.tracking.AnnotationState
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

    var onConnected: (() -> Unit)? = null
    var onDisconnected: ((DisconnectReason) -> Unit)? = null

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

    // Conflated channel guarantees stale frames are dropped immediately if decoder falls behind
    private val videoDecodeChannel = Channel<RawVideoPacket>(Channel.CONFLATED)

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

                val now = System.currentTimeMillis()
                _displayFrame.value = DisplayFrame(
                    bitmap = bmp.asImageBitmap(),
                    androidBitmap = bmp,
                    cursorX = packet.cursorX,
                    cursorY = packet.cursorY,
                    timestampMs = now
                )

                fpsFrameCounter++
                val elapsed = now - fpsWindowStartMs
                if (elapsed >= 1000L) {
                    _fps.value = ((fpsFrameCounter * 1000L) / elapsed).toInt()
                    fpsFrameCounter = 0
                    fpsWindowStartMs = now
                }
            }
        }
    }

    fun updateStatusMessage(message: String) {
        _statusMessage.value = message
    }

    fun connect(endpointInput: String, token: String = "") {
        closeActiveSocketQuietly()
        authToken = token.trim()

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
                            if (caps != null) {
                                for (i in 0 until caps.length()) {
                                    when (caps.optString(i)) {
                                        "annotation_v1" -> supportsAnn = true
                                        "remote_input_v1" -> supportsInput = true
                                    }
                                }
                            }
                            _hostSupportsAnnotations.value = supportsAnn
                            _hostSupportsRemoteInput.value = supportsInput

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
                            }
                        }

                        "auth_ok" -> {
                            _statusMessage.value = "接続済み (認証OK)"
                        }

                        "auth_error" -> {
                            val msg = json.optString("message", "認証トークンが一致しません")
                            handleAuthFailure(ws, msg)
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
        _fps.value = 0
        _rttMs.value = null
    }

    fun disconnect() {
        closeActiveSocketQuietly()
        _lastDisconnectReason.value = DisconnectReason.USER_DISCONNECT
        _status.value = ConnectionStatus.DISCONNECTED
        _statusMessage.value = "未接続"
        resetStreamMetrics()
    }

    fun sendPttAudioPacket(packetWithHeader0x03: ByteArray) {
        val ws = webSocket ?: return
        if (_status.value != ConnectionStatus.CONNECTED) return
        if (ws.queueSize() > 65_536L) return
        ws.send(packetWithHeader0x03.toByteString(0, packetWithHeader0x03.size))
    }

    fun sendPttReleaseFlush() {
        val ws = webSocket ?: return
        if (_status.value != ConnectionStatus.CONNECTED) return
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
                }
                webSocket?.send(ping.toString())
                delay(2000L)
            }
        }
    }

    fun destroy() {
        disconnect()
        videoDecodeChannel.close()
        clientScope.cancel()
    }
}
