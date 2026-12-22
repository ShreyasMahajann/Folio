package com.shreyas.pdfreader.lite

import kotlin.math.min

/** Learns how long the reader stays on a page, for the time that is left. */
object Pace {
    /** Fewer page turns than this say too little. */
    const val ENOUGH_TURNS = 5

    // Shorter is leafing through the book, longer is a break.
    private val READING = 3_000L..300_000L

    fun counts(millis: Long) = millis in READING

    /** The new average after one more page. The last 20 pages or so count most. */
    fun learn(average: Long, turns: Int, millis: Long): Long {
        val weight = min(turns, 19)
        return (average * weight + millis) / (weight + 1)
    }

    fun text(pages: Int, average: Long): String {
        val minutes = (pages * average + 59_999) / 60_000
        return if (minutes < 60) "$minutes min" else "${minutes / 60} h ${minutes % 60} min"
    }
}
