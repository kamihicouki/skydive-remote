package jp.solutus.skydiveremote.ui

import android.content.res.Configuration
import android.view.HapticFeedbackConstants
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CenterFocusStrong
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.KeyboardReturn
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material.icons.filled.PanTool
import androidx.compose.material.icons.filled.RocketLaunch
import androidx.compose.material.icons.filled.SettingsEthernet
import androidx.compose.material.icons.filled.Stars
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.TextFields
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material.icons.filled.VolumeOff
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import jp.solutus.skydiveremote.network.ConnectionStatus
import jp.solutus.skydiveremote.network.StreamQualityMode
import jp.solutus.skydiveremote.tracking.AnnotationState
import jp.solutus.skydiveremote.voice.EffectiveVoiceRoute
import jp.solutus.skydiveremote.voice.MacActiveTarget
import jp.solutus.skydiveremote.voice.MicTriggerMode
import jp.solutus.skydiveremote.voice.SkydiveInputMode
import jp.solutus.skydiveremote.voice.VoiceTarget
import jp.solutus.skydiveremote.voice.VoiceTargetRouter
import kotlinx.coroutines.delay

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

    val view = LocalView.current
    val configuration = LocalConfiguration.current
    val isLandscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

    var showConnectionSheet by rememberSaveable { mutableStateOf(true) }
    var showQuickTextDialog by rememberSaveable { mutableStateOf(false) }
    var clockNowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }

    LaunchedEffect(displayFrame?.timestampMs, annotationState.updatedAtMs, annotationState.active) {
        clockNowMs = System.currentTimeMillis()
        if (annotationState.active) {
            delay(AnnotationState.DEFAULT_STALE_TIMEOUT_MS + 100L)
            clockNowMs = System.currentTimeMillis()
        }
    }

    val isFollowingAnnotation = followMode.usesAnnotation && annotationState.isFreshActive(clockNowMs)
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

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(BgDark)
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        TopStatusHeader(
            status = status,
            statusMessage = statusMessage,
            remoteHostName = remoteHostName,
            fps = fps,
            rttMs = rttMs,
            reconnectAttempt = reconnectAttempt,
            isRemoteTouchEnabled = isRemoteTouchEnabled,
            isViewportExpanded = isViewportExpanded,
            streamQualityMode = streamQualityMode,
            isSpeakerMuted = isSpeakerMuted,
            onToggleConnectionSheet = { showConnectionSheet = !showConnectionSheet },
            onToggleRemoteTouch = {
                view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                viewModel.toggleRemoteTouchMode()
            },
            onToggleViewportExpanded = {
                view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                viewModel.toggleViewportExpanded()
            },
            onOpenQuickText = {
                view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                showQuickTextDialog = true
            },
            onCycleQualityMode = {
                view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                viewModel.cycleStreamQualityMode()
            },
            onToggleMute = {
                view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                viewModel.toggleSpeakerMute()
            }
        )

        val viewportContent: @Composable (Modifier) -> Unit = { boxModifier ->
            Box(
                modifier = boxModifier
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color(0xFF05070A))
                    .border(
                        width = 1.dp,
                        color = when {
                            isPttHeld -> ActiveGreen
                            isRemoteTouchEnabled -> AccentBlue.copy(alpha = 0.85f)
                            isFollowingAnnotation -> AnnotationAmber.copy(alpha = 0.75f)
                            else -> BorderDark
                        },
                        shape = RoundedCornerShape(14.dp)
                    )
            ) {
                MacDisplayViewport(
                    frame = displayFrame,
                    followMode = followMode,
                    annotationState = annotationState,
                    nowMs = clockNowMs,
                    isConnected = isConnected,
                    isRemoteTouchEnabled = isRemoteTouchEnabled,
                    isViewportExpanded = isViewportExpanded,
                    onToggleViewportExpanded = viewModel::toggleViewportExpanded,
                    onZoomDetailChanged = viewModel::setZoomDetailWanted,
                    onRemoteClick = viewModel::sendRemoteClick,
                    onRemoteScroll = viewModel::sendRemoteScroll
                )

                if (isViewportExpanded && !showConnectionSheet) {
                    ExpandedFloatingMicHud(
                        isConnected = isConnected,
                        hasMicPermission = hasMicPermission,
                        isPttHeld = isPttHeld,
                        micTriggerMode = micTriggerMode,
                        selectedTarget = selectedVoiceTarget,
                        skydiveInputMode = skydiveInputMode,
                        macActiveTarget = macActiveTarget,
                        sttPartialText = sttPartialText,
                        onCycleTarget = {
                            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                            viewModel.cycleVoiceTarget()
                        },
                        onToggleTriggerMode = {
                            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                            viewModel.toggleMicTriggerMode()
                        },
                        onRequestMicPermission = onRequestMicPermission,
                        onHoldStart = viewModel::onPttPressed,
                        onHoldEnd = viewModel::onPttReleased,
                        onToggleTap = viewModel::onMicToggleTapped,
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(12.dp)
                    )
                }

                androidx.compose.animation.AnimatedVisibility(
                    visible = actionToast != null && !showConnectionSheet,
                    modifier = Modifier
                        .align(if (isViewportExpanded) Alignment.TopStart else Alignment.BottomCenter)
                        .padding(horizontal = 10.dp, vertical = 10.dp)
                ) {
                    Surface(
                        color = Color(0xDD111827),
                        shape = RoundedCornerShape(50)
                    ) {
                        Text(
                            text = actionToast.orEmpty(),
                            color = TextPrimary,
                            fontSize = 11.sp,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp)
                        )
                    }
                }

                androidx.compose.animation.AnimatedVisibility(
                    visible = showConnectionSheet,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                ) {
                    ConnectionSettingsOverlay(
                        endpointText = endpointText,
                        tokenText = tokenText,
                        status = status,
                        isAutoReconnecting = reconnectAttempt > 0,
                        savedProfiles = savedProfiles,
                        discoveredHosts = discoveredHosts.map { "${it.serviceName} (${it.endpoint})" to it.endpoint },
                        onEndpointChange = viewModel::updateEndpoint,
                        onTokenChange = viewModel::updateToken,
                        onSaveProfile = viewModel::saveCurrentProfile,
                        onSelectProfile = viewModel::connectToProfile,
                        onDeleteProfile = viewModel::deleteProfile,
                        onConnect = { ep -> viewModel.connect(ep) },
                        onDisconnect = viewModel::disconnect
                    )
                }
            }
        }

        val controlContent: @Composable (Modifier) -> Unit = { panelModifier ->
            RemoteControlsPanel(
                isConnected = isConnected,
                hasMicPermission = hasMicPermission,
                isPttHeld = isPttHeld,
                micLevel = micLevel,
                selectedVoiceTarget = selectedVoiceTarget,
                micTriggerMode = micTriggerMode,
                skydiveInputMode = skydiveInputMode,
                voiceAutoSubmit = voiceAutoSubmit,
                macActiveTarget = macActiveTarget,
                sttPartialText = sttPartialText,
                followLabel = if (isFollowingAnnotation) "注釈追従中" else followMode.buttonLabel,
                followActive = followMode.isEnabled,
                followHighlighted = isFollowingAnnotation,
                onSelectVoiceTarget = { target ->
                    view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    viewModel.selectVoiceTarget(target)
                },
                onToggleMicTriggerMode = {
                    view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    viewModel.toggleMicTriggerMode()
                },
                onToggleSkydiveInputMode = {
                    view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    viewModel.toggleSkydiveInputMode()
                },
                onToggleVoiceAutoSubmit = {
                    view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    viewModel.toggleVoiceAutoSubmit()
                },
                onCycleFollowMode = {
                    view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    viewModel.cycleFollowMode()
                },
                onToggleSkydive = {
                    view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_PRESS)
                    viewModel.triggerToggleSkydive()
                },
                onToggleSkydiveMic = {
                    view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_PRESS)
                    viewModel.triggerToggleSkydiveMic()
                },
                onEmergencyStop = {
                    view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_PRESS)
                    viewModel.triggerEmergencyStop()
                },
                onRequestMicPermission = onRequestMicPermission,
                onPttStart = viewModel::onPttPressed,
                onPttEnd = viewModel::onPttReleased,
                onMicToggleTap = viewModel::onMicToggleTapped,
                modifier = panelModifier
            )
        }

        if (isViewportExpanded) {
            viewportContent(
                Modifier
                    .fillMaxSize()
                    .padding(horizontal = 6.dp, vertical = 4.dp)
            )
        } else if (isLandscape) {
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                viewportContent(
                    Modifier
                        .weight(0.58f)
                        .fillMaxHeight()
                )
                controlContent(
                    Modifier
                        .weight(0.42f)
                        .fillMaxHeight()
                )
            }
        } else {
            viewportContent(
                Modifier
                    .fillMaxWidth()
                    .weight(0.50f)
                    .padding(horizontal = 8.dp, vertical = 2.dp)
            )
            controlContent(
                Modifier
                    .fillMaxWidth()
                    .weight(0.50f)
                    .padding(horizontal = 12.dp, vertical = 6.dp)
            )
        }
    }
}

