package jp.solutus.skydiveremote.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import jp.solutus.skydiveremote.SkydiveApplication
import jp.solutus.skydiveremote.audio.MicInputMode
import jp.solutus.skydiveremote.network.ConnectionProfile
import jp.solutus.skydiveremote.network.ConnectionStatus
import jp.solutus.skydiveremote.network.DiscoveredHost
import jp.solutus.skydiveremote.network.DisplayFrame
import jp.solutus.skydiveremote.network.RemoteDisplayInfo
import jp.solutus.skydiveremote.network.StreamQualityMode
import jp.solutus.skydiveremote.tracking.AnnotationState
import jp.solutus.skydiveremote.tracking.FollowMode
import jp.solutus.skydiveremote.voice.MacActiveTarget
import jp.solutus.skydiveremote.voice.MicTriggerMode
import jp.solutus.skydiveremote.voice.SkydiveInputMode
import jp.solutus.skydiveremote.voice.VoiceTarget
import kotlinx.coroutines.flow.StateFlow

class SkydiveRemoteViewModel(application: Application) : AndroidViewModel(application) {
    private val repository = (application as SkydiveApplication).sessionRepository

    val connectionStatus: StateFlow<ConnectionStatus> = repository.connectionStatus
    val statusMessage: StateFlow<String> = repository.statusMessage
    val remoteHostName: StateFlow<String> = repository.remoteHostName
    val displayFrame: StateFlow<DisplayFrame?> = repository.displayFrame
    val annotationState: StateFlow<AnnotationState> = repository.annotationState
    val hostSupportsAnnotations: StateFlow<Boolean> = repository.hostSupportsAnnotations
    val hostSupportsRemoteInput: StateFlow<Boolean> = repository.hostSupportsRemoteInput
    val hostSupportsH264: StateFlow<Boolean> = repository.hostSupportsH264
    val hostSupportsAdpcmAudio: StateFlow<Boolean> = repository.hostSupportsAdpcmAudio
    val hostSupportsDisplaySelect: StateFlow<Boolean> = repository.hostSupportsDisplaySelect
    val remoteDisplays: StateFlow<List<RemoteDisplayInfo>> = repository.remoteDisplays
    val activeDisplayId: StateFlow<Long?> = repository.activeDisplayId
    val fps: StateFlow<Int> = repository.fps
    val rttMs: StateFlow<Long?> = repository.rttMs
    val micLevel: StateFlow<Float> = repository.micLevel
    val discoveredHosts: StateFlow<List<DiscoveredHost>> = repository.discoveredHosts
    val savedProfiles: StateFlow<List<ConnectionProfile>> = repository.savedProfiles

    val endpointText: StateFlow<String> = repository.endpointText
    val tokenText: StateFlow<String> = repository.tokenText
    val reconnectAttempt: StateFlow<Int> = repository.reconnectAttempt
    val isPttHeld: StateFlow<Boolean> = repository.isPttHeld
    val selectedVoiceTarget: StateFlow<VoiceTarget> = repository.selectedVoiceTarget
    val micTriggerMode: StateFlow<MicTriggerMode> = repository.micTriggerMode
    val micInputMode: StateFlow<MicInputMode> = repository.micInputMode
    val isBluetoothAudioConnected: StateFlow<Boolean> = repository.isBluetoothAudioConnected
    val skydiveInputMode: StateFlow<SkydiveInputMode> = repository.skydiveInputMode
    val voiceAutoSubmit: StateFlow<Boolean> = repository.voiceAutoSubmit
    val isViewportExpanded: StateFlow<Boolean> = repository.isViewportExpanded
    val macActiveTarget: StateFlow<MacActiveTarget> = repository.macActiveTarget
    val sttPartialText: StateFlow<String> = repository.sttPartialText
    val followMode: StateFlow<FollowMode> = repository.followMode
    val isRemoteTouchEnabled: StateFlow<Boolean> = repository.isRemoteTouchEnabled
    val streamQualityMode: StateFlow<StreamQualityMode> = repository.streamQualityMode
    val isSpeakerMuted: StateFlow<Boolean> = repository.isSpeakerMuted
    val actionToast: StateFlow<String?> = repository.actionToast

