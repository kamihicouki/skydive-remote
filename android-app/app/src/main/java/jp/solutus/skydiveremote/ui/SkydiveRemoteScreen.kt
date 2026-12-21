package jp.solutus.skydiveremote.ui

import android.content.res.Configuration
import android.view.HapticFeedbackConstants
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import jp.solutus.skydiveremote.audio.MicInputMode
import jp.solutus.skydiveremote.network.ConnectionStatus
import jp.solutus.skydiveremote.network.RemoteDisplayInfo
import jp.solutus.skydiveremote.network.StreamQualityMode
import jp.solutus.skydiveremote.tracking.AnnotationState
import jp.solutus.skydiveremote.tracking.FollowMode
import jp.solutus.skydiveremote.voice.MacActiveTarget
import jp.solutus.skydiveremote.voice.MicTriggerMode
import jp.solutus.skydiveremote.voice.SkydiveInputMode
import jp.solutus.skydiveremote.voice.VoiceTarget
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

/**
 * Skydive Remote v1.0 — "Less, but better" (Dieter Rams × Massimo Vignelli)
 *
 * Resting portrait view exposes ONLY 3 calm elements:
 *   1. Full-bleed unobtrusive Mac display viewport
 *   2. One quiet monochrome signal line (opens unified Instrument Sheet; quick-cycles mic input)
 *   3. Tactile Voice & Touch deck (matte touch pad + single convex Braun-style voice button,
 *      flanked by subtle `⌘` on-demand precision rail toggle and `拡大` viewport toggle)
 */
