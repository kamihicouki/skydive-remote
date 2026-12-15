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
        assertFalse(cam.manualGestureEnabled)
        assertTrue("Expected close-up zoom >= 2.1f, got ${cam.targetScale}", cam.targetScale >= 2.1f)
        // Annotation is on the right (x=0.80 > 0.5) and upper half (y=0.30 < 0.5),
        // so camera pans left (negative X) and down (positive Y).
        assertTrue(cam.targetOffsetX < 0f)
        assertTrue(cam.targetOffsetY > 0f)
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
            nowMs = 10_000L // 9s > 6.5s staleness timeout
        )

        assertEquals(FocusTarget.CURSOR, cam.focusTarget)
        assertEquals(cam.heightFitScale, cam.targetScale, 0.001f)
        // Cursor is on the left (x=0.15 < 0.5), so camera pans right (positive X)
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
        // Bottom-edge alignment: (450 - 250) / 2 = +100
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
        assertFalse(activeCam.manualGestureEnabled)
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
        // Padded width = 0.74 * 1.30 = 0.962 -> maxFitW = 400 / (400 * 0.962) ~= 1.0395
        assertTrue("Wide annotation should zoom out below 1.2f to avoid horizontal clipping, got ${cam.targetScale}", cam.targetScale in 1.0f..1.2f)
    }
}
