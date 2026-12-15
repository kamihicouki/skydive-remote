package jp.solutus.skydiveremote.tracking

enum class FollowMode(
    val prefKey: String,
    val buttonLabel: String,
    val toastDescription: String
) {
    ANNOTATION_AND_CURSOR(
        prefKey = "annotation_and_cursor",
        buttonLabel = "注釈+カーソル",
        toastDescription = "自動追従（注釈優先＋カーソル）"
    ),
    ANNOTATION_ONLY(
        prefKey = "annotation_only",
        buttonLabel = "注釈のみ",
        toastDescription = "注釈のみ追従（通常は全体表示）"
    ),
    CURSOR_ONLY(
        prefKey = "cursor_only",
        buttonLabel = "カーソルのみ",
        toastDescription = "カーソル追従（縦フィット）"
    ),
    OFF(
        prefKey = "off",
        buttonLabel = "全体表示",
        toastDescription = "全体表示（追従オフ）"
    );

    val usesAnnotation: Boolean
        get() = this == ANNOTATION_AND_CURSOR || this == ANNOTATION_ONLY

    val isEnabled: Boolean
        get() = this != OFF

    fun next(): FollowMode = when (this) {
        ANNOTATION_AND_CURSOR -> ANNOTATION_ONLY
        ANNOTATION_ONLY -> CURSOR_ONLY
        CURSOR_ONLY -> OFF
        OFF -> ANNOTATION_AND_CURSOR
    }

    companion object {
        fun fromPref(value: String?): FollowMode {
            return entries.firstOrNull { it.prefKey == value } ?: ANNOTATION_AND_CURSOR
        }
    }
}

data class AnnotationState(
    val active: Boolean = false,
    val centerX: Float = 0.5f,
    val centerY: Float = 0.5f,
    val width: Float = 0f,
    val height: Float = 0f,
    val source: String = "none",
    val updatedAtMs: Long = 0L
) {
    fun isFreshActive(nowMs: Long, maxStaleMs: Long = DEFAULT_STALE_TIMEOUT_MS): Boolean {
        if (!active) return false
        if (updatedAtMs <= 0L || nowMs <= 0L) return true
        return (nowMs - updatedAtMs) <= maxStaleMs
    }

    companion object {
        const val DEFAULT_STALE_TIMEOUT_MS = 6_500L
        val Inactive = AnnotationState()
    }
}

enum class FocusTarget {
    NONE,
    CURSOR,
    ANNOTATION
}

data class ViewportCameraState(
    val drawnWidth: Float,
    val drawnHeight: Float,
    val heightFitScale: Float,
    val targetScale: Float,
    val targetOffsetX: Float,
    val targetOffsetY: Float,
    val focusTarget: FocusTarget,
    val manualGestureEnabled: Boolean
)

object ViewportTransformCalculator {
    private const val MIN_SCALE = 1.0f
    private const val MAX_AUTO_SCALE = 3.0f
    private const val MAX_MANUAL_SCALE = 4.0f
    private const val ANNOTATION_CLOSEUP_MIN_SCALE = 2.15f
    private const val ANNOTATION_PADDING_FACTOR = 1.30f
    private const val MIN_PADDED_FRACTION = 0.12f