@Composable
fun SkydiveRemoteScreen(
    viewModel: SkydiveRemoteViewModel,
    hasMicPermission: Boolean,
    onRequestMicPermission: () -> Unit
) {
    val status by viewModel.connectionStatus.collectAsState()
    val statusMessage by viewModel.statusMessage.collectAsState()
    val remoteHostName by viewModel.remoteHostName.collectAsState()
    val displayFrame by viewModel.displayFrame.collectAsState()
    val annotationState by viewModel.annotationState.collectAsState()
    val fps by viewModel.fps.collectAsState()
    val rttMs by viewModel.rttMs.collectAsState()
    val micLevel by viewModel.micLevel.collectAsState()
    val discoveredHosts by viewModel.discoveredHosts.collectAsState()
    val savedProfiles by viewModel.savedProfiles.collectAsState()
    val endpointText by viewModel.endpointText.collectAsState()
    val tokenText by viewModel.tokenText.collectAsState()
    val reconnectAttempt by viewModel.reconnectAttempt.collectAsState()
    val isPttHeld by viewModel.isPttHeld.collectAsState()
    val selectedVoiceTarget by viewModel.selectedVoiceTarget.collectAsState()
    val micTriggerMode by viewModel.micTriggerMode.collectAsState()
    val micInputMode by viewModel.micInputMode.collectAsState()
    val isBluetoothAudioConnected by viewModel.isBluetoothAudioConnected.collectAsState()
    val skydiveInputMode by viewModel.skydiveInputMode.collectAsState()
    val voiceAutoSubmit by viewModel.voiceAutoSubmit.collectAsState()
    val isViewportExpanded by viewModel.isViewportExpanded.collectAsState()
    val macActiveTarget by viewModel.macActiveTarget.collectAsState()
    val sttPartialText by viewModel.sttPartialText.collectAsState()
    val followMode by viewModel.followMode.collectAsState()
    val isRemoteTouchEnabled by viewModel.isRemoteTouchEnabled.collectAsState()
    val streamQualityMode by viewModel.streamQualityMode.collectAsState()
    val isSpeakerMuted by viewModel.isSpeakerMuted.collectAsState()
    val actionToast by viewModel.actionToast.collectAsState()
    val hostSupportsDisplaySelect by viewModel.hostSupportsDisplaySelect.collectAsState()
    val remoteDisplays by viewModel.remoteDisplays.collectAsState()
    val activeDisplayId by viewModel.activeDisplayId.collectAsState()

    val view = LocalView.current
    val configuration = LocalConfiguration.current
    val isLandscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

    var showConnectionSheet by rememberSaveable { mutableStateOf(true) }
    var showInstrumentSheet by rememberSaveable { mutableStateOf(false) }
    var showPrecisionRail by rememberSaveable { mutableStateOf(false) }
    var showQuickTextDialog by rememberSaveable { mutableStateOf(false) }
    var clockNowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }

    // Virtual cursor position (0..1) for the matte thumb trackpad
    var trackpadCursorX by remember { mutableFloatStateOf(0.5f) }
    var trackpadCursorY by remember { mutableFloatStateOf(0.5f) }

    LaunchedEffect(displayFrame?.cursorX, displayFrame?.cursorY) {
        displayFrame?.let { frame ->
            if (frame.cursorX in 0f..1f) trackpadCursorX = frame.cursorX
            if (frame.cursorY in 0f..1f) trackpadCursorY = frame.cursorY
        }
    }

    LaunchedEffect(displayFrame?.timestampMs, annotationState.updatedAtMs, annotationState.active) {
        clockNowMs = System.currentTimeMillis()
        if (annotationState.active) {
            delay(AnnotationState.DEFAULT_STALE_TIMEOUT_MS + 100L)
            clockNowMs = System.currentTimeMillis()
        }
    }

    val isConnected = status == ConnectionStatus.CONNECTED

    LaunchedEffect(status, reconnectAttempt) {
        if (status == ConnectionStatus.CONNECTED) {
            showConnectionSheet = false
        } else if (status == ConnectionStatus.ERROR && reconnectAttempt == 0) {
            showConnectionSheet = true
        }
    }

    if (showQuickTextDialog) {
        QuickTextBarOrDialog(
            enabled = isConnected,
            onSendText = { text, submitReturn ->
                viewModel.sendRemoteText(text, submitReturn)
                showQuickTextDialog = false
            },
            onSendKey = { keyName ->
                viewModel.sendRemoteKey(keyName)
            },
            onDismiss = { showQuickTextDialog = false }
        )
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(BgDark)
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        if (isLandscape && !isViewportExpanded) {
            // Two-Handed Landscape Console (Calm Matte)
            Row(modifier = Modifier.fillMaxSize()) {
                LandscapeLeftGrip(
                    enabled = isConnected,
                    onSendKey = { key ->
                        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        viewModel.sendRemoteKey(key)
                    },
                    onToggleSkydiveMic = {
                        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        viewModel.triggerToggleSkydiveMic()
                    },
                    onOpenKeyboard = {
                        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        showQuickTextDialog = true
                    },
                    onEmergencyStop = {
                        view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                        viewModel.triggerEmergencyStop()
                    }
                )

                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                ) {
                    ViewportFrame(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                        frame = displayFrame,
                        activeDisplayId = activeDisplayId,
                        followMode = followMode,
                        annotationState = annotationState,
                        nowMs = clockNowMs,
                        isConnected = isConnected,
                        isPttHeld = isPttHeld,
                        isRemoteTouchEnabled = isRemoteTouchEnabled,
                        isViewportExpanded = isViewportExpanded,
                        onToggleViewportExpanded = viewModel::toggleViewportExpanded,
                        onZoomDetailChanged = viewModel::setZoomDetailWanted,
                        onViewportStateChanged = viewModel::updatePhoneViewportState,
                        onRemoteClick = viewModel::sendRemoteClick,
                        onRemoteScroll = viewModel::sendRemoteScroll
                    )

                    QuietSignalLine(
                        status = status,
                        remoteHostName = remoteHostName,
                        selectedVoiceTarget = selectedVoiceTarget,
                        macActiveTarget = macActiveTarget,
                        micInputMode = micInputMode,
                        isSpeakerMuted = isSpeakerMuted,
                        isBluetoothAudioConnected = isBluetoothAudioConnected,
                        isPttHeld = isPttHeld,
                        hostSupportsDisplaySelect = hostSupportsDisplaySelect,
                        remoteDisplays = remoteDisplays,
                        activeDisplayId = activeDisplayId,
                        onQuickCycleDisplay = {
                            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                            viewModel.cycleRemoteDisplay()
                        },
                        onOpenSheet = {
                            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                            if (isConnected) showInstrumentSheet = true else showConnectionSheet = true
                        },
                        onQuickCycleMic = {
                            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                            viewModel.cycleMicInputMode()
                        }
                    )
                }

                LandscapeRightGrip(
                    isConnected = isConnected,
                    hasMicPermission = hasMicPermission,
                    isPttHeld = isPttHeld,
                    micTriggerMode = micTriggerMode,
                    micInputMode = micInputMode,
                    isViewportExpanded = isViewportExpanded,
                    onRequestMicPermission = onRequestMicPermission,
                    onPttPress = {
                        view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                        viewModel.onPttPressed()
                    },
                    onPttRelease = {
                        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        viewModel.onPttReleased()
                    },
                    onMicToggleTap = {
                        view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                        viewModel.onMicToggleTapped()
                    },
                    onToggleViewportExpanded = {
                        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        viewModel.toggleViewportExpanded()
                    },
                    onOpenSheet = {
                        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        showInstrumentSheet = true
                    }
                )
            }
        } else {
            // Portrait (Primary Calm 3-Element View) OR Fullscreen Expanded Mode
            Column(modifier = Modifier.fillMaxSize()) {
                // Element 1: Full-Bleed Unobtrusive Mac Viewport
                ViewportFrame(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    frame = displayFrame,
                    activeDisplayId = activeDisplayId,
                    followMode = followMode,
                    annotationState = annotationState,
                    nowMs = clockNowMs,
                    isConnected = isConnected,
                    isPttHeld = isPttHeld,
                    isRemoteTouchEnabled = isRemoteTouchEnabled,
                    isViewportExpanded = isViewportExpanded,
                    onToggleViewportExpanded = viewModel::toggleViewportExpanded,
                    onZoomDetailChanged = viewModel::setZoomDetailWanted,
                        onViewportStateChanged = viewModel::updatePhoneViewportState,
                    onRemoteClick = viewModel::sendRemoteClick,
                    onRemoteScroll = viewModel::sendRemoteScroll
                )

                if (!isViewportExpanded) {
                    // Element 2: One Quiet Monochrome Signal Line
                    QuietSignalLine(
                        status = status,
                        remoteHostName = remoteHostName,
                        selectedVoiceTarget = selectedVoiceTarget,
                        macActiveTarget = macActiveTarget,
                        micInputMode = micInputMode,
                        isSpeakerMuted = isSpeakerMuted,
                        isBluetoothAudioConnected = isBluetoothAudioConnected,
                        isPttHeld = isPttHeld,
                        hostSupportsDisplaySelect = hostSupportsDisplaySelect,
                        remoteDisplays = remoteDisplays,
                        activeDisplayId = activeDisplayId,
                        onQuickCycleDisplay = {
                            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                            viewModel.cycleRemoteDisplay()
                        },
                        onOpenSheet = {
                            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                            if (isConnected) showInstrumentSheet = true else showConnectionSheet = true
                        },
                        onQuickCycleMic = {
                            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                            viewModel.cycleMicInputMode()
                        }
                    )

                    // On-Demand Two-Handed Precision Rail (Hidden at rest!)
                    AnimatedVisibility(
                        visible = showPrecisionRail,
                        enter = expandVertically() + fadeIn(),
                        exit = shrinkVertically() + fadeOut()
                    ) {
                        OnDemandPrecisionRail(
                            enabled = isConnected,
                            onSendKey = { key ->
                                view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                viewModel.sendRemoteKey(key)
                            },
                            onToggleSkydiveMic = {
                                view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                viewModel.triggerToggleSkydiveMic()
                            },
                            onEmergencyStop = {
                                view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                                viewModel.triggerEmergencyStop()
                            },
                            onOpenKeyboard = {
                                view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                showQuickTextDialog = true
                            }
                        )
                    }

                    // Element 3: Calm Tactile Voice & Touch Deck
                    TactileVoiceDeck(
                        isConnected = isConnected,
                        hasMicPermission = hasMicPermission,
                        isPttHeld = isPttHeld,
                        micTriggerMode = micTriggerMode,
                        micInputMode = micInputMode,
                        micLevel = micLevel,
                        selectedVoiceTarget = selectedVoiceTarget,
                        sttPartialText = sttPartialText,
                        showPrecisionRail = showPrecisionRail,
                        isViewportExpanded = isViewportExpanded,
                        isRemoteTouchEnabled = isRemoteTouchEnabled,
                        onToggleRemoteTouch = {
                            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                            viewModel.toggleRemoteTouchMode()
                        },
                        onTogglePrecisionRail = {
                            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                            showPrecisionRail = !showPrecisionRail
                        },
                        onToggleViewportExpanded = {
                            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                            viewModel.toggleViewportExpanded()
                        },
                        onToggleMicTriggerMode = {
                            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                            viewModel.toggleMicTriggerMode()
                        },
                        onRequestMicPermission = onRequestMicPermission,
                        onPttPress = {
                            view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                            viewModel.onPttPressed()
                        },
                        onPttRelease = {
                            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                            viewModel.onPttReleased()
                        },
                        onMicToggleTap = {
                            view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                            viewModel.onMicToggleTapped()
                        },
                        onTrackpadMove = { dxNorm, dyNorm ->
                            trackpadCursorX = (trackpadCursorX + dxNorm).coerceIn(0.01f, 0.99f)
                            trackpadCursorY = (trackpadCursorY + dyNorm).coerceIn(0.01f, 0.99f)
                        },
                        onTrackpadTap = {
                            if (isConnected) {
                                view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                viewModel.sendRemoteClick(trackpadCursorX, trackpadCursorY, rightButton = false, clicks = 1)
                            }
                        },
                        onTrackpadDoubleTap = {
                            if (isConnected) {
                                view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                viewModel.sendRemoteClick(trackpadCursorX, trackpadCursorY, rightButton = false, clicks = 2)
                            }
                        },
                        onTrackpadLongPress = {
                            if (isConnected) {
                                view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                                viewModel.sendRemoteClick(trackpadCursorX, trackpadCursorY, rightButton = true, clicks = 1)
                            }
                        }
                    )
                }
            }
        }

        // Minimal Floating Controls ONLY in Fullscreen Expanded Mode
        if (isViewportExpanded && !showConnectionSheet && !showInstrumentSheet) {
            ExpandedMinimalOverlay(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 18.dp, start = 20.dp, end = 20.dp),
                isConnected = isConnected,
                hasMicPermission = hasMicPermission,
                isPttHeld = isPttHeld,
                micTriggerMode = micTriggerMode,
                micInputMode = micInputMode,
                selectedVoiceTarget = selectedVoiceTarget,
                sttPartialText = sttPartialText,
                onRequestMicPermission = onRequestMicPermission,
                onPttPress = {
                    view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                    viewModel.onPttPressed()
                },
                onPttRelease = {
                    view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    viewModel.onPttReleased()
                },
                onMicToggleTap = {
                    view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                    viewModel.onMicToggleTapped()
                },
                onOpenSheet = { showInstrumentSheet = true },
                onExitExpanded = { viewModel.setViewportExpanded(false) }
            )
        }

        // Unified Instrument Sheet (Progressive Disclosure)
        if (showInstrumentSheet) {
            UnifiedInstrumentSheet(
                status = status,
                remoteHostName = remoteHostName,
                fps = fps,
                rttMs = rttMs,
                selectedVoiceTarget = selectedVoiceTarget,
                skydiveInputMode = skydiveInputMode,
                micInputMode = micInputMode,
                micTriggerMode = micTriggerMode,
                voiceAutoSubmit = voiceAutoSubmit,
                isSpeakerMuted = isSpeakerMuted,
                isBluetoothAudioConnected = isBluetoothAudioConnected,
                isRemoteTouchEnabled = isRemoteTouchEnabled,
                followMode = followMode,
                streamQualityMode = streamQualityMode,
                hostSupportsDisplaySelect = hostSupportsDisplaySelect,
                remoteDisplays = remoteDisplays,
                activeDisplayId = activeDisplayId,
                onSelectRemoteDisplay = { displayId ->
                    view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    viewModel.selectRemoteDisplay(displayId)
                },
                onRefreshRemoteDisplays = {
                    view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    viewModel.refreshRemoteDisplays()
                },
                onSelectTarget = {
                    view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    viewModel.selectVoiceTarget(it)
                },
                onToggleSkydiveInputMode = {
                    view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    viewModel.toggleSkydiveInputMode()
                },
                onSelectMicInputMode = {
                    view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    viewModel.selectMicInputMode(it)
                },
                onToggleSpeakerMute = {
                    view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    viewModel.toggleSpeakerMute()
                },
                onToggleMicTriggerMode = {
                    view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    viewModel.toggleMicTriggerMode()
                },
                onToggleVoiceAutoSubmit = {
                    view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    viewModel.toggleVoiceAutoSubmit()
                },
                onToggleRemoteTouch = {
                    view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    viewModel.toggleRemoteTouchMode()
                },
                onCycleFollowMode = {
                    view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    viewModel.cycleFollowMode()
                },
                onCycleQualityMode = {
                    view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    viewModel.cycleStreamQualityMode()
                },
                onOpenConnection = {
                    showInstrumentSheet = false
                    showConnectionSheet = true
                },
                onDismiss = { showInstrumentSheet = false }
            )
        }

        // Connection Sheet Overlay (Only when disconnected or opened from Instrument Sheet)
        if (showConnectionSheet) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.68f))
                    .clickable(enabled = isConnected) { showConnectionSheet = false }
                    .padding(16.dp),
                contentAlignment = Alignment.Center
            ) {
                Box(modifier = Modifier.clickable(enabled = false) {}) {
                    ConnectionSettingsOverlay(
                        endpointText = endpointText,
                        tokenText = tokenText,
                        status = status,
                        isAutoReconnecting = reconnectAttempt > 0,
                        savedProfiles = savedProfiles,
                        discoveredHosts = discoveredHosts.map { it.serviceName to it.endpoint },
                        onEndpointChange = viewModel::updateEndpoint,
                        onTokenChange = viewModel::updateToken,
                        onSaveProfile = viewModel::saveCurrentProfile,
                        onSelectProfile = viewModel::connectToProfile,
                        onDeleteProfile = viewModel::deleteProfile,
                        onConnect = { override -> viewModel.connect(override) },
                        onDisconnect = viewModel::disconnect
                    )
                }
            }
        }

        // Quiet Minimal Toast
        if (actionToast != null) {
            Surface(
                color = CardDark.copy(alpha = 0.96f),
                shape = RoundedCornerShape(999.dp),
                border = BorderStroke(1.dp, BorderDark),
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 12.dp, start = 20.dp, end = 20.dp)
            ) {
                Text(
                    text = actionToast.orEmpty(),
                    color = TextPrimary,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp)
                )
            }
        }

        // Subtle status banner when reconnecting
        if (!isConnected && !showConnectionSheet && statusMessage.isNotBlank()) {
            Surface(
                color = PanelDark.copy(alpha = 0.92f),
                shape = RoundedCornerShape(999.dp),
                border = BorderStroke(1.dp, BorderDark),
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 12.dp)
                    .clickable { showConnectionSheet = true }
            ) {
                Text(
                    text = statusMessage,
                    color = TextMuted,
                    fontSize = 11.sp,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp)
                )
            }
        }
    }
}

