package jp.solutus.skydiveremote

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import jp.solutus.skydiveremote.audio.DuplexAudioEngine
import jp.solutus.skydiveremote.audio.MicInputMode
import jp.solutus.skydiveremote.network.BonjourDiscovery
import jp.solutus.skydiveremote.network.ConnectionProfile
import jp.solutus.skydiveremote.network.ConnectionProfileStore
import jp.solutus.skydiveremote.network.ConnectionStatus
import jp.solutus.skydiveremote.network.DisconnectReason
import jp.solutus.skydiveremote.network.DiscoveredHost
import jp.solutus.skydiveremote.network.DisplayFrame
import jp.solutus.skydiveremote.network.RemoteDisplayInfo
import jp.solutus.skydiveremote.network.RemoteDisplayProtocol
import jp.solutus.skydiveremote.network.NetworkConnectivityMonitor
import jp.solutus.skydiveremote.network.PairingUriParser
import jp.solutus.skydiveremote.network.ReconnectPolicy
import jp.solutus.skydiveremote.network.SkydiveRelayClient
import jp.solutus.skydiveremote.network.StreamQualityMode
import jp.solutus.skydiveremote.service.SkydiveForegroundService
import jp.solutus.skydiveremote.tracking.AnnotationState
import jp.solutus.skydiveremote.tracking.FollowMode
import jp.solutus.skydiveremote.tracking.SharedViewportState
import jp.solutus.skydiveremote.voice.AndroidSpeechDictationEngine
import jp.solutus.skydiveremote.voice.EffectiveVoiceRoute
import jp.solutus.skydiveremote.voice.MacActiveTarget
import jp.solutus.skydiveremote.voice.MicTriggerMode
import jp.solutus.skydiveremote.voice.SkydiveInputMode
import jp.solutus.skydiveremote.voice.VoiceTarget
import jp.solutus.skydiveremote.voice.VoiceTargetRouter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.UUID
import kotlin.random.Random

/**
 * Application-scoped shared session holding the WebSocket relay, audio engine, Bonjour discovery,
 * saved LAN/Tailscale connection profiles, adaptive H.264/JPEG + IMA-ADPCM streaming modes,
 * Hold/Toggle mic trigger control, Skydive live-voice/text routing, expanded zoom state, and Foreground Service.
 */
