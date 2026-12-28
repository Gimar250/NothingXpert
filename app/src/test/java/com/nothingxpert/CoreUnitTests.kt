package com.nothingxpert

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CoreUnitTests {
    @Test
    fun refreshRateNormalizeHandlesKnownAndUnknownValues() {
        assertEquals("default", RefreshRateController.normalize(null))
        assertEquals("default", RefreshRateController.normalize("144"))
        assertEquals("60", RefreshRateController.normalize("60"))
        assertEquals("90", RefreshRateController.normalize("90"))
        assertEquals("120", RefreshRateController.normalize("120"))
    }

    @Test
    fun glyphNotificationUtilsStripsMessageCounters() {
        assertEquals("Team", GlyphNotificationUtils.normalizeTitle("Team (3 messages)"))
        assertEquals("Familia", GlyphNotificationUtils.normalizeTitle("Familia (1 mensaje)"))
        assertEquals("Alice", GlyphNotificationUtils.normalizeTitle("Alice"))
    }

    @Test
    fun glyphZoneNamesReturnsConsistentLabelsAndSortOrder() {
        val phone2Camera = GlyphZoneNames.displayName("CAMERA", phone1 = false)
        assertTrue(phone2Camera.isNotBlank())
        assertTrue(
            GlyphZoneNames.sortKey("TOP_LEFT", phone1 = false) <
                GlyphZoneNames.sortKey("BOTTOM", phone1 = false)
        )
    }

    @Test
    fun glyphAnimatorGeneratesFramesForKnownAnimations() {
        val zones = setOf("CAMERA", "BOTTOM")
        assertTrue(GlyphAnimator.framesFor(GlyphAnimation.PULSE, zones).isNotEmpty())
        assertTrue(GlyphAnimator.framesFor(GlyphAnimation.WAVE, zones).isNotEmpty())
        assertTrue(GlyphAnimator.framesFor(GlyphAnimation.PING_PONG, zones).isNotEmpty())
    }
}