@Composable
private fun ViewportFrame(
    modifier: Modifier,
    frame: jp.solutus.skydiveremote.network.DisplayFrame?,
    activeDisplayId: Long? = null,
    followMode: FollowMode,
    annotationState: AnnotationState,
    nowMs: Long,
    isConnected: Boolean,
    isPttHeld: Boolean,
    isRemoteTouchEnabled: Boolean,
    isViewportExpanded: Boolean,
    onToggleViewportExpanded: () -> Unit,
    onZoomDetailChanged: (Boolean) -> Unit,
    onViewportStateChanged: (manualScale: Float, focusNormX: Float, focusNormY: Float, phoneEffectiveScale: Float) -> Unit = { _, _, _, _ -> },
    onRemoteClick: (normX: Float, normY: Float, rightButton: Boolean, clicks: Int) -> Unit,
    onRemoteScroll: (dx: Int, dy: Int, normX: Float?, normY: Float?) -> Unit
) {
    val borderColor by animateColorAsState(
        targetValue = if (isPttHeld) SignalOrange else BorderDark,
        animationSpec = tween(160),
        label = "viewportBorder"
    )
    Box(
        modifier = modifier
            .background(Color(0xFF0A0B0E))
            .border(width = if (isPttHeld) 1.5.dp else 0.5.dp, color = borderColor)
    ) {
        MacDisplayViewport(
            frame = frame,
            activeDisplayId = activeDisplayId,
            followMode = followMode,
            annotationState = annotationState,
            nowMs = nowMs,
            isConnected = isConnected,
            isRemoteTouchEnabled = isRemoteTouchEnabled,
            isViewportExpanded = isViewportExpanded,
            onToggleViewportExpanded = onToggleViewportExpanded,
            onZoomDetailChanged = onZoomDetailChanged,
            onViewportStateChanged = onViewportStateChanged,
            onRemoteClick = onRemoteClick,
            onRemoteScroll = onRemoteScroll
        )
    }
}

