package com.shreyas.pdfreader.sync

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.security.MessageDigest

/*
 * Keeps the books and the reading position the same on all devices of one person.
 * Both apps compile this file. It uses only what Android 4.0 has.
 */

/** [at] is the time of the last page turn on this device, 0 for a book that was never read. */
class LocalBook(
    val id: String,
    val name: String,
    val size: Long,
    val pages: Int,
    val page: Int,
    val at: Long,
    /** A small JPEG for the website. Gets whether the website has one, gives null when that one can stay. */
    val cover: (stored: Boolean) -> ByteArray? = { null },
    val open: () -> InputStream,
)

/** The library of one device. */
interface Shelf {
    fun books(): List<LocalBook>

    /** True for a book that is or was on this device. A book that the reader removed does not come back. */
    fun knows(id: String): Boolean

    /** The reader got to [page] on another device. */
    fun move(id: String, page: Int, at: Long)

    /** An empty place for a download. */
    fun temporary(): File

    /** The website has the cover of this device now. */
    fun coverSent(id: String) = Unit

    /** Takes over [file], a complete book. */
    fun add(id: String, name: String, file: File, page: Int, at: Long)
}

/** One request to the website. Path starts with "/". Throws [SyncException] for an answer that is not 200. */
fun interface Web {
    fun call(method: String, path: String, body: ByteArray?): ByteArray
}

class SyncException(val status: Int) : IOException("The website answered with status $status")

class SyncResult(val sent: Int, val received: Int, val full: Boolean)

class BookSync(private val web: Web, private val shelf: Shelf, private val clock: () -> Long = System::currentTimeMillis) {

    /** One exchange. Safe to stop at any time: the next one goes on with the parts that are missing. */
    fun run(): SyncResult {
        // Two copies of one file are one book. The copy that was read last speaks for it.
        val local = shelf.books().sortedBy { it.at }.associateBy { it.id }
        val question = JSONObject().put("now", clock()).put(
            "books",
            JSONArray(local.values.map {
                JSONObject().put("id", it.id).put("name", it.name).put("size", it.size)
                    .put("pages", it.pages).put("page", it.page).put("at", it.at)
            }),
        )
        val answer = JSONObject(String(web.call("POST", "/api/sync", question.toString().toByteArray()), Charsets.UTF_8))
        val partBytes = answer.getInt("partBytes")
        val list = answer.getJSONArray("books")
        val remote = (0 until list.length()).map { list.getJSONObject(it) }

        // Positions first: they are small, and someone may be waiting to read.
        for (book in remote) {
            val mine = local[book.getString("id")] ?: continue
            if (book.getLong("at") > mine.at && book.getInt("page") != mine.page) {
                shelf.move(mine.id, book.getInt("page"), book.getLong("at"))
            }
        }

        var sent = 0
        var received = 0
        for (book in remote) {
            val id = book.getString("id")
            val size = book.getLong("size")
            val parts = ((size + partBytes - 1) / partBytes).toInt()
            val stored = book.getJSONArray("have").let { have -> (0 until have.length()).map { have.getInt(it) }.toSet() }
            val mine = local[id]
            if (mine != null) {
                if (stored.size < parts) {
                    send(mine, parts, partBytes, stored)
                    sent++
                }
                sendCover(mine, book.optBoolean("cover"))
            } else if (stored.size == parts && !shelf.knows(id)) {
                val file = receive(id, parts) ?: continue
                shelf.add(id, book.getString("name"), file, book.getInt("page"), book.getLong("at"))
                received++
            }
        }
        return SyncResult(sent, received, answer.optBoolean("full"))
    }

    /** A cover is decoration: when it cannot go out, the books still do. */
    private fun sendCover(book: LocalBook, stored: Boolean) {
        val cover = book.cover(stored) ?: return
        try {
            web.call("PUT", "/api/sync/${book.id}/cover", cover)
            shelf.coverSent(book.id)
        } catch (_: IOException) {
            // The next exchange tries again.
        }
    }

    private fun send(book: LocalBook, parts: Int, partBytes: Int, stored: Set<Int>) {
        book.open().use { input ->
            for (number in 0 until parts) {
                val bytes = ByteArray(minOf(partBytes.toLong(), book.size - number.toLong() * partBytes).toInt())
                var filled = 0
                while (filled < bytes.size) {
                    val read = input.read(bytes, filled, bytes.size - filled)
                    if (read < 0) throw IOException("${book.name} is shorter than before")
                    filled += read
                }
                if (number !in stored) web.call("PUT", "/api/sync/${book.id}/$number", bytes)
            }
        }
    }

    /** Null when the file does not arrive as it left the other device. */
    private fun receive(id: String, parts: Int): File? {
        val file = shelf.temporary()
        try {
            file.outputStream().use { output ->
                for (number in 0 until parts) output.write(web.call("GET", "/api/sync/$id/$number", null))
            }
            if (file.inputStream().use(::sha256) == id) return file
        } catch (e: IOException) {
            file.delete()
            throw e
        }
        file.delete()
        return null
    }

    companion object {
        fun sha256(input: InputStream): String {
            val digest = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }

        /** The address as typed, as "https://host". Null when it cannot be one. The password never goes out without TLS. */
        fun site(typed: String): String? {
            val text = typed.trim().trimEnd('/')
            val address = if ("://" in text) text else "https://$text"
            return address.takeIf { Regex("""https://[A-Za-z0-9.-]+\.[A-Za-z]{2,}(:\d+)?""").matches(it) }
        }

        /** Sends one request over an open connection that knows its address. */
        fun call(connection: HttpURLConnection, method: String, password: String, body: ByteArray?): ByteArray {
            try {
                connection.requestMethod = method
                connection.connectTimeout = 15_000
                connection.readTimeout = 60_000
                connection.instanceFollowRedirects = false  // the password goes to one address only
                connection.setRequestProperty("Authorization", "Bearer $password")
                if (body != null) {
                    connection.doOutput = true
                    connection.setRequestProperty("Content-Type", if (method == "POST") "application/json" else "application/octet-stream")
                    connection.setFixedLengthStreamingMode(body.size)
                    connection.outputStream.use { it.write(body) }
                }
                val status = connection.responseCode
                if (status != 200) throw SyncException(status)
                return connection.inputStream.use { input ->
                    ByteArrayOutputStream().also { input.copyTo(it) }.toByteArray()
                }
            } finally {
                connection.disconnect()
            }
        }
    }
}
