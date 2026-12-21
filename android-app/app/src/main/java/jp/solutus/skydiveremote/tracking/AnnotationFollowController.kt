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

/**
 * Phone viewport zoom & focus state shared with Android Auto / Car Display so the car monitor
 * mirrors the user's zoom scale and focus region across different aspect ratios.
 */
data class SharedViewportState(
    val manualScale: Float = 1f,
    val focusNormX: Float = 0.5f,
    val focusNormY: Float = 0.5f,
    val phoneEffectiveScale: Float = 1f,
    val isViewportExpanded: Boolean = false
) {
    val isManualZoomActive: Boolean
        get() = manualScale >= 1.02f
}

data class ViewportCameraState(
    val drawnWidth: Float,
    val drawnHeight: Float,
    val heightFitScale: Float,
    val targetScale: Float,
    val targetOffsetX: Float,
    val targetOffsetY: Float,
    val focusTarget: FocusTarget,
    val manualGestureEnabled: Boolean,
    val isManualOverrideActive: Boolean = false
)

object ViewportTransformCalculator {
    const val MIN_SCALE = 1.0f
    const val MAX_AUTO_SCALE = 3.0f
    const val MAX_MANUAL_SCALE = 6.0f
    private const val MANUAL_OVERRIDE_EPSILON = 1.02f
    private const val ANNOTATION_CLOSEUP_MIN_SCALE = 2.15f
    private const val ANNOTATION_PADDING_FACTOR = 1.30f
    private const val MIN_PADDED_FRACTION = 0.12f

    /**
     * Computes the target viewport camera scale and translation.
     *
     * Manual zoom (`manualScale > 1.02f` via pinch-to-zoom, `+` zoom button, or double-tap) works
     * in EVERY [FollowMode], temporarily overriding automatic follow until reset back to `1.0f`.
     */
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
        manualOffsetY: Float = 0f,
        minCursorFollowScale: Float = MIN_SCALE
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
        val autoFocusTarget = when (followMode) {
            FollowMode.ANNOTATION_AND_CURSOR ->
                if (annotationActive) FocusTarget.ANNOTATION else FocusTarget.CURSOR

            FollowMode.ANNOTATION_ONLY ->
                if (annotationActive) FocusTarget.ANNOTATION else FocusTarget.NONE

            FollowMode.CURSOR_ONLY ->
                FocusTarget.CURSOR

            FollowMode.OFF ->
                FocusTarget.NONE
        }

        val clampedManualScale = manualScale.coerceIn(MIN_SCALE, MAX_MANUAL_SCALE)
        val isManualZoomOverride = clampedManualScale >= MANUAL_OVERRIDE_EPSILON

        val targetScale = if (isManualZoomOverride) {
            clampedManualScale
        } else {
            when (autoFocusTarget) {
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

                FocusTarget.CURSOR -> maxOf(heightFitScale, minCursorFollowScale)
                    .coerceIn(MIN_SCALE, MAX_AUTO_SCALE)

                FocusTarget.NONE -> MIN_SCALE
            }
        }

        val scaledW = drawnW * targetScale
        val scaledH = drawnH * targetScale
        val maxPanX = ((scaledW - cW) / 2f).coerceAtLeast(0f)
        val maxPanY = ((scaledH - cH) / 2f).coerceAtLeast(0f)

        val targetOffsetX: Float
        val targetOffsetY: Float

        if (isManualZoomOverride) {
            val headroom = if (targetScale > 1.25f) 56f else 0f
            targetOffsetX = manualOffsetX.coerceIn(-(maxPanX + headroom), maxPanX + headroom)
            targetOffsetY = if (scaledH <= cH && targetScale <= 1.25f) {
                (cH - scaledH) / 2f
            } else {
                manualOffsetY.coerceIn(-(maxPanY + headroom), maxPanY + headroom)
            }
        } else {
            when (autoFocusTarget) {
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
                    targetOffsetX = 0f
                    targetOffsetY = if (scaledH <= cH) {
                        (cH - scaledH) / 2f
                    } else {
                        0f
                    }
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
            focusTarget = autoFocusTarget,
            manualGestureEnabled = true,
            isManualOverrideActive = isManualZoomOverride
        )
    }

