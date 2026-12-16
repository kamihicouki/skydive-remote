package jp.solutus.skydiveremote.ui

import android.view.HapticFeedbackConstants
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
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
import kotlin.math.roundToInt

@Composable
internal fun MacDisplayViewport(
    frame: DisplayFrame?,
    followMode: FollowMode,
    annotationState: AnnotationState,
    nowMs: Long,
    isConnected: Boolean,
    isRemoteTouchEnabled: Boolean,
    onRemoteClick: (normX: Float, normY: Float, rightButton: Boolean, clicks: Int) -> Unit,
    onRemoteScroll: (dx: Int, dy: Int, normX: Float?, normY: Float?) -> Unit
) {
    val view = LocalView.current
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
    val manualEnabled = camera.manualGestureEnabled && !isRemoteTouchEnabled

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

    val latestScale by rememberUpdatedState(animatedScale)
    val latestOffsetX by rememberUpdatedState(animatedOffsetX)
    val latestOffsetY by rememberUpdatedState(animatedOffsetY)
    val latestDrawnW by rememberUpdatedState(drawnW)
    val latestDrawnH by rememberUpdatedState(drawnH)
    val latestContainerW by rememberUpdatedState(containerW)
    val latestContainerH by rememberUpdatedState(containerH)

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
            .pointerInput(isRemoteTouchEnabled, isConnected, manualEnabled, drawnW, drawnH, containerSize) {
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
                        onDoubleTap = {
                            if (manualEnabled) {
                                manualScale = if (manualScale > 1.1f) 1f else heightFitScale.coerceAtLeast(1.8f)
                                manualOffset = Offset.Zero
                            }
                        }
                    )
                }
            }
            .pointerInput(isRemoteTouchEnabled, isConnected, manualEnabled, drawnW, drawnH, containerSize) {
                if (isRemoteTouchEnabled && isConnected) {
                    var anchorPoint: Offset? = null
                    detectDragGestures(
                        onDragStart = { startOffset ->
                            anchorPoint = mapTouchToNormalizedMacPoint(startOffset)
                        },
                        onDragEnd = { anchorPoint = null },
                        onDragCancel = { anchorPoint = null },
                        onDrag = { change, dragAmount ->
                            change.consume()
                            val scrollDx = (dragAmount.x * 1.4f).roundToInt()
                            val scrollDy = (dragAmount.y * 1.4f).roundToInt()
                            if (scrollDx != 0 || scrollDy != 0) {
                                onRemoteScroll(scrollDx, scrollDy, anchorPoint?.x, anchorPoint?.y)
                            }
                        }
                    )
                } else if (manualEnabled) {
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
