package com.shreyas.pdfreader.audio

import java.text.BreakIterator
import java.util.Locale

/*
 * Makes text for the ear from recognized pages. Plain functions, so they are tested without a phone.
 * A page is text with an empty line between paragraphs, as assembleText makes it.
 */

/** Google takes 5,000 bytes. Short pieces also start sooner. A character has at most four bytes. */
const val PIECE_LENGTH = 600

/** A longer rest of a sentence is more likely a page without full stops, such as a table. */
private const val MAX_REST = 600

private val PAGE_NUMBER = Regex("""(?i)[\s\-–—|·•.]*(page\s*)?(\d{1,4}|[ivxlc]{1,7})(\s*(of|/)\s*\d{1,4})?[\s\-–—|·•.]*""")
private val SENTENCE_END = Regex("""[.!?…:]["'”’)\]]*$""")

private fun paragraphs(page: String) = page.split("\n\n").map { it.trim() }.filter { it.isNotEmpty() }

/** A running header without its page number: "12  THE HOBBIT" and "THE HOBBIT 13" are the same. */
private fun headerKey(line: String) = line.filter { it.isLetter() }.lowercase()

/**
 * [page] without its page number, and without a header or footer that is also on one of the [near] pages.
 * Books often have one header on left pages and one on right pages, so [near] needs two pages on a side.
 */
fun withoutFurniture(page: String, near: List<String>): String {
    val edges = near.flatMap { other -> paragraphs(other).let { listOfNotNull(it.firstOrNull(), it.lastOrNull()) } }
        .map(::headerKey).filter { it.length >= 3 }.toSet()
    fun furniture(line: String) =
        PAGE_NUMBER.matches(line) || (line.length <= 100 && !SENTENCE_END.containsMatchIn(line) && headerKey(line) in edges)

    val lines = paragraphs(page).toMutableList()
    // A number and a header can be two lines, so look twice at each end.
    repeat(2) {
        if (lines.isNotEmpty() && furniture(lines.first())) lines.removeAt(0)
        if (lines.isNotEmpty() && furniture(lines.last())) lines.removeAt(lines.lastIndex)
    }
    return lines.joinToString("\n\n")
}

/** How many characters at the start of [next] finish the last sentence of [page]. 0 when it is finished. */
private fun restLength(page: String, next: String): Int {
    if (page.isEmpty() || SENTENCE_END.containsMatchIn(page)) return 0
    // A page that ends with a heading has no full stop, too. Then the next page starts with a capital.
    if (next.firstOrNull()?.isLowerCase() != true) return 0
    val first = next.substringBefore("\n\n")
    val end = sentences(first).firstOrNull()?.length ?: return 0
    return if (end <= MAX_REST) end else 0
}

/**
 * What the voice says for a page. A sentence that runs over the end of the page is said with the page
 * where it starts, so it has no break. All three pages are without furniture.
 */
fun narration(previous: String, page: String, next: String): String {
    val own = page.drop(restLength(previous, page)).trim()
    val rest = next.take(restLength(page, next)).trim()
    if (own.isEmpty() || rest.isEmpty()) return own
    val split = own.length > 1 && own.last() == '-' && own[own.length - 2].isLetter()
    return if (split) own.dropLast(1) + rest else "$own $rest"
}

/** The sentences of [text] with the spaces after them. Together they are [text]. */
private fun sentences(text: String): List<String> {
    val iterator = BreakIterator.getSentenceInstance(Locale.ENGLISH).apply { setText(text) }
    val result = mutableListOf<String>()
    var start = iterator.first()
    var end = iterator.next()
    while (end != BreakIterator.DONE) {
        result += text.substring(start, end)
        start = end
        end = iterator.next()
    }
    return result
}

/** A sentence that is too long for one request, cut at a comma or a space where possible. */
private fun cut(sentence: String): List<String> {
    val parts = mutableListOf<String>()
    var rest = sentence
    while (rest.length > PIECE_LENGTH) {
        val head = rest.take(PIECE_LENGTH)
        val at = listOf(head.lastIndexOfAny(charArrayOf(',', ';', ':')), head.lastIndexOf(' '))
            .firstOrNull { it > PIECE_LENGTH / 2 }?.plus(1)
            // Never between the two halves of one character.
            ?: if (head.last().isHighSurrogate()) PIECE_LENGTH - 1 else PIECE_LENGTH
        parts += rest.take(at)
        rest = rest.drop(at)
    }
    return parts + rest
}

/** [text] in pieces for one request each. A piece ends at the end of a paragraph or a sentence. */
fun pieces(text: String): List<String> {
    val result = mutableListOf<String>()
    var piece = ""
    fun close() {
        if (piece.any { it.isLetterOrDigit() }) result += piece.trim()
        piece = ""
    }
    for (paragraph in paragraphs(text)) {
        if (piece.length + paragraph.length + 2 > PIECE_LENGTH) close() else if (piece.isNotEmpty()) piece += "\n\n"
        for (part in sentences(paragraph).flatMap(::cut)) {
            if (piece.length + part.length > PIECE_LENGTH) close()
            piece += part
        }
    }
    close()
    return result
}

/** A place in a row of audio pieces. */
data class Spot(val index: Int, val position: Long)

/**
 * The place [delta] milliseconds from [from], over the borders of the pieces.
 * Before the first piece the position is negative: that much is missing. After the last one it is its end.
 */
fun jump(durations: List<Long>, from: Spot, delta: Long): Spot {
    var index = from.index
    var position = from.position + delta
    while (position < 0 && index > 0) position += durations[--index]
    while (index < durations.lastIndex && position >= durations[index]) position -= durations[index++]
    return Spot(index, if (index in durations.indices) position.coerceAtMost(durations[index]) else 0)
}
