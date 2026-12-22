package com.shreyas.pdfreader.lite

import android.graphics.ColorMatrixColorFilter

/** Colours of the reader. White paper becomes [paper], black print becomes [ink]. */
enum class Theme(val paper: Int, val ink: Int) {
    DAY(0xFFFFFFFF.toInt(), 0xFF000000.toInt()),
    SEPIA(0xFFF4ECD8.toInt(), 0xFF3B2F2F.toInt()),
    // Softer than white on black: less glare in a dark room.
    NIGHT(0xFF000000.toInt(), 0xFFC8C2B6.toInt());

    val filter: ColorMatrixColorFilter? = if (ordinal == 0) null else ColorMatrixColorFilter(
        FloatArray(20).also { m ->
            for (row in 0..2) {
                val shift = 16 - 8 * row
                val from = ink shr shift and 0xFF
                val to = paper shr shift and 0xFF
                m[row * 5 + row] = (to - from) / 255f
                m[row * 5 + 4] = from.toFloat()
            }
            m[18] = 1f
        }
    )

    fun next() = values()[(ordinal + 1) % values().size]
}