    fun onMicPermissionResult(granted: Boolean) = repository.onMicPermissionResult(granted)
    fun onAppForegrounded() = repository.onPhoneForegrounded()
    fun onAppBackgrounded() = repository.onPhoneBackgrounded()
    fun updateEndpoint(value: String) = repository.updateEndpoint(value)
    fun updateToken(value: String) = repository.updateToken(value)
    fun saveCurrentProfile(name: String) = repository.saveCurrentProfile(name)
    fun connectToProfile(profile: ConnectionProfile) = repository.connectToProfile(profile)
    fun deleteProfile(profileId: String) = repository.deleteProfile(profileId)
    fun connect(endpointOverride: String? = null) = repository.connect(endpointOverride)
    fun disconnect() = repository.disconnect()
    fun selectVoiceTarget(target: VoiceTarget) = repository.selectVoiceTarget(target)
    fun cycleVoiceTarget() = repository.cycleVoiceTarget()
    fun toggleMicTriggerMode() = repository.toggleMicTriggerMode()
    fun selectMicInputMode(mode: MicInputMode) = repository.selectMicInputMode(mode)
    fun cycleMicInputMode() = repository.cycleMicInputMode()
    fun toggleSkydiveInputMode() = repository.toggleSkydiveInputMode()
    fun toggleVoiceAutoSubmit() = repository.toggleVoiceAutoSubmit()
    fun toggleViewportExpanded() = repository.toggleViewportExpanded()
    fun setViewportExpanded(expanded: Boolean) = repository.setViewportExpanded(expanded)
    fun setZoomDetailWanted(wanted: Boolean) = repository.setZoomDetailWanted(wanted)
    fun updatePhoneViewportState(
        manualScale: Float,
        focusNormX: Float,
        focusNormY: Float,
        phoneEffectiveScale: Float
    ) = repository.updatePhoneViewportState(manualScale, focusNormX, focusNormY, phoneEffectiveScale)
    fun onMicToggleTapped() = repository.onMicToggleTapped()
    fun onPttPressed() = repository.onPttPressed()
    fun onPttReleased() = repository.onPttReleased()
    fun cycleFollowMode() { repository.cycleFollowMode() }
    fun toggleCursorFollowZoom() { repository.cycleFollowMode() }
    fun toggleRemoteTouchMode() = repository.toggleRemoteTouchMode()
    fun sendRemoteClick(normX: Float, normY: Float, rightButton: Boolean = false, clicks: Int = 1) =
        repository.sendRemoteClick(normX, normY, rightButton, clicks)
    fun sendRemoteScroll(dx: Int, dy: Int, normX: Float? = null, normY: Float? = null) =
        repository.sendRemoteScroll(dx, dy, normX, normY)
    fun sendRemoteText(text: String, submitReturn: Boolean) =
        repository.sendRemoteText(text, submitReturn)
    fun sendRemoteKey(keyName: String) = repository.sendRemoteKey(keyName)
    fun cycleStreamQualityMode() { repository.cycleStreamQualityMode() }
    fun selectRemoteDisplay(displayId: Long) = repository.selectRemoteDisplay(displayId)
    fun cycleRemoteDisplay() = repository.cycleRemoteDisplay()
    fun refreshRemoteDisplays() = repository.refreshRemoteDisplays()
    fun toggleSpeakerMute() = repository.toggleSpeakerMute()
    fun triggerToggleSkydive() { repository.triggerToggleSkydive() }
    fun triggerToggleSkydiveMic() { repository.triggerToggleSkydiveMic() }
    fun triggerEmergencyStop() { repository.triggerEmergencyStop() }
}