    fun compute(
        containerWidth: Float,
        containerHeight: Float,
        bitmapWidth: Float,
        bitmapHeight: Float,
        followMode: FollowMode,
        cursorX: Float,
        cursorY: Float,
        annotation: AnnotationState,
        nowMs: Long,
        manualScale: Float = 1f,
        manualOffsetX: Float = 0f,
        manualOffsetY: Float = 0f
    ): ViewportCameraState {
        val cW = containerWidth.coerceAtLeast(1f)
        val cH = containerHeight.coerceAtLeast(1f)
        val bW = bitmapWidth.coerceAtLeast(1f)
        val bH = bitmapHeight.coerceAtLeast(1f)

        val fitScale = minOf(cW / bW, cH / bH)
        val drawnW = (bW * fitScale).coerceAtLeast(1f)
        val drawnH = (bH * fitScale).coerceAtLeast(1f)
        val heightFitScale = (cH / drawnH).coerceIn(MIN_SCALE, MAX_AUTO_SCALE)

        val annotationActive = annotation.isFreshActive(nowMs)
        val focusTarget = when (followMode) {
            FollowMode.ANNOTATION_AND_CURSOR ->
                if (annotationActive) FocusTarget.ANNOTATION else FocusTarget.CURSOR

            FollowMode.ANNOTATION_ONLY ->
                if (annotationActive) FocusTarget.ANNOTATION else FocusTarget.NONE

            FollowMode.CURSOR_ONLY ->
                FocusTarget.CURSOR

            FollowMode.OFF ->
                FocusTarget.NONE
        }

        val targetScale = when (focusTarget) {
            FocusTarget.ANNOTATION -> {
                val desiredScale = maxOf(heightFitScale, ANNOTATION_CLOSEUP_MIN_SCALE)
                    .coerceAtMost(MAX_AUTO_SCALE)
                val paddedFracW = (annotation.width.coerceIn(0f, 1f) * ANNOTATION_PADDING_FACTOR)
                    .coerceIn(MIN_PADDED_FRACTION, 1.0f)
                val paddedFracH = (annotation.height.coerceIn(0f, 1f) * ANNOTATION_PADDING_FACTOR)
                    .coerceIn(MIN_PADDED_FRACTION, 1.0f)
                val maxFitW = cW / (drawnW * paddedFracW)
                val maxFitH = cH / (drawnH * paddedFracH)
                minOf(desiredScale, maxFitW, maxFitH).coerceIn(MIN_SCALE, MAX_AUTO_SCALE)
            }

            FocusTarget.CURSOR -> heightFitScale

            FocusTarget.NONE -> manualScale.coerceIn(MIN_SCALE, MAX_MANUAL_SCALE)
        }

        val scaledW = drawnW * targetScale
        val scaledH = drawnH * targetScale
        val maxPanX = ((scaledW - cW) / 2f).coerceAtLeast(0f)
        val maxPanY = ((scaledH - cH) / 2f).coerceAtLeast(0f)

        val targetOffsetX: Float
        val targetOffsetY: Float

        when (focusTarget) {
            FocusTarget.ANNOTATION -> {
                val ax = annotation.centerX.coerceIn(0f, 1f)
                val ay = annotation.centerY.coerceIn(0f, 1f)
                targetOffsetX = ((0.5f - ax) * scaledW).coerceIn(-maxPanX, maxPanX)
                targetOffsetY = if (scaledH <= cH) {
                    (cH - scaledH) / 2f
                } else {
                    ((0.5f - ay) * scaledH).coerceIn(-maxPanY, maxPanY)
                }
            }

            FocusTarget.CURSOR -> {
                val cx = cursorX.coerceIn(0f, 1f)
                val cy = cursorY.coerceIn(0f, 1f)
                targetOffsetX = ((0.5f - cx) * scaledW).coerceIn(-maxPanX, maxPanX)
                targetOffsetY = if (scaledH <= cH) {
                    (cH - scaledH) / 2f
                } else {
                    ((0.5f - cy) * scaledH).coerceIn(-maxPanY, maxPanY)
                }
            }

            FocusTarget.NONE -> {
                targetOffsetX = manualOffsetX.coerceIn(-maxPanX, maxPanX)
                targetOffsetY = if (scaledH <= cH) {
                    (cH - scaledH) / 2f
                } else {
                    manualOffsetY.coerceIn(-maxPanY, maxPanY)
                }
            }
        }

        return ViewportCameraState(
            drawnWidth = drawnW,
            drawnHeight = drawnH,
            heightFitScale = heightFitScale,
            targetScale = targetScale,
            targetOffsetX = targetOffsetX,
            targetOffsetY = targetOffsetY,
            focusTarget = focusTarget,
            manualGestureEnabled = (focusTarget == FocusTarget.NONE)
        )
    }
}