@Composable
private fun QuietSignalLine(
    status: ConnectionStatus,
    remoteHostName: String,
    selectedVoiceTarget: VoiceTarget,
    macActiveTarget: MacActiveTarget,
    micInputMode: MicInputMode,
    isSpeakerMuted: Boolean,
    isBluetoothAudioConnected: Boolean,
    isPttHeld: Boolean,
    hostSupportsDisplaySelect: Boolean = false,
    remoteDisplays: List<RemoteDisplayInfo> = emptyList(),
    activeDisplayId: Long? = null,
    onQuickCycleDisplay: () -> Unit = {},
    onOpenSheet: () -> Unit,
    onQuickCycleMic: () -> Unit
) {
    val isConnected = status == ConnectionStatus.CONNECTED
    val targetLabel = if (selectedVoiceTarget == VoiceTarget.AUTO) {
        macActiveTarget.displayAppName
    } else {
        selectedVoiceTarget.label
    }
    val spkLabel = when {
        isSpeakerMuted -> "消音"
        isBluetoothAudioConnected -> if (micInputMode == MicInputMode.BLUETOOTH) "BT SCO" else "BT A2DP"
        else -> "Pixel"
    }
    val isScoWarning = micInputMode == MicInputMode.BLUETOOTH && isBluetoothAudioConnected

    Surface(
        color = PanelDark,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .clickable { onOpenSheet() },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(
                                when {
                                    isPttHeld -> SignalOrange
                                    isConnected -> TextPrimary.copy(alpha = 0.72f)
                                    else -> TextFaint
                                }
                            )
                    )
                    if (isConnected) {
                        Text(
                            text = targetLabel,
                            color = TextPrimary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text("·", color = TextFaint, fontSize = 12.sp)
                        Text(
                            text = micInputMode.label,
                            color = if (isScoWarning || micInputMode == MicInputMode.MUTE) SignalOrange else TextMuted,
                            fontSize = 12.sp,
                            maxLines = 1
                        )
                        Text("·", color = TextFaint, fontSize = 12.sp)
                        Text(
                            text = spkLabel,
                            color = TextMuted,
                            fontSize = 12.sp,
                            maxLines = 1
                        )
                    } else {
                        Text(
                            text = if (remoteHostName.isNotBlank()) "$remoteHostName（未接続）" else "Mac へ接続",
                            color = TextMuted,
                            fontSize = 12.sp,
                            maxLines = 1
                        )
                    }
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    // Instant 1-tap Mac Display switcher when multiple displays exist
                    if (isConnected && hostSupportsDisplaySelect && remoteDisplays.size > 1) {
                        val activeIdx = remoteDisplays.indexOfFirst { it.id == activeDisplayId }.coerceAtLeast(0)
                        val activeDisp = remoteDisplays.getOrNull(activeIdx)
                        val isVirtualWhilePhysicalExists = (activeDisp?.isVirtual == true) &&
                            remoteDisplays.any { it.isPhysical }
                        val chipLabel = if (activeDisp != null && activeDisp.kind.badgeLabel.isNotEmpty()) {
                            "${activeDisp.kind.badgeLabel}${activeIdx + 1}/${remoteDisplays.size}"
                        } else {
                            "画面${activeIdx + 1}/${remoteDisplays.size}"
                        }
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (isVirtualWhilePhysicalExists) SignalOrange.copy(alpha = 0.14f) else CardDark)
                                .border(
                                    width = 0.5.dp,
                                    color = if (isVirtualWhilePhysicalExists) SignalOrange else BorderInteractive,
                                    shape = RoundedCornerShape(8.dp)
                                )
                                .clickable { onQuickCycleDisplay() }
                                .padding(horizontal = 8.dp, vertical = 5.dp)
                        ) {
                            Text(
                                text = chipLabel,
                                color = if (isVirtualWhilePhysicalExists) SignalOrange else TextPrimary,
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }

                    // Instant 1-tap Mic Source switcher without opening sheet
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (micInputMode == MicInputMode.BUILTIN) CardDark else SignalOrange.copy(alpha = 0.14f))
                            .border(
                                width = 0.5.dp,
                                color = if (micInputMode == MicInputMode.BUILTIN) BorderInteractive else SignalOrange,
                                shape = RoundedCornerShape(8.dp)
                            )
                            .clickable { onQuickCycleMic() }
                            .padding(horizontal = 8.dp, vertical = 5.dp)
                    ) {
                        Text(
                            text = micInputMode.shortLabel,
                            color = if (micInputMode == MicInputMode.BUILTIN) TextPrimary else SignalOrange,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Medium
                        )
                    }

                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { onOpenSheet() }
                            .padding(4.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Tune,
                            contentDescription = "ルーティング設定を開く",
                            tint = TextMuted,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }
            HorizontalDivider(thickness = 0.5.dp, color = BorderDark)
        }
    }
}

@Composable
private fun OnDemandPrecisionRail(
    enabled: Boolean,
    onSendKey: (String) -> Unit,
    onToggleSkydiveMic: () -> Unit,
    onEmergencyStop: () -> Unit,
    onOpenKeyboard: () -> Unit
) {
    Surface(
        color = PanelDark,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                PrecisionKeyChip("Sky ⌘D", enabled = enabled, accent = false, onClick = onToggleSkydiveMic)
                PrecisionKeyChip("⏎", enabled = enabled, accent = false, onClick = { onSendKey("enter") })
                PrecisionKeyChip("Tab", enabled = enabled, accent = false, onClick = { onSendKey("tab") })
                PrecisionKeyChip("Esc", enabled = enabled, accent = false, onClick = { onSendKey("escape") })
                PrecisionKeyChip("⌫", enabled = enabled, accent = false, onClick = { onSendKey("backspace") })
                PrecisionKeyChip("↑", enabled = enabled, accent = false, onClick = { onSendKey("up") })
                PrecisionKeyChip("↓", enabled = enabled, accent = false, onClick = { onSendKey("down") })
                PrecisionKeyChip("⌨ 入力", enabled = enabled, accent = false, onClick = onOpenKeyboard)
                PrecisionKeyChip("停止 ⇧⌘.", enabled = enabled, accent = true, onClick = onEmergencyStop)
            }
            HorizontalDivider(thickness = 0.5.dp, color = BorderDark)
        }
    }
}