@Composable
private fun TopStatusHeader(
    status: ConnectionStatus,
    statusMessage: String,
    remoteHostName: String,
    fps: Int,
    rttMs: Long?,
    reconnectAttempt: Int,
    isRemoteTouchEnabled: Boolean,
    isViewportExpanded: Boolean,
    streamQualityMode: StreamQualityMode,
    isSpeakerMuted: Boolean,
    onToggleConnectionSheet: () -> Unit,
    onToggleRemoteTouch: () -> Unit,
    onToggleViewportExpanded: () -> Unit,
    onOpenQuickText: () -> Unit,
    onCycleQualityMode: () -> Unit,
    onToggleMute: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp, vertical = 5.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Surface(
            color = PanelDark,
            shape = RoundedCornerShape(50),
            modifier = Modifier
                .weight(1f, fill = false)
                .clickable(onClick = onToggleConnectionSheet)
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val dotColor = when {
                    status == ConnectionStatus.CONNECTED -> ActiveGreen
                    status == ConnectionStatus.CONNECTING || reconnectAttempt > 0 -> AnnotationAmber
                    status == ConnectionStatus.ERROR -> DangerRed
                    else -> TextMuted
                }
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(dotColor)
                )
                Spacer(modifier = Modifier.width(7.dp))
                val title = if (status == ConnectionStatus.CONNECTED) {
                    buildString {
                        append(remoteHostName.ifEmpty { "MacBook" })
                        append(" · ${fps}fps")
                        rttMs?.let { append(" · ${it}ms") }
                    }
                } else {
                    statusMessage
                }
                Text(
                    text = title,
                    color = TextPrimary,
                    fontSize = 11.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.width(5.dp))
                Icon(
                    imageVector = Icons.Default.SettingsEthernet,
                    contentDescription = "接続設定",
                    tint = TextMuted,
                    modifier = Modifier.size(14.dp)
                )
            }
        }

        Spacer(modifier = Modifier.width(6.dp))

        Row(
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Surface(
                color = if (isViewportExpanded) Color(0xFF1E3A8A) else PanelDark,
                shape = CircleShape,
                modifier = Modifier.size(30.dp)
            ) {
                IconButton(onClick = onToggleViewportExpanded) {
                    Icon(
                        imageVector = if (isViewportExpanded) Icons.Default.FullscreenExit else Icons.Default.Fullscreen,
                        contentDescription = "拡大表示切替",
                        tint = if (isViewportExpanded) Color(0xFF93C5FD) else TextPrimary,
                        modifier = Modifier.size(17.dp)
                    )
                }
            }

            Surface(
                color = if (isRemoteTouchEnabled) Color(0xFF1E3A8A) else PanelDark,
                shape = CircleShape,
                modifier = Modifier.size(30.dp)
            ) {
                IconButton(onClick = onToggleRemoteTouch) {
                    Icon(
                        imageVector = Icons.Default.TouchApp,
                        contentDescription = "タッチ操作モード切替",
                        tint = if (isRemoteTouchEnabled) Color(0xFF93C5FD) else TextPrimary,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }

            Surface(
                color = PanelDark,
                shape = CircleShape,
                modifier = Modifier.size(30.dp)
            ) {
                IconButton(onClick = onOpenQuickText) {
                    Icon(
                        imageVector = Icons.Default.Keyboard,
                        contentDescription = "テキスト・キー送信",
                        tint = TextPrimary,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }

            val badgeColor = when (streamQualityMode) {
                StreamQualityMode.AUTO_ADAPTIVE -> ActiveGreen
                StreamQualityMode.H264_HARDWARE -> Color(0xFFA78BFA)
                StreamQualityMode.LAN_HIGH -> AccentBlue
                StreamQualityMode.MOBILE_SAVER -> Color(0xFFFBBF24)
            }
            Surface(
                color = PanelDark,
                shape = RoundedCornerShape(50),
                modifier = Modifier.clickable(onClick = onCycleQualityMode)
            ) {
                Text(
                    text = streamQualityMode.badgeLabel,
                    color = badgeColor,
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp)
                )
            }

            Surface(
                color = PanelDark,
                shape = CircleShape,
                modifier = Modifier.size(30.dp)
            ) {
                IconButton(onClick = onToggleMute) {
                    Icon(
                        imageVector = if (isSpeakerMuted) Icons.Default.VolumeOff else Icons.Default.VolumeUp,
                        contentDescription = "Mac音声ミュート切替",
                        tint = if (isSpeakerMuted) DangerRed else TextPrimary,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun RemoteControlsPanel(
    isConnected: Boolean,
    hasMicPermission: Boolean,
    isPttHeld: Boolean,
    micLevel: Float,
    selectedVoiceTarget: VoiceTarget,
    micTriggerMode: MicTriggerMode,
    skydiveInputMode: SkydiveInputMode,
    voiceAutoSubmit: Boolean,
    macActiveTarget: MacActiveTarget,
    sttPartialText: String,
    followLabel: String,
    followActive: Boolean,
    followHighlighted: Boolean,
    onSelectVoiceTarget: (VoiceTarget) -> Unit,
    onToggleMicTriggerMode: () -> Unit,
    onToggleSkydiveInputMode: () -> Unit,
    onToggleVoiceAutoSubmit: () -> Unit,
    onCycleFollowMode: () -> Unit,
    onToggleSkydive: () -> Unit,
    onToggleSkydiveMic: () -> Unit,
    onEmergencyStop: () -> Unit,
    onRequestMicPermission: () -> Unit,
    onPttStart: () -> Unit,
    onPttEnd: () -> Unit,
    onMicToggleTap: () -> Unit,
    modifier: Modifier = Modifier
) {
    val effectiveRoute = remember(selectedVoiceTarget, macActiveTarget, skydiveInputMode) {
        VoiceTargetRouter.resolve(selectedVoiceTarget, macActiveTarget, skydiveInputMode)
    }
    val isTargetingSkydive = remember(selectedVoiceTarget, macActiveTarget) {
        VoiceTargetRouter.isTargetingSkydive(selectedVoiceTarget, macActiveTarget)
    }
    val activeAccent = voiceTargetAccentColor(selectedVoiceTarget)

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        // 1. Quick Mac & Skydive shortcut row
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            QuickActionButton(
                label = followLabel,
                icon = Icons.Default.CenterFocusStrong,
                active = followActive,
                highlighted = followHighlighted,
                enabled = true,
                onClick = onCycleFollowMode,
                modifier = Modifier.weight(1.26f)
            )
            QuickActionButton(
                label = "⌃Space",
                icon = Icons.Default.OpenInNew,
                active = macActiveTarget.skydiveOverlayState == "active_composer",
                enabled = isConnected,
                onClick = onToggleSkydive,
                modifier = Modifier.weight(0.82f)
            )
            QuickActionButton(
                label = if (macActiveTarget.isSkydiveMicUnmuted) "Sky ⌘D ON" else "Sky ⌘D",
                icon = if (macActiveTarget.isSkydiveMicUnmuted) Icons.Default.GraphicEq else Icons.Default.MicOff,
                active = macActiveTarget.isSkydiveMicUnmuted,
                enabled = isConnected,
                onClick = onToggleSkydiveMic,
                modifier = Modifier.weight(0.92f)
            )
            FilledTonalButton(
                onClick = onEmergencyStop,
                enabled = isConnected,
                colors = ButtonDefaults.filledTonalButtonColors(
                    containerColor = Color(0xFF3B1219),
                    contentColor = Color(0xFFFCA5A5),
                    disabledContainerColor = Color(0xFF1F171A),
                    disabledContentColor = TextMuted
                ),
                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 6.dp),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .weight(0.75f)
                    .height(38.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Stop,
                    contentDescription = null,
                    modifier = Modifier.size(15.dp)
                )
                Spacer(modifier = Modifier.width(2.dp))
                Text("停止", fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
            }
        }

        // 2. Live Mac status + Hold/Toggle switch + Skydive Voice/Text & Enter switch
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 2.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.weight(1f)
            ) {
                val dotColor = when {
                    !isConnected -> TextMuted
                    macActiveTarget.isSkydiveMicUnmuted -> ActiveGreen
                    else -> activeAccent
                }
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(dotColor)
                )
                Spacer(modifier = Modifier.width(5.dp))
                val frontLabel = if (!isConnected) {
                    "音声入力先を選択"
                } else {
                    macActiveTarget.displayAppName
                }
                Text(
                    text = frontLabel,
                    color = TextMuted,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Spacer(modifier = Modifier.width(5.dp))

            Row(
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val isToggle = micTriggerMode == MicTriggerMode.TOGGLE
                CompactSettingChip(
                    label = micTriggerMode.shortLabel,
                    icon = if (isToggle) Icons.Default.Lock else Icons.Default.PanTool,
                    active = isToggle,
                    activeBg = Color(0xFF1E3A8A),
                    activeBorder = AccentBlue,
                    activeText = Color(0xFF93C5FD),
                    onClick = onToggleMicTriggerMode
                )

                if (isTargetingSkydive) {
                    val isTextMode = skydiveInputMode == SkydiveInputMode.TEXT_DICTATION
                    CompactSettingChip(
                        label = if (isTextMode) "文字" else "音声",
                        icon = if (isTextMode) Icons.Default.TextFields else Icons.Default.GraphicEq,
                        active = !isTextMode,
                        activeBg = Color(0xFF0C4A6E),
                        activeBorder = Color(0xFF38BDF8),
                        activeText = Color(0xFFBAE6FD),
                        onClick = onToggleSkydiveInputMode
                    )
                }

                if (effectiveRoute is EffectiveVoiceRoute.TextDictation) {
                    CompactSettingChip(
                        label = if (voiceAutoSubmit) "⏎ ON" else "⏎ OFF",
                        icon = Icons.Default.KeyboardReturn,
                        active = voiceAutoSubmit,
                        activeBg = Color(0xFF064E3B),
                        activeBorder = ActiveGreen.copy(alpha = 0.65f),
                        activeText = Color(0xFF6EE7B7),
                        onClick = onToggleVoiceAutoSubmit
                    )
                }
            }
        }

        // 3. Plan A: High-visibility 4-column Target Chips
        VoiceTargetSelectorRow(
            selectedTarget = selectedVoiceTarget,
            onSelect = onSelectVoiceTarget,
            modifier = Modifier.fillMaxWidth()
        )

        // 4. Mic level meter
        LinearProgressIndicator(
            progress = { if (isPttHeld) micLevel else 0f },
            color = if (isPttHeld) ActiveGreen else activeAccent,
            trackColor = CardDark,
            modifier = Modifier
                .fillMaxWidth()
                .height(5.dp)
                .clip(RoundedCornerShape(4.dp))
        )

        // 5. Large Push-to-Talk / Toggle-to-Talk pad
        PushToTalkPad(
            isConnected = isConnected,
            hasMicPermission = hasMicPermission,
            isPttHeld = isPttHeld,
            micTriggerMode = micTriggerMode,
            selectedTarget = selectedVoiceTarget,
            effectiveRoute = effectiveRoute,
            sttPartialText = sttPartialText,
            onRequestMicPermission = onRequestMicPermission,
            onPressStart = onPttStart,
            onPressEnd = onPttEnd,
            onToggleTap = onMicToggleTap,
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
        )
    }
}

@Composable
private fun CompactSettingChip(
    label: String,
    icon: ImageVector,
    active: Boolean,
    activeBg: Color,
    activeBorder: Color,
    activeText: Color,
    onClick: () -> Unit
) {
    val bg = if (active) activeBg else CardDark
    val border = if (active) activeBorder else BorderDark
    val content = if (active) activeText else TextMuted
    Surface(
        color = bg,
        shape = RoundedCornerShape(50),
        modifier = Modifier
            .border(1.dp, border, RoundedCornerShape(50))
            .clip(RoundedCornerShape(50))
            .clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = content,
                modifier = Modifier.size(11.dp)
            )
            Spacer(modifier = Modifier.width(3.dp))
            Text(
                text = label,
                color = content,
                fontSize = 10.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1
            )
        }
    }
}

private fun voiceTargetAccentColor(target: VoiceTarget): Color = when (target) {
    VoiceTarget.AUTO -> ActiveGreen
    VoiceTarget.SKYDIVE -> AccentBlue
    VoiceTarget.ANTIGRAVITY -> AnnotationAmber
    VoiceTarget.GEMINI -> Color(0xFFA78BFA)
}

private fun voiceTargetIcon(target: VoiceTarget): ImageVector = when (target) {
    VoiceTarget.AUTO -> Icons.Default.AutoAwesome
    VoiceTarget.SKYDIVE -> Icons.Default.GraphicEq
    VoiceTarget.ANTIGRAVITY -> Icons.Default.RocketLaunch
    VoiceTarget.GEMINI -> Icons.Default.Stars
}

@Composable
private fun VoiceTargetSelectorRow(
    selectedTarget: VoiceTarget,
    onSelect: (VoiceTarget) -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        VoiceTarget.entries.forEach { target ->
            val selected = target == selectedTarget
            val accent = voiceTargetAccentColor(target)
            val containerColor by animateColorAsState(
                targetValue = if (selected) accent.copy(alpha = 0.22f) else CardDark,
                label = "chip_bg_${target.wireKey}"
            )
            val borderColor by animateColorAsState(
                targetValue = if (selected) accent else BorderDark,
                label = "chip_border_${target.wireKey}"
            )

            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
                modifier = Modifier
                    .weight(1f)
                    .height(50.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(containerColor)
                    .border(
                        width = if (selected) 1.8.dp else 1.dp,
                        color = borderColor,
                        shape = RoundedCornerShape(14.dp)
                    )
                    .clickable { onSelect(target) }
                    .padding(horizontal = 4.dp, vertical = 4.dp)
            ) {
                Icon(
                    imageVector = voiceTargetIcon(target),
                    contentDescription = target.label,
                    tint = if (selected) accent else Color(0xFFD1D5DB),
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = target.label,
                    color = if (selected) Color.White else Color(0xFFE5E7EB),
                    fontSize = 11.5.sp,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center
                )
            }
        }
    }
}

@Composable
private fun QuickActionButton(
    label: String,
    icon: ImageVector,
    active: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    highlighted: Boolean = false
) {
    val containerColor = when {
        highlighted -> Color(0xFF451A03)
        active -> Color(0xFF1E3A8A)
        else -> CardDark
    }
    val contentColor = when {
        highlighted -> Color(0xFFFCD34D)
        active -> Color(0xFF93C5FD)
        else -> TextPrimary
    }

    FilledTonalButton(
        onClick = onClick,
        enabled = enabled,
        colors = ButtonDefaults.filledTonalButtonColors(
            containerColor = containerColor,
            contentColor = contentColor,
            disabledContainerColor = Color(0xFF151A24),
            disabledContentColor = TextMuted
        ),
        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 5.dp),
        shape = RoundedCornerShape(12.dp),
        modifier = modifier.height(38.dp)
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(14.dp))
        Spacer(modifier = Modifier.width(3.dp))
        Text(label, fontSize = 10.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun PushToTalkPad(
    isConnected: Boolean,
    hasMicPermission: Boolean,
    isPttHeld: Boolean,
    micTriggerMode: MicTriggerMode,
    selectedTarget: VoiceTarget,
    effectiveRoute: EffectiveVoiceRoute,
    sttPartialText: String,
    onRequestMicPermission: () -> Unit,
    onPressStart: () -> Unit,
    onPressEnd: () -> Unit,
    onToggleTap: () -> Unit,
    modifier: Modifier = Modifier
) {
    val view = LocalView.current
    val currentConnected by rememberUpdatedState(isConnected)
    val currentHasMic by rememberUpdatedState(hasMicPermission)
    val currentTriggerMode by rememberUpdatedState(micTriggerMode)
    val currentIsHeld by rememberUpdatedState(isPttHeld)
    val currentRequestMic by rememberUpdatedState(onRequestMicPermission)
    val currentPressStart by rememberUpdatedState(onPressStart)
    val currentPressEnd by rememberUpdatedState(onPressEnd)
    val currentToggleTap by rememberUpdatedState(onToggleTap)

    DisposableEffect(Unit) {
        onDispose {
            if (currentTriggerMode == MicTriggerMode.HOLD && currentIsHeld) {
                currentPressEnd()
            }
        }
    }

    val idleTop = when (selectedTarget) {
        VoiceTarget.ANTIGRAVITY -> Color(0xFFB45309)
        VoiceTarget.GEMINI -> Color(0xFF6D28D9)
        else -> Color(0xFF1D4ED8)
    }
    val idleBottom = when (selectedTarget) {
        VoiceTarget.ANTIGRAVITY -> Color(0xFF78350F)
        VoiceTarget.GEMINI -> Color(0xFF4C1D95)
        else -> Color(0xFF1E3A8A)
    }
    val idleBorder = voiceTargetAccentColor(selectedTarget).copy(alpha = 0.55f)

    val bgTop by animateColorAsState(
        targetValue = when {
            !hasMicPermission || !isConnected -> Color(0xFF1F2937)
            isPttHeld -> Color(0xFF059669)
            else -> idleTop
        },
        label = "ptt_top"
    )
    val bgBottom by animateColorAsState(
        targetValue = when {
            !hasMicPermission || !isConnected -> Color(0xFF111827)
            isPttHeld -> Color(0xFF047857)
            else -> idleBottom
        },
        label = "ptt_bottom"
    )

    val isToggle = micTriggerMode == MicTriggerMode.TOGGLE

    val routeBadgeText = when (effectiveRoute) {
        is EffectiveVoiceRoute.SkydiveAudio -> if (effectiveRoute.willAutoOpenSkydive) {
            "BlackHole + ⌘D 自動ミュート解除 · ${micTriggerMode.shortLabel}"
        } else {
            "Skydive マイクON直結 (BlackHole) · ${micTriggerMode.shortLabel}"
        }

        is EffectiveVoiceRoute.TextDictation ->
            "音声認識 → ${effectiveRoute.displayTargetName} · ${micTriggerMode.shortLabel}"
    }

    val mainLabel = when {
        !hasMicPermission -> "タップしてマイク権限を許可"
        !isConnected -> "MacBookに接続すると音声入力できます"
        isPttHeld -> if (isToggle) {
            when (effectiveRoute) {
                is EffectiveVoiceRoute.SkydiveAudio -> "Skydive 通話中 — タップで停止"
                is EffectiveVoiceRoute.TextDictation -> "${effectiveRoute.displayTargetName} 認識中 — タップで送信"
            }
        } else {
            when (effectiveRoute) {
                is EffectiveVoiceRoute.SkydiveAudio -> "Skydive へ音声送信中..."
                is EffectiveVoiceRoute.TextDictation -> "${effectiveRoute.displayTargetName} へ音声認識中..."
            }
        }
        else -> if (isToggle) {
            when (effectiveRoute) {
                is EffectiveVoiceRoute.SkydiveAudio -> "タップして Skydive に話す (TOGGLE)"
                is EffectiveVoiceRoute.TextDictation -> "タップして ${effectiveRoute.displayTargetName} に入力"
            }
        } else {
            when (effectiveRoute) {
                is EffectiveVoiceRoute.SkydiveAudio -> "長押しで Skydive に話す (HOLD)"
                is EffectiveVoiceRoute.TextDictation -> "長押しで ${effectiveRoute.displayTargetName} に入力"
            }
        }
    }

    val subLabel = when {
        isPttHeld && effectiveRoute is EffectiveVoiceRoute.TextDictation && sttPartialText.isNotBlank() ->
            "「$sttPartialText」"
        isPttHeld && isToggle ->
            "もう一度タップするとマイクを停止・送信します"
        isPttHeld && effectiveRoute is EffectiveVoiceRoute.TextDictation ->
            "話し終えて指を離すとテキスト送信します"
        isPttHeld ->
            "指を離すと即座に停止し Skydive を自動ミュートします"
        isToggle ->
            "1回タップで録音開始 · 再タップで停止（連続発話対応）"
        else ->
            "押している間だけ入力 · 離すと自動で元に戻ります"
    }

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .clip(RoundedCornerShape(22.dp))
            .background(Brush.verticalGradient(listOf(bgTop, bgBottom)))
            .border(
                width = if (isPttHeld) 2.5.dp else 1.2.dp,
                color = if (isPttHeld) Color(0xFF6EE7B7) else idleBorder,
                shape = RoundedCornerShape(22.dp)
            )
            .pointerInput(micTriggerMode) {
                if (micTriggerMode == MicTriggerMode.TOGGLE) {
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false)
                        val up = waitForUpOrCancellation()
                        if (up != null) {
                            if (!currentHasMic) {
                                currentRequestMic()
                            } else if (currentConnected) {
                                view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_PRESS)
                                currentToggleTap()
                            }
                        }
                    }
                } else {
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false)
                        if (!currentHasMic) {
                            currentRequestMic()
                            waitForUpOrCancellation()
                            return@awaitEachGesture
                        }
                        if (!currentConnected) {
                            waitForUpOrCancellation()
                            return@awaitEachGesture
                        }

                        view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_PRESS)
                        currentPressStart()
                        try {
                            waitForUpOrCancellation()
                        } finally {
                            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                            currentPressEnd()
                        }
                    }
                }
            }
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
        ) {
            if (isConnected && hasMicPermission) {
                Surface(
                    color = Color.Black.copy(alpha = 0.28f),
                    shape = RoundedCornerShape(50)
                ) {
                    Text(
                        text = routeBadgeText,
                        color = Color.White.copy(alpha = 0.92f),
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp)
                    )
                }
                Spacer(modifier = Modifier.height(6.dp))
            }
            val pulseTransition = rememberInfiniteTransition(label = "mic_pulse")
            val pulseAlpha by pulseTransition.animateFloat(
                initialValue = 0.22f,
                targetValue = 0.65f,
                animationSpec = infiniteRepeatable(
                    animation = tween(durationMillis = 650),
                    repeatMode = RepeatMode.Reverse
                ),
                label = "mic_pulse_alpha"
            )
            val activeCircleColor = when {
                !isPttHeld -> Color.White.copy(alpha = 0.15f)
                isToggle -> Color(0xFFDC2626)
                else -> Color(0xFFEF4444)
            }
            val activeIcon = when {
                !isPttHeld -> Icons.Default.Mic
                isToggle -> Icons.Default.Stop
                else -> Icons.Default.GraphicEq
            }
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(56.dp)
                    .clip(CircleShape)
                    .background(
                        if (isPttHeld) Color.White.copy(alpha = pulseAlpha * 0.45f) else Color.Transparent
                    )
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(46.dp)
                        .clip(CircleShape)
                        .background(activeCircleColor)
                        .border(
                            width = if (isPttHeld) 2.dp else 0.dp,
                            color = if (isPttHeld) Color.White.copy(alpha = 0.92f) else Color.Transparent,
                            shape = CircleShape
                        )
                ) {
                    Icon(
                        imageVector = activeIcon,
                        contentDescription = if (isPttHeld) "音声入力中" else "Microphone",
                        tint = Color.White,
                        modifier = Modifier.size(27.dp)
                    )
                }
            }
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = mainLabel,
                color = Color.White,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = subLabel,
                color = Color.White.copy(alpha = 0.84f),
                fontSize = 11.5.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center
            )
        }
    }
}

