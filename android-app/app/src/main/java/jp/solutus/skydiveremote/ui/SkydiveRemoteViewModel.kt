package jp.solutus.skydiveremote.ui

import android.app.Application
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import jp.solutus.skydiveremote.audio.DuplexAudioEngine
import jp.solutus.skydiveremote.network.BonjourDiscovery
import jp.solutus.skydiveremote.network.ConnectionStatus
import jp.solutus.skydiveremote.network.DisplayFrame
import jp.solutus.skydiveremote.network.DiscoveredHost
import jp.solutus.skydiveremote.network.SkydiveRelayClient
import jp.solutus.skydiveremote.tracking.AnnotationState
import jp.solutus.skydiveremote.tracking.FollowMode
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class SkydiveRemoteViewModel(application: Application) : AndroidViewModel(application) {
    private val prefs = application.getSharedPreferences("skydive_remote_prefs", Context.MODE_PRIVATE)

    private val audioEngine = DuplexAudioEngine(application)
    private val relayClient = SkydiveRelayClient { data, offset, length ->
        audioEngine.playRemotePcmFrame(data, offset, length)
    }
    private val bonjourDiscovery = BonjourDiscovery(application)

    val connectionStatus: StateFlow<ConnectionStatus> = relayClient.status
    val statusMessage: StateFlow<String> = relayClient.statusMessage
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

    private val _isPttHeld = MutableStateFlow(false)
    val isPttHeld: StateFlow<Boolean> = _isPttHeld.asStateFlow()

    // Default to annotation-priority + cursor-follow mode derived from height-fit cursor tracking
    private val _followMode = MutableStateFlow(FollowMode.fromPref(prefs.getString("follow_mode", null)))
    val followMode: StateFlow<FollowMode> = _followMode.asStateFlow()

    private val _isMobilePreset = MutableStateFlow(false)
    val isMobilePreset: StateFlow<Boolean> = _isMobilePreset.asStateFlow()

    private val _isSpeakerMuted = MutableStateFlow(false)
    val isSpeakerMuted: StateFlow<Boolean> = _isSpeakerMuted.asStateFlow()

    private val _actionToast = MutableStateFlow<String?>(null)
    val actionToast: StateFlow<String?> = _actionToast.asStateFlow()

    private var hasMicPermission: Boolean = false
    private var wantsConnected: Boolean = false
    private var toastJob: Job? = null

    init {
        audioEngine.onPttAudioFrame = { packet ->
            relayClient.sendPttAudioPacket(packet)
        }
        audioEngine.onPttReleasedPacket = {
            relayClient.sendPttReleaseFlush()
        }
        bonjourDiscovery.start()
    }

    fun onMicPermissionResult(granted: Boolean) {
        hasMicPermission = granted
        if (connectionStatus.value == ConnectionStatus.CONNECTED || wantsConnected) {
            audioEngine.start(hasMicPermission = granted)
        }
    }

    fun onAppForegrounded() {
        if (wantsConnected) {
            val status = connectionStatus.value
            if (status == ConnectionStatus.DISCONNECTED || status == ConnectionStatus.ERROR) {
                connect()
            } else {
                audioEngine.onForegrounded()
            }
        }
    }

    fun onAppBackgrounded() {
        onPttReleased()
        audioEngine.onBackgrounded()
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
        prefs.edit()
            .putString("endpoint", target)
            .putString("token", _tokenText.value.trim())
            .apply()

        audioEngine.start(hasMicPermission = hasMicPermission)
        relayClient.connect(target, _tokenText.value)
    }

    fun disconnect() {
        wantsConnected = false
        onPttReleased()
        relayClient.disconnect()
        audioEngine.stop()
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

    fun cycleFollowMode() {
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
    }

    fun toggleCursorFollowZoom() = cycleFollowMode()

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

    fun triggerToggleSkydive() {
        if (connectionStatus.value != ConnectionStatus.CONNECTED) {
            showActionFeedback("未接続のため送信できません")
            return
        }
        relayClient.sendShortcut("toggle_skydive")
        showActionFeedback("⌃Space を送信しました")
    }

    fun triggerEmergencyStop() {
        if (connectionStatus.value != ConnectionStatus.CONNECTED) {
            showActionFeedback("未接続のため送信できません")
            return
        }
        relayClient.sendShortcut("emergency_stop")
        showActionFeedback("緊急停止 (Esc×2) を送信しました")
    }

    private fun showActionFeedback(message: String) {
        _actionToast.value = message
        toastJob?.cancel()
        toastJob = viewModelScope.launch {
            delay(1800L)
            _actionToast.value = null
        }
    }

    override fun onCleared() {
        super.onCleared()
        bonjourDiscovery.stop()
        relayClient.destroy()
        audioEngine.destroy()
    }
}