    /**
     * Cycles double-tap or button zoom steps (`1.0x -> 2.4x -> 4.0x -> 1.0x`), centering on a normalized
     * display coordinate `(focusNormX, focusNormY)` when zooming in.
     */
    fun nextZoomStep(
        currentManualScale: Float,
        currentEffectiveScale: Float,
        focusNormX: Float,
        focusNormY: Float,
        containerWidth: Float,
        containerHeight: Float,
        drawnWidth: Float,
        drawnHeight: Float
    ): Triple<Float, Float, Float> {
        val nextScale = when {
            currentManualScale < 1.05f -> maxOf(2.4f, (currentEffectiveScale * 1.35f).coerceAtMost(2.8f))
            currentManualScale < 3.3f -> 4.0f
            else -> 1.0f
        }.coerceIn(MIN_SCALE, MAX_MANUAL_SCALE)

        if (nextScale <= 1.02f) {
            return Triple(1.0f, 0f, 0f)
        }

        val cW = containerWidth.coerceAtLeast(1f)
        val cH = containerHeight.coerceAtLeast(1f)
        val scaledW = drawnWidth.coerceAtLeast(1f) * nextScale
        val scaledH = drawnHeight.coerceAtLeast(1f) * nextScale
        val maxPanX = ((scaledW - cW) / 2f).coerceAtLeast(0f)
        val maxPanY = ((scaledH - cH) / 2f).coerceAtLeast(0f)

        val nx = focusNormX.coerceIn(0f, 1f)
        val ny = focusNormY.coerceIn(0f, 1f)
        val offsetX = ((0.5f - nx) * scaledW).coerceIn(-maxPanX, maxPanX)
        val offsetY = if (scaledH <= cH) 0f else ((0.5f - ny) * scaledH).coerceIn(-maxPanY, maxPanY)

        return Triple(nextScale, offsetX, offsetY)
    }

    /**
     * Converts pixel translation offsets on one viewport (e.g. portrait Pixel 8) into normalized
     * Mac-display focus coordinates `(0..1, 0..1)` so a differently-shaped display (e.g. landscape
     * Android Auto head unit) can center on the same Mac content region.
     */
    fun offsetsToNormalizedFocus(
        scale: Float,
        offsetX: Float,
        offsetY: Float,
        drawnWidth: Float,
        drawnHeight: Float
    ): Pair<Float, Float> {
        val scaledW = (drawnWidth * scale).coerceAtLeast(1f)
        val scaledH = (drawnHeight * scale).coerceAtLeast(1f)
        val normX = (0.5f - (offsetX / scaledW)).coerceIn(0f, 1f)
        val normY = (0.5f - (offsetY / scaledH)).coerceIn(0f, 1f)
        return normX to normY
    }

    /**
     * Converts normalized Mac-display focus coordinates `(focusNormX, focusNormY)` and a target
     * zoom scale into clamped pixel translation offsets for a given destination viewport.
     */
    fun normalizedFocusToOffsets(
        scale: Float,
        focusNormX: Float,
        focusNormY: Float,
        containerWidth: Float,
        containerHeight: Float,
        bitmapWidth: Float,
        bitmapHeight: Float
    ): Pair<Float, Float> {
        val cW = containerWidth.coerceAtLeast(1f)
        val cH = containerHeight.coerceAtLeast(1f)
        val bW = bitmapWidth.coerceAtLeast(1f)
        val bH = bitmapHeight.coerceAtLeast(1f)
        val fitScale = minOf(cW / bW, cH / bH)
        val drawnW = (bW * fitScale).coerceAtLeast(1f)
        val drawnH = (bH * fitScale).coerceAtLeast(1f)
        val clampedScale = scale.coerceIn(MIN_SCALE, MAX_MANUAL_SCALE)
        val scaledW = drawnW * clampedScale
        val scaledH = drawnH * clampedScale
        val maxPanX = ((scaledW - cW) / 2f).coerceAtLeast(0f)
        val maxPanY = ((scaledH - cH) / 2f).coerceAtLeast(0f)
        val ox = ((0.5f - focusNormX.coerceIn(0f, 1f)) * scaledW).coerceIn(-maxPanX, maxPanX)
        val oy = if (scaledH <= cH) 0f else ((0.5f - focusNormY.coerceIn(0f, 1f)) * scaledH).coerceIn(-maxPanY, maxPanY)
        return ox to oy
    }
}
