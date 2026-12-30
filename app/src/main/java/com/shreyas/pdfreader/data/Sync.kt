package com.shreyas.pdfreader.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import com.shreyas.pdfreader.data.db.DocumentEntity
import com.shreyas.pdfreader.sync.BookSync
import com.shreyas.pdfreader.sync.LocalBook
import com.shreyas.pdfreader.sync.Shelf
import com.shreyas.pdfreader.sync.SyncException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean

/** [site] is null when nobody is signed in. The app works the same without an account. */
data class SyncState(val site: String? = null, val running: Boolean = false, val message: String? = null)

/** The reader got to [page] of a document on another device. */
data class RemoteMove(val documentId: Long, val page: Int)

/**
 * Keeps books and reading positions the same on all devices of the reader, through their own website.
 * ponytail: runs while the app is open and a moment after. A large upload goes on at the next start.
 * Use WorkManager if books must move while the app is closed.
 */
class Sync(context: Context, private val scope: CoroutineScope, private val repository: LibraryRepository) {

    private val store = context.getSharedPreferences("sync", Context.MODE_PRIVATE)
    private val resolver = context.contentResolver
    private val downloads = File(context.cacheDir, "sync")
    private val lock = Mutex()
    private val waiting = AtomicBoolean()

    private val _state = MutableStateFlow(SyncState(site = store.getString(SITE, null)))
    val state: StateFlow<SyncState> = _state.asStateFlow()

    private val _moves = MutableSharedFlow<RemoteMove>(extraBufferCapacity = 16)
    val moves: SharedFlow<RemoteMove> = _moves

    /** False when [address] cannot be the address of a website. */
    fun signIn(address: String, password: String): Boolean {
        val site = BookSync.site(address) ?: return false
        store.edit().putString(SITE, site).putString(PASSWORD, password).apply()
        _state.value = SyncState(site)
        request()
        return true
    }

    /** The address of the website and its password. Null when nobody is signed in. */
    fun account(): Pair<String, String>? =
        store.getString(SITE, null)?.let { it to store.getString(PASSWORD, null).orEmpty() }

    fun signOut() {
        store.edit().remove(SITE).remove(PASSWORD).apply()
        _state.value = SyncState()
    }

    /** Call on each page turn. Only a page turn wins over the other devices, not the opening of a book. */
    fun turned(documentId: Long) = store.edit().putLong(TURNED + documentId, System.currentTimeMillis()).apply()

    /** Starts an exchange in the background. */
    fun request() {
        val site = store.getString(SITE, null) ?: return
        val password = store.getString(PASSWORD, null).orEmpty()
        if (!waiting.compareAndSet(false, true)) return
        scope.launch(Dispatchers.IO) {
            lock.withLock {
                waiting.set(false)
                if (store.getString(SITE, null) != site) return@withLock
                _state.value = SyncState(site, running = true)
                val message = try {
                    val result = BookSync({ method, path, body ->
                        BookSync.call(URL(site + path).openConnection() as HttpURLConnection, method, password, body)
                    }, Library()).run()
                    if (result.full) "In sync, but the website has no space for some books" else "Books are in sync"
                } catch (e: SyncException) {
                    if (e.status == 401) "The password is wrong" else "The website does not answer as expected (${e.status})"
                } catch (e: IOException) {
                    "The website cannot be reached"
                } catch (e: Exception) {
                    android.util.Log.w("FolioSync", e)
                    "Sync failed"
                }
                if (store.getString(SITE, null) == site) _state.value = SyncState(site, message = message)
            }
        }
    }

    /** Called on a background thread only, so waiting for the database is fine. */
    private inner class Library : Shelf {
        private val documents = HashMap<String, DocumentEntity>()
        private val coverVersions = HashMap<String, Long>()

        override fun books(): List<LocalBook> = runBlocking { repository.observeLibrary().first() }
            .filter { it.available }
            .mapNotNull { item ->
                val document = item.document
                val uri = Uri.parse(document.uri)
                // One book that cannot be read must not stop the others.
                val (id, size) = runCatching { identify(uri) }.getOrNull() ?: return@mapNotNull null
                val turned = TURNED + document.id
                if (!store.contains(turned)) store.edit().putLong(turned, document.lastOpenedAt ?: 0).apply()
                val at = store.getLong(turned, 0)
                documents[id] = document
                coverVersions[id] = item.coverVersion
                store.edit().putBoolean(KNOWN + id, true).apply()
                LocalBook(id, document.title, size, document.pageCount, document.currentPage, at, { stored ->
                    // The reader can choose a cover here, so this one replaces that of a device that cannot.
                    if (stored && store.getLong(COVER + id, 0) == item.coverVersion) null else jpeg(item.cover)
                }) { open(uri) }
            }

        private fun jpeg(cover: File): ByteArray? {
            val picture = BitmapFactory.decodeFile(cover.path) ?: return null
            return ByteArrayOutputStream().also { picture.compress(Bitmap.CompressFormat.JPEG, 80, it) }.toByteArray()
        }

        private fun open(uri: Uri) = resolver.openInputStream(uri) ?: throw IOException("Cannot read $uri")

        /** Hash and size. Kept, because a book does not change and reading all of them takes time. */
        private fun identify(uri: Uri): Pair<String, Long> {
            store.getString(HASH + uri, null)?.let { return it.substringBefore(' ') to it.substringAfter(' ').toLong() }
            var size = 0L
            val counted = object : java.io.FilterInputStream(open(uri)) {
                override fun read(b: ByteArray, off: Int, len: Int) = super.read(b, off, len).also { if (it > 0) size += it }
            }
            val id = counted.use { BookSync.sha256(it) }
            store.edit().putString(HASH + uri, "$id $size").apply()
            return id to size
        }

        override fun coverSent(id: String) =
            store.edit().putLong(COVER + id, coverVersions[id] ?: 0).apply()

        override fun knows(id: String) = store.getBoolean(KNOWN + id, false)

        override fun move(id: String, page: Int, at: Long) {
            val document = documents[id] ?: return
            store.edit().putLong(TURNED + document.id, at).apply()
            runBlocking { repository.saveProgress(document.id, page) }
            _moves.tryEmit(RemoteMove(document.id, page))
        }

        override fun temporary(): File {
            downloads.deleteRecursively()
            downloads.mkdirs()
            return File(downloads, "download")
        }

        override fun add(id: String, name: String, file: File, page: Int, at: Long) {
            // The import takes the title from the file name.
            val named = File(downloads, PdfDownloader.safeFileName("$name.pdf"))
            if (!file.renameTo(named)) throw IOException("Cannot store $name")
            try {
                runBlocking {
                    val documentId = repository.import(Uri.fromFile(named))
                    store.edit().putLong(TURNED + documentId, at).putBoolean(KNOWN + id, true).apply()
                    repository.saveProgress(documentId, page)
                }
            } finally {
                named.delete()
            }
        }
    }

    private companion object {
        const val SITE = "site"
        const val PASSWORD = "password"
        const val TURNED = "turned:"
        const val HASH = "hash:"
        const val KNOWN = "known:"
        const val COVER = "cover:"
    }
}
