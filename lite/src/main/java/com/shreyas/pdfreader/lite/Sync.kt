package com.shreyas.pdfreader.lite

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import com.shreyas.pdfreader.sync.BookSync
import com.shreyas.pdfreader.sync.LocalBook
import com.shreyas.pdfreader.sync.Shelf
import com.shreyas.pdfreader.sync.SyncException
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** Keeps the books and pages of this tablet the same as on the other devices, through the website. */
object Sync {
    private const val HASH = "hash:"
    private const val KNOWN = "known:"
    private const val TRIES = 4
    private const val TRY_AGAIN_MS = 15_000L

    /** What an open screen wants to know. Called on the main thread. */
    interface Listener {
        /** The reader got to [page] of the book with this key on another device. */
        fun onMoved(key: String, page: Int) = Unit
        fun onSynced(message: String, newBooks: Boolean) = Unit
    }

    var listener: Listener? = null

    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val waiting = AtomicBoolean()

    /** Starts an exchange in the background. Does nothing without an account. */
    fun request(context: Context, tries: Int = TRIES) {
        val app = context.applicationContext
        val account = Account.of(app) ?: return
        if (!waiting.compareAndSet(false, true)) return
        worker.execute {
            waiting.set(false)
            var received = 0
            val message = try {
                val tls = Tls.get(app)
                val result = BookSync({ method, path, body ->
                    BookSync.call(tls.connect(account.site + path), method, account.password, body)
                }, Library(app)).run()
                received = result.received
                app.getString(if (result.full) R.string.sync_full else R.string.sync_done)
            } catch (e: SyncException) {
                app.getString(if (e.status == 401) R.string.sync_password else R.string.sync_failed)
            } catch (e: IOException) {
                // After the screen comes on, the Wi-Fi of the tablet needs some time.
                if (tries > 1) main.postDelayed({ request(app, tries - 1) }, TRY_AGAIN_MS)
                app.getString(R.string.sync_failed)
            } catch (e: Exception) {
                android.util.Log.w("Sync", e)
                app.getString(R.string.sync_failed)
            }
            main.post { listener?.onSynced(message, received > 0) }
        }
    }

    private class Library(private val context: Context) : Shelf {
        private val progress = context.getSharedPreferences(Prefs.PROGRESS, Context.MODE_PRIVATE)
        private val hashes = context.getSharedPreferences("sync", Context.MODE_PRIVATE)
        private val keys = HashMap<String, String>()

        override fun books() = Books.find().filter { it.length() > 0 }.map { file ->
            val key = Uri.fromFile(file).toString()
            val id = hash(file)
            keys[id] = key
            hashes.edit().putBoolean(KNOWN + id, true).apply()
            LocalBook(
                id, file.name.dropLast(4), file.length(),
                pages = progress.getInt(Prefs.COUNT + key, 0),
                page = progress.getInt(Prefs.PAGE + key, 0),
                at = progress.getLong(Prefs.MOVED + key, progress.getLong(Prefs.TIME + key, 0)),
                cover = { stored ->
                    if (stored) null else runCatching { Covers(context).file(file)?.readBytes() }.getOrNull()
                },
            ) { file.inputStream() }
        }

        /** Reading a whole book takes some seconds here, so its hash is kept. */
        private fun hash(file: File): String {
            val name = HASH + file.path + ":" + file.length() + ":" + file.lastModified()
            return hashes.getString(name, null) ?: file.inputStream().use { BookSync.sha256(it) }
                .also { hashes.edit().putString(name, it).apply() }
        }

        override fun knows(id: String) = hashes.getBoolean(KNOWN + id, false)

        override fun move(id: String, page: Int, at: Long) {
            val key = keys[id] ?: return
            progress.edit().putInt(Prefs.PAGE + key, page).putLong(Prefs.MOVED + key, at).apply()
            main.post { listener?.onMoved(key, page) }
        }

        override fun temporary(): File {
            Books.folder.mkdirs()
            return File(Books.folder, ".download")  // the search for books skips names with a dot
        }

        override fun add(id: String, name: String, file: File, page: Int, at: Long) {
            val safe = name.replace(Regex("""[\\/:*?"<>|\u0000-\u001f]"""), "_").trim().trim('.').take(100).ifEmpty { "Book" }
            var target = File(Books.folder, "$safe.pdf")
            var number = 2
            while (target.exists()) target = File(Books.folder, "$safe (${number++}).pdf")
            if (!file.renameTo(target)) throw IOException("Cannot store $target")
            val key = Uri.fromFile(target).toString()
            progress.edit().putInt(Prefs.PAGE + key, page).putLong(Prefs.MOVED + key, at).putLong(Prefs.TIME + key, at).apply()
            hashes.edit().putBoolean(KNOWN + id, true).apply()
        }
    }
}

/** The website of the reader and its password. */
class Account(val site: String, val password: String) {
    companion object {
        fun of(context: Context): Account? {
            val settings = context.getSharedPreferences(Prefs.SETTINGS, Context.MODE_PRIVATE)
            val site = settings.getString(Prefs.SITE, null) ?: return null
            return Account(site, settings.getString(Prefs.PASSWORD, "") ?: "")
        }
    }
}
