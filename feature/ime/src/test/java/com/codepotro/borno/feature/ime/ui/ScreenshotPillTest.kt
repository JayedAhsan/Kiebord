package com.codepotro.borno.feature.ime.ui

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenshotPillTest {

    @Test
    fun `pulse alpha goes dim to bright and clamps`() {
        assertEquals(SCREENSHOT_PILL_PULSE_MIN_ALPHA, screenshotPillPulseAlpha(0f), 0.001f)
        assertEquals(SCREENSHOT_PILL_PULSE_MAX_ALPHA, screenshotPillPulseAlpha(1f), 0.001f)
        val middle = screenshotPillPulseAlpha(0.5f)
        assertTrue(middle > SCREENSHOT_PILL_PULSE_MIN_ALPHA)
        assertTrue(middle < SCREENSHOT_PILL_PULSE_MAX_ALPHA)
        assertEquals(SCREENSHOT_PILL_PULSE_MIN_ALPHA, screenshotPillPulseAlpha(-1f), 0.001f)
        assertEquals(SCREENSHOT_PILL_PULSE_MAX_ALPHA, screenshotPillPulseAlpha(2f), 0.001f)
        assertEquals(1500, SCREENSHOT_PILL_PULSE_DURATION_MS)
    }

    @Test
    fun `pill fades quickly instead of hard cut`() {
        assertEquals(260, SCREENSHOT_PILL_FADE_MS)
        assertTrue(SCREENSHOT_PILL_FADE_MS in 180..320)
    }

    @Test
    fun `pill background is opaque over the host app`() {
        val translucentKey = Color.White.copy(alpha = 0.12f)
        val dark = screenshotPillBackgroundColor(translucentKey, Color(0xFF202024))
        assertEquals(1f, dark.alpha, 0.001f)
        val light = screenshotPillBackgroundColor(
            Color.Black.copy(alpha = 0.08f),
            Color(0xFFF2F2F2)
        )
        assertEquals(1f, light.alpha, 0.001f)
        // Unspecified/transparent container falls back to a solid colour.
        val fallback = screenshotPillBackgroundColor(translucentKey, Color.Unspecified)
        assertEquals(1f, fallback.alpha, 0.001f)
    }

    @Test
    fun `border is a light shade on a dark pill and deepens on a light pill`() {
        val accent = Color(0xFF3D7BFF)
        val onDark = screenshotPillBorderColor(accent, Color.White, Color(0xFF202024))
        assertTrue(onDark.red > accent.red && onDark.green > accent.green)
        val onLight = screenshotPillBorderColor(accent, Color.Black, Color(0xFFF2F2F2))
        assertTrue(onLight.red < accent.red && onLight.green < accent.green)
    }
}