class SkydiveSessionRepository(private val appContext: Context) {
    private val prefs = appContext.getSharedPreferences("skydive_remote_prefs", Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val profileStore = ConnectionProfileStore(prefs)
    private val reconnectPolicy = ReconnectPolicy()
    private val audioEngine = DuplexAudioEngine(appContext)
    private val speechDictationEngine = AndroidSpeechDictationEngine(appContext)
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
    val hostSupportsRemoteInput: StateFlow<Boolean> = relayClient.hostSupportsRemoteInput
    val hostSupportsH264: StateFlow<Boolean> = relayClient.hostSupportsH264
    val hostSupportsAdpcmAudio: StateFlow<Boolean> = relayClient.hostSupportsAdpcmAudio
    val hostSupportsVoiceTargets: StateFlow<Boolean> = relayClient.hostSupportsVoiceTargets
    val hostSupportsDisplaySelect: StateFlow<Boolean> = relayClient.hostSupportsDisplaySelect
    val remoteDisplays: StateFlow<List<RemoteDisplayInfo>> = relayClient.remoteDisplays
    val activeDisplayId: StateFlow<Long?> = relayClient.activeDisplayId
    val macActiveTarget: StateFlow<MacActiveTarget> = relayClient.macActiveTarget
    val fps: StateFlow<Int> = relayClient.fps
    val rttMs: StateFlow<Long?> = relayClient.rttMs
    val micLevel: StateFlow<Float> = audioEngine.micLevel
    val isBluetoothAudioConnected: StateFlow<Boolean> = audioEngine.isBluetoothAudioConnected
    val discoveredHosts: StateFlow<List<DiscoveredHost>> = bonjourDiscovery.hosts

    private val _savedProfiles = MutableStateFlow(profileStore.listProfiles())
    val savedProfiles: StateFlow<List<ConnectionProfile>> = _savedProfiles.asStateFlow()

    private val _endpointText = MutableStateFlow(prefs.getString("endpoint", "192.168.1.10:8787") ?: "")
    val endpointText: StateFlow<String> = _endpointText.asStateFlow()

    private val _tokenText = MutableStateFlow(prefs.getString("token", "") ?: "")
    val tokenText: StateFlow<String> = _tokenText.asStateFlow()

    private val _reconnectAttempt = MutableStateFlow(0)
    val reconnectAttempt: StateFlow<Int> = _reconnectAttempt.asStateFlow()

    private val _isPttHeld = MutableStateFlow(false)
    val isPttHeld: StateFlow<Boolean> = _isPttHeld.asStateFlow()

    private val _selectedVoiceTarget = MutableStateFlow(
        VoiceTarget.fromPref(prefs.getString("voice_target", null))
    )
    val selectedVoiceTarget: StateFlow<VoiceTarget> = _selectedVoiceTarget.asStateFlow()

    private val _micTriggerMode = MutableStateFlow(
        MicTriggerMode.fromPref(prefs.getString("mic_trigger_mode", null))
    )
    val micTriggerMode: StateFlow<MicTriggerMode> = _micTriggerMode.asStateFlow()

    private val _micInputMode = MutableStateFlow(
        MicInputMode.fromPref(prefs.getString("mic_input_mode", null))
    )
    val micInputMode: StateFlow<MicInputMode> = _micInputMode.asStateFlow()

    private val _skydiveInputMode = MutableStateFlow(
        SkydiveInputMode.fromPref(prefs.getString("skydive_input_mode", null))
    )
    val skydiveInputMode: StateFlow<SkydiveInputMode> = _skydiveInputMode.asStateFlow()

    private val _voiceAutoSubmit = MutableStateFlow(prefs.getBoolean("voice_auto_submit", true))
    val voiceAutoSubmit: StateFlow<Boolean> = _voiceAutoSubmit.asStateFlow()

    private val _isViewportExpanded = MutableStateFlow(false)
    val isViewportExpanded: StateFlow<Boolean> = _isViewportExpanded.asStateFlow()

    private val _sharedViewportState = MutableStateFlow(SharedViewportState())
    val sharedViewportState: StateFlow<SharedViewportState> = _sharedViewportState.asStateFlow()

    private val _sttPartialText = MutableStateFlow("")
    val sttPartialText: StateFlow<String> = _sttPartialText.asStateFlow()

    private var activePttRoute: EffectiveVoiceRoute? = null

    private val _isCarMicActive = MutableStateFlow(false)
    val isCarMicActive: StateFlow<Boolean> = _isCarMicActive.asStateFlow()

    private val _isCarSessionActive = MutableStateFlow(false)
    val isCarSessionActive: StateFlow<Boolean> = _isCarSessionActive.asStateFlow()

    private val _followMode = MutableStateFlow(FollowMode.fromPref(prefs.getString("follow_mode", null)))
    val followMode: StateFlow<FollowMode> = _followMode.asStateFlow()

    private val _isRemoteTouchEnabled = MutableStateFlow(false)
    val isRemoteTouchEnabled: StateFlow<Boolean> = _isRemoteTouchEnabled.asStateFlow()

    private val _streamQualityMode = MutableStateFlow(
        StreamQualityMode.fromPref(prefs.getString("stream_quality_mode", null))
    )
    val streamQualityMode: StateFlow<StreamQualityMode> = _streamQualityMode.asStateFlow()

    private val _isSpeakerMuted = MutableStateFlow(false)
    val isSpeakerMuted: StateFlow<Boolean> = _isSpeakerMuted.asStateFlow()

    private val _actionToast = MutableStateFlow<String?>(null)
    val actionToast: StateFlow<String?> = _actionToast.asStateFlow()

    private var activeAttemptEndpoint: String = _endpointText.value
    private var activeAttemptToken: String = _tokenText.value
    private var hasMicPermission: Boolean = checkMicPermission()
    private var isPhoneInForeground: Boolean = false
    private var wantsConnected: Boolean = false
    private var preferredDisplayId: Long? = prefs.getLong("preferred_display_id", -1L).takeIf { it > 0L }
    private var pendingReconnectDisplayRestore: Boolean = false
    private var reconnectJob: Job? = null
    private var toastJob: Job? = null

    init {
        relayClient.setDesiredQualityMode(_streamQualityMode.value)
        audioEngine.setMicInputMode(_micInputMode.value)
        audioEngine.onPttAudioFrame = { packet ->
            relayClient.sendPttAudioPacket(packet)
        }
        audioEngine.onPttReleasedPacket = {
            relayClient.sendPttReleaseFlush()
        }
        relayClient.onH264HardwareFallback = {
            scope.launch {
                if (_streamQualityMode.value == StreamQualityMode.H264_HARDWARE) {
                    _streamQualityMode.value = StreamQualityMode.AUTO_ADAPTIVE
                    prefs.edit().putString("stream_quality_mode", StreamQualityMode.AUTO_ADAPTIVE.prefKey).apply()
                    relayClient.setDesiredQualityMode(StreamQualityMode.AUTO_ADAPTIVE)
                    showActionFeedback("端末デコーダ制限のため Auto最適化 (JPEG) に自動切替しました")
                }
            }
        }
        relayClient.onDisplayCatalogReceived = { catalog ->
            scope.launch {
                if (pendingReconnectDisplayRestore) {
                    pendingReconnectDisplayRestore = false
                    val targetToRestore = RemoteDisplayProtocol.reconcileSelectionOnReconnect(
                        catalog = catalog,
                        preferredDisplayId = preferredDisplayId
                    )
                    if (targetToRestore != null) {
                        relayClient.sendSelectDisplay(targetToRestore)
                    }
                }
            }
        }
        relayClient.onConnected = {
            scope.launch {
                reconnectJob?.cancel()
                reconnectJob = null
                _reconnectAttempt.value = 0
                pendingReconnectDisplayRestore = (preferredDisplayId != null)
                if (activeAttemptEndpoint.isNotBlank()) {
                    _endpointText.value = activeAttemptEndpoint
                    _tokenText.value = activeAttemptToken
                    val defaultLabel = inferDefaultProfileName(activeAttemptEndpoint)
                    profileStore.recordSuccessfulConnection(
                        endpoint = activeAttemptEndpoint,
                        token = activeAttemptToken,
                        defaultName = defaultLabel,
                        preferMobilePreset = (_streamQualityMode.value == StreamQualityMode.MOBILE_SAVER)
                    )
                    _savedProfiles.value = profileStore.listProfiles()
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

    private fun inferDefaultProfileName(endpoint: String): String {
        val host = endpoint.substringBefore(':').lowercase()
        return when {
            host.startsWith("100.") -> "Tailscale ($endpoint)"
            host.startsWith("192.168.") || host.startsWith("10.") -> "LAN ($endpoint)"
            else -> remoteHostName.value.ifBlank { endpoint }
        }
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

    fun applyPairingUri(rawUri: String): Boolean {
        val parsed = PairingUriParser.parse(rawUri) ?: return false
        val baseLabel = parsed.hostName.ifBlank { "MacBook" }

        parsed.tailscaleEndpoint?.let { tsEndpoint ->
            profileStore.recordSuccessfulConnection(
                endpoint = tsEndpoint,
                token = parsed.token,
                defaultName = "$baseLabel (Tailscale)",
                preferMobilePreset = true,
                nowMs = System.currentTimeMillis() - 1000L
            )
        }

        profileStore.recordSuccessfulConnection(
            endpoint = parsed.primaryEndpoint,
            token = parsed.token,
            defaultName = "$baseLabel (LAN)",
            preferMobilePreset = false
        )
        _savedProfiles.value = profileStore.listProfiles()

        _endpointText.value = parsed.primaryEndpoint
        _tokenText.value = parsed.token
        showActionFeedback("QRペアリング完了: ${parsed.primaryEndpoint} に接続します")
        connect(parsed.primaryEndpoint)
        return true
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
        val candidates = profileStore.orderedFallbackCandidates(
            primaryEndpoint = _endpointText.value.trim(),
            primaryToken = _tokenText.value.trim(),
            profiles = _savedProfiles.value,
            discoveredEndpoints = discoveredHosts.value.map { it.endpoint }
        )
        val first = candidates.firstOrNull()
        if (first != null) {
            _tokenText.value = first.second
            connect(first.first)
        }
    }

    fun updateEndpoint(value: String) {
        _endpointText.value = value
    }

    fun updateToken(value: String) {
        _tokenText.value = value
    }

    fun saveCurrentProfile(customName: String) {
        val ep = _endpointText.value.trim()
        if (ep.isEmpty()) {
            showActionFeedback("保存する接続先IPを入力してください")
            return
        }
        val cleanName = customName.trim().ifEmpty { inferDefaultProfileName(ep) }
        val existing = _savedProfiles.value.firstOrNull {
            it.endpoint.equals(ep, ignoreCase = true)
        }
        val profile = ConnectionProfile(
            id = existing?.id ?: UUID.randomUUID().toString(),
            name = cleanName,
            endpoint = ep,
            token = _tokenText.value.trim(),
            preferMobilePreset = (_streamQualityMode.value == StreamQualityMode.MOBILE_SAVER),
            lastConnectedAtMs = existing?.lastConnectedAtMs ?: System.currentTimeMillis()
        )
        _savedProfiles.value = profileStore.upsert(profile)
        showActionFeedback("プロファイル「$cleanName」を保存しました")
    }

    fun connectToProfile(profile: ConnectionProfile) {
        _endpointText.value = profile.endpoint
        _tokenText.value = profile.token
        if (profile.preferMobilePreset && _streamQualityMode.value != StreamQualityMode.MOBILE_SAVER) {
            _streamQualityMode.value = StreamQualityMode.MOBILE_SAVER
            relayClient.setDesiredQualityMode(StreamQualityMode.MOBILE_SAVER)
        }
        connect(profile.endpoint)
    }

    fun deleteProfile(profileId: String) {
        _savedProfiles.value = profileStore.delete(profileId)
        showActionFeedback("接続プロファイルを削除しました")
    }

    fun connect(endpointOverride: String? = null) {
        val target = (endpointOverride ?: _endpointText.value).trim()
        val token = _tokenText.value.trim()
        _endpointText.value = target
        activeAttemptEndpoint = target
        activeAttemptToken = token
        wantsConnected = true
        reconnectJob?.cancel()
        reconnectJob = null
        _reconnectAttempt.value = 0
        hasMicPermission = checkMicPermission()
        prefs.edit()
            .putString("endpoint", target)
            .putString("token", token)
            .apply()

        audioEngine.start(
            hasMicPermission = hasMicPermission,
            startLocalMic = !_isCarSessionActive.value && isPhoneInForeground
        )
        relayClient.connect(target, token, _streamQualityMode.value)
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

        val candidate = resolveReconnectCandidate(nextAttemptNumber)
        val candidateLabel = candidate?.first ?: _endpointText.value
        val waitSec = "%.1f".format(delayMs / 1000f)
        relayClient.updateStatusMessage("再接続待機 (#$nextAttemptNumber · $candidateLabel · ${waitSec}秒後)...")
        syncForegroundService()

        reconnectJob = scope.launch {
            delay(delayMs)
            reconnectJob = null
            if (!wantsConnected) return@launch
            val status = connectionStatus.value
            if (status == ConnectionStatus.CONNECTED || status == ConnectionStatus.CONNECTING) {
                return@launch
            }
            val nextCandidate = resolveReconnectCandidate(nextAttemptNumber)
            if (nextCandidate != null) {
                activeAttemptEndpoint = nextCandidate.first
                activeAttemptToken = nextCandidate.second
                relayClient.connect(nextCandidate.first, nextCandidate.second, _streamQualityMode.value)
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
        val candidate = resolveReconnectCandidate(_reconnectAttempt.value + 1)
        if (candidate != null) {
            activeAttemptEndpoint = candidate.first
            activeAttemptToken = candidate.second
            relayClient.connect(candidate.first, candidate.second, _streamQualityMode.value)
            syncForegroundService()
        }
    }

    private fun resolveReconnectCandidate(attemptNumber: Int): Pair<String, String>? {
        val candidates = profileStore.orderedFallbackCandidates(
            primaryEndpoint = _endpointText.value.trim(),
            primaryToken = _tokenText.value.trim(),
            profiles = _savedProfiles.value,
            discoveredEndpoints = discoveredHosts.value.map { it.endpoint }
        )
        if (candidates.isEmpty()) return null
        val idx = ((attemptNumber - 1).coerceAtLeast(0)) % candidates.size
        return candidates[idx]
    }

    private fun syncForegroundService() {
        if (!wantsConnected && !_isCarSessionActive.value) {
            SkydiveForegroundService.stop(appContext)
            return
        }
        val status = connectionStatus.value
        val hostLabel = remoteHostName.value.ifBlank { activeAttemptEndpoint.ifBlank { "MacBook" } }
        val (title, body) = when (status) {
            ConnectionStatus.CONNECTED ->
                "Skydive Remote 接続中" to "$hostLabel (${_streamQualityMode.value.badgeLabel})"

            ConnectionStatus.CONNECTING ->
                "Skydive Remote 接続試行中" to "$hostLabel へ接続しています..."

            ConnectionStatus.DISCONNECTED,
            ConnectionStatus.ERROR -> {
                val attempt = _reconnectAttempt.value
                if (attempt > 0) {
                    "Skydive Remote 自動再接続中" to "LAN/Tailscale 候補を自動試行中 (#$attempt)"
                } else {
                    "Skydive Remote 待機中" to statusMessage.value
                }
            }
        }
        SkydiveForegroundService.startOrUpdate(appContext, title, body)
    }

    fun selectVoiceTarget(target: VoiceTarget) {
        if (_selectedVoiceTarget.value == target) return
        if (_isPttHeld.value) {
            onPttReleased()
        }
        _selectedVoiceTarget.value = target
        prefs.edit().putString("voice_target", target.wireKey).apply()
        showActionFeedback("送信先: ${target.label}（${target.description}）")
    }

    fun cycleVoiceTarget() {
        selectVoiceTarget(_selectedVoiceTarget.value.next())
    }

    fun selectMicInputMode(mode: MicInputMode) {
        if (_micInputMode.value == mode) return
        if (mode == MicInputMode.MUTE && _isPttHeld.value) {
            onPttReleased()
        }
        _micInputMode.value = mode
        prefs.edit().putString("mic_input_mode", mode.prefKey).apply()
        audioEngine.setMicInputMode(mode)
        showActionFeedback("マイク入力: ${mode.label}（${mode.description}）")
    }

    fun cycleMicInputMode() {
        selectMicInputMode(_micInputMode.value.next(isBluetoothAudioConnected.value))
    }

    fun toggleMicTriggerMode() {
        if (_isPttHeld.value) {
            onPttReleased()
        }
        val next = _micTriggerMode.value.next()
        _micTriggerMode.value = next
        prefs.edit().putString("mic_trigger_mode", next.prefKey).apply()
        showActionFeedback(next.toastDescription)
    }

    fun toggleSkydiveInputMode() {
        if (_isPttHeld.value) {
            onPttReleased()
        }
        val next = _skydiveInputMode.value.next()
        _skydiveInputMode.value = next
        prefs.edit().putString("skydive_input_mode", next.prefKey).apply()
        showActionFeedback(next.toastDescription)
    }

    fun toggleVoiceAutoSubmit() {
        val next = !_voiceAutoSubmit.value
        _voiceAutoSubmit.value = next
        prefs.edit().putBoolean("voice_auto_submit", next).apply()
        showActionFeedback(if (next) "Enter自動送信: ON" else "Enter自動送信: OFF（入力のみ）")
    }

    fun toggleViewportExpanded() {
        setViewportExpanded(!_isViewportExpanded.value)
    }

    fun setViewportExpanded(expanded: Boolean) {
        if (_isViewportExpanded.value == expanded) return
        _isViewportExpanded.value = expanded
        _sharedViewportState.value = _sharedViewportState.value.copy(isViewportExpanded = expanded)
        showActionFeedback(if (expanded) "画面拡大表示モード（ピンチ・ダブルタップで最大6倍拡大）" else "標準分割モードに戻りました")
    }

    fun updatePhoneViewportState(
        manualScale: Float,
        focusNormX: Float,
        focusNormY: Float,
        phoneEffectiveScale: Float
    ) {
        val next = SharedViewportState(
            manualScale = manualScale,
            focusNormX = focusNormX.coerceIn(0f, 1f),
            focusNormY = focusNormY.coerceIn(0f, 1f),
            phoneEffectiveScale = phoneEffectiveScale.coerceAtLeast(1f),
            isViewportExpanded = _isViewportExpanded.value
        )
        if (_sharedViewportState.value != next) {
            _sharedViewportState.value = next
        }
    }

    fun setZoomDetailWanted(wanted: Boolean) {
        relayClient.setZoomDetailWanted(wanted)
    }

    fun onMicToggleTapped() {
        if (connectionStatus.value != ConnectionStatus.CONNECTED) return
        if (_isPttHeld.value) {
            onPttReleased()
        } else {
            onPttPressed()
        }
    }

    fun onPttPressed() {
        if (connectionStatus.value != ConnectionStatus.CONNECTED) return
        if (_micInputMode.value == MicInputMode.MUTE) {
            showActionFeedback("マイクが消音中です（上部ステータスから解除）")
            return
        }
        if (_isPttHeld.value) return
        val route = VoiceTargetRouter.resolve(
            selected = _selectedVoiceTarget.value,
            macTarget = macActiveTarget.value,
            skydiveInputMode = _skydiveInputMode.value
        )
        val isToggleMode = (_micTriggerMode.value == MicTriggerMode.TOGGLE)
        activePttRoute = route
        _isPttHeld.value = true

        when (route) {
            is EffectiveVoiceRoute.SkydiveAudio -> {
                _sttPartialText.value = ""
                relayClient.sendPttStart(
                    target = route.wireTarget,
                    autoSubmit = _voiceAutoSubmit.value,
                    autoMute = true
                )
                audioEngine.setPttPressed(true)
            }

            is EffectiveVoiceRoute.TextDictation -> {
                _sttPartialText.value = ""
                audioEngine.suspendMicForSpeechRecognizer(suspended = true)
                val targetWire = route.wireTarget
                val targetDisplay = route.displayTargetName
                val submit = _voiceAutoSubmit.value
                speechDictationEngine.startListening(
                    continuousUntilStopped = isToggleMode,
                    onPartial = { partial ->
                        scope.launch { _sttPartialText.value = partial }
                    },
                    onRmsLevel = { level ->
                        audioEngine.updateExternalMicLevel(level)
                    },
                    onFinal = { finalText ->
                        scope.launch {
                            _isPttHeld.value = false
                            activePttRoute = null
                            _sttPartialText.value = ""
                            audioEngine.suspendMicForSpeechRecognizer(
                                suspended = false,
                                resumeLocalMic = isPhoneInForeground && !_isCarSessionActive.value
                            )
                            if (connectionStatus.value == ConnectionStatus.CONNECTED) {
                                relayClient.sendVoiceText(targetWire, finalText, submit)
                                val preview = if (finalText.length > 22) finalText.take(22) + "…" else finalText
                                showActionFeedback("$targetDisplay へ送信: 「$preview」")
                            }
                        }
                    },
                    onError = { message ->
                        scope.launch {
                            _isPttHeld.value = false
                            activePttRoute = null
                            _sttPartialText.value = ""
                            audioEngine.suspendMicForSpeechRecognizer(
                                suspended = false,
                                resumeLocalMic = isPhoneInForeground && !_isCarSessionActive.value
                            )
                            showActionFeedback(message)
                        }
                    }
                )
            }
        }
    }

    fun onPttReleased() {
        if (!_isPttHeld.value) return
        _isPttHeld.value = false
        val route = activePttRoute
        activePttRoute = null
        when (route) {
            is EffectiveVoiceRoute.TextDictation -> {
                speechDictationEngine.stopAndFinalize()
            }
            else -> {
                audioEngine.setPttPressed(false)
            }
        }
    }

    fun setCarMicStreamingState(
        active: Boolean,
        target: String? = null,
        autoSubmit: Boolean = _voiceAutoSubmit.value
    ) {
        val prev = _isCarMicActive.value
        _isCarMicActive.value = active
        audioEngine.setExternalMicActive(active)
        if (active && !prev) {
            val wireTarget = target ?: _selectedVoiceTarget.value.wireKey
            relayClient.sendPttStart(
                target = wireTarget,
                autoSubmit = autoSubmit,
                autoMute = true
            )
        } else if (!active && prev) {
            relayClient.sendPttReleaseFlush()
        }
    }

    fun sendCarAudioPacket(packetWithHeader0x03: ByteArray, level: Float) {
        if (connectionStatus.value != ConnectionStatus.CONNECTED) return
        relayClient.sendPttAudioPacket(packetWithHeader0x03)
        audioEngine.updateExternalMicLevel(level)
    }

    fun setFallbackPhoneMicStreaming(
        active: Boolean,
        target: String? = null,
        autoSubmit: Boolean = _voiceAutoSubmit.value
    ) {
        if (active) {
            if (connectionStatus.value != ConnectionStatus.CONNECTED) return
            _isCarMicActive.value = true
            val wireTarget = target ?: _selectedVoiceTarget.value.wireKey
            relayClient.sendPttStart(
                target = wireTarget,
                autoSubmit = autoSubmit,
                autoMute = true
            )
            audioEngine.setMicInputMode(_micInputMode.value)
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

    fun toggleRemoteTouchMode() {
        val next = !_isRemoteTouchEnabled.value
        _isRemoteTouchEnabled.value = next
        showActionFeedback(
            if (next) "タッチ操作オン（1本指=クリック/スクロール · 2本指ピンチ=拡大）"
            else "タッチ操作オフ（視点パン・ピンチズーム・ダブルタップ拡大）"
        )
    }

    fun sendRemoteClick(normX: Float, normY: Float, rightButton: Boolean = false, clicks: Int = 1) {
        if (connectionStatus.value != ConnectionStatus.CONNECTED) return
        relayClient.sendRemoteClick(normX, normY, rightButton, clicks)
    }

    fun sendRemoteScroll(dx: Int, dy: Int, normX: Float? = null, normY: Float? = null) {
        if (connectionStatus.value != ConnectionStatus.CONNECTED) return
        relayClient.sendRemoteScroll(dx, dy, normX, normY)
    }

    fun sendRemoteText(text: String, submitReturn: Boolean) {
        if (connectionStatus.value != ConnectionStatus.CONNECTED) {
            showActionFeedback("未接続のためテキストを送信できません")
            return
        }
        relayClient.sendRemoteText(text, submitReturn)
        showActionFeedback("テキストを送信しました")
    }

    fun sendRemoteKey(keyName: String) {
        if (connectionStatus.value != ConnectionStatus.CONNECTED) {
            showActionFeedback("未接続のためキーを送信できません")
            return
        }
        relayClient.sendRemoteKey(keyName)
    }

    fun cycleStreamQualityMode(): StreamQualityMode {
        val canUseH264 = (connectionStatus.value != ConnectionStatus.CONNECTED) || hostSupportsH264.value
        val next = _streamQualityMode.value.next(hostSupportsH264 = canUseH264)
        _streamQualityMode.value = next
        prefs.edit().putString("stream_quality_mode", next.prefKey).apply()
        relayClient.setDesiredQualityMode(next)
        showActionFeedback(next.toastDescription)
        syncForegroundService()
        return next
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
        showActionFeedback("⌃Space (Skydive表示切替) を送信しました")
        return true
    }

    fun triggerToggleSkydiveMic(): Boolean {
        if (connectionStatus.value != ConnectionStatus.CONNECTED) {
            showActionFeedback("未接続のため送信できません")
            return false
        }
        relayClient.sendShortcut("toggle_voice")
        showActionFeedback("Skydive マイク切替 (⌘D) を送信しました")
        return true
    }

    fun triggerEmergencyStop(): Boolean {
        if (connectionStatus.value != ConnectionStatus.CONNECTED) {
            showActionFeedback("未接続のため送信できません")
            return false
        }
        relayClient.sendShortcut("emergency_stop")
        showActionFeedback("緊急停止 (⇧⌘.) を送信しました")
        return true
    }

    fun selectRemoteDisplay(displayId: Long) {
        if (connectionStatus.value != ConnectionStatus.CONNECTED) {
            showActionFeedback("未接続のため画面を切り替えられません")
            return
        }
        preferredDisplayId = displayId
        prefs.edit().putLong("preferred_display_id", displayId).apply()
        pendingReconnectDisplayRestore = false
        relayClient.sendSelectDisplay(displayId)
        val picked = remoteDisplays.value.firstOrNull { it.id == displayId }
        val label = picked?.name ?: "Display $displayId"
        showActionFeedback("表示画面を切替: $label")
    }

    fun cycleRemoteDisplay() {
        val nextId = RemoteDisplayProtocol.nextDisplayIdToCycle(
            displays = remoteDisplays.value,
            activeDisplayId = activeDisplayId.value
        ) ?: return
        selectRemoteDisplay(nextId)
    }

    fun refreshRemoteDisplays() {
        if (connectionStatus.value != ConnectionStatus.CONNECTED) return
        relayClient.sendListDisplays()
        showActionFeedback("Macの画面一覧を更新しました")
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
