package jp.solutus.skydiveremote.ui

import android.view.HapticFeedbackConstants
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CenterFocusStrong
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.LinkOff
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material.icons.filled.SettingsEthernet
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.VolumeOff
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import jp.solutus.skydiveremote.network.ConnectionStatus
import jp.solutus.skydiveremote.network.DisplayFrame
import jp.solutus.skydiveremote.tracking.AnnotationState
import jp.solutus.skydiveremote.tracking.FocusTarget
import jp.solutus.skydiveremote.tracking.FollowMode
import jp.solutus.skydiveremote.tracking.ViewportTransformCalculator
import kotlinx.coroutines.delay

private val BgDark = Color(0xFF0B0E14)
private val PanelDark = Color(0xFF141923)
private val CardDark = Color(0xFF1C2331)
private val AccentBlue = Color(0xFF3B82F6)
private val ActiveGreen = Color(0xFF10B981)
private val AnnotationAmber = Color(0xFFF59E0B)
private val DangerRed = Color(0xFFEF4444)
private val TextPrimary = Color(0xFFF3F4F6)
private val TextMuted = Color(0xFF9CA3AF)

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
    val endpointText by viewModel.endpointText.collectAsState()
    val tokenText by viewModel.tokenText.collectAsState()
    val reconnectAttempt by viewModel.reconnectAttempt.collectAsState()
    val isPttHeld by viewModel.isPttHeld.collectAsState()
    val followMode by viewModel.followMode.collectAsState()
    val isMobilePreset by viewModel.isMobilePreset.collectAsState()
    val isSpeakerMuted by viewModel.isSpeakerMuted.collectAsState()
    val actionToast by viewModel.actionToast.collectAsState()

    val view = LocalView.current
    var showConnectionSheet by remember { mutableStateOf(true) }
    var clockNowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }

    LaunchedEffect(displayFrame?.timestampMs, annotationState.updatedAtMs, annotationState.active) {
        clockNowMs = System.currentTimeMillis()
        if (annotationState.active) {
            delay(AnnotationState.DEFAULT_STALE_TIMEOUT_MS + 100L)
            clockNowMs = System.currentTimeMillis()
        }
    }

    val isFollowingAnnotation = followMode.usesAnnotation && annotationState.isFreshActive(clockNowMs)

    LaunchedEffect(status, reconnectAttempt) {
        if (status == ConnectionStatus.CONNECTED) {
            showConnectionSheet = false
        } else if (status == ConnectionStatus.ERROR && reconnectAttempt == 0) {
            showConnectionSheet = true
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(BgDark)
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        // ============================================================
        // TOP STATUS BAR (Outside Display Viewport so Mac menu bar is NEVER covered)
        // ============================================================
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
                    .clickable { showConnectionSheet = !showConnectionSheet }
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
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    color = PanelDark,
                    shape = RoundedCornerShape(50),
                    modifier = Modifier.clickable {
                        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        viewModel.toggleStreamPreset()
                    }
                ) {
                    Text(
                        text = if (isMobilePreset) "Mobile省帯域" else "LAN高画質",
                        color = if (isMobilePreset) Color(0xFFFBBF24) else AccentBlue,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                    )
                }

                Surface(
                    color = PanelDark,
                    shape = CircleShape,
                    modifier = Modifier.size(30.dp)
                ) {
                    IconButton(onClick = {
                        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        viewModel.toggleSpeakerMute()
                    }) {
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

        // ============================================================
        // UPPER AREA (~58%): Live MacBook Display Viewport
        // ============================================================
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(0.58f)
                .padding(horizontal = 8.dp, vertical = 2.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(Color(0xFF05070A))
                .border(
                    width = 1.dp,
                    color = when {
                        isPttHeld -> ActiveGreen
                        isFollowingAnnotation -> AnnotationAmber.copy(alpha = 0.75f)
                        else -> Color(0xFF263042)
                    },
                    shape = RoundedCornerShape(14.dp)
                )
        ) {
            MacDisplayViewport(
                frame = displayFrame,
                followMode = followMode,
                annotationState = annotationState,
                nowMs = clockNowMs,
                isConnected = status == ConnectionStatus.CONNECTED
            )

            // Brief non-blocking feedback pill at bottom of viewport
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

            // Expandable LAN / Tailscale Connection Drawer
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
                    discoveredHosts = discoveredHosts.map { "${it.serviceName} (${it.endpoint})" to it.endpoint },
                    onEndpointChange = viewModel::updateEndpoint,
                    onTokenChange = viewModel::updateToken,
                    onConnect = { ep -> viewModel.connect(ep) },
                    onDisconnect = viewModel::disconnect
                )
            }
        }

        // ============================================================
        // LOWER AREA (~42%): Clean Remote Controls + Hold-to-Talk Pad
        // ============================================================
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(0.42f)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // 1. Quick Control Bar (Annotation/Cursor Follow, Toggle Skydive, Emergency Stop)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                QuickActionButton(
                    label = if (isFollowingAnnotation) "注釈追従中" else followMode.buttonLabel,
                    icon = Icons.Default.CenterFocusStrong,
                    active = followMode.isEnabled,
                    highlighted = isFollowingAnnotation,
                    enabled = true,
                    onClick = {
                        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        viewModel.cycleFollowMode()
                    },
                    modifier = Modifier.weight(1.15f)
                )
                QuickActionButton(
                    label = "表示 ⌃Space",
                    icon = Icons.Default.OpenInNew,
                    active = false,
                    enabled = status == ConnectionStatus.CONNECTED,
                    onClick = {
                        view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_PRESS)
                        viewModel.triggerToggleSkydive()
                    },
                    modifier = Modifier.weight(1f)
                )
                FilledTonalButton(
                    onClick = {
                        view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_PRESS)
                        viewModel.triggerEmergencyStop()
                    },
                    enabled = status == ConnectionStatus.CONNECTED,
                    colors = ButtonDefaults.filledTonalButtonColors(
                        containerColor = Color(0xFF3B1219),
                        contentColor = Color(0xFFFCA5A5),
                        disabledContainerColor = Color(0xFF1F171A),
                        disabledContentColor = TextMuted
                    ),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .weight(0.85f)
                        .height(44.dp)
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

            // 2. Slim Live Mic Level Indicator
            LinearProgressIndicator(
                progress = { if (isPttHeld) micLevel else 0f },
                color = ActiveGreen,
                trackColor = CardDark,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(RoundedCornerShape(4.dp))
            )

            // 3. Large Ergonomic Push-to-Talk Pad
            PushToTalkPad(
                isConnected = status == ConnectionStatus.CONNECTED,
                hasMicPermission = hasMicPermission,
                isPttHeld = isPttHeld,
                onRequestMicPermission = onRequestMicPermission,
                onPressStart = viewModel::onPttPressed,
                onPressEnd = viewModel::onPttReleased,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
            )
        }
    }
}

