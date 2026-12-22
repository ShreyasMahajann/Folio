package com.shreyas.pdfreader.lite

import android.app.Activity
import android.app.AlertDialog
import android.app.DownloadManager
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.WindowManager
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.Toast
import org.json.JSONObject
import java.io.File

/**
 * Shows the board page that the laptop serves (see tools/board/server.py): clock, notes,
 * Spotify, shortcut buttons and a list of PDFs. With an account the page comes through the website and works
 * from any Wi-Fi. Without one it comes straight from the laptop, by its IP address on the same network.
 */
class BoardActivity : Activity(), Sync.Listener {

    private lateinit var web: WebView
    private val settings by lazy { getSharedPreferences(Prefs.SETTINGS, MODE_PRIVATE) }
    private val progress by lazy { getSharedPreferences(Prefs.PROGRESS, MODE_PRIVATE) }
    private val handler = Handler()
    private var failed = false
    private var relay: Relay? = null
    private val reload = Runnable { load() }

    // The board stays open for hours, so new books come in while it shows.
    private val syncNow = object : Runnable {
        override fun run() {
            Sync.request(this@BoardActivity)
            handler.postDelayed(this, SYNC_MS)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        web = WebView(this)
        web.setBackgroundColor(android.graphics.Color.BLACK)  // no white flash before the page
        web.systemUiVisibility = View.SYSTEM_UI_FLAG_LOW_PROFILE
        @Suppress("SetJavaScriptEnabled")
        web.settings.javaScriptEnabled = true
        // No zoom: the page is made for the screen, and without double-tap zoom taps are not held back.
        web.settings.setSupportZoom(false)
        @Suppress("DEPRECATION")
        web.settings.setRenderPriority(android.webkit.WebSettings.RenderPriority.HIGH)
        web.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView, url: String) {
                handler.removeCallbacks(reload)
                if (failed) handler.postDelayed(reload, RETRY_MS) else showReading()
            }

            @Deprecated("Deprecated in Java")
            override fun shouldOverrideUrlLoading(view: WebView, url: String): Boolean {
                if (url != "folio:continue") return false
                lastBook()?.let { startActivity(Intent(this@BoardActivity, ReaderActivity::class.java).setData(it)) }
                return true
            }

            @Deprecated("Deprecated in Java")
            override fun onReceivedError(view: WebView, code: Int, description: String, url: String) {
                failed = true
                view.loadData(getString(R.string.board_waiting, Account.of(this@BoardActivity)?.site ?: address()), "text/html", "utf-8")
            }
        }
        // A tapped PDF goes to the Download folder, where "Scan again" in the library finds it.
        web.setDownloadListener { url, _, _, _, _ ->
            val name = Uri.parse(url).lastPathSegment ?: "book.pdf"
            val request = DownloadManager.Request(Uri.parse(url))
                .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, name)
            (getSystemService(DOWNLOAD_SERVICE) as DownloadManager).enqueue(request)
            Toast.makeText(this, getString(R.string.board_downloading, name), Toast.LENGTH_SHORT).show()
        }
        setContentView(web)
        if (Account.of(this) == null && address().isEmpty()) askAddress() else load()
    }

    private fun address() = settings.getString(Prefs.BOARD, "") ?: ""

    private fun load() {
        failed = false
        // A connection that stalls gives no error, and the page would never come.
        handler.removeCallbacks(reload)
        handler.postDelayed(reload, STALLED_MS)
        relay?.stop()
        relay = Account.of(this)?.let { Relay(Tls.get(this), it.site + "/api/board", it.password) }
        web.loadUrl(relay?.address ?: "http://${address()}:8765/")
    }

    /** The book that was read last, when its file is still there. */
    private fun lastBook(): Uri? = progress.all
        .filterKeys { it.startsWith(Prefs.TIME) }
        .maxByOrNull { it.value as? Long ?: 0 }
        ?.let { Uri.parse(it.key.removePrefix(Prefs.TIME)) }
        ?.takeIf { it.scheme == "file" && File(it.path!!).exists() }

    /** Tells the page which book to offer. The page has no access to the tablet: it only gets this text. */
    private fun showReading() {
        val book = lastBook() ?: return
        val page = progress.getInt(Prefs.PAGE + book, 0) + 1
        val place = getString(R.string.page_of, page, progress.getInt(Prefs.COUNT + book, 0))
        val title = book.lastPathSegment.orEmpty().removeSuffix(".pdf")
        // WebViews differ in whether they decode a % here, so none goes in.
        val words = listOf(title, place).joinToString(",") { JSONObject.quote(it).replace("%", "\\u0025") }
        web.loadUrl("javascript:if(window.reading)reading($words)")
    }

    override fun onSynced(message: String, newBooks: Boolean) = showReading()

    private fun askAddress() {
        val field = EditText(this).apply { setText(address().ifEmpty { "192.168.137.1" }) }
        AlertDialog.Builder(this)
            .setTitle(R.string.board_address)
            .setView(field)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                settings.edit().putString(Prefs.BOARD, field.text.toString().trim()).apply()
                load()
            }
            .show()
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menu.add(R.string.board_address)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        askAddress()
        return true
    }

    override fun onResume() {
        super.onResume()
        web.onResume()
        web.resumeTimers()
        if (failed) load() else showReading()
        Sync.listener = this
        syncNow.run()
    }

    // While a book is open the board page gets no CPU: no timers, no long poll.
    override fun onPause() {
        handler.removeCallbacks(syncNow)
        if (Sync.listener === this) Sync.listener = null
        web.onPause()
        web.pauseTimers()
        super.onPause()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        relay?.stop()
        super.onDestroy()
    }

    private companion object {
        const val RETRY_MS = 10_000L
        const val STALLED_MS = 25_000L
        const val SYNC_MS = 10 * 60_000L
    }
}
