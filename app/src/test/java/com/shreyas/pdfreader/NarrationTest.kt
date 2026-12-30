package com.shreyas.pdfreader

import com.shreyas.pdfreader.audio.PIECE_LENGTH
import com.shreyas.pdfreader.audio.Spot
import com.shreyas.pdfreader.audio.jump
import com.shreyas.pdfreader.audio.narration
import com.shreyas.pdfreader.audio.pieces
import com.shreyas.pdfreader.audio.withoutFurniture
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NarrationTest {

    @Test
    fun pageNumbersAndRepeatedHeadersAreNotRead() {
        val page = "12 THE LONG WAY\n\nShe opened the door.\n\nIt was dark.\n\n- 12 -"
        assertEquals("She opened the door.\n\nIt was dark.", withoutFurniture(page, listOf("THE LONG WAY 14\n\nMore.")))
        assertEquals("Text here.", withoutFurniture("Page 3 of 120\n\nText here.", emptyList()))
        assertEquals("Text here.", withoutFurniture("Text here.\n\nxiv", emptyList()))
    }

    @Test
    fun realTextStaysOnThePage() {
        // A chapter title is there once, and a repeated sentence is not a header.
        assertEquals("Chapter One\n\nIt began.", withoutFurniture("Chapter One\n\nIt began.", listOf("Other text.")))
        assertEquals("No.\n\nYes.", withoutFurniture("No.\n\nYes.", listOf("No.\n\nMaybe.")))
        assertEquals("", withoutFurniture("7", emptyList()))
    }

    @Test
    fun aSentenceOverTwoPagesIsSaidOnce() {
        val a = "It was late. He walked to the"
        val b = "old bridge. Then he stopped.\n\nNobody came."
        assertEquals("It was late. He walked to the old bridge.", narration("", a, b))
        assertEquals("Then he stopped.\n\nNobody came.", narration(a, b, ""))
    }

    @Test
    fun aSplitWordIsOneWordAgain() {
        assertEquals("A long conver-sation.".replace("-", ""), narration("", "A long conver-", "sation. Next."))
    }

    @Test
    fun aHeadingAtTheEndDoesNotTakeTheNextPage() {
        assertEquals("Part Two", narration("", "Part Two", "The rain came. It stayed."))
        assertEquals("The rain came. It stayed.", narration("Part Two", "The rain came. It stayed.", ""))
    }

    @Test
    fun piecesAreShortAndKeepEveryWord() {
        val sentence = "The quick brown fox jumps over the lazy dog, and nobody is surprised. "
        val text = (sentence.repeat(30).trim() + "\n\n" + "word ".repeat(400).trim() + "\n\n" + "x".repeat(1500))
        val result = pieces(text)
        assertTrue(result.all { it.length <= PIECE_LENGTH && it.isNotBlank() })
        assertEquals(text.filterNot { it.isWhitespace() }, result.joinToString("").filterNot { it.isWhitespace() })
        // Normal prose never breaks inside a sentence.
        assertTrue(pieces(sentence.repeat(30)).all { it.endsWith(".") })
    }

    @Test
    fun aPageWithoutWordsHasNoPieces() {
        assertEquals(emptyList<String>(), pieces(""))
        assertEquals(emptyList<String>(), pieces("* * *\n\n---"))
    }

    @Test
    fun jumpsCrossTheBordersOfPieces() {
        val durations = listOf(10_000L, 5_000L, 20_000L)
        assertEquals(Spot(1, 3_000), jump(durations, Spot(2, 8_000), -10_000))
        assertEquals(Spot(0, 8_000), jump(durations, Spot(2, 8_000), -15_000))
        assertEquals(Spot(2, 8_000), jump(durations, Spot(0, 8_000), 15_000))
        assertEquals(Spot(0, -13_000), jump(durations, Spot(0, 2_000), -15_000))
        assertEquals(Spot(2, 20_000), jump(durations, Spot(2, 19_000), 15_000))
        assertEquals(Spot(1, 0), jump(durations, Spot(0, 0), 10_000))
        assertEquals(Spot(0, 0), jump(emptyList(), Spot(0, 0), 15_000))
    }
}
