package com.nothingxpert

/**
 * Zone ids -> ordering and display label. Shared by the rules list and the zone
 * picker so both always agree (the two copies had already diverged).
 */
object GlyphZoneNames {

    fun sortKey(zone: String, phone1: Boolean): Int {
        if (phone1) {
            return when (zone) {
                "CAMERA" -> 0
                "DIAGONAL" -> 1
                "BATTERY" -> 2
                "CENTER" -> 3
                "BOTTOM" -> 4
                else -> 100
            }
        }

        return when (zone) {
            "TOP_LEFT" -> 0
            "TOP_RIGHT" -> 1
            "CAMERA" -> 2
            "STRIP_LEFT" -> 3
            "STRIP_RIGHT" -> 4
            "CURVE_LEFT" -> 5
            "CURVE_BOTTOM_LEFT" -> 6
            "CURVE_BOTTOM_RIGHT" -> 7
            "CURVE_RIGHT" -> 8
            "USB" -> 9
            "BOTTOM" -> 10
            else -> 100
        }
    }

    fun displayName(zone: String, phone1: Boolean): String {
        if (phone1) {
            return when (zone) {
                "CAMERA" -> "A1 (0)"
                "DIAGONAL" -> "B1 (1)"
                "BATTERY" -> "C1-C4 (2-5)"
                "CENTER" -> "D1_1-D1_8 (7-14)"
                "BOTTOM" -> "E1 (6)"
                else -> zone
            }
        }

        return when (zone) {
            "TOP_LEFT" -> "A1 (0)"
            "TOP_RIGHT" -> "A2 (1)"
            "CAMERA" -> "B1 (2)"
            "STRIP_LEFT" -> "C2 (19)"
            "STRIP_RIGHT" -> "C1 (3-18)"
            "STRIP" -> "C1+C2 (3-19)"
            "CURVE_LEFT" -> "C3 (20)"
            "CURVE_BOTTOM_LEFT" -> "C4 (21)"
            "CURVE_BOTTOM_RIGHT" -> "C5 (22)"
            "CURVE_RIGHT" -> "C6 (23)"
            "CURVE" -> "C2-C6 (19-23)"
            "USB" -> "D1_1-D1_8 (25-32)"
            "BOTTOM" -> "E1 (24)"
            else -> zone
        }
    }
}
