package com.codepotro.borno.feature.ime.screenshot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ThumbnailSampleSizeTest {

    @Test
    fun portraitScreenshotDecodesAtCardResolution() {
        // User 2026-12-16: clipboard screenshot cards blurry.
        // Old Size(256, 256) request returned a 1080x2400
        // portrait shot about 115px wide for a 240-500px
        // square card. Now the short side targets 512px:
        // fallback decode samples by 2 -> 540x1200, square
        // crop 540, scaled to 512.
        assertEquals(2, thumbnailSampleSize(1080, 2400, 512))
        assertTrue(1080 / 2 >= 512)
        // Landscape screenshot: same short-side rule.
        assertEquals(2, thumbnailSampleSize(2400, 1080, 512))
        // Already small: no sampling, never upscale.
        assertEquals(1, thumbnailSampleSize(300, 600, 512))
        assertEquals(1, thumbnailSampleSize(512, 512, 512))
    }

    @Test
    fun requestBoxGivesShortSideRoomForAspect() {
        // Portrait: width is the target, height has room.
        assertEquals(512 to 2048, thumbnailRequestSize(1080, 2400, 512))
        // Landscape: height is the target, width has room.
        assertEquals(2048 to 512, thumbnailRequestSize(2400, 1080, 512))
        // Square counts as portrait, still 512 short side.
        assertEquals(512 to 2048, thumbnailRequestSize(1000, 1000, 512))
    }

    @Test
    fun cropRectMatchesCardTopCenterSquare() {
        // Portrait decode 512x1138: top square.
        assertEquals(Triple(0, 0, 512), thumbnailCropRect(512, 1138))
        // Landscape decode 1138x512: centre square.
        assertEquals(Triple(313, 0, 512), thumbnailCropRect(1138, 512))
        // Square stays whole.
        assertEquals(Triple(0, 0, 512), thumbnailCropRect(512, 512))
    }

    @Test
    fun targetStepsDownWhenManyPinnedHeld() {
        // Default count and max recent count get full 512.
        assertEquals(512, thumbnailTargetPx(1))
        assertEquals(512, thumbnailTargetPx(6))
        assertEquals(512, thumbnailTargetPx(16))
        assertEquals(384, thumbnailTargetPx(17))
        assertEquals(384, thumbnailTargetPx(32))
        // 15 recent + 50 pinned worst case stays bounded:
        // 65 x 320x320 ARGB is about 27 MB.
        assertEquals(320, thumbnailTargetPx(65))
    }

    @Test
    fun extremeAspectStripIsBounded() {
        // Bug hunt 2026-12-14 17:44: both-dims rule kept
        // sample=1 for a 20000x400 strip (full-size decode).
        // Long side stays near 4x target.
        val sample = thumbnailSampleSize(20000, 400, 512)
        assertTrue(20000 / sample <= 2048)
        val tall = thumbnailSampleSize(400, 20000, 512)
        assertTrue(20000 / tall <= 2048)
    }

    @Test
    fun invalidBoundsDoNotLoop() {
        assertEquals(1, thumbnailSampleSize(-1, -1, 512))
        assertEquals(1, thumbnailSampleSize(0, 100, 512))
    }
}