@Composable
private fun ExpandedFloatingMicHud(
    isConnected: Boolean,
    hasMicPermission: Boolean,
    isPttHeld: Boolean,
    micTriggerMode: MicTriggerMode,
    selectedTarget: VoiceTarget,
    skydiveInputMode: SkydiveInputMode,
    macActiveTarget: MacActiveTarget,
    sttPartialText: String,
    onCycleTarget: () -> Unit,
    onToggleTriggerMode: () -> Unit,
    onRequestMicPermission: () -> Unit,
    onHoldStart: () -> Unit,
    onHoldEnd: () -> Unit,
    onToggleTap: () -> Unit,
    modifier: Modifier = Modifier
) {
    val view = LocalView.current
    val currentConnected by rememberUpdatedState(isConnected)
    val currentHasMic by rememberUpdatedState(hasMicPermission)
    val currentRequestMic by rememberUpdatedState(onRequestMicPermission)
    val currentHoldStart by rememberUpdatedState(onHoldStart)
    val currentHoldEnd by rememberUpdatedState(onHoldEnd)
    val currentToggleTap by rememberUpdatedState(onToggleTap)

    val accent = voiceTargetAccentColor(selectedTarget)
    val isToggle = micTriggerMode == MicTriggerMode.TOGGLE
    val effectiveRoute = remember(selectedTarget, macActiveTarget, skydiveInputMode) {
        VoiceTargetRouter.resolve(selectedTarget, macActiveTarget, skydiveInputMode)
    }

    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Column(
            horizontalAlignment = Alignment.End,
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            if (isPttHeld && sttPartialText.isNotBlank()) {
                Surface(
                    color = Color(0xDD064E3B),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.widthIn(max = 230.dp)
                ) {
                    Text(
                        text = "「$sttPartialText」",
                        color = Color.White,
                        fontSize = 11.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                    )
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                Surface(
                    color = Color(0xCC0F172A),
                    shape = RoundedCornerShape(50),
                    modifier = Modifier
                        .border(1.dp, accent.copy(alpha = 0.75f), RoundedCornerShape(50))
                        .clip(RoundedCornerShape(50))
                        .clickable(onClick = onCycleTarget)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp)
                    ) {
                        Icon(
                            imageVector = voiceTargetIcon(selectedTarget),
                            contentDescription = null,
                            tint = accent,
                            modifier = Modifier.size(13.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        val label = when (effectiveRoute) {
                            is EffectiveVoiceRoute.SkydiveAudio -> "Skydive"
                            is EffectiveVoiceRoute.TextDictation -> effectiveRoute.displayTargetName
                        }
                        Text(
                            text = if (selectedTarget == VoiceTarget.AUTO) "Auto($label)" else selectedTarget.label,
                            color = Color.White,
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }

                Surface(
                    color = if (isToggle) Color(0xCC1E3A8A) else Color(0xCC0F172A),
                    shape = RoundedCornerShape(50),
                    modifier = Modifier
                        .border(1.dp, if (isToggle) AccentBlue else BorderDark, RoundedCornerShape(50))
                        .clip(RoundedCornerShape(50))
                        .clickable(onClick = onToggleTriggerMode)
                ) {
                    Text(
                        text = micTriggerMode.shortLabel,
                        color = if (isToggle) Color(0xFF93C5FD) else TextPrimary,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp)
                    )
                }
            }
        }

        val fabBg = when {
            !isConnected || !hasMicPermission -> Color(0xCC374151)
            isPttHeld -> Color(0xFFDC2626)
            else -> accent
        }
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(56.dp)
                .clip(CircleShape)
                .background(fabBg)
                .border(
                    width = if (isPttHeld) 2.8.dp else 1.5.dp,
                    color = if (isPttHeld) Color.White else Color.White.copy(alpha = 0.5f),
                    shape = CircleShape
                )
                .pointerInput(micTriggerMode) {
                    if (micTriggerMode == MicTriggerMode.TOGGLE) {
                        awaitEachGesture {
                            awaitFirstDown(requireUnconsumed = false)
                            val up = waitForUpOrCancellation()
                            if (up != null) {
                                if (!currentHasMic) {
                                    currentRequestMic()
                                } else if (currentConnected) {
                                    view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_PRESS)
                                    currentToggleTap()
                                }
                            }
                        }
                    } else {
                        awaitEachGesture {
                            awaitFirstDown(requireUnconsumed = false)
                            if (!currentHasMic) {
                                currentRequestMic()
                                waitForUpOrCancellation()
                                return@awaitEachGesture
                            }
                            if (!currentConnected) {
                                waitForUpOrCancellation()
                                return@awaitEachGesture
                            }
                            view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_PRESS)
                            currentHoldStart()
                            try {
                                waitForUpOrCancellation()
                            } finally {
                                view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                currentHoldEnd()
                            }
                        }
                    }
                }
        ) {
            Icon(
                imageVector = when {
                    !isPttHeld -> Icons.Default.Mic
                    isToggle -> Icons.Default.Stop
                    else -> Icons.Default.GraphicEq
                },
                contentDescription = if (isPttHeld) "音声入力中" else "音声入力",
                tint = Color.White,
                modifier = Modifier.size(26.dp)
            )
        }
    }
}
