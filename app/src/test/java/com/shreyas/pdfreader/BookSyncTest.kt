package com.shreyas.pdfreader

import com.shreyas.pdfreader.sync.BookSync
import com.shreyas.pdfreader.sync.LocalBook
import com.shreyas.pdfreader.sync.Shelf
import com.shreyas.pdfreader.sync.Web
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File

class BookSyncTest {

    /** Does what the website does, with parts of 4 bytes. */
    private class Site : Web {
        val books = linkedMapOf<String, JSONObject>()
        val parts = hashMapOf<String, ByteArray>()
        var failAfterParts = Int.MAX_VALUE
        var covers = 0

        override fun call(method: String, path: String, body: ByteArray?): ByteArray {
            val key = path.removePrefix("/api/sync").removePrefix("/")
            if (method == "GET") return parts.getValue(key)
            if (method == "PUT") {
                if (failAfterParts-- <= 0) throw java.io.IOException("connection lost")
                parts[key] = body!!
                if (key.endsWith("/cover")) {
                    books.getValue(key.substringBefore('/')).put("cover", true)
                    covers++
                    return ByteArray(0)
                }
                books.getValue(key.substringBefore('/')).getJSONArray("have").put(key.substringAfter('/').toInt())
                return ByteArray(0)
            }
            val sent = JSONObject(String(body!!)).getJSONArray("books")
            for (i in 0 until sent.length()) {
                val book = sent.getJSONObject(i)
                val old = books.getOrPut(book.getString("id")) { JSONObject(book.toString()).put("have", JSONArray()) }
                if (book.getLong("at") > old.getLong("at")) old.put("at", book.getLong("at")).put("page", book.getInt("page"))
            }
            return JSONObject().put("partBytes", 4).put("books", JSONArray(books.values)).toString().toByteArray()
        }
    }

    private class Device : Shelf {
        class Entry(val bytes: ByteArray, var page: Int, var at: Long)

        val entries = hashMapOf<String, Entry>()
        val known = hashSetOf<String>()

        fun put(text: String, page: Int = 0, at: Long = 0): String {
            val id = BookSync.sha256(text.byteInputStream())
            entries[id] = Entry(text.toByteArray(), page, at)
            known += id
            return id
        }

        override fun books() = entries.map { (id, e) ->
            LocalBook(id, "book", e.bytes.size.toLong(), 100, e.page, e.at, { stored -> if (stored) null else byteArrayOf(1) }) { e.bytes.inputStream() }
        }
        override fun knows(id: String) = id in known
        override fun move(id: String, page: Int, at: Long) = entries.getValue(id).let { it.page = page; it.at = at }
        override fun temporary(): File = File.createTempFile("book", null)
        override fun add(id: String, name: String, file: File, page: Int, at: Long) {
            entries[id] = Entry(file.readBytes(), page, at)
            known += id
            file.delete()
        }
    }

    private val site = Site()
    private val phone = Device()
    private val tablet = Device()

    @Test
    fun aBookAndItsPageGoToTheOtherDeviceAndBack() {
        val id = phone.put("ten bytes!", page = 7, at = 10)
        BookSync(site, phone).run()
        BookSync(site, tablet).run()
        assertArrayEquals("ten bytes!".toByteArray(), tablet.entries.getValue(id).bytes)
        assertEquals(7, tablet.entries.getValue(id).page)

        tablet.move(id, 20, 30)
        BookSync(site, tablet).run()
        BookSync(site, phone).run()
        assertEquals(20, phone.entries.getValue(id).page)
    }

    @Test
    fun anOlderPageNeverWins() {
        val id = phone.put("book", page = 50, at = 100)
        tablet.put("book", page = 3, at = 5)
        BookSync(site, phone).run()
        BookSync(site, tablet).run()
        assertEquals(50, tablet.entries.getValue(id).page)
        BookSync(site, phone).run()
        assertEquals(50, phone.entries.getValue(id).page)
    }

    @Test
    fun aLostConnectionGoesOnWithTheMissingParts() {
        val id = phone.put("ten bytes!")
        site.failAfterParts = 1
        runCatching { BookSync(site, phone).run() }
        BookSync(site, tablet).run()
        assertNull("half a book must not arrive", tablet.entries[id])
        site.failAfterParts = 2  // enough for the two parts that are missing, not for all three
        BookSync(site, phone).run()
        BookSync(site, tablet).run()
        assertEquals("ten bytes!", String(tablet.entries.getValue(id).bytes))
    }

    @Test
    fun aRemovedOrDamagedBookDoesNotArrive() {
        val id = phone.put("ten bytes!")
        BookSync(site, phone).run()
        tablet.known += id
        BookSync(site, tablet).run()
        assertNull(tablet.entries[id])

        tablet.known.clear()
        site.parts["$id/0"] = "evil".toByteArray()
        BookSync(site, tablet).run()
        assertNull(tablet.entries[id])
    }

    @Test
    fun aCoverGoesOutOnce() {
        phone.put("book")
        repeat(2) { BookSync(site, phone).run() }
        BookSync(site, tablet).run()
        BookSync(site, tablet).run()
        assertEquals(1, site.covers)
    }

    @Test
    fun site_isAlwaysHttps() {
        assertEquals("https://example.com", BookSync.site(" example.com/ "))
        assertEquals("https://example.com", BookSync.site("https://example.com"))
        assertNull(BookSync.site("http://example.com"))
        assertNull(BookSync.site("https://example.com@evil.com/x"))
        assertNull(BookSync.site(""))
    }
}
