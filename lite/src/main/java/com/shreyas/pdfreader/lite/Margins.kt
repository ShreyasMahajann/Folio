package com.shreyas.pdfreader.lite

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** A part of a page. Values are fractions 0..1 of the page width and height. */
data class Box(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    override fun toString() = "$left,$top,$right,$bottom"

    companion object {
        fun parse(text: String?): Box? {
            val v = text?.split(',')?.mapNotNull { it.toFloatOrNull() } ?: return null
            return if (v.size == 4) Box(v[0], v[1], v[2], v[3]) else null
        }
    }
}

/** Finds the empty margins of pages, so the text can fill a small screen. */
object Margins {
    private const val PAD = 0.012f
    private const val DIFFERENCE = 48

    /** The part of a small picture of a page that has print on it, or null for an empty page. */
    fun content(pixels: IntArray, width: Int, height: Int): Box? {
        val paper = green(pixels[0])
        val columns = IntArray(width)
        val rows = IntArray(height)
        for (y in 0 until height) for (x in 0 until width) {
            if (abs(green(pixels[y * width + x]) - paper) > DIFFERENCE) {
                columns[x]++
                rows[y]++
            }
        }
        // One pixel alone is dust on a scan.
        val left = columns.indexOfFirst { it > 1 }
        val top = rows.indexOfFirst { it > 1 }
        if (left < 0 || top < 0) return null
        return Box(
            left.toFloat() / width,
            top.toFloat() / height,
            (columns.indexOfLast { it > 1 } + 1f) / width,
            (rows.indexOfLast { it > 1 } + 1f) / height,
        )
    }

    /**
     * One box for the whole book, from some of its pages. The same box on every page keeps the letters
     * the same size. Quartiles leave out odd pages such as a full-page picture, and still cover the
     * different margins of left and right pages.
     */
    fun ofBook(pages: List<Box>): Box? {
        if (pages.isEmpty()) return null
        fun low(edge: (Box) -> Float) = pages.map(edge).sorted()[pages.size / 4]
        fun high(edge: (Box) -> Float) = pages.map(edge).sorted()[pages.size - 1 - pages.size / 4]
        return Box(low { it.left }, low { it.top }, high { it.right }, high { it.bottom })
            .takeIf { it.right - it.left > 0.4f && it.bottom - it.top > 0.4f }
    }

    /** The part of one page to show. Print outside the box of the book makes it larger: nothing is cut off. */
    fun forPage(book: Box, page: Box?): Box {
        val p = page ?: book
        return Box(
            max(0f, min(book.left, p.left) - PAD),
            max(0f, min(book.top, p.top) - PAD),
            min(1f, max(book.right, p.right) + PAD),
            min(1f, max(book.bottom, p.bottom) + PAD),
        )
    }

    private fun green(pixel: Int) = pixel shr 8 and 0xFF
}
