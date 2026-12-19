package jp.solutus.skydiveremote.ui

import android.content.res.Configuration
import android.view.HapticFeedbackConstants
import androidx.compose.animation.animateColorAsState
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CenterFocusStrong
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.KeyboardReturn
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material.icons.filled.RocketLaunch
import androidx.compose.material.icons.filled.SettingsEthernet
import androidx.compose.material.icons.filled.Stars
import androidx.compose.material.icons.filled.Stop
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
    val voiceAutoSubmit by viewModel.voiceAutoSubmit.collectAsState()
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
            streamQualityMode = streamQualityMode,
            isSpeakerMuted = isSpeakerMuted,
            onToggleConnectionSheet = { showConnectionSheet = !showConnectionSheet },
            onToggleRemoteTouch = {
                view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                viewModel.toggleRemoteTouchMode()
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
                    onRemoteClick = viewModel::sendRemoteClick,
                    onRemoteScroll = viewModel::sendRemoteScroll
                )

                androidx.compose.animation.AnimatedVisibility(
                    visible = actionToast != null && !showConnectionSheet,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 10.dp)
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
                onEmergencyStop = {
                    view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_PRESS)
                    viewModel.triggerEmergencyStop()
                },
                onRequestMicPermission = onRequestMicPermission,
                onPttStart = viewModel::onPttPressed,
                onPttEnd = viewModel::onPttReleased,
                modifier = panelModifier
            )
        }

        if (isLandscape) {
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
    streamQualityMode: StreamQualityMode,
    isSpeakerMuted: Boolean,
    onToggleConnectionSheet: () -> Unit,
    onToggleRemoteTouch: () -> Unit,
    onOpenQuickText: () -> Unit,
    onCycleQualityMode: () -> Unit,
    onToggleMute: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp, vertical = 6.dp),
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
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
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
                Spacer(modifier = Modifier.width(8.dp))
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
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.width(6.dp))
                Icon(
                    imageVector = Icons.Default.SettingsEthernet,
                    contentDescription = "接続設定",
                    tint = TextMuted,
                    modifier = Modifier.size(15.dp)
                )
            }
        }

        Spacer(modifier = Modifier.width(6.dp))

        Row(
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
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
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp)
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
    voiceAutoSubmit: Boolean,
    macActiveTarget: MacActiveTarget,
    sttPartialText: String,
    followLabel: String,
    followActive: Boolean,
    followHighlighted: Boolean,
    onSelectVoiceTarget: (VoiceTarget) -> Unit,
    onToggleVoiceAutoSubmit: () -> Unit,
    onCycleFollowMode: () -> Unit,
    onToggleSkydive: () -> Unit,
    onEmergencyStop: () -> Unit,
    onRequestMicPermission: () -> Unit,
    onPttStart: () -> Unit,
    onPttEnd: () -> Unit,
    modifier: Modifier = Modifier
) {
    val effectiveRoute = remember(selectedVoiceTarget, macActiveTarget) {
        VoiceTargetRouter.resolve(selectedVoiceTarget, macActiveTarget)
    }
    val activeAccent = voiceTargetAccentColor(selectedVoiceTarget)

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        // 1. Quick Mac action row
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            QuickActionButton(
                label = followLabel,
                icon = Icons.Default.CenterFocusStrong,
                active = followActive,
                highlighted = followHighlighted,
                enabled = true,
                onClick = onCycleFollowMode,
                modifier = Modifier.weight(1.15f)
            )
            QuickActionButton(
                label = "表示 ⌃Space",
                icon = Icons.Default.OpenInNew,
                active = false,
                enabled = isConnected,
                onClick = onToggleSkydive,
                modifier = Modifier.weight(1f)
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
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .weight(0.85f)
                    .height(40.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Stop,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(3.dp))
                Text("停止", fontSize = 12.sp, fontWeight = FontWeight.Bold)
            }
        }

        // 2. Live Mac frontmost indicator + Enter auto-submit toggle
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
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(if (isConnected) activeAccent else TextMuted)
                )
                Spacer(modifier = Modifier.width(6.dp))
                val frontLabel = if (!isConnected) {
                    "音声入力先を選択"
                } else {
                    "Mac前面: ${macActiveTarget.displayAppName}"
                }
                Text(
                    text = frontLabel,
                    color = TextMuted,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Spacer(modifier = Modifier.width(8.dp))

            val enterBg = if (voiceAutoSubmit) Color(0xFF064E3B) else CardDark
            val enterBorder = if (voiceAutoSubmit) ActiveGreen.copy(alpha = 0.65f) else BorderDark
            val enterText = if (voiceAutoSubmit) Color(0xFF6EE7B7) else TextMuted
            Surface(
                color = enterBg,
                shape = RoundedCornerShape(50),
                modifier = Modifier
                    .border(1.dp, enterBorder, RoundedCornerShape(50))
                    .clip(RoundedCornerShape(50))
                    .clickable(onClick = onToggleVoiceAutoSubmit)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Default.KeyboardReturn,
                        contentDescription = null,
                        tint = enterText,
                        modifier = Modifier.size(12.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = if (voiceAutoSubmit) "Enter送信 ON" else "Enter送信 OFF",
                        color = enterText,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.SemiBold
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

        // 5. Large Push-to-Talk pad
        PushToTalkPad(
            isConnected = isConnected,
            hasMicPermission = hasMicPermission,
            isPttHeld = isPttHeld,
            selectedTarget = selectedVoiceTarget,
            effectiveRoute = effectiveRoute,
            sttPartialText = sttPartialText,
            onRequestMicPermission = onRequestMicPermission,
            onPressStart = onPttStart,
            onPressEnd = onPttEnd,
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
        )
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
                    .height(52.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(containerColor)
                    .border(
                        width = if (selected) 1.8.dp else 1.dp,
                        color = borderColor,
                        shape = RoundedCornerShape(14.dp)
                    )
                    .clickable { onSelect(target) }
                    .padding(horizontal = 4.dp, vertical = 5.dp)
            ) {
                Icon(
                    imageVector = voiceTargetIcon(target),
                    contentDescription = target.label,
                    tint = if (selected) accent else Color(0xFFD1D5DB),
                    modifier = Modifier.size(19.dp)
                )
                Spacer(modifier = Modifier.height(3.dp))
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
        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
        shape = RoundedCornerShape(12.dp),
        modifier = modifier.height(40.dp)
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(15.dp))
        Spacer(modifier = Modifier.width(4.dp))
        Text(label, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun PushToTalkPad(
    isConnected: Boolean,
    hasMicPermission: Boolean,
    isPttHeld: Boolean,
    selectedTarget: VoiceTarget,
    effectiveRoute: EffectiveVoiceRoute,
    sttPartialText: String,
    onRequestMicPermission: () -> Unit,
    onPressStart: () -> Unit,
    onPressEnd: () -> Unit,
    modifier: Modifier = Modifier
) {
    val view = LocalView.current
    val currentConnected by rememberUpdatedState(isConnected)
    val currentHasMic by rememberUpdatedState(hasMicPermission)
    val currentRequestMic by rememberUpdatedState(onRequestMicPermission)
    val currentPressStart by rememberUpdatedState(onPressStart)
    val currentPressEnd by rememberUpdatedState(onPressEnd)

    DisposableEffect(Unit) {
        onDispose {
            currentPressEnd()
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

    val routeBadgeText = when (effectiveRoute) {
        is EffectiveVoiceRoute.SkydiveAudio -> if (effectiveRoute.willAutoOpenSkydive) {
            "⌃Space 自動起動 + 仮想マイク"
        } else {
            "仮想マイク直結 (BlackHole)"
        }

        is EffectiveVoiceRoute.TextDictation -> "音声認識 → ${effectiveRoute.displayTargetName} へ入力"
    }

    val mainLabel = when {
        !hasMicPermission -> "タップしてマイク権限を許可"
        !isConnected -> "MacBookに接続すると通話できます"
        isPttHeld -> when (effectiveRoute) {
            is EffectiveVoiceRoute.SkydiveAudio -> "Skydive へ音声送信中..."
            is EffectiveVoiceRoute.TextDictation -> "${effectiveRoute.displayTargetName} へ音声認識中..."
        }
        else -> when (effectiveRoute) {
            is EffectiveVoiceRoute.SkydiveAudio -> "Skydive に話す (HOLD TO TALK)"
            is EffectiveVoiceRoute.TextDictation -> "${effectiveRoute.displayTargetName} に音声入力 (HOLD)"
        }
    }

    val subLabel = when {
        isPttHeld && effectiveRoute is EffectiveVoiceRoute.TextDictation && sttPartialText.isNotBlank() ->
            "「$sttPartialText」"
        isPttHeld && effectiveRoute is EffectiveVoiceRoute.TextDictation ->
            "話し終えて指を離すとテキスト送信します"
        isPttHeld ->
            "指を離すと即座にマイク送信を停止します"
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
            .pointerInput(Unit) {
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
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
        ) {
            if (isConnected && hasMicPermission) {
                Surface(
                    color = Color.Black.copy(alpha = 0.26f),
                    shape = RoundedCornerShape(50)
                ) {
                    Text(
                        text = routeBadgeText,
                        color = Color.White.copy(alpha = 0.9f),
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp)
                    )
                }
                Spacer(modifier = Modifier.height(8.dp))
            }
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(50.dp)
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = if (isPttHeld) 0.24f else 0.14f))
            ) {
                Icon(
                    imageVector = Icons.Default.Mic,
                    contentDescription = "Push to Talk",
                    tint = Color.White,
                    modifier = Modifier.size(28.dp)
                )
            }
            Spacer(modifier = Modifier.height(7.dp))
            Text(
                text = mainLabel,
                color = Color.White,
                fontSize = 15.5.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center
            )
            Spacer(modifier = Modifier.height(3.dp))
            Text(
                text = subLabel,
                color = Color.White.copy(alpha = 0.82f),
                fontSize = 11.5.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center
            )
        }
    }
}
