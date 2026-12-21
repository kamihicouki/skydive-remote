package jp.solutus.skydiveremote.tracking

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AnnotationFollowControllerTest {

    @Test
    fun followModeCycleAndPreferenceRoundTrip() {
        assertEquals(FollowMode.ANNOTATION_AND_CURSOR, FollowMode.fromPref(null))
        assertEquals(FollowMode.ANNOTATION_AND_CURSOR, FollowMode.fromPref("unknown"))
        assertEquals(FollowMode.ANNOTATION_ONLY, FollowMode.fromPref("annotation_only"))

        var mode = FollowMode.ANNOTATION_AND_CURSOR
        mode = mode.next()
        assertEquals(FollowMode.ANNOTATION_ONLY, mode)
        mode = mode.next()
        assertEquals(FollowMode.CURSOR_ONLY, mode)
        mode = mode.next()
        assertEquals(FollowMode.OFF, mode)
        mode = mode.next()
        assertEquals(FollowMode.ANNOTATION_AND_CURSOR, mode)
    }

    @Test
    fun annotationAndCursorModePrioritizesAnnotationOverCursor() {
        val activeAnn = AnnotationState(
            active = true,
            centerX = 0.80f,
            centerY = 0.30f,
            width = 0.10f,
            height = 0.10f,
            source = "overlay_pixels",
            updatedAtMs = 10_000L
        )

        val cam = ViewportTransformCalculator.compute(
            containerWidth = 400f,
            containerHeight = 450f,
            bitmapWidth = 1280f,
            bitmapHeight = 800f,
            followMode = FollowMode.ANNOTATION_AND_CURSOR,
            cursorX = 0.20f,
            cursorY = 0.80f,
            annotation = activeAnn,
            nowMs = 11_000L
        )

        assertEquals(FocusTarget.ANNOTATION, cam.focusTarget)
        assertTrue(cam.manualGestureEnabled)
        assertFalse(cam.isManualOverrideActive)
        assertTrue("Expected close-up zoom >= 2.1f, got ${cam.targetScale}", cam.targetScale >= 2.1f)
        assertTrue(cam.targetOffsetX < 0f)
        assertTrue(cam.targetOffsetY > 0f)
    }

    @Test
    fun manualZoomOverridesFollowModeUpTo6xAndResetsCleanly() {
        val zoomedCam = ViewportTransformCalculator.compute(
            containerWidth = 400f,
            containerHeight = 450f,
            bitmapWidth = 1280f,
            bitmapHeight = 800f,
            followMode = FollowMode.ANNOTATION_AND_CURSOR,
            cursorX = 0.15f,
            cursorY = 0.50f,
            annotation = AnnotationState.Inactive,
            nowMs = 10_000L,
            manualScale = 4.5f,
            manualOffsetX = -220f,
            manualOffsetY = 90f
        )

        assertTrue(zoomedCam.manualGestureEnabled)
        assertTrue(zoomedCam.isManualOverrideActive)
        assertEquals(4.5f, zoomedCam.targetScale, 0.001f)
        assertEquals(-220f, zoomedCam.targetOffsetX, 0.01f)

        // Stepped double-tap zoom cycles 1.0x -> >=2.4x -> 4.0x -> 1.0x
        val step1 = ViewportTransformCalculator.nextZoomStep(
            currentManualScale = 1.0f,
            currentEffectiveScale = 1.8f,
            focusNormX = 0.75f,
            focusNormY = 0.25f,
            containerWidth = 400f,
            containerHeight = 450f,
            drawnWidth = 400f,
            drawnHeight = 250f
        )
        assertTrue(step1.first >= 2.4f)
        assertTrue("Focusing right half (0.75) shifts offset negative", step1.second < 0f)

        val step2 = ViewportTransformCalculator.nextZoomStep(
            currentManualScale = step1.first,
            currentEffectiveScale = step1.first,
            focusNormX = 0.75f,
            focusNormY = 0.25f,
            containerWidth = 400f,
            containerHeight = 450f,
            drawnWidth = 400f,
            drawnHeight = 250f
        )
        assertEquals(4.0f, step2.first, 0.001f)

        val stepReset = ViewportTransformCalculator.nextZoomStep(
            currentManualScale = step2.first,
            currentEffectiveScale = step2.first,
            focusNormX = 0.5f,
            focusNormY = 0.5f,
            containerWidth = 400f,
            containerHeight = 450f,
            drawnWidth = 400f,
            drawnHeight = 250f
        )
        assertEquals(1.0f, stepReset.first, 0.001f)
        assertEquals(0f, stepReset.second, 0.001f)
    }

    @Test
    fun annotationAndCursorFallsBackToHeightFitCursorWhenAnnotationInactiveOrStale() {
        val staleAnn = AnnotationState(
            active = true,
            centerX = 0.85f,
            centerY = 0.25f,
            width = 0.10f,
            height = 0.10f,
            updatedAtMs = 1_000L
        )

        val cam = ViewportTransformCalculator.compute(
            containerWidth = 400f,
            containerHeight = 450f,
            bitmapWidth = 1280f,
            bitmapHeight = 800f,
            followMode = FollowMode.ANNOTATION_AND_CURSOR,
            cursorX = 0.15f,
            cursorY = 0.50f,
            annotation = staleAnn,
            nowMs = 10_000L
        )

        assertEquals(FocusTarget.CURSOR, cam.focusTarget)
        assertEquals(cam.heightFitScale, cam.targetScale, 0.001f)
        assertTrue(cam.targetOffsetX > 0f)
    }

    @Test
    fun annotationOnlyStaysInBottomAlignedOverviewWhenIdleAndZoomsOnAnnotation() {
        val idleCam = ViewportTransformCalculator.compute(
            containerWidth = 400f,
            containerHeight = 450f,
            bitmapWidth = 1280f,
            bitmapHeight = 800f,
            followMode = FollowMode.ANNOTATION_ONLY,
            cursorX = 0.10f,
            cursorY = 0.90f,
            annotation = AnnotationState.Inactive,
            nowMs = 5_000L,
            manualScale = 1.0f
        )

        assertEquals(FocusTarget.NONE, idleCam.focusTarget)
        assertTrue(idleCam.manualGestureEnabled)
        assertEquals(1.0f, idleCam.targetScale, 0.001f)
        assertEquals(100f, idleCam.targetOffsetY, 0.01f)

        val activeCam = ViewportTransformCalculator.compute(
            containerWidth = 400f,
            containerHeight = 450f,
            bitmapWidth = 1280f,
            bitmapHeight = 800f,
            followMode = FollowMode.ANNOTATION_ONLY,
            cursorX = 0.10f,
            cursorY = 0.90f,
            annotation = AnnotationState(
                active = true,
                centerX = 0.75f,
                centerY = 0.40f,
                width = 0.08f,
                height = 0.08f,
                updatedAtMs = 5_000L
            ),
            nowMs = 5_200L
        )

        assertEquals(FocusTarget.ANNOTATION, activeCam.focusTarget)
        assertTrue(activeCam.manualGestureEnabled)
        assertFalse(activeCam.isManualOverrideActive)
        assertTrue(activeCam.targetScale >= 2.1f)
        assertTrue(activeCam.targetOffsetX < 0f)
    }

    @Test
    fun wideTextCalloutAutomaticallyReducesZoomSoEdgesDoNotClip() {
        val wideBanner = AnnotationState(
            active = true,
            centerX = 0.50f,
            centerY = 0.80f,
            width = 0.74f,
            height = 0.18f,
            updatedAtMs = 2_000L
        )

        val cam = ViewportTransformCalculator.compute(
            containerWidth = 400f,
            containerHeight = 450f,
            bitmapWidth = 1280f,
            bitmapHeight = 800f,
            followMode = FollowMode.ANNOTATION_AND_CURSOR,
            cursorX = 0.50f,
            cursorY = 0.50f,
            annotation = wideBanner,
            nowMs = 2_100L
        )

        assertEquals(FocusTarget.ANNOTATION, cam.focusTarget)
        assertTrue("Wide annotation should zoom out below 1.2f to avoid horizontal clipping, got ${cam.targetScale}", cam.targetScale in 1.0f..1.2f)
    }

    @Test
    fun landscapeCarDisplayZoomsAndTracksCursorWithMinCursorFollowScaleAndSyncedFocus() {
        // 961x540 landscape car display showing 1280x800 Mac screen has heightFitScale == 1.0f
        val carCam = ViewportTransformCalculator.compute(
            containerWidth = 961f,
            containerHeight = 540f,
            bitmapWidth = 1280f,
            bitmapHeight = 800f,
            followMode = FollowMode.ANNOTATION_AND_CURSOR,
            cursorX = 0.85f,
            cursorY = 0.20f,
            annotation = AnnotationState.Inactive,
            nowMs = 10_000L,
            minCursorFollowScale = 2.15f
        )
        assertEquals(FocusTarget.CURSOR, carCam.focusTarget)
        assertEquals(2.15f, carCam.targetScale, 0.001f)
        assertTrue("Cursor on right side must pan left (negative offsetX)", carCam.targetOffsetX < -100f)
        assertTrue("Cursor near top must pan down (positive offsetY)", carCam.targetOffsetY > 100f)

        // Normalized focus round-trip from portrait Pixel 8 to landscape car display
        val (normX, normY) = ViewportTransformCalculator.offsetsToNormalizedFocus(
            scale = 2.5f,
            offsetX = -300f,
            offsetY = 150f,
            drawnWidth = 1080f,
            drawnHeight = 675f
        )
        assertTrue(normX > 0.5f)
        assertTrue(normY < 0.5f)
        val (carOx, carOy) = ViewportTransformCalculator.normalizedFocusToOffsets(
            scale = 2.5f,
            focusNormX = normX,
            focusNormY = normY,
            containerWidth = 961f,
            containerHeight = 540f,
            bitmapWidth = 1280f,
            bitmapHeight = 800f
        )
        assertTrue(carOx < 0f)
        assertTrue(carOy > 0f)
    }
}
