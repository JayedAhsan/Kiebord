package com.codepotro.borno.feature.ime.screenshot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenshotDismissalTest {

    @Test
    fun `membership not ordering decides suppression`() {
        // Dismissing the newest (11) must not suppress a
        // never-shown older screenshot (10), and a low id after
        // a MediaStore id-space reset is not below a floor.
        val dismissed = ScreenshotDismissal.withDismissed(emptyList(), 11L)
        assertTrue(11L in dismissed)
        assertFalse(10L in dismissed)
        assertFalse(50L in ScreenshotDismissal.withDismissed(listOf(50_000L), 50_001L))
    }

    @Test
    fun `bounded set evicts oldest and re-dismiss refreshes`() {
        var ids: Collection<Long> = emptyList()
        for (id in 1L..80L) ids = ScreenshotDismissal.withDismissed(ids, id)
        assertEquals(ScreenshotDismissal.MAX_DISMISSED, ids.size)
        assertFalse(1L in ids)
        assertTrue(80L in ids)
        // Re-dismissing an existing id moves it to newest.
        val refreshed = ScreenshotDismissal.withDismissed(ids, 20L)
        assertEquals(20L, refreshed.last())
        assertEquals(ScreenshotDismissal.MAX_DISMISSED, refreshed.size)
    }

    @Test
    fun `parse and serialize round trip, junk ignored`() {
        val ids = ScreenshotDismissal.parse("10, 11,junk,,12")
        assertEquals(listOf(10L, 11L, 12L), ids.toList())
        assertEquals("10,11,12", ScreenshotDismissal.serialize(ids))
        assertTrue(ScreenshotDismissal.parse("").isEmpty())
    }
}
