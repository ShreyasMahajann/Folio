package com.shreyas.pdfreader.lite

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.util.LruCache
import com.shockwave.pdfium.PdfiumCore
import java.io.File
import java.util.concurrent.Executors

/** First pages of the books as small pictures. Drawn once, then kept as files. */
class Covers(context: Context) {

    private val core = PdfiumCore(context)
    private val folder = File(context.cacheDir, "covers").apply { mkdirs() }
    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val memory = LruCache<String, Bitmap>(30)

    fun ready(book: File): Bitmap? = memory.get(name(book))

    fun load(book: File, done: () -> Unit) {
        val name = name(book)
        worker.execute {
            val picture = try {
                file(book)?.let { BitmapFactory.decodeFile(it.path) }
            } catch (e: Exception) {
                null
            } catch (e: OutOfMemoryError) {
                null
            }
            if (picture != null) main.post {
                memory.put(name, picture)
                done()
            }
        }
    }

    /** The cover as a JPEG file. Null when the book cannot be drawn. */
    fun file(book: File): File? = synchronized(DRAWING) {
        val stored = File(folder, name(book))
        if (stored.length() == 0L) {
            val picture = draw(book) ?: return null
            stored.outputStream().use { picture.compress(Bitmap.CompressFormat.JPEG, 85, it) }
        }
        stored
    }

    fun stop() = worker.shutdownNow()

    private fun name(book: File) = "${book.path.hashCode()}-${book.length()}.jpg"

    private fun draw(book: File): Bitmap? {
        val pdf = core.newDocument(ParcelFileDescriptor.open(book, ParcelFileDescriptor.MODE_READ_ONLY))
        try {
            core.openPage(pdf, 0)
            val wide = core.getPageWidthPoint(pdf, 0)
            if (wide <= 0) return null
            val height = (WIDTH * core.getPageHeightPoint(pdf, 0) / wide).coerceIn(1, WIDTH * 3)
            val bitmap = Bitmap.createBitmap(WIDTH, height, Bitmap.Config.RGB_565)
            core.renderPageBitmap(pdf, bitmap, 0, 0, 0, WIDTH, height)
            return bitmap
        } finally {
            core.closeDocument(pdf)
        }
    }

    private companion object {
        const val WIDTH = 160
        val DRAWING = Any()  // the library and the sync can want the same cover
    }
}
