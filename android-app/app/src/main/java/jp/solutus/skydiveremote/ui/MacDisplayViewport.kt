package jp.solutus.skydiveremote.ui

import android.view.HapticFeedbackConstants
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
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.ZoomIn
import androidx.compose.material.icons.filled.ZoomOut
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import jp.solutus.skydiveremote.network.DisplayFrame
import jp.solutus.skydiveremote.tracking.AnnotationState
import jp.solutus.skydiveremote.tracking.FocusTarget
import jp.solutus.skydiveremote.tracking.FollowMode
import jp.solutus.skydiveremote.tracking.ViewportTransformCalculator
import kotlin.math.abs
import kotlin.math.roundToInt

@Composable
internal fun MacDisplayViewport(
    frame: DisplayFrame?,
    activeDisplayId: Long? = null,
    followMode: FollowMode,
    annotationState: AnnotationState,
    nowMs: Long,
    isConnected: Boolean,
    isRemoteTouchEnabled: Boolean,
    isViewportExpanded: Boolean,
    onToggleViewportExpanded: () -> Unit,
    onZoomDetailChanged: (Boolean) -> Unit,
    onViewportStateChanged: (manualScale: Float, focusNormX: Float, focusNormY: Float, phoneEffectiveScale: Float) -> Unit = { _, _, _, _ -> },
    onRemoteClick: (normX: Float, normY: Float, rightButton: Boolean, clicks: Int) -> Unit,
    onRemoteScroll: (dx: Int, dy: Int, normX: Float?, normY: Float?) -> Unit
) {
    val view = LocalView.current
    var containerSize by remember { mutableStateOf(IntSize.Zero) }
    var manualScale by remember { mutableFloatStateOf(1f) }
    var manualOffset by remember { mutableStateOf(Offset.Zero) }

    LaunchedEffect(activeDisplayId) {
        if (activeDisplayId != null) {
            manualScale = 1f
            manualOffset = Offset.Zero
        }
    }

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

    // Mirror phone zoom & normalized focus region to Android Auto / Car Display
    LaunchedEffect(manualScale, manualOffset, camera.targetScale, drawnW, drawnH, isViewportExpanded) {
        val (normX, normY) = if (manualScale >= 1.02f) {
            ViewportTransformCalculator.offsetsToNormalizedFocus(
                scale = manualScale,
                offsetX = manualOffset.x,
                offsetY = manualOffset.y,
                drawnWidth = drawnW,
                drawnHeight = drawnH
            )
        } else {
            0.5f to 0.5f
        }
        onViewportStateChanged(manualScale, normX, normY, camera.targetScale)
    }

    // Request 1920px high-detail capture from Mac Host whenever enlarged
    val wantsHighDetail = isConnected && (isViewportExpanded || manualScale >= 1.65f)
    LaunchedEffect(wantsHighDetail) {
        onZoomDetailChanged(wantsHighDetail)
    }
    DisposableEffect(Unit) {
        onDispose {
            onZoomDetailChanged(false)
        }
    }

    val latestScale by rememberUpdatedState(animatedScale)
    val latestOffsetX by rememberUpdatedState(animatedOffsetX)
    val latestOffsetY by rememberUpdatedState(animatedOffsetY)
    val latestDrawnW by rememberUpdatedState(drawnW)
    val latestDrawnH by rememberUpdatedState(drawnH)
    val latestContainerW by rememberUpdatedState(containerW)
    val latestContainerH by rememberUpdatedState(containerH)

    fun clampManualOffset(scale: Float, rawOffset: Offset): Offset {
        if (scale <= 1.02f) return Offset.Zero
        val toolbarHeadroom = if (scale > 1.25f) 56f else 0f
        val maxPanX = (((latestDrawnW * scale - latestContainerW) / 2f) + toolbarHeadroom).coerceAtLeast(0f)
        val maxPanY = (((latestDrawnH * scale - latestContainerH) / 2f) + toolbarHeadroom).coerceAtLeast(0f)
        return Offset(
            x = rawOffset.x.coerceIn(-maxPanX, maxPanX),
            y = rawOffset.y.coerceIn(-maxPanY, maxPanY)
        )
    }

    fun applyPinchAndPan(zoomFactor: Float, panDelta: Offset) {
        val isZooming = abs(zoomFactor - 1f) > 0.004f
        val canTakeOverFromAutoZoom = panDelta.getDistance() > 1.5f && latestScale > 1.05f
        if (!isZooming && manualScale < 1.02f && !canTakeOverFromAutoZoom) {
            return
        }
        val seedScale = if (manualScale >= 1.02f) manualScale else latestScale.coerceAtLeast(1f)
        val seedOffset = if (manualScale >= 1.02f) manualOffset else Offset(latestOffsetX, latestOffsetY)
        val nextScale = (seedScale * zoomFactor).coerceIn(
            ViewportTransformCalculator.MIN_SCALE,
            ViewportTransformCalculator.MAX_MANUAL_SCALE
        )
        if (nextScale < 1.03f) {
            manualScale = 1f
            manualOffset = Offset.Zero
        } else {
            manualScale = nextScale
            manualOffset = clampManualOffset(nextScale, seedOffset + panDelta)
        }
    }

    fun stepZoomByButton(zoomIn: Boolean) {
        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        val base = if (manualScale >= 1.02f) manualScale else latestScale.coerceAtLeast(1f)
        val baseOffset = if (manualScale >= 1.02f) manualOffset else Offset(latestOffsetX, latestOffsetY)
        val next = if (zoomIn) {
            (if (base < 1.15f) 2.0f else base * 1.45f).coerceAtMost(ViewportTransformCalculator.MAX_MANUAL_SCALE)
        } else {
            base / 1.45f
        }
        if (next < 1.08f) {
            manualScale = 1f
            manualOffset = Offset.Zero
        } else {
            manualScale = next
            manualOffset = clampManualOffset(next, baseOffset)
        }
    }

    fun mapTouchToNormalizedMacPoint(touchOffset: Offset): Offset? {
        val scale = latestScale.coerceAtLeast(0.1f)
        val cW = latestContainerW
        val cH = latestContainerH
        val dW = latestDrawnW.coerceAtLeast(1f)
        val dH = latestDrawnH.coerceAtLeast(1f)

        val unscaledX = (touchOffset.x - cW / 2f - latestOffsetX) / scale + cW / 2f
        val unscaledY = (touchOffset.y - cH / 2f - latestOffsetY) / scale + cH / 2f
        val left = (cW - dW) / 2f
        val top = (cH - dH) / 2f

        val rawX = (unscaledX - left) / dW
        val rawY = (unscaledY - top) / dH
        if (rawX < -0.05f || rawX > 1.05f || rawY < -0.05f || rawY > 1.05f) {
            return null
        }
        return Offset(rawX.coerceIn(0f, 1f), rawY.coerceIn(0f, 1f))
    }

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .fillMaxSize()
            .clipToBounds()
            .onSizeChanged { containerSize = it }
            .pointerInput(isRemoteTouchEnabled, isConnected, drawnW, drawnH, containerSize) {
                if (isRemoteTouchEnabled && isConnected) {
                    detectTapGestures(
                        onTap = { pos ->
                            val pt = mapTouchToNormalizedMacPoint(pos) ?: return@detectTapGestures
                            view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                            onRemoteClick(pt.x, pt.y, false, 1)
                        },
                        onDoubleTap = { pos ->
                            val pt = mapTouchToNormalizedMacPoint(pos) ?: return@detectTapGestures
                            view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_PRESS)
                            onRemoteClick(pt.x, pt.y, false, 2)
                        },
                        onLongPress = { pos ->
                            val pt = mapTouchToNormalizedMacPoint(pos) ?: return@detectTapGestures
                            view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                            onRemoteClick(pt.x, pt.y, true, 1)
                        }
                    )
                } else {
                    detectTapGestures(
                        onDoubleTap = { tapPos ->
                            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                            val pt = mapTouchToNormalizedMacPoint(tapPos) ?: Offset(0.5f, 0.5f)
                            val (nextScale, nextOx, nextOy) = ViewportTransformCalculator.nextZoomStep(
                                currentManualScale = manualScale,
                                currentEffectiveScale = latestScale,
                                focusNormX = pt.x,
                                focusNormY = pt.y,
                                containerWidth = latestContainerW,
                                containerHeight = latestContainerH,
                                drawnWidth = latestDrawnW,
                                drawnHeight = latestDrawnH
                            )
                            manualScale = nextScale
                            manualOffset = Offset(nextOx, nextOy)
                        }
                    )
                }
            }
            .pointerInput(isRemoteTouchEnabled, isConnected, drawnW, drawnH, containerSize) {
                if (isRemoteTouchEnabled && isConnected) {
                    awaitEachGesture {
                        val firstDown = awaitFirstDown(requireUnconsumed = false)
                        val anchorPoint = mapTouchToNormalizedMacPoint(firstDown.position)
                        var sawMultiTouch = false
                        val touchSlop = viewConfiguration.touchSlop
                        var passedSlop = false
                        var totalSingleDelta = Offset.Zero

                        do {
                            val event = awaitPointerEvent()
                            val pressed = event.changes.filter { it.pressed }
                            if (pressed.size >= 2) {
                                sawMultiTouch = true
                                val zoom = event.calculateZoom()
                                val pan = event.calculatePan()
                                applyPinchAndPan(zoom, pan)
                                event.changes.forEach { if (it.positionChanged()) it.consume() }
                            } else if (!sawMultiTouch && pressed.size == 1) {
                                val change = pressed[0]
                                val delta = change.position - change.previousPosition
                                if (delta != Offset.Zero) {
                                    totalSingleDelta += delta
                                    if (!passedSlop && totalSingleDelta.getDistance() > touchSlop) {
                                        passedSlop = true
                                    }
                                    if (passedSlop) {
                                        change.consume()
                                        val scrollDx = (delta.x * 1.4f).roundToInt()
                                        val scrollDy = (delta.y * 1.4f).roundToInt()
                                        if (scrollDx != 0 || scrollDy != 0) {
                                            onRemoteScroll(scrollDx, scrollDy, anchorPoint?.x, anchorPoint?.y)
                                        }
                                    }
                                }
                            }
                        } while (event.changes.any { it.pressed })
                    }
                } else {
                    detectTransformGestures { _, pan, zoom, _ ->
                        applyPinchAndPan(zoom, pan)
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

                if (camera.focusTarget != FocusTarget.NONE && !camera.isManualOverrideActive) {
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
                    text = "Mac側で Skydive Remote を起動し、同じWi-Fi（またはTailscale IP）に接続してください。",
                    color = TextMuted,
                    fontSize = 12.sp
                )
            }
        }

        ViewportZoomToolbar(
            effectiveScale = animatedScale,
            isManualZoomActive = camera.isManualOverrideActive,
            isViewportExpanded = isViewportExpanded,
            onZoomOut = { stepZoomByButton(zoomIn = false) },
            onResetOrStepZoom = {
                view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                if (camera.isManualOverrideActive) {
                    manualScale = 1f
                    manualOffset = Offset.Zero
                } else {
                    stepZoomByButton(zoomIn = true)
                }
            },
            onZoomIn = { stepZoomByButton(zoomIn = true) },
            onToggleExpanded = {
                view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                onToggleViewportExpanded()
            },
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(8.dp)
        )
    }
}