@Composable
private fun MacDisplayViewport(
    frame: DisplayFrame?,
    followMode: FollowMode,
    annotationState: AnnotationState,
    nowMs: Long,
    isConnected: Boolean
) {
    var containerSize by remember { mutableStateOf(IntSize.Zero) }
    var manualScale by remember { mutableFloatStateOf(1f) }
    var manualOffset by remember { mutableStateOf(Offset.Zero) }

    val containerW = containerSize.width.toFloat().coerceAtLeast(1f)
    val containerH = containerSize.height.toFloat().coerceAtLeast(1f)
    val bmpW = (frame?.bitmap?.width ?: 1280).toFloat().coerceAtLeast(1f)
    val bmpH = (frame?.bitmap?.height ?: 800).toFloat().coerceAtLeast(1f)

    val cursorX = frame?.cursorX ?: 0.5f
    val cursorY = frame?.cursorY ?: 0.5f

    val camera = ViewportTransformCalculator.compute(
        containerWidth = containerW,
        containerHeight = containerH,
        bitmapWidth = bmpW,
        bitmapHeight = bmpH,
        followMode = followMode,
        cursorX = cursorX,
        cursorY = cursorY,
        annotation = annotationState,
        nowMs = nowMs,
        manualScale = manualScale,
        manualOffsetX = manualOffset.x,
        manualOffsetY = manualOffset.y
    )

    val drawnW = camera.drawnWidth
    val drawnH = camera.drawnHeight
    val heightFitScale = camera.heightFitScale
    val manualEnabled = camera.manualGestureEnabled

    val animatedScale by animateFloatAsState(
        targetValue = camera.targetScale,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "zoom_scale"
    )
    val animatedOffsetX by animateFloatAsState(
        targetValue = camera.targetOffsetX,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "offset_x"
    )
    val animatedOffsetY by animateFloatAsState(
        targetValue = camera.targetOffsetY,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "offset_y"
    )

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .fillMaxSize()
            .clipToBounds()
            .onSizeChanged { containerSize = it }
            .pointerInput(manualEnabled, drawnW, drawnH, containerSize) {
                detectTapGestures(
                    onDoubleTap = {
                        if (manualEnabled) {
                            manualScale = if (manualScale > 1.1f) 1f else heightFitScale.coerceAtLeast(1.8f)
                            manualOffset = Offset.Zero
                        }
                    }
                )
            }
            .pointerInput(manualEnabled, drawnW, drawnH, containerSize) {
                if (manualEnabled) {
                    detectTransformGestures { _, pan, zoom, _ ->
                        val newScale = (manualScale * zoom).coerceIn(1f, 4f)
                        manualScale = newScale
                        val newScaledW = drawnW * newScale
                        val newScaledH = drawnH * newScale
                        val newMaxX = ((newScaledW - containerW) / 2f).coerceAtLeast(0f)
                        val newMaxY = ((newScaledH - containerH) / 2f).coerceAtLeast(0f)
                        if (newScale <= 1.01f) {
                            manualOffset = Offset.Zero
                        } else {
                            manualOffset = Offset(
                                x = (manualOffset.x + pan.x).coerceIn(-newMaxX, newMaxX),
                                y = (manualOffset.y + pan.y).coerceIn(-newMaxY, newMaxY)
                            )
                        }
                    }
                }
            }
    ) {
        if (frame != null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        scaleX = animatedScale
                        scaleY = animatedScale
                        translationX = animatedOffsetX
                        translationY = animatedOffsetY
                    },
                contentAlignment = Alignment.Center
            ) {
                Image(
                    bitmap = frame.bitmap,
                    contentDescription = "MacBook Display",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize()
                )

                if (camera.focusTarget != FocusTarget.NONE) {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val cFit = minOf(size.width / bmpW, size.height / bmpH)
                        val cDrawnW = bmpW * cFit
                        val cDrawnH = bmpH * cFit
                        val left = (size.width - cDrawnW) / 2f
                        val top = (size.height - cDrawnH) / 2f

                        when (camera.focusTarget) {
                            FocusTarget.ANNOTATION -> {
                                val padPx = 8.dp.toPx()
                                val minBoxPx = 28.dp.toPx()
                                val boxW = maxOf(annotationState.width * cDrawnW + padPx * 2f, minBoxPx)
                                val boxH = maxOf(annotationState.height * cDrawnH + padPx * 2f, minBoxPx)
                                val cx = left + annotationState.centerX * cDrawnW
                                val cy = top + annotationState.centerY * cDrawnH
                                drawRoundRect(
                                    color = Color(0xCCF59E0B),
                                    topLeft = Offset(cx - boxW / 2f, cy - boxH / 2f),
                                    size = Size(boxW, boxH),
                                    cornerRadius = CornerRadius(8.dp.toPx(), 8.dp.toPx()),
                                    style = Stroke(width = 1.8.dp.toPx())
                                )
                            }

                            FocusTarget.CURSOR -> {
                                val px = left + cursorX * cDrawnW
                                val py = top + cursorY * cDrawnH
                                drawCircle(
                                    color = Color(0x993B82F6),
                                    radius = 10.dp.toPx(),
                                    center = Offset(px, py),
                                    style = Stroke(width = 1.8.dp.toPx())
                                )
                            }

                            FocusTarget.NONE -> Unit
                        }
                    }
                }
            }
        } else {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.padding(24.dp)
            ) {
                Text(
                    text = if (isConnected) "映像フレーム待機中..." else "MacBook 未接続",
                    color = TextPrimary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "Mac側で `start-mac-host.command` を起動し、同じWi-Fi（またはTailscale IP）に接続してください。",
                    color = TextMuted,
                    fontSize = 12.sp
                )
            }
        }
    }
}

