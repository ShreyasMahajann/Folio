package com.shreyas.pdfreader.lite

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MarginsTest {

    private fun page(vararg black: Pair<IntRange, IntRange>): IntArray = IntArray(100 * 100) { i ->
        if (black.any { (x, y) -> i % 100 in x && i / 100 in y }) 0xFF000000.toInt() else -1
    }

    @Test
    fun content_findsThePrintAndIgnoresDust() {
        assertEquals(Box(.2f, .1f, .8f, .9f), Margins.content(page(20..79 to 10..89, 5..5 to 5..5), 100, 100))
        assertNull(Margins.content(page(), 100, 100))
    }

    @Test
    fun ofBook_leavesOutAFullPagePicture() {
        val text = Box(.2f, .1f, .8f, .9f)
        assertEquals(text, Margins.ofBook(List(7) { text } + Box(0f, 0f, 1f, 1f)))
        assertNull(Margins.ofBook(emptyList()))
    }

    @Test
    fun forPage_neverCutsPrintOff() {
        val shown = Margins.forPage(Box(.2f, .1f, .8f, .9f), Box(.1f, .3f, .95f, .5f))
        assert(shown.left <= .1f && shown.right >= .95f && shown.top <= .1f && shown.bottom >= .9f)
    }

    @Test
    fun box_survivesStorage() {
        val box = Box(.125f, .1f, .8f, .9f)
        assertEquals(box, Box.parse(box.toString()))
        assertNull(Box.parse("1,2"))
        assertNull(Box.parse(null))
    }

    @Test
    fun pace_averagesAndFormats() {
        assertEquals(60_000, Pace.learn(0, 0, 60_000))
        assertEquals(45_000, Pace.learn(60_000, 1, 30_000))
        assertEquals("2 min", Pace.text(3, 30_000))
        assertEquals("1 h 5 min", Pace.text(65, 60_000))
    }
}
