package jp.solutus.skydiveremote

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import jp.solutus.skydiveremote.audio.DuplexAudioEngine
import jp.solutus.skydiveremote.network.BonjourDiscovery
import jp.solutus.skydiveremote.network.ConnectionStatus
import jp.solutus.skydiveremote.network.DisconnectReason
import jp.solutus.skydiveremote.network.DiscoveredHost
import jp.solutus.skydiveremote.network.DisplayFrame
import jp.solutus.skydiveremote.network.NetworkConnectivityMonitor
import jp.solutus.skydiveremote.network.ReconnectPolicy
import jp.solutus.skydiveremote.network.SkydiveRelayClient
import jp.solutus.skydiveremote.service.SkydiveForegroundService
import jp.solutus.skydiveremote.tracking.AnnotationState
import jp.solutus.skydiveremote.tracking.FollowMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlin.random.Random

/**
 * Application-scoped shared session holding the WebSocket relay, audio engine, Bonjour discovery,
 * automatic exponential-backoff reconnection, and Foreground Service lifecycle so both the phone UI
 * (MainActivity) and Android Auto / AARE (SkydiveCarAppService) maintain one resilient connection.
 */
class SkydiveSessionRepository(private val appContext: Context) {
    private val prefs = appContext.getSharedPreferences("skydive_remote_prefs", Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val reconnectPolicy = ReconnectPolicy()
    private val audioEngine = DuplexAudioEngine(appContext)
    private val relayClient = SkydiveRelayClient { data, offset, length ->
        audioEngine.playRemotePcmFrame(data, offset, length)
    }
    private val bonjourDiscovery = BonjourDiscovery(appContext)
    private val networkMonitor = NetworkConnectivityMonitor(appContext) {
        scope.launch {
            onNetworkRestored()
        }
    }

    val connectionStatus: StateFlow<ConnectionStatus> = relayClient.status
    val statusMessage: StateFlow<String> = relayClient.statusMessage
    val lastDisconnectReason: StateFlow<DisconnectReason> = relayClient.lastDisconnectReason
    val remoteHostName: StateFlow<String> = relayClient.remoteHostName
    val displayFrame: StateFlow<DisplayFrame?> = relayClient.displayFrame
    val annotationState: StateFlow<AnnotationState> = relayClient.annotationState
    val hostSupportsAnnotations: StateFlow<Boolean> = relayClient.hostSupportsAnnotations
    val fps: StateFlow<Int> = relayClient.fps
    val rttMs: StateFlow<Long?> = relayClient.rttMs
    val micLevel: StateFlow<Float> = audioEngine.micLevel
    val discoveredHosts: StateFlow<List<DiscoveredHost>> = bonjourDiscovery.hosts

    private val _endpointText = MutableStateFlow(prefs.getString("endpoint", "192.168.1.10:8787") ?: "")
    val endpointText: StateFlow<String> = _endpointText.asStateFlow()

    private val _tokenText = MutableStateFlow(prefs.getString("token", "") ?: "")
    val tokenText: StateFlow<String> = _tokenText.asStateFlow()

    private val _reconnectAttempt = MutableStateFlow(0)
    val reconnectAttempt: StateFlow<Int> = _reconnectAttempt.asStateFlow()

    private val _isPttHeld = MutableStateFlow(false)
    val isPttHeld: StateFlow<Boolean> = _isPttHeld.asStateFlow()

    private val _isCarMicActive = MutableStateFlow(false)
    val isCarMicActive: StateFlow<Boolean> = _isCarMicActive.asStateFlow()

    private val _isCarSessionActive = MutableStateFlow(false)
    val isCarSessionActive: StateFlow<Boolean> = _isCarSessionActive.asStateFlow()

    private val _followMode = MutableStateFlow(FollowMode.fromPref(prefs.getString("follow_mode", null)))
    val followMode: StateFlow<FollowMode> = _followMode.asStateFlow()

    private val _isMobilePreset = MutableStateFlow(false)
    val isMobilePreset: StateFlow<Boolean> = _isMobilePreset.asStateFlow()

    private val _isSpeakerMuted = MutableStateFlow(false)
    val isSpeakerMuted: StateFlow<Boolean> = _isSpeakerMuted.asStateFlow()

    private val _actionToast = MutableStateFlow<String?>(null)
    val actionToast: StateFlow<String?> = _actionToast.asStateFlow()

    private var hasMicPermission: Boolean = checkMicPermission()
    private var isPhoneInForeground: Boolean = false
    private var wantsConnected: Boolean = false
    private var reconnectJob: Job? = null
    private var toastJob: Job? = null

    init {
        audioEngine.onPttAudioFrame = { packet ->
            relayClient.sendPttAudioPacket(packet)
        }
        audioEngine.onPttReleasedPacket = {
            relayClient.sendPttReleaseFlush()
        }
        relayClient.onConnected = {
            scope.launch {
                reconnectJob?.cancel()
                reconnectJob = null
                _reconnectAttempt.value = 0
                if (_isMobilePreset.value) {
                    relayClient.sendPreset("mobile")
                }
                syncForegroundService()
            }
        }
        relayClient.onDisconnected = { reason ->
            scope.launch {
                onPttReleased()
                setCarMicStreamingState(false)
                if (reason == DisconnectReason.AUTH_FAILED) {
                    wantsConnected = false
                    reconnectJob?.cancel()
                    reconnectJob = null
                    _reconnectAttempt.value = 0
                    SkydiveForegroundService.stop(appContext)
                    showActionFeedback("認証トークンエラー: 接続設定を確認してください")
                } else if (reconnectPolicy.shouldAutoReconnect(wantsConnected, reason)) {
                    scheduleAutoReconnect()
                } else {
                    syncForegroundService()
                }
            }
        }
        bonjourDiscovery.start()
        networkMonitor.start()
    }

    fun checkMicPermission(): Boolean =
        ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED

    fun onMicPermissionResult(granted: Boolean) {
        hasMicPermission = granted
        if (connectionStatus.value == ConnectionStatus.CONNECTED || wantsConnected) {
            audioEngine.start(
                hasMicPermission = granted,
                startLocalMic = !_isCarSessionActive.value && isPhoneInForeground
            )
            syncForegroundService()
        }
    }

    fun onPhoneForegrounded() {
        isPhoneInForeground = true
        hasMicPermission = checkMicPermission()
        if (wantsConnected) {
            val status = connectionStatus.value
            if (status == ConnectionStatus.DISCONNECTED || status == ConnectionStatus.ERROR) {
                triggerImmediateReconnectIfWanted()
            } else {
                audioEngine.onForegrounded()
            }
            syncForegroundService()
        }
    }

    fun onPhoneBackgrounded() {
        isPhoneInForeground = false
        onPttReleased()
        if (!_isCarSessionActive.value) {
            // Stop idle phone mic capture in background while keeping remote audio playback + FGS alive
            audioEngine.onBackgrounded()
        }
    }

    fun onCarSessionStarted() {
        hasMicPermission = checkMicPermission()
        _isCarSessionActive.value = true
        audioEngine.setCarOutputMode(true)
        connectIfNeeded()
        syncForegroundService()
    }

    fun onCarSessionStopped() {
        _isCarSessionActive.value = false
        setCarMicStreamingState(false)
        audioEngine.setCarOutputMode(false)
        syncForegroundService()
    }

    fun connectIfNeeded() {
        val status = connectionStatus.value
        if (status == ConnectionStatus.CONNECTED || status == ConnectionStatus.CONNECTING) {
            audioEngine.start(
                hasMicPermission = checkMicPermission(),
                startLocalMic = !_isCarSessionActive.value && isPhoneInForeground
            )
            syncForegroundService()
            return
        }
        val saved = _endpointText.value.trim()
        val discovered = discoveredHosts.value.firstOrNull()?.endpoint
        val target = saved.ifEmpty { discovered ?: "" }
        if (target.isNotEmpty()) {
            connect(target)
        }
    }

    fun updateEndpoint(value: String) {
        _endpointText.value = value
    }

    fun updateToken(value: String) {
        _tokenText.value = value
    }

    fun connect(endpointOverride: String? = null) {
        val target = (endpointOverride ?: _endpointText.value).trim()
        _endpointText.value = target
        wantsConnected = true
        reconnectJob?.cancel()
        reconnectJob = null
        _reconnectAttempt.value = 0
        hasMicPermission = checkMicPermission()
        prefs.edit()
            .putString("endpoint", target)
            .putString("token", _tokenText.value.trim())
            .apply()

        audioEngine.start(
            hasMicPermission = hasMicPermission,
            startLocalMic = !_isCarSessionActive.value && isPhoneInForeground
        )
        relayClient.connect(target, _tokenText.value)
        syncForegroundService()
    }

    fun disconnect() {
        wantsConnected = false
        reconnectJob?.cancel()
        reconnectJob = null
        _reconnectAttempt.value = 0
        onPttReleased()
        setCarMicStreamingState(false)
        relayClient.disconnect()
        audioEngine.stop()
        SkydiveForegroundService.stop(appContext)
    }

    private fun scheduleAutoReconnect() {
        if (!wantsConnected) return
        if (reconnectJob?.isActive == true) return

        val attempt = _reconnectAttempt.value
        val jitter = (Random.nextFloat() * 2f) - 1f
        val delayMs = reconnectPolicy.nextDelayMs(attempt, jitterSample = jitter)
        val nextAttemptNumber = attempt + 1
        _reconnectAttempt.value = nextAttemptNumber

        val waitSec = "%.1f".format(delayMs / 1000f)
        relayClient.updateStatusMessage("再接続待機中 (#$nextAttemptNumber · ${waitSec}秒後)...")
        syncForegroundService()

        reconnectJob = scope.launch {
            delay(delayMs)
            reconnectJob = null
            if (!wantsConnected) return@launch
            val status = connectionStatus.value
            if (status == ConnectionStatus.CONNECTED || status == ConnectionStatus.CONNECTING) {
                return@launch
            }
            val target = resolveBestReconnectTarget()
            if (target.isNotEmpty()) {
                relayClient.connect(target, _tokenText.value)
                syncForegroundService()
            }
        }
    }

    private fun onNetworkRestored() {
        if (!wantsConnected) return
        val status = connectionStatus.value
        if (status == ConnectionStatus.CONNECTED || status == ConnectionStatus.CONNECTING) return
        triggerImmediateReconnectIfWanted()
    }

    private fun triggerImmediateReconnectIfWanted() {
        if (!wantsConnected) return
        reconnectJob?.cancel()
        reconnectJob = null
        val target = resolveBestReconnectTarget()
        if (target.isNotEmpty()) {
            relayClient.connect(target, _tokenText.value)
            syncForegroundService()
        }
    }

    private fun resolveBestReconnectTarget(): String {
        val saved = _endpointText.value.trim()
        if (saved.isNotEmpty()) return saved
        return discoveredHosts.value.firstOrNull()?.endpoint.orEmpty()
    }

    private fun syncForegroundService() {
        if (!wantsConnected && !_isCarSessionActive.value) {
            SkydiveForegroundService.stop(appContext)
            return
        }
        val status = connectionStatus.value
        val hostLabel = remoteHostName.value.ifBlank { _endpointText.value.ifBlank { "MacBook" } }
        val (title, body) = when (status) {
            ConnectionStatus.CONNECTED ->
                "Skydive Remote 接続中" to "$hostLabel とリアルタイム音声・画面同期中"

            ConnectionStatus.CONNECTING ->
                "Skydive Remote 接続試行中" to "$hostLabel へ接続しています..."

            ConnectionStatus.DISCONNECTED,
            ConnectionStatus.ERROR -> {
                val attempt = _reconnectAttempt.value
                if (attempt > 0) {
                    "Skydive Remote 自動再接続中" to "通信復帰を待機しています (試行 #$attempt)"
                } else {
                    "Skydive Remote 待機中" to statusMessage.value
                }
            }
        }
        SkydiveForegroundService.startOrUpdate(appContext, title, body)
    }

    fun onPttPressed() {
        if (connectionStatus.value != ConnectionStatus.CONNECTED) return
        if (_isPttHeld.value) return
        _isPttHeld.value = true
        audioEngine.setPttPressed(true)
    }

    fun onPttReleased() {
        if (!_isPttHeld.value) return
        _isPttHeld.value = false
        audioEngine.setPttPressed(false)
    }

    fun setCarMicStreamingState(active: Boolean) {
        val prev = _isCarMicActive.value
        _isCarMicActive.value = active
        audioEngine.setExternalMicActive(active)
        if (!active && prev) {
            relayClient.sendPttReleaseFlush()
        }
    }

    fun sendCarAudioPacket(packetWithHeader0x03: ByteArray, level: Float) {
        if (connectionStatus.value != ConnectionStatus.CONNECTED) return
        relayClient.sendPttAudioPacket(packetWithHeader0x03)
        audioEngine.updateExternalMicLevel(level)
    }

    fun setFallbackPhoneMicStreaming(active: Boolean) {
        if (active) {
            if (connectionStatus.value != ConnectionStatus.CONNECTED) return
            _isCarMicActive.value = true
            audioEngine.start(hasMicPermission = checkMicPermission(), startLocalMic = true)
            audioEngine.setPttPressed(true)
        } else {
            val wasActive = _isCarMicActive.value
            _isCarMicActive.value = false
            if (wasActive) {
                audioEngine.setPttPressed(false)
            }
        }
    }

    fun cycleFollowMode(): FollowMode {
        val next = _followMode.value.next()
        _followMode.value = next
        prefs.edit().putString("follow_mode", next.prefKey).apply()
        val hostNote = if (next.usesAnnotation &&
            connectionStatus.value == ConnectionStatus.CONNECTED &&
            !hostSupportsAnnotations.value
        ) {
            " ※Macホストの更新が必要"
        } else {
            ""
        }
        showActionFeedback(next.toastDescription + hostNote)
        return next
    }

    fun toggleStreamPreset() {
        val nextMobile = !_isMobilePreset.value
        _isMobilePreset.value = nextMobile
        relayClient.sendPreset(if (nextMobile) "mobile" else "lan")
        showActionFeedback(if (nextMobile) "Mobile省帯域に切替" else "LAN高画質に切替")
    }

    fun toggleSpeakerMute() {
        val next = !_isSpeakerMuted.value
        _isSpeakerMuted.value = next
        audioEngine.setSpeakerMuted(next)
        showActionFeedback(if (next) "Mac音声ミュート" else "Mac音声オン")
    }

    fun triggerToggleSkydive(): Boolean {
        if (connectionStatus.value != ConnectionStatus.CONNECTED) {
            showActionFeedback("未接続のため送信できません")
            return false
        }
        relayClient.sendShortcut("toggle_skydive")
        showActionFeedback("⌃Space を送信しました")
        return true
    }

    fun triggerEmergencyStop(): Boolean {
        if (connectionStatus.value != ConnectionStatus.CONNECTED) {
            showActionFeedback("未接続のため送信できません")
            return false
        }
        relayClient.sendShortcut("emergency_stop")
        showActionFeedback("緊急停止 (Esc×2) を送信しました")
        return true
    }

    private fun showActionFeedback(message: String) {
        _actionToast.value = message
        toastJob?.cancel()
        toastJob = scope.launch {
            delay(1800L)
            _actionToast.value = null
        }
    }
}