@Composable
private fun ConnectionSettingsOverlay(
    endpointText: String,
    tokenText: String,
    status: ConnectionStatus,
    isAutoReconnecting: Boolean,
    discoveredHosts: List<Pair<String, String>>,
    onEndpointChange: (String) -> Unit,
    onTokenChange: (String) -> Unit,
    onConnect: (String?) -> Unit,
    onDisconnect: () -> Unit
) {
    var showTokenField by remember { mutableStateOf(tokenText.isNotEmpty()) }
    var revealToken by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(Color(0xEE111827))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (discoveredHosts.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("自動検出:", color = TextMuted, fontSize = 11.sp)
                discoveredHosts.forEach { (label, endpoint) ->
                    AssistChip(
                        onClick = { onConnect(endpoint) },
                        label = { Text(label, fontSize = 11.sp, color = TextPrimary) },
                        colors = AssistChipDefaults.assistChipColors(containerColor = CardDark)
                    )
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                value = endpointText,
                onValueChange = onEndpointChange,
                label = { Text("Mac IP:Port (LAN / Tailscale)", fontSize = 11.sp) },
                singleLine = true,
                trailingIcon = {
                    IconButton(onClick = { showTokenField = !showTokenField }) {
                        Icon(
                            imageVector = Icons.Default.Key,
                            contentDescription = "認証トークン設定",
                            tint = if (tokenText.isNotEmpty() || showTokenField) AccentBlue else TextMuted,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                },
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = TextPrimary,
                    unfocusedTextColor = TextPrimary,
                    focusedBorderColor = AccentBlue,
                    unfocusedBorderColor = Color(0xFF374151),
                    focusedLabelColor = AccentBlue,
                    unfocusedLabelColor = TextMuted
                ),
                modifier = Modifier.weight(1f)
            )

            if (status == ConnectionStatus.CONNECTED ||
                status == ConnectionStatus.CONNECTING ||
                isAutoReconnecting
            ) {
                Button(
                    onClick = onDisconnect,
                    colors = ButtonDefaults.buttonColors(containerColor = DangerRed),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.height(52.dp)
                ) {
                    Icon(Icons.Default.LinkOff, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(if (isAutoReconnecting) "停止" else "切断", fontSize = 13.sp)
                }
            } else {
                Button(
                    onClick = { onConnect(null) },
                    colors = ButtonDefaults.buttonColors(containerColor = AccentBlue),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.height(52.dp)
                ) {
                    Icon(Icons.Default.Link, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("接続", fontSize = 13.sp)
                }
            }
        }

        androidx.compose.animation.AnimatedVisibility(visible = showTokenField || tokenText.isNotEmpty()) {
            OutlinedTextField(
                value = tokenText,
                onValueChange = onTokenChange,
                label = { Text("認証トークン (Mac側 --token 指定時)", fontSize = 11.sp) },
                singleLine = true,
                visualTransformation = if (revealToken) {
                    VisualTransformation.None
                } else {
                    PasswordVisualTransformation()
                },
                trailingIcon = {
                    IconButton(onClick = { revealToken = !revealToken }) {
                        Icon(
                            imageVector = if (revealToken) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                            contentDescription = "トークン表示切替",
                            tint = TextMuted,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                },
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = TextPrimary,
                    unfocusedTextColor = TextPrimary,
                    focusedBorderColor = AccentBlue,
                    unfocusedBorderColor = Color(0xFF374151),
                    focusedLabelColor = AccentBlue,
                    unfocusedLabelColor = TextMuted
                ),
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

@Composable
private fun QuickActionButton(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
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
        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
        shape = RoundedCornerShape(12.dp),
        modifier = modifier.height(44.dp)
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

    val bgTop by animateColorAsState(
        targetValue = when {
            !hasMicPermission || !isConnected -> Color(0xFF1F2937)
            isPttHeld -> Color(0xFF059669)
            else -> Color(0xFF1D4ED8)
        },
        label = "ptt_top"
    )
    val bgBottom by animateColorAsState(
        targetValue = when {
            !hasMicPermission || !isConnected -> Color(0xFF111827)
            isPttHeld -> Color(0xFF047857)
            else -> Color(0xFF1E3A8A)
        },
        label = "ptt_bottom"
    )

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .clip(RoundedCornerShape(22.dp))
            .background(Brush.verticalGradient(listOf(bgTop, bgBottom)))
            .border(
                width = if (isPttHeld) 2.5.dp else 1.dp,
                color = if (isPttHeld) Color(0xFF6EE7B7) else Color(0xFF3B82F6).copy(alpha = 0.45f),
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
            modifier = Modifier.padding(16.dp)
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(62.dp)
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = if (isPttHeld) 0.24f else 0.12f))
            ) {
                Icon(
                    imageVector = Icons.Default.Mic,
                    contentDescription = "Push to Talk",
                    tint = Color.White,
                    modifier = Modifier.size(34.dp)
                )
            }
            Spacer(modifier = Modifier.height(10.dp))
            val mainLabel = when {
                !hasMicPermission -> "タップしてマイク権限を許可"
                !isConnected -> "MacBookに接続すると通話できます"
                isPttHeld -> "Skydive へ音声送信中..."
                else -> "押している間だけ話す (HOLD TO TALK)"
            }
            Text(
                text = mainLabel,
                color = Color.White,
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = if (isPttHeld) {
                    "指を離すと即座にマイク送信を停止します"
                } else {
                    "離している間は周囲の音声はMacへ送られません"
                },
                color = Color.White.copy(alpha = 0.75f),
                fontSize = 12.sp
            )
        }
    }
}
