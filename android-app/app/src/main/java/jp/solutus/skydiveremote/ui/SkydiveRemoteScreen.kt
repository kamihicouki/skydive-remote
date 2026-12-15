package jp.solutus.skydiveremote.ui

import android.view.HapticFeedbackConstants
import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CenterFocusStrong
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.LinkOff
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material.icons.filled.SettingsEthernet
import androidx.compose.material.icons.filled.Stop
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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import jp.solutus.skydiveremote.network.ConnectionStatus
import jp.solutus.skydiveremote.network.DisplayFrame

private val BgDark = Color(0xFF0B0E14)
private val PanelDark = Color(0xFF141923)
private val CardDark = Color(0xFF1C2331)
private val AccentBlue = Color(0xFF3B82F6)
private val ActiveGreen = Color(0xFF10B981)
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
    val fps by viewModel.fps.collectAsState()
    val rttMs by viewModel.rttMs.collectAsState()
    val micLevel by viewModel.micLevel.collectAsState()
    val discoveredHosts by viewModel.discoveredHosts.collectAsState()
    val endpointText by viewModel.endpointText.collectAsState()
    val isPttHeld by viewModel.isPttHeld.collectAsState()
    val cursorFollowZoom by viewModel.cursorFollowZoom.collectAsState()
    val isMobilePreset by viewModel.isMobilePreset.collectAsState()
    val isSpeakerMuted by viewModel.isSpeakerMuted.collectAsState()
    val autoToggleVoiceOnPtt by viewModel.autoToggleVoiceOnPtt.collectAsState()

    var showConnectionSheet by remember { mutableStateOf(true) }

    LaunchedEffect(status) {
        if (status == ConnectionStatus.CONNECTED) {
            showConnectionSheet = false
        } else if (status == ConnectionStatus.ERROR) {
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
        // UPPER AREA (~54%): Live MacBook Display Viewport
        // ============================================================
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(0.54f)
                .padding(horizontal = 8.dp, vertical = 6.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(Color(0xFF05070A))
                .border(
                    width = 1.dp,
                    color = if (isPttHeld) ActiveGreen else Color(0xFF263042),
                    shape = RoundedCornerShape(16.dp)
                )
        ) {
            MacDisplayViewport(
                frame = displayFrame,
                cursorFollowZoom = cursorFollowZoom,
                isConnected = status == ConnectionStatus.CONNECTED
            )

            // Top HUD bar inside display viewport
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    color = Color(0xCC111827),
                    shape = RoundedCornerShape(50),
                    modifier = Modifier.clickable { showConnectionSheet = !showConnectionSheet }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val dotColor = when (status) {
                            ConnectionStatus.CONNECTED -> ActiveGreen
                            ConnectionStatus.CONNECTING -> Color(0xFFF59E0B)
                            ConnectionStatus.ERROR -> DangerRed
                            ConnectionStatus.DISCONNECTED -> TextMuted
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

                //Preset + Speaker Mute quick pill
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Surface(
                        color = Color(0xCC111827),
                        shape = RoundedCornerShape(50),
                        modifier = Modifier.clickable { viewModel.toggleStreamPreset() }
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
                        color = Color(0xCC111827),
                        shape = CircleShape,
                        modifier = Modifier.size(30.dp)
                    ) {
                        IconButton(onClick = { viewModel.toggleSpeakerMute() }) {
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

            // Expandable LAN / Tailscale Connection Drawer
            androidx.compose.animation.AnimatedVisibility(
                visible = showConnectionSheet,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
            ) {
                ConnectionSettingsOverlay(
                    endpointText = endpointText,
                    status = status,
                    discoveredHosts = discoveredHosts.map { "${it.serviceName} (${it.endpoint})" to it.endpoint },
                    onEndpointChange = viewModel::updateEndpoint,
                    onConnect = { ep -> viewModel.connect(ep) },
                    onDisconnect = viewModel::disconnect
                )
            }
        }

        // ============================================================
        // LOWER AREA (~46%): Skydive Remote Controls + Hold-to-Talk Pad
        // ============================================================
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(0.46f)
                .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // 1. Quick Skydive Shortcut Bar
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                QuickActionButton(
                    label = "Voice ⌘D",
                    icon = Icons.Default.GraphicEq,
                    active = false,
                    onClick = viewModel::triggerToggleVoice,
                    modifier = Modifier.weight(1f)
                )
                QuickActionButton(
                    label = "表示 ⌃Space",
                    icon = Icons.Default.OpenInNew,
                    active = false,
                    onClick = viewModel::triggerToggleSkydive,
                    modifier = Modifier.weight(1f)
                )
                QuickActionButton(
                    label = "追従 2.2x",
                    icon = Icons.Default.CenterFocusStrong,
                    active = cursorFollowZoom,
                    onClick = viewModel::toggleCursorFollowZoom,
                    modifier = Modifier.weight(1f)
                )
                FilledTonalButton(
                    onClick = viewModel::triggerEmergencyStop,
                    colors = ButtonDefaults.filledTonalButtonColors(
                        containerColor = Color(0xFF3B1219),
                        contentColor = Color(0xFFFCA5A5)
                    ),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .weight(0.95f)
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

            // 2. Quota-Saver Toggle + Mic Level Bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(PanelDark)
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "PTT連動で ⌘D 自動切替（待機枠の節約）",
                        color = TextPrimary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium
                    )
                    LinearProgressIndicator(
                        progress = { if (isPttHeld) micLevel else 0f },
                        color = ActiveGreen,
                        trackColor = CardDark,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 5.dp, end = 12.dp)
                            .height(5.dp)
                            .clip(RoundedCornerShape(4.dp))
                    )
                }
                Switch(
                    checked = autoToggleVoiceOnPtt,
                    onCheckedChange = viewModel::setAutoToggleVoiceOnPtt
                )
            }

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
    cursorFollowZoom: Boolean,
    isConnected: Boolean
) {
    var containerSize by remember { mutableStateOf(IntSize.Zero) }
    var manualScale by remember { mutableFloatStateOf(1f) }
    var manualOffset by remember { mutableStateOf(Offset.Zero) }

    val targetAutoScale = if (cursorFollowZoom) 2.2f else manualScale
    val animatedScale by animateFloatAsState(
        targetValue = targetAutoScale,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "zoom_scale"
    )

    val cursorX = frame?.cursorX ?: 0.5f
    val cursorY = frame?.cursorY ?: 0.5f

    val autoOffsetX = if (cursorFollowZoom && containerSize.width > 0) {
        (0.5f - cursorX) * containerSize.width * (2.2f - 1f)
    } else {
        manualOffset.x
    }
    val autoOffsetY = if (cursorFollowZoom && containerSize.height > 0) {
        (0.5f - cursorY) * containerSize.height * (2.2f - 1f)
    } else {
        manualOffset.y
    }

    val animatedOffsetX by animateFloatAsState(targetValue = autoOffsetX, label = "offset_x")
    val animatedOffsetY by animateFloatAsState(targetValue = autoOffsetY, label = "offset_y")

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .fillMaxSize()
            .clipToBounds()
            .onSizeChanged { containerSize = it }
            .pointerInput(cursorFollowZoom) {
                detectTapGestures(
                    onDoubleTap = {
                        if (!cursorFollowZoom) {
                            manualScale = if (manualScale > 1.1f) 1f else 2.2f
                            manualOffset = Offset.Zero
                        }
                    }
                )
            }
            .pointerInput(cursorFollowZoom) {
                if (!cursorFollowZoom) {
                    detectTransformGestures { _, pan, zoom, _ ->
                        val newScale = (manualScale * zoom).coerceIn(1f, 4f)
                        manualScale = newScale
                        if (newScale <= 1.01f) {
                            manualOffset = Offset.Zero
                        } else {
                            val maxX = (containerSize.width * (newScale - 1f)) / 2f
                            val maxY = (containerSize.height * (newScale - 1f)) / 2f
                            manualOffset = Offset(
                                x = (manualOffset.x + pan.x).coerceIn(-maxX, maxX),
                                y = (manualOffset.y + pan.y).coerceIn(-maxY, maxY)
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

                // Subtle cursor highlight ring so user can track Skydive pointer on small screen
                if (cursorFollowZoom) {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val bmpW = frame.bitmap.width.toFloat().coerceAtLeast(1f)
                        val bmpH = frame.bitmap.height.toFloat().coerceAtLeast(1f)
                        val scaleFit = minOf(size.width / bmpW, size.height / bmpH)
                        val drawnW = bmpW * scaleFit
                        val drawnH = bmpH * scaleFit
                        val left = (size.width - drawnW) / 2f
                        val top = (size.height - drawnH) / 2f

                        val px = left + cursorX * drawnW
                        val py = top + cursorY * drawnH
                        drawCircle(
                            color = Color(0x883B82F6),
                            radius = 12.dp.toPx(),
                            center = Offset(px, py),
                            style = Stroke(width = 2.dp.toPx())
                        )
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
                    text = "Mac側で `swift run skydive-mac-host` を起動し、同じWi-Fi（またはTailscale IP）に接続してください。ピンチ操作またはダブルタップで画面を拡大できます。",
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
    status: ConnectionStatus,
    discoveredHosts: List<Pair<String, String>>,
    onEndpointChange: (String) -> Unit,
    onConnect: (String?) -> Unit,
    onDisconnect: () -> Unit
) {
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

            if (status == ConnectionStatus.CONNECTED || status == ConnectionStatus.CONNECTING) {
                Button(
                    onClick = onDisconnect,
                    colors = ButtonDefaults.buttonColors(containerColor = DangerRed),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.height(52.dp)
                ) {
                    Icon(Icons.Default.LinkOff, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("切断", fontSize = 13.sp)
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
    }
}

@Composable
private fun QuickActionButton(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    active: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    FilledTonalButton(
        onClick = onClick,
        colors = ButtonDefaults.filledTonalButtonColors(
            containerColor = if (active) Color(0xFF1E3A8A) else CardDark,
            contentColor = if (active) Color(0xFF93C5FD) else TextPrimary
        ),
        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 8.dp),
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
            .pointerInput(isConnected, hasMicPermission) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    if (!hasMicPermission) {
                        onRequestMicPermission()
                        waitForUpOrCancellation()
                        return@awaitEachGesture
                    }
                    if (!isConnected) {
                        waitForUpOrCancellation()
                        return@awaitEachGesture
                    }

                    view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_PRESS)
                    onPressStart()
                    try {
                        waitForUpOrCancellation()
                    } finally {
                        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        onPressEnd()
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
                    .size(58.dp)
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = if (isPttHeld) 0.24f else 0.12f))
            ) {
                Icon(
                    imageVector = Icons.Default.Mic,
                    contentDescription = "Push to Talk",
                    tint = Color.White,
                    modifier = Modifier.size(32.dp)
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