@Composable
private fun PrecisionKeyChip(
    label: String,
    enabled: Boolean,
    accent: Boolean,
    onClick: () -> Unit
) {
    Surface(
        color = CardDark,
        shape = RoundedCornerShape(8.dp),
        border = BorderStroke(0.5.dp, if (accent) SignalOrange.copy(alpha = 0.55f) else BorderDark),
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .clickable(enabled = enabled, onClick = onClick)
    ) {
        Text(
            text = label,
            color = when {
                !enabled -> TextFaint
                accent -> SignalOrange
                else -> TextPrimary
            },
            fontSize = 11.sp,
            fontFamily = FontFamily.Monospace,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
        )
    }
}

@Composable
private fun TactileVoiceDeck(
    isConnected: Boolean,
    hasMicPermission: Boolean,
    isPttHeld: Boolean,
    micTriggerMode: MicTriggerMode,
    micInputMode: MicInputMode,
    micLevel: Float,
    selectedVoiceTarget: VoiceTarget,
    sttPartialText: String,
    showPrecisionRail: Boolean,
    isViewportExpanded: Boolean,
    isRemoteTouchEnabled: Boolean,
    onToggleRemoteTouch: () -> Unit,
    onTogglePrecisionRail: () -> Unit,
    onToggleViewportExpanded: () -> Unit,
    onToggleMicTriggerMode: () -> Unit,
    onRequestMicPermission: () -> Unit,
    onPttPress: () -> Unit,
    onPttRelease: () -> Unit,
    onMicToggleTap: () -> Unit,
    onTrackpadMove: (dxNorm: Float, dyNorm: Float) -> Unit,
    onTrackpadTap: () -> Unit,
    onTrackpadDoubleTap: () -> Unit,
    onTrackpadLongPress: () -> Unit
) {
    val currentMove by rememberUpdatedState(onTrackpadMove)
    val currentTap by rememberUpdatedState(onTrackpadTap)
    val currentDoubleTap by rememberUpdatedState(onTrackpadDoubleTap)
    val currentLongPress by rememberUpdatedState(onTrackpadLongPress)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(BgDark)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        // Seamless Matte Touch Surface / Live Voice Assistant Transcript Bar
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(62.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(PanelDark)
                .border(
                    width = 0.5.dp,
                    color = if (isPttHeld) SignalOrange.copy(alpha = 0.7f) else BorderInteractive,
                    shape = RoundedCornerShape(16.dp)
                )
                .pointerInput(Unit) {
                    detectTapGestures(
                        onTap = { currentTap() },
                        onDoubleTap = { currentDoubleTap() },
                        onLongPress = { currentLongPress() }
                    )
                }
                .pointerInput(Unit) {
                    detectDragGestures { change, dragAmount ->
                        change.consume()
                        val w = size.width.toFloat().coerceAtLeast(1f)
                        val h = size.height.toFloat().coerceAtLeast(1f)
                        currentMove(dragAmount.x / (w * 1.3f), dragAmount.y / (h * 2.2f))
                    }
                }
                .padding(horizontal = 14.dp),
            contentAlignment = Alignment.Center
        ) {
            if (isPttHeld) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Text(
                        text = sttPartialText.ifBlank { "${selectedVoiceTarget.label} へ入力中…" },
                        color = TextPrimary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    LinearProgressIndicator(
                        progress = { micLevel.coerceIn(0.05f, 1f) },
                        color = SignalOrange,
                        trackColor = BorderDark,
                        modifier = Modifier
                            .fillMaxWidth(0.55f)
                            .height(2.dp)
                            .clip(RoundedCornerShape(999.dp))
                    )
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = if (isConnected) "トラックパッド（なぞる・タップ）" else "Mac との接続を待機中",
                        color = TextMuted,
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    if (isConnected) {
                        Spacer(modifier = Modifier.width(8.dp))
                        // 1-tap viewport interaction mode pill so users always know whether screen tap clicks or zooms
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(
                                    if (isRemoteTouchEnabled) SignalOrange.copy(alpha = 0.16f) else CardDark
                                )
                                .border(
                                    width = 0.5.dp,
                                    color = if (isRemoteTouchEnabled) SignalOrange else BorderInteractive,
                                    shape = RoundedCornerShape(8.dp)
                                )
                                .clickable { onToggleRemoteTouch() }
                                .padding(horizontal = 8.dp, vertical = 5.dp)
                        ) {
                            Text(
                                text = if (isRemoteTouchEnabled) "画面: タッチ" else "画面: ズーム",
                                color = if (isRemoteTouchEnabled) SignalOrange else TextPrimary,
                                fontSize = 10.sp,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }
                }
            }
        }

        // Primary Row: Left `⌘` Precision Toggle · Center Braun Tactile Voice Button · Right Expand
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            // Left affordance: On-demand Precision Rail (48dp touch target + explicit label)
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .background(if (showPrecisionRail) SignalOrange.copy(alpha = 0.14f) else PanelDark)
                        .border(
                            width = if (showPrecisionRail) 1.dp else 0.5.dp,
                            color = if (showPrecisionRail) SignalOrange else BorderInteractive,
                            shape = CircleShape
                        )
                        .clickable { onTogglePrecisionRail() },
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "⌘",
                        color = if (showPrecisionRail) SignalOrange else TextPrimary,
                        fontSize = 18.sp,
                        fontFamily = FontFamily.Monospace
                    )
                }
                Text(
                    text = "キー操作",
                    color = if (showPrecisionRail) SignalOrange else TextFaint,
                    fontSize = 10.sp
                )
            }

            // Centerpiece: Single Convex Braun ET 66-Style Tactile Voice Button
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                BraunTactileVoiceButton(
                    size = 70.dp,
                    isConnected = isConnected,
                    hasMicPermission = hasMicPermission,
                    isPttHeld = isPttHeld,
                    micTriggerMode = micTriggerMode,
                    micInputMode = micInputMode,
                    onRequestMicPermission = onRequestMicPermission,
                    onPttPress = onPttPress,
                    onPttRelease = onPttRelease,
                    onMicToggleTap = onMicToggleTap
                )
                Spacer(modifier = Modifier.height(6.dp))
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(if (isPttHeld) SignalOrange.copy(alpha = 0.14f) else PanelDark)
                        .border(
                            width = 0.5.dp,
                            color = if (isPttHeld) SignalOrange else BorderInteractive,
                            shape = RoundedCornerShape(999.dp)
                        )
                        .clickable { onToggleMicTriggerMode() }
                        .padding(horizontal = 10.dp, vertical = 4.dp)
                ) {
                    Text(
                        text = when {
                            !hasMicPermission -> "マイク許可"
                            micInputMode == MicInputMode.MUTE -> "消音中"
                            isPttHeld && micTriggerMode == MicTriggerMode.TOGGLE -> "タップで送信"
                            isPttHeld -> "離して送信"
                            micTriggerMode == MicTriggerMode.HOLD -> "押して話す ⇄"
                            else -> "タップで録音 ⇄"
                        },
                        color = if (isPttHeld) SignalOrange else TextMuted,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            }

            // Right affordance: Fullscreen Expand / Zoom (48dp touch target + explicit label)
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .background(PanelDark)
                        .border(
                            width = 0.5.dp,
                            color = BorderInteractive,
                            shape = CircleShape
                        )
                        .clickable { onToggleViewportExpanded() },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = if (isViewportExpanded) Icons.Default.FullscreenExit else Icons.Default.Fullscreen,
                        contentDescription = if (isViewportExpanded) "通常表示" else "全画面表示",
                        tint = TextPrimary,
                        modifier = Modifier.size(20.dp)
                    )
                }
                Text(
                    text = if (isViewportExpanded) "通常" else "全画面",
                    color = TextFaint,
                    fontSize = 10.sp
                )
            }
        }
    }
}

