package jp.solutus.skydiveremote.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import jp.solutus.skydiveremote.SkydiveApplication
import jp.solutus.skydiveremote.network.ConnectionStatus
import jp.solutus.skydiveremote.network.DiscoveredHost
import jp.solutus.skydiveremote.network.DisplayFrame
import jp.solutus.skydiveremote.tracking.AnnotationState
import jp.solutus.skydiveremote.tracking.FollowMode
import kotlinx.coroutines.flow.StateFlow

class SkydiveRemoteViewModel(application: Application) : AndroidViewModel(application) {
    private val repository = (application as SkydiveApplication).sessionRepository

    val connectionStatus: StateFlow<ConnectionStatus> = repository.connectionStatus
    val statusMessage: StateFlow<String> = repository.statusMessage
    val remoteHostName: StateFlow<String> = repository.remoteHostName
    val displayFrame: StateFlow<DisplayFrame?> = repository.displayFrame
    val annotationState: StateFlow<AnnotationState> = repository.annotationState
    val hostSupportsAnnotations: StateFlow<Boolean> = repository.hostSupportsAnnotations
    val fps: StateFlow<Int> = repository.fps
    val rttMs: StateFlow<Long?> = repository.rttMs
    val micLevel: StateFlow<Float> = repository.micLevel
    val discoveredHosts: StateFlow<List<DiscoveredHost>> = repository.discoveredHosts

    val endpointText: StateFlow<String> = repository.endpointText
    val tokenText: StateFlow<String> = repository.tokenText
    val reconnectAttempt: StateFlow<Int> = repository.reconnectAttempt
    val isPttHeld: StateFlow<Boolean> = repository.isPttHeld
    val followMode: StateFlow<FollowMode> = repository.followMode
    val isMobilePreset: StateFlow<Boolean> = repository.isMobilePreset
    val isSpeakerMuted: StateFlow<Boolean> = repository.isSpeakerMuted
    val actionToast: StateFlow<String?> = repository.actionToast

    fun onMicPermissionResult(granted: Boolean) = repository.onMicPermissionResult(granted)
    fun onAppForegrounded() = repository.onPhoneForegrounded()
    fun onAppBackgrounded() = repository.onPhoneBackgrounded()
    fun updateEndpoint(value: String) = repository.updateEndpoint(value)
    fun updateToken(value: String) = repository.updateToken(value)
    fun connect(endpointOverride: String? = null) = repository.connect(endpointOverride)
    fun disconnect() = repository.disconnect()
    fun onPttPressed() = repository.onPttPressed()
    fun onPttReleased() = repository.onPttReleased()
    fun cycleFollowMode() { repository.cycleFollowMode() }
    fun toggleCursorFollowZoom() { repository.cycleFollowMode() }
    fun toggleStreamPreset() = repository.toggleStreamPreset()
    fun toggleSpeakerMute() = repository.toggleSpeakerMute()
    fun triggerToggleSkydive() { repository.triggerToggleSkydive() }
    fun triggerEmergencyStop() { repository.triggerEmergencyStop() }
}
