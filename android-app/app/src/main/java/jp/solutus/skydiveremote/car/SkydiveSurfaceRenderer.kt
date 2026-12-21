package jp.solutus.skydiveremote.car

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.util.Log
import android.view.Surface
import androidx.car.app.SurfaceCallback
import androidx.car.app.SurfaceContainer
import jp.solutus.skydiveremote.SkydiveSessionRepository
import jp.solutus.skydiveremote.network.ConnectionStatus
import jp.solutus.skydiveremote.tracking.ViewportTransformCalculator
import jp.solutus.skydiveremote.voice.VoiceTarget
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Renders live MacBook display frames from [SkydiveSessionRepository] directly onto
 * the Android Auto / AARE navigation [Surface], applying annotation/cursor viewport tracking
 * and drawing a clear recording indicator when the vehicle microphone is active.
 */
class SkydiveSurfaceRenderer(
    private val repository: SkydiveSessionRepository
) : SurfaceCallback {

    companion object {
        private const val TAG = "SkydiveSurfaceRenderer"
        private const val LERP_ALPHA = 0.28f
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val surfaceLock = Any()

    @Volatile
    private var surface: Surface? = null
    @Volatile
    private var surfaceWidth: Int = 0
    @Volatile
    private var surfaceHeight: Int = 0
    @Volatile
    private var visibleArea: Rect? = null

    private var smoothScale = 1f
    private var smoothOffsetX = 0f
    private var smoothOffsetY = 0f
    private var hasInitializedCamera = false

    private var frameObserverJob: Job? = null
    private var statusObserverJob: Job? = null
    private var viewportObserverJob: Job? = null
    private var phoneMicObserverJob: Job? = null
    private var micObserverJob: Job? = null
    private var animationTickJob: Job? = null

    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val matrix = Matrix()

    private val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 40f
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
    }

    private val subtitlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#B0B8C4")
        textSize = 26f
        typeface = Typeface.SANS_SERIF
        textAlign = Paint.Align.CENTER
    }

    private val recBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#EF4444")
        style = Paint.Style.STROKE
        strokeWidth = 10f
    }

    private val recPillBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#D9DC2626")
        style = Paint.Style.FILL
    }

    private val hudPillBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#B3111827")
        style = Paint.Style.FILL
    }

    private val pillTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 24f
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        textAlign = Paint.Align.LEFT
    }

    private val levelBarBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#66FFFFFF")
        style = Paint.Style.FILL
    }

    private val levelBarFgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.FILL
    }

    override fun onSurfaceAvailable(surfaceContainer: SurfaceContainer) {
        synchronized(surfaceLock) {
            surface = surfaceContainer.surface
            surfaceWidth = surfaceContainer.width
            surfaceHeight = surfaceContainer.height
            hasInitializedCamera = false
        }
        Log.i(TAG, "Car surface available: ${surfaceContainer.width}x${surfaceContainer.height}")
        startObserving()
        renderFrame()
    }

    override fun onVisibleAreaChanged(visibleArea: Rect) {
        this.visibleArea = Rect(visibleArea)
        renderFrame()
    }

    override fun onStableAreaChanged(stableArea: Rect) {
        renderFrame()
    }

    override fun onSurfaceDestroyed(surfaceContainer: SurfaceContainer) {
        Log.i(TAG, "Car surface destroyed")
        stopObserving()
        synchronized(surfaceLock) {
            surface = null
            surfaceWidth = 0
            surfaceHeight = 0
            visibleArea = null
        }
    }

    fun destroy() {
        stopObserving()
        synchronized(surfaceLock) {
            surface = null
        }
        scope.cancel()
    }

    private fun startObserving() {
        stopObserving()

        frameObserverJob = scope.launch {
            repository.displayFrame.collectLatest {
                renderFrame()
            }
        }
        statusObserverJob = scope.launch {
            repository.connectionStatus.collectLatest {
                renderFrame()
            }
        }
        viewportObserverJob = scope.launch {
            repository.sharedViewportState.collectLatest {
                renderFrame()
            }
        }
        phoneMicObserverJob = scope.launch {
            repository.isPttHeld.collectLatest {
                updateMicAnimationLoop()
            }
        }
        micObserverJob = scope.launch {
            repository.isCarMicActive.collectLatest {
                updateMicAnimationLoop()
            }
        }
    }

    private fun updateMicAnimationLoop() {
        val active = repository.isCarMicActive.value || repository.isPttHeld.value
        renderFrame()
        animationTickJob?.cancel()
        if (active) {
            animationTickJob = scope.launch {
                while (isActive && (repository.isCarMicActive.value || repository.isPttHeld.value)) {
                    renderFrame()
                    delay(66L) // ~15 fps live audio meter updates while speaking
                }
            }
        }
    }

    private fun stopObserving() {
        frameObserverJob?.cancel()
        frameObserverJob = null
        statusObserverJob?.cancel()
        statusObserverJob = null
        viewportObserverJob?.cancel()
        viewportObserverJob = null
        phoneMicObserverJob?.cancel()
        phoneMicObserverJob = null
        micObserverJob?.cancel()
        micObserverJob = null
        animationTickJob?.cancel()
        animationTickJob = null
    }

    fun renderFrame() {
        synchronized(surfaceLock) {
            val s = surface ?: return
            if (!s.isValid || surfaceWidth <= 0 || surfaceHeight <= 0) return

            val canvas = try {
                s.lockHardwareCanvas()
            } catch (_: Exception) {
                try {
                    s.lockCanvas(null)
                } catch (_: Exception) {
                    null
                }
            } ?: return

            try {
                drawScene(canvas, surfaceWidth.toFloat(), surfaceHeight.toFloat())
            } catch (e: Exception) {
                Log.w(TAG, "Error drawing car surface: ${e.message}")
            } finally {
                try {
                    s.unlockCanvasAndPost(canvas)
                } catch (_: Exception) {
                }
            }
        }
    }

    private fun drawScene(canvas: Canvas, width: Float, height: Float) {
        canvas.drawColor(Color.parseColor("#0B0E14"))

        val frame = repository.displayFrame.value
        val status = repository.connectionStatus.value
        val micActive = repository.isCarMicActive.value || repository.isPttHeld.value

        if (frame != null && !frame.androidBitmap.isRecycled) {
            val bmp = frame.androidBitmap
            val followMode = repository.followMode.value
            val annotation = repository.annotationState.value
            val sharedVp = repository.sharedViewportState.value

            val manualScale = if (sharedVp.isManualZoomActive) sharedVp.manualScale else 1f
            val (manualOx, manualOy) = if (sharedVp.isManualZoomActive) {
                ViewportTransformCalculator.normalizedFocusToOffsets(
                    scale = manualScale,
                    focusNormX = sharedVp.focusNormX,
                    focusNormY = sharedVp.focusNormY,
                    containerWidth = width,
                    containerHeight = height,
                    bitmapWidth = bmp.width.toFloat(),
                    bitmapHeight = bmp.height.toFloat()
                )
            } else {
                0f to 0f
            }

            // Landscape car displays (16:9) have heightFitScale ~= 1.0, so enforce a readable close-up
            // cursor-follow scale synced with Pixel 8's effective zoom whenever follow mode is active.
            val carCursorFollowScale = maxOf(2.15f, sharedVp.phoneEffectiveScale)
                .coerceIn(1.8f, ViewportTransformCalculator.MAX_AUTO_SCALE)

            val camera = ViewportTransformCalculator.compute(
                containerWidth = width,
                containerHeight = height,
                bitmapWidth = bmp.width.toFloat(),
                bitmapHeight = bmp.height.toFloat(),
                followMode = followMode,
                cursorX = frame.cursorX,
                cursorY = frame.cursorY,
                annotation = annotation,
                nowMs = System.currentTimeMillis(),
                manualScale = manualScale,
                manualOffsetX = manualOx,
                manualOffsetY = manualOy,
                minCursorFollowScale = carCursorFollowScale
            )

            if (!hasInitializedCamera) {
                smoothScale = camera.targetScale
                smoothOffsetX = camera.targetOffsetX
                smoothOffsetY = camera.targetOffsetY
                hasInitializedCamera = true
            } else {
                smoothScale += (camera.targetScale - smoothScale) * LERP_ALPHA
                smoothOffsetX += (camera.targetOffsetX - smoothOffsetX) * LERP_ALPHA
                smoothOffsetY += (camera.targetOffsetY - smoothOffsetY) * LERP_ALPHA
            }

            val fitScale = minOf(width / bmp.width.toFloat(), height / bmp.height.toFloat())
            val totalScale = fitScale * smoothScale
            val scaledW = bmp.width * totalScale
            val scaledH = bmp.height * totalScale
            val left = (width - scaledW) / 2f + smoothOffsetX
            val top = (height - scaledH) / 2f + smoothOffsetY

            matrix.reset()
            matrix.postScale(totalScale, totalScale)
            matrix.postTranslate(left, top)
            canvas.drawBitmap(bmp, matrix, bitmapPaint)
        } else {
            drawDisconnectedOverlay(canvas, width, height, status)
        }

        drawHudBadges(canvas, width, height, status, micActive)
    }

    private fun drawDisconnectedOverlay(
        canvas: Canvas,
        width: Float,
        height: Float,
        status: ConnectionStatus
    ) {
        val cx = width / 2f
        val cy = height / 2f
        val title = when (status) {
            ConnectionStatus.CONNECTING -> "MacBook へ接続中..."
            ConnectionStatus.CONNECTED -> "映像待機中..."
            ConnectionStatus.ERROR -> "接続エラー"
            ConnectionStatus.DISCONNECTED -> "Skydive Remote 未接続"
        }
        val endpoint = repository.endpointText.value.ifBlank { "未設定" }
        val detail = "${repository.statusMessage.value} ($endpoint)"

        canvas.drawText(title, cx, cy - 18f, titlePaint)
        canvas.drawText(detail, cx, cy + 28f, subtitlePaint)
    }

    private fun drawHudBadges(
        canvas: Canvas,
        width: Float,
        height: Float,
        status: ConnectionStatus,
        micActive: Boolean
    ) {
        val safeLeft = (visibleArea?.left?.toFloat() ?: 0f) + 20f
        val safeTop = (visibleArea?.top?.toFloat() ?: 0f) + 18f

        if (micActive) {
            val inset = recBorderPaint.strokeWidth / 2f
            canvas.drawRect(inset, inset, width - inset, height - inset, recBorderPaint)

            val level = repository.micLevel.value.coerceIn(0f, 1f)
            val label = "REC 音声送信中"
            val textWidth = pillTextPaint.measureText(label)
            val barWidth = 96f
            val pillW = 24f + textWidth + 16f + barWidth + 20f
            val pillH = 48f
            val pillRect = RectF(safeLeft, safeTop, safeLeft + pillW, safeTop + pillH)
            canvas.drawRoundRect(pillRect, 24f, 24f, recPillBgPaint)

            val baseline = safeTop + pillH / 2f + 8f
            canvas.drawText(label, safeLeft + 20f, baseline, pillTextPaint)

            val barLeft = safeLeft + 20f + textWidth + 14f
            val barTop = safeTop + pillH / 2f - 6f
            canvas.drawRoundRect(
                RectF(barLeft, barTop, barLeft + barWidth, barTop + 12f),
                6f,
                6f,
                levelBarBgPaint
            )
            val activeW = (barWidth * level).coerceAtLeast(8f)
            canvas.drawRoundRect(
                RectF(barLeft, barTop, barLeft + activeW, barTop + 12f),
                6f,
                6f,
                levelBarFgPaint
            )
        } else if (status == ConnectionStatus.CONNECTED) {
            val fps = repository.fps.value
            val rtt = repository.rttMs.value
            val mode = repository.followMode.value.buttonLabel
            val selectedTarget = repository.selectedVoiceTarget.value
            val targetLabel = if (selectedTarget == VoiceTarget.AUTO) {
                "Auto(${repository.macActiveTarget.value.displayAppName})"
            } else {
                selectedTarget.label
            }
            val triggerLabel = repository.micTriggerMode.value.shortLabel
            val badge = buildString {
                append(mode)
                append(" · ")
                append(targetLabel)
                append(" · ")
                append(triggerLabel)
                if (fps > 0) append("  ${fps}fps")
                if (rtt != null) append("  ${rtt}ms")
            }
            val textWidth = pillTextPaint.measureText(badge)
            val pillRect = RectF(safeLeft, safeTop, safeLeft + textWidth + 32f, safeTop + 42f)
            canvas.drawRoundRect(pillRect, 21f, 21f, hudPillBgPaint)
            canvas.drawText(badge, safeLeft + 16f, safeTop + 29f, pillTextPaint)
        }
    }
}