@Composable
private fun BraunTactileVoiceButton(
    size: Dp,
    isConnected: Boolean,
    hasMicPermission: Boolean,
    isPttHeld: Boolean,
    micTriggerMode: MicTriggerMode,
    micInputMode: MicInputMode,
    onRequestMicPermission: () -> Unit,
    onPttPress: () -> Unit,
    onPttRelease: () -> Unit,
    onMicToggleTap: () -> Unit
) {
    val currentConnected by rememberUpdatedState(isConnected)
    val currentHasPermission by rememberUpdatedState(hasMicPermission)
    val currentTriggerMode by rememberUpdatedState(micTriggerMode)
    val currentOnRequestPerm by rememberUpdatedState(onRequestMicPermission)
    val currentOnPress by rememberUpdatedState(onPttPress)
    val currentOnRelease by rememberUpdatedState(onPttRelease)
    val currentOnToggle by rememberUpdatedState(onMicToggleTap)

    val infiniteTransition = rememberInfiniteTransition(label = "voiceRing")
    val pulseAlpha by infiniteTransition.animateFloat(
        initialValue = 0.25f,
        targetValue = 0.65f,
        animationSpec = infiniteRepeatable(
            animation = tween(750),
            repeatMode = RepeatMode.Reverse
        ),
        label = "voiceRingAlpha"
    )

    val fillBrush = when {
        isPttHeld -> Brush.verticalGradient(listOf(Color(0xFFF06A38), Color(0xFFD94E1F)))
        else -> Brush.verticalGradient(listOf(Color(0xFF272B33), Color(0xFF1B1E24)))
    }
    val ringColor = when {
        isPttHeld -> SignalOrange.copy(alpha = pulseAlpha)
        else -> Color.White.copy(alpha = 0.08f)
    }

    Box(
        modifier = Modifier
            .size(size + 8.dp)
            .clip(CircleShape)
            .border(width = if (isPttHeld) 2.dp else 1.dp, color = ringColor, shape = CircleShape)
            .padding(4.dp)
            .clip(CircleShape)
            .background(fillBrush)
            .pointerInput(micTriggerMode) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    if (!currentHasPermission) {
                        waitForUpOrCancellation()
                        currentOnRequestPerm()
                        return@awaitEachGesture
                    }
                    if (!currentConnected) {
                        waitForUpOrCancellation()
                        return@awaitEachGesture
                    }
                    if (currentTriggerMode == MicTriggerMode.HOLD) {
                        currentOnPress()
                        waitForUpOrCancellation()
                        currentOnRelease()
                    } else {
                        val up = waitForUpOrCancellation()
                        if (up != null) {
                            currentOnToggle()
                        }
                    }
                }
            },
        contentAlignment = Alignment.Center
    ) {
        val icon = when {
            micInputMode == MicInputMode.MUTE -> Icons.Default.MicOff
            isPttHeld && micTriggerMode == MicTriggerMode.TOGGLE -> Icons.Default.Stop
            isPttHeld -> Icons.Default.GraphicEq
            else -> Icons.Default.Mic
        }
        Icon(
            imageVector = icon,
            contentDescription = "音声入力",
            tint = when {
                isPttHeld -> Color.White
                micInputMode == MicInputMode.MUTE -> TextFaint
                isConnected -> TextPrimary
                else -> TextFaint
            },
            modifier = Modifier.size(if (size >= 64.dp) 26.dp else 22.dp)
        )
    }
}

@Composable
private fun LandscapeLeftGrip(
    enabled: Boolean,
    onSendKey: (String) -> Unit,
    onToggleSkydiveMic: () -> Unit,
    onOpenKeyboard: () -> Unit,
    onEmergencyStop: () -> Unit
) {
    Column(
        modifier = Modifier
            .width(92.dp)
            .fillMaxHeight()
            .background(PanelDark)
            .border(width = 0.5.dp, color = BorderDark)
            .padding(8.dp),
        verticalArrangement = Arrangement.SpaceBetween,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
            PrecisionKeyChip("Sky ⌘D", enabled = enabled, accent = false, onClick = onToggleSkydiveMic)
            PrecisionKeyChip("⏎ Enter", enabled = enabled, accent = false, onClick = { onSendKey("enter") })
            PrecisionKeyChip("Tab", enabled = enabled, accent = false, onClick = { onSendKey("tab") })
            PrecisionKeyChip("Esc", enabled = enabled, accent = false, onClick = { onSendKey("escape") })
        }
        Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
            PrecisionKeyChip("⌨ 入力", enabled = enabled, accent = false, onClick = onOpenKeyboard)
            PrecisionKeyChip("停止", enabled = enabled, accent = true, onClick = onEmergencyStop)
        }
    }
}

