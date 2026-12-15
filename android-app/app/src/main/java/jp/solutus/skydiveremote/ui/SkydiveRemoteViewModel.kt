package jp.solutus.skydiveremote.ui

import android.app.Application
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import jp.solutus.skydiveremote.audio.DuplexAudioEngine
import jp.solutus.skydiveremote.network.BonjourDiscovery
import jp.solutus.skydiveremote.network.ConnectionStatus
import jp.solutus.skydiveremote.network.DisplayFrame
import jp.solutus.skydiveremote.network.DiscoveredHost
import jp.solutus.skydiveremote.network.SkydiveRelayClient
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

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

    private val _cursorFollowZoom = MutableStateFlow(false)
    val cursorFollowZoom: StateFlow<Boolean> = _cursorFollowZoom.asStateFlow()

    private val _isMobilePreset = MutableStateFlow(false)
    val isMobilePreset: StateFlow<Boolean> = _isMobilePreset.asStateFlow()

    private val _isSpeakerMuted = MutableStateFlow(false)
    val isSpeakerMuted: StateFlow<Boolean> = _isSpeakerMuted.asStateFlow()

    private val _autoToggleVoiceOnPtt = MutableStateFlow(prefs.getBoolean("auto_cmd_d", false))
    val autoToggleVoiceOnPtt: StateFlow<Boolean> = _autoToggleVoiceOnPtt.asStateFlow()

    private var hasMicPermission: Boolean = false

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
        if (connectionStatus.value == ConnectionStatus.CONNECTED) {
            audioEngine.stop()
            audioEngine.start(hasMicPermission = granted)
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
        prefs.edit()
            .putString("endpoint", target)
            .putString("token", _tokenText.value.trim())
            .apply()

        audioEngine.start(hasMicPermission = hasMicPermission)
        relayClient.connect(target, _tokenText.value)
    }

    fun disconnect() {
        onPttReleased()
        relayClient.disconnect()
        audioEngine.stop()
    }

    fun onPttPressed() {
        if (connectionStatus.value != ConnectionStatus.CONNECTED) return
        if (_isPttHeld.value) return
        _isPttHeld.value = true
        if (_autoToggleVoiceOnPtt.value) {
            relayClient.sendShortcut("toggle_voice")
        }
        audioEngine.setPttPressed(true)
    }

    fun onPttReleased() {
        if (!_isPttHeld.value) return
        _isPttHeld.value = false
        audioEngine.setPttPressed(false)
        if (_autoToggleVoiceOnPtt.value) {
            relayClient.sendShortcut("toggle_voice")
        }
    }

    fun toggleCursorFollowZoom() {
        _cursorFollowZoom.value = !_cursorFollowZoom.value
    }

    fun toggleStreamPreset() {
        val nextMobile = !_isMobilePreset.value
        _isMobilePreset.value = nextMobile
        relayClient.sendPreset(if (nextMobile) "mobile" else "lan")
    }

    fun toggleSpeakerMute() {
        val next = !_isSpeakerMuted.value
        _isSpeakerMuted.value = next
        audioEngine.setSpeakerMuted(next)
    }

    fun setAutoToggleVoiceOnPtt(enabled: Boolean) {
        _autoToggleVoiceOnPtt.value = enabled
        prefs.edit().putBoolean("auto_cmd_d", enabled).apply()
    }

    fun triggerToggleVoice() = relayClient.sendShortcut("toggle_voice")
    fun triggerToggleSkydive() = relayClient.sendShortcut("toggle_skydive")
    fun triggerEmergencyStop() = relayClient.sendShortcut("emergency_stop")

    override fun onCleared() {
        super.onCleared()
        bonjourDiscovery.stop()
        relayClient.destroy()
        audioEngine.destroy()
    }
}
