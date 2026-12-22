package com.shreyas.pdfreader.lite

import android.content.Context
import android.graphics.Bitmap
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.ParcelFileDescriptor
import com.shockwave.pdfium.PdfDocument
import com.shockwave.pdfium.PdfiumCore
import kotlin.math.max
import kotlin.math.roundToInt

/** A line of the table of contents. [page] counts from 0, [depth] is 0 for a chapter and 1 for a section in it. */
class Chapter(val title: String, val page: Int, val depth: Int)

class Book(val pageCount: Int, val chapters: List<Chapter>, val margins: Box?)

/**
 * Draws PDF pages to bitmaps on one background thread. All results arrive on the main thread.
 *
 * @param open gives a new file descriptor for the PDF. pdfium closes it together with the document.
 */
class PageRenderer(context: Context, private val open: () -> ParcelFileDescriptor) {

    private val core = PdfiumCore(context)
    private val thread = HandlerThread("render").apply { start() }
    private val worker = Handler(thread.looper)
    private val main = Handler(Looper.getMainLooper())

    private var document: PdfDocument? = null
    private var openPages = 0

    /** Opens the PDF. [margins] are the margins found at an earlier time; without them some pages are measured. */
    fun start(margins: Box?, onReady: (Book) -> Unit, onError: () -> Unit) {
        worker.post {
            try {
                val count = core.getPageCount(document())
                val chapters = ArrayList<Chapter>()
                addChapters(core.getTableOfContents(document()), 0, count, chapters)
                val book = Book(count, chapters, margins ?: measure(count))
                main.post { onReady(book) }
            } catch (e: Exception) {
                main.post(onError)
            }
        }
    }

    private fun addChapters(from: List<PdfDocument.Bookmark>, depth: Int, pageCount: Int, to: MutableList<Chapter>) {
        for (entry in from) {
            val page = entry.pageIdx.toInt()
            val title = entry.title?.trim().orEmpty()
            if (title.isNotEmpty() && page in 0 until pageCount) to.add(Chapter(title, page, depth))
            if (depth < 2) addChapters(entry.children, depth + 1, pageCount, to)
        }
    }

    private fun measure(pageCount: Int): Box? {
        val step = max(1, pageCount / (SAMPLES + 1))
        val found = (1..SAMPLES).map { it * step }.filter { it < pageCount }.mapNotNull { page ->
            try {
                val pdf = openPage(page)
                contentOf(pdf, page)
            } catch (e: Exception) {
                null
            }
        }
        return Margins.ofBook(found)
    }

    private fun contentOf(pdf: PdfDocument, page: Int): Box? {
        val small = draw(pdf, page, SMALL_WIDTH, null)
        val pixels = IntArray(small.width * small.height)
        small.getPixels(pixels, 0, small.width, 0, 0, small.width, small.height)
        val box = Margins.content(pixels, small.width, small.height)
        small.recycle()
        return box
    }

    /**
     * Draws one page with the given width in pixels. The height follows the shape of the page.
     * With [margins] the empty border of the page is left out and the print fills the width.
     */
    fun render(page: Int, width: Int, margins: Box?, done: (Bitmap) -> Unit) {
        worker.post {
            try {
                val pdf = openPage(page)
                val part = margins?.let { Margins.forPage(it, contentOf(pdf, page)) }
                val bitmap = draw(pdf, page, width, part)
                main.post { done(bitmap) }
            } catch (e: Exception) {
                // A page that cannot be drawn stays empty. The other pages still work.
            } catch (e: OutOfMemoryError) {
                close()
            }
        }
    }

    private fun draw(pdf: PdfDocument, page: Int, width: Int, part: Box?): Bitmap {
        val box = part ?: Box(0f, 0f, 1f, 1f)
        val fullWidth = width / (box.right - box.left)
        val fullHeight = fullWidth * core.getPageHeightPoint(pdf, page) / max(1, core.getPageWidthPoint(pdf, page))
        val height = max(1, (fullHeight * (box.bottom - box.top)).roundToInt())
        // RGB_565 takes half the memory of ARGB_8888. A page has no transparent parts.
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.RGB_565)
        core.renderPageBitmap(
            pdf, bitmap, page,
            (-box.left * fullWidth).roundToInt(), (-box.top * fullHeight).roundToInt(),
            fullWidth.roundToInt(), fullHeight.roundToInt(),
        )
        return bitmap
    }

    private fun openPage(page: Int): PdfDocument {
        val pdf = document()
        core.openPage(pdf, page)
        openPages++
        return pdf
    }

    /** Drops the pages that wait in the queue. Use it before a request for a new current page. */
    fun cancelPending() = worker.removeCallbacksAndMessages(null)

    fun stop() {
        cancelPending()
        worker.post {
            close()
            thread.quit()
        }
    }

    private fun document(): PdfDocument {
        // pdfium keeps each opened page in memory until the document closes, and this library
        // cannot close one page. A new document after some pages keeps the memory use low.
        if (openPages >= MAX_OPEN_PAGES) close()
        return document ?: core.newDocument(open()).also {
            document = it
            openPages = 0
        }
    }

    private fun close() {
        document?.let { core.closeDocument(it) }
        document = null
    }

    private companion object {
        const val MAX_OPEN_PAGES = 20
        const val SAMPLES = 8
        const val SMALL_WIDTH = 160
    }
}