@Composable
private fun LandscapeRightGrip(
    isConnected: Boolean,
    hasMicPermission: Boolean,
    isPttHeld: Boolean,
    micTriggerMode: MicTriggerMode,
    micInputMode: MicInputMode,
    isViewportExpanded: Boolean,
    onRequestMicPermission: () -> Unit,
    onPttPress: () -> Unit,
    onPttRelease: () -> Unit,
    onMicToggleTap: () -> Unit,
    onToggleViewportExpanded: () -> Unit,
    onOpenSheet: () -> Unit
) {
    Column(
        modifier = Modifier
            .width(100.dp)
            .fillMaxHeight()
            .background(PanelDark)
            .border(width = 0.5.dp, color = BorderDark)
            .padding(10.dp),
        verticalArrangement = Arrangement.SpaceBetween,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(
                imageVector = Icons.Default.Tune,
                contentDescription = "設定",
                tint = TextMuted,
                modifier = Modifier
                    .size(20.dp)
                    .clickable { onOpenSheet() }
            )
            Icon(
                imageVector = if (isViewportExpanded) Icons.Default.FullscreenExit else Icons.Default.Fullscreen,
                contentDescription = "拡大",
                tint = TextMuted,
                modifier = Modifier
                    .size(20.dp)
                    .clickable { onToggleViewportExpanded() }
            )
        }

        BraunTactileVoiceButton(
            size = 60.dp,
            isConnected = isConnected,
            hasMicPermission = hasMicPermission,
            isPttHeld = isPttHeld,
            micTriggerMode = micTriggerMode,
            micInputMode = micInputMode,
            onRequestMicPermission = onRequestMicPermission,
            onPttPress = onPttPress,
            onPttRelease = onPttRelease,
            onMicToggleTap = onMicToggleTap
        )

        Text(
            text = micInputMode.shortLabel,
            color = TextFaint,
            fontSize = 10.sp,
            fontFamily = FontFamily.Monospace
        )
    }
}

@Composable
private fun ExpandedMinimalOverlay(
    modifier: Modifier,
    isConnected: Boolean,
    hasMicPermission: Boolean,
    isPttHeld: Boolean,
    micTriggerMode: MicTriggerMode,
    micInputMode: MicInputMode,
    selectedVoiceTarget: VoiceTarget,
    sttPartialText: String,
    onRequestMicPermission: () -> Unit,
    onPttPress: () -> Unit,
    onPttRelease: () -> Unit,
    onMicToggleTap: () -> Unit,
    onOpenSheet: () -> Unit,
    onExitExpanded: () -> Unit
) {
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (isPttHeld && sttPartialText.isNotBlank()) {
            Surface(
                color = PanelDark.copy(alpha = 0.92f),
                shape = RoundedCornerShape(999.dp),
                border = BorderStroke(0.5.dp, SignalOrange.copy(alpha = 0.6f))
            ) {
                Text(
                    text = sttPartialText,
                    color = TextPrimary,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp)
                )
            }
        }

        Surface(
            color = PanelDark.copy(alpha = 0.92f),
            shape = RoundedCornerShape(999.dp),
            border = BorderStroke(0.5.dp, BorderDark)
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Tune,
                    contentDescription = "設定",
                    tint = TextMuted,
                    modifier = Modifier
                        .size(18.dp)
                        .clickable { onOpenSheet() }
                )

                BraunTactileVoiceButton(
                    size = 48.dp,
                    isConnected = isConnected,
                    hasMicPermission = hasMicPermission,
                    isPttHeld = isPttHeld,
                    micTriggerMode = micTriggerMode,
                    micInputMode = micInputMode,
                    onRequestMicPermission = onRequestMicPermission,
                    onPttPress = onPttPress,
                    onPttRelease = onPttRelease,
                    onMicToggleTap = onMicToggleTap
                )

                Text(
                    text = selectedVoiceTarget.label,
                    color = TextMuted,
                    fontSize = 11.sp
                )

                Icon(
                    imageVector = Icons.Default.FullscreenExit,
                    contentDescription = "拡大終了",
                    tint = TextMuted,
                    modifier = Modifier
                        .size(18.dp)
                        .clickable { onExitExpanded() }
                )
            }
        }
    }
}

