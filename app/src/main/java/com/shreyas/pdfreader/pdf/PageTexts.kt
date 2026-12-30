package com.shreyas.pdfreader.pdf

import com.shreyas.pdfreader.data.LibraryRepository
import kotlinx.coroutines.CancellationException

/** The recognized text of pages. Each page is recognized once, then the text comes from storage. */
class PageTexts(private val repository: LibraryRepository) {

    private var ocr: PageOcr? = null

    /**
     * The text of [page] as the reader shows it, with its crop. Empty when the page has no text.
     * Null when the page cannot be read. [crop] is asked again at the end: a text of an old crop is not stored.
     */
    suspend fun read(source: PageSource?, documentId: Long, page: Int, script: OcrScript, crop: () -> PageCrop?): String? {
        repository.pageText(documentId, page, script.name)?.let { return it }
        val used = crop()
        val bitmap = source?.bitmap(page, OCR_WIDTH_PX, OCR_MAX_PIXELS, used, cached = false) ?: return null
        val text = try {
            recognizer(script).recognize(bitmap)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return null
        }
        if (used == crop()) repository.savePageText(documentId, page, script.name, text)
        return text
    }

    private fun recognizer(script: OcrScript): PageOcr {
        ocr?.let { if (it.script == script) return it else it.close() }
        return PageOcr(script).also { ocr = it }
    }

    fun close() {
        ocr?.close()
        ocr = null
    }

    private companion object {
        // Wide enough for small print. A page of a book at this width has letters of about 25 pixels.
        const val OCR_WIDTH_PX = 1600
        const val OCR_MAX_PIXELS = 4_000_000
    }
}