@Composable
private fun ViewportZoomToolbar(
    effectiveScale: Float,
    isManualZoomActive: Boolean,
    isViewportExpanded: Boolean,
    onZoomOut: () -> Unit,
    onResetOrStepZoom: () -> Unit,
    onZoomIn: () -> Unit,
    onToggleExpanded: () -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Surface(
            color = Color(0xCC0F172A),
            shape = RoundedCornerShape(50),
            modifier = Modifier.border(
                width = 1.dp,
                color = if (isManualZoomActive) AccentBlue.copy(alpha = 0.7f) else BorderDark.copy(alpha = 0.8f),
                shape = RoundedCornerShape(50)
            )
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(horizontal = 4.dp, vertical = 3.dp)
            ) {
                if (isManualZoomActive || effectiveScale > 1.08f) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(26.dp)
                            .clip(CircleShape)
                            .clickable(onClick = onZoomOut)
                    ) {
                        Icon(
                            imageVector = Icons.Default.ZoomOut,
                            contentDescription = "縮小",
                            tint = TextPrimary,
                            modifier = Modifier.size(15.dp)
                        )
                    }
                }

                val scaleText = if (isManualZoomActive) {
                    "%.1fx リセット".format(effectiveScale)
                } else {
                    "%.1fx".format(effectiveScale)
                }
                Text(
                    text = scaleText,
                    color = if (isManualZoomActive) Color(0xFF93C5FD) else TextPrimary.copy(alpha = 0.9f),
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .clickable(onClick = onResetOrStepZoom)
                        .padding(horizontal = 7.dp, vertical = 3.dp)
                )

                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(26.dp)
                        .clip(CircleShape)
                        .clickable(onClick = onZoomIn)
                ) {
                    Icon(
                        imageVector = Icons.Default.ZoomIn,
                        contentDescription = "拡大",
                        tint = TextPrimary,
                        modifier = Modifier.size(15.dp)
                    )
                }
            }
        }

        val expandBg = if (isViewportExpanded) Color(0xDD1E3A8A) else Color(0xCC0F172A)
        val expandBorder = if (isViewportExpanded) AccentBlue else BorderDark.copy(alpha = 0.85f)
        Surface(
            color = expandBg,
            shape = RoundedCornerShape(50),
            modifier = Modifier
                .border(1.dp, expandBorder, RoundedCornerShape(50))
                .clip(RoundedCornerShape(50))
                .clickable(onClick = onToggleExpanded)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp)
            ) {
                Icon(
                    imageVector = if (isViewportExpanded) Icons.Default.FullscreenExit else Icons.Default.Fullscreen,
                    contentDescription = if (isViewportExpanded) "標準表示に戻す" else "画面を拡大表示",
                    tint = if (isViewportExpanded) Color(0xFF93C5FD) else TextPrimary,
                    modifier = Modifier.size(16.dp)
                )
                Text(
                    text = if (isViewportExpanded) " 縮小" else " 拡大",
                    color = if (isViewportExpanded) Color.White else TextPrimary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
    }
}