@Composable
private fun UnifiedInstrumentSheet(
    status: ConnectionStatus,
    remoteHostName: String,
    fps: Int,
    rttMs: Long?,
    selectedVoiceTarget: VoiceTarget,
    skydiveInputMode: SkydiveInputMode,
    micInputMode: MicInputMode,
    micTriggerMode: MicTriggerMode,
    voiceAutoSubmit: Boolean,
    isSpeakerMuted: Boolean,
    isBluetoothAudioConnected: Boolean,
    isRemoteTouchEnabled: Boolean,
    followMode: FollowMode,
    streamQualityMode: StreamQualityMode,
    hostSupportsDisplaySelect: Boolean,
    remoteDisplays: List<RemoteDisplayInfo>,
    activeDisplayId: Long?,
    onSelectRemoteDisplay: (Long) -> Unit,
    onRefreshRemoteDisplays: () -> Unit,
    onSelectTarget: (VoiceTarget) -> Unit,
    onToggleSkydiveInputMode: () -> Unit,
    onSelectMicInputMode: (MicInputMode) -> Unit,
    onToggleSpeakerMute: () -> Unit,
    onToggleMicTriggerMode: () -> Unit,
    onToggleVoiceAutoSubmit: () -> Unit,
    onToggleRemoteTouch: () -> Unit,
    onCycleFollowMode: () -> Unit,
    onCycleQualityMode: () -> Unit,
    onOpenConnection: () -> Unit,
    onDismiss: () -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.58f))
            .clickable { onDismiss() },
        contentAlignment = Alignment.BottomCenter
    ) {
        Surface(
            color = PanelDark,
            shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
            border = BorderStroke(0.5.dp, BorderDark),
            modifier = Modifier
                .fillMaxWidth()
                .clickable(enabled = false) {}
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 18.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                // Drag handle
                Box(
                    modifier = Modifier
                        .width(36.dp)
                        .height(3.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .background(BorderDark)
                        .align(Alignment.CenterHorizontally)
                )

                // Header
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text(
                            text = "ルーティングと操作設定",
                            color = TextPrimary,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        val telemetry = buildString {
                            append(remoteHostName.ifBlank { "Mac" })
                            if (status == ConnectionStatus.CONNECTED) {
                                append(" · ${fps}fps")
                                rttMs?.let { append(" · ${it}ms") }
                            }
                        }
                        Text(text = telemetry, color = TextFaint, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                    }
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "閉じる",
                        tint = TextMuted,
                        modifier = Modifier
                            .size(20.dp)
                            .clickable { onDismiss() }
                    )
                }

                // 1. Mac Display Selector (prioritized at top when host supports display_select_v1)
                if (hostSupportsDisplaySelect && remoteDisplays.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("Mac 表示画面", color = TextMuted, fontSize = 11.sp, fontWeight = FontWeight.Medium)
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(CardDark)
                                    .border(0.5.dp, BorderInteractive, RoundedCornerShape(8.dp))
                                    .clickable { onRefreshRemoteDisplays() }
                                    .padding(horizontal = 8.dp, vertical = 4.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Refresh,
                                    contentDescription = "画面一覧を更新",
                                    tint = TextMuted,
                                    modifier = Modifier.size(13.dp)
                                )
                                Text("更新", color = TextMuted, fontSize = 10.sp)
                            }
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            remoteDisplays.forEach { display ->
                                val isSelected = display.id == activeDisplayId
                                val subtitle = buildString {
                                    if (display.resolutionLabel.isNotEmpty()) append(display.resolutionLabel)
                                    if (display.isMain) {
                                        if (isNotEmpty()) append(" · ")
                                        append("メイン")
                                    }
                                }
                                Surface(
                                    color = if (isSelected) SignalOrange.copy(alpha = 0.14f) else BgDark,
                                    shape = RoundedCornerShape(10.dp),
                                    border = BorderStroke(
                                        width = if (isSelected) 1.dp else 0.5.dp,
                                        color = if (isSelected) SignalOrange else BorderInteractive
                                    ),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(10.dp))
                                        .clickable { onSelectRemoteDisplay(display.id) }
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 12.dp, vertical = 10.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = display.displayLabel,
                                            color = if (isSelected) TextPrimary else TextMuted,
                                            fontSize = 12.sp,
                                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f)
                                        )
                                        if (subtitle.isNotEmpty()) {
                                            Spacer(modifier = Modifier.width(8.dp))
                                            Text(
                                                text = subtitle,
                                                color = if (isSelected) SignalOrange else TextFaint,
                                                fontSize = 10.sp,
                                                fontFamily = FontFamily.Monospace
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                    HorizontalDivider(thickness = 0.5.dp, color = BorderDark)
                }

                // 2. Target App
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("送信先アプリ", color = TextMuted, fontSize = 11.sp, fontWeight = FontWeight.Medium)
                        if (selectedVoiceTarget == VoiceTarget.SKYDIVE || selectedVoiceTarget == VoiceTarget.AUTO) {
                            Text(
                                text = "方式: ${skydiveInputMode.shortLabel} ⇄",
                                color = SignalOrange,
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .clickable { onToggleSkydiveInputMode() }
                                    .padding(horizontal = 4.dp, vertical = 2.dp)
                            )
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        listOf(
                            VoiceTarget.SKYDIVE,
                            VoiceTarget.ANTIGRAVITY,
                            VoiceTarget.GEMINI,
                            VoiceTarget.AUTO
                        ).forEach { target ->
                            SheetOptionCell(
                                label = target.label,
                                selected = selectedVoiceTarget == target,
                                modifier = Modifier.weight(1f),
                                onClick = { onSelectTarget(target) }
                            )
                        }
                    }
                }

                // 3. Mic Input (Default: Built-in)
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("マイク入力（既定: 本体）", color = TextMuted, fontSize = 11.sp, fontWeight = FontWeight.Medium)
                        Text(
                            text = micInputMode.description,
                            color = TextFaint,
                            fontSize = 10.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        MicInputMode.entries.forEach { mode ->
                            val enabled = !(mode == MicInputMode.BLUETOOTH && !isBluetoothAudioConnected)
                            SheetOptionCell(
                                label = mode.shortLabel,
                                selected = micInputMode == mode,
                                enabled = enabled,
                                modifier = Modifier.weight(1f),
                                onClick = { onSelectMicInputMode(mode) }
                            )
                        }
                    }
                }

                // 4. Speaker Output & Mic Behavior
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text("音声出力", color = TextMuted, fontSize = 11.sp, fontWeight = FontWeight.Medium)
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            SheetOptionCell(
                                label = if (isBluetoothAudioConnected) "BT" else "本体",
                                selected = !isSpeakerMuted,
                                modifier = Modifier.weight(1f),
                                onClick = { if (isSpeakerMuted) onToggleSpeakerMute() }
                            )
                            SheetOptionCell(
                                label = "消音",
                                selected = isSpeakerMuted,
                                modifier = Modifier.weight(1f),
                                onClick = { if (!isSpeakerMuted) onToggleSpeakerMute() }
                            )
                        }
                    }

                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text("マイク方式", color = TextMuted, fontSize = 11.sp, fontWeight = FontWeight.Medium)
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            SheetOptionCell(
                                label = "ホールド",
                                selected = micTriggerMode == MicTriggerMode.HOLD,
                                modifier = Modifier.weight(1f),
                                onClick = { if (micTriggerMode != MicTriggerMode.HOLD) onToggleMicTriggerMode() }
                            )
                            SheetOptionCell(
                                label = "トグル",
                                selected = micTriggerMode == MicTriggerMode.TOGGLE,
                                modifier = Modifier.weight(1f),
                                onClick = { if (micTriggerMode != MicTriggerMode.TOGGLE) onToggleMicTriggerMode() }
                            )
                        }
                    }
                }

                HorizontalDivider(thickness = 0.5.dp, color = BorderDark)

                // 5. Screen & Secondary Controls
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("画面・操作", color = TextMuted, fontSize = 11.sp, fontWeight = FontWeight.Medium)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                    SheetOptionCell(
                        label = if (isRemoteTouchEnabled) "直接タッチ" else "ズーム優先",
                        selected = isRemoteTouchEnabled,
                        modifier = Modifier.weight(1f),
                        onClick = onToggleRemoteTouch
                    )
                    SheetOptionCell(
                        label = "追従: ${followMode.buttonLabel}",
                        selected = followMode != FollowMode.OFF,
                        modifier = Modifier.weight(1f),
                        onClick = onCycleFollowMode
                    )
                    SheetOptionCell(
                        label = streamQualityMode.badgeLabel,
                        selected = false,
                        modifier = Modifier.weight(1f),
                        onClick = onCycleQualityMode
                    )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    SheetOptionCell(
                        label = if (voiceAutoSubmit) "Enter自動送信: ON" else "Enter自動送信: OFF",
                        selected = voiceAutoSubmit,
                        modifier = Modifier.weight(1f),
                        onClick = onToggleVoiceAutoSubmit
                    )
                    Surface(
                        color = BgDark,
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(0.5.dp, BorderDark),
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .clickable { onOpenConnection() }
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Link,
                                contentDescription = "接続設定",
                                tint = TextMuted,
                                modifier = Modifier.size(14.dp)
                            )
                            Text("接続設定", color = TextMuted, fontSize = 11.sp)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SheetOptionCell(
    label: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    Surface(
        color = if (selected) SignalOrange.copy(alpha = 0.14f) else BgDark,
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(
            width = if (selected) 1.dp else 0.5.dp,
            color = if (selected) SignalOrange else BorderDark
        ),
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .clickable(enabled = enabled, onClick = onClick)
    ) {
        Text(
            text = label,
            color = when {
                !enabled -> TextFaint.copy(alpha = 0.5f)
                selected -> TextPrimary
                else -> TextMuted
            },
            fontSize = 11.sp,
            fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
            textAlign = TextAlign.Center,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 6.dp, vertical = 9.dp)
        )
    }
}
