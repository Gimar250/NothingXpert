package com.nothingxpert

/**
 * Builds the frame sequence for a glyph animation.
 *
 * The Ketchum SDK only turns channels on or off, so animations are expressed as a
 * repeating list of lit/unlit frames with a duration each.
 */
object GlyphAnimator {
    data class Frame(val zones: Set<String>, val durationMs: Long)

    fun framesFor(animation: String, zones: Set<String>): List<Frame> {
        if (zones.isEmpty()) return emptyList()
        return when (animation) {
            GlyphAnimation.PULSE -> listOf(
                Frame(zones, 450),
                Frame(emptySet(), 1_450)
            )
            GlyphAnimation.FLICKER -> listOf(
                Frame(zones, 90),
                Frame(emptySet(), 90),
                Frame(zones, 90),
                Frame(emptySet(), 90),
                Frame(zones, 60),
                Frame(emptySet(), 1_100)
            )
            GlyphAnimation.BREATHING -> listOf(
                Frame(zones, 1_300),
                Frame(emptySet(), 1_300)
            )
            GlyphAnimation.WAVE -> {
                val ordered = zones.sorted()
                ordered.flatMap { zone ->
                    listOf(Frame(setOf(zone), 180), Frame(emptySet(), 60))
                }
            }
            GlyphAnimation.PING_PONG -> {
                val ordered = zones.sorted()
                val half = (ordered.size + 1) / 2
                listOf(
                    Frame(ordered.take(half).toSet(), 420),
                    Frame(ordered.drop(half).toSet(), 420)
                )
            }
            else -> listOf(Frame(zones, Long.MAX_VALUE))
        }
    }
}
