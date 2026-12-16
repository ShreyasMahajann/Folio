package com.shreyas.pdfreader.lite

import android.app.Activity
import android.app.AlertDialog
import android.app.DownloadManager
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

/**
 * Shows the board page that the laptop serves (see tools/board/server.py): clock, notes,
 * laptop stats, shortcut buttons and a list of PDFs. Plain HTTP on the local network.
 */
class BoardActivity : Activity() {

    private lateinit var web: WebView
    private val settings by lazy { getSharedPreferences(Prefs.SETTINGS, MODE_PRIVATE) }
    private val handler = Handler()
    private var failed = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        web = WebView(this)
        web.systemUiVisibility = View.SYSTEM_UI_FLAG_LOW_PROFILE
        @Suppress("SetJavaScriptEnabled")
        web.settings.javaScriptEnabled = true
        // No zoom: the page is made for the screen, and without double-tap zoom taps are not held back.
        web.settings.setSupportZoom(false)
        @Suppress("DEPRECATION")
        web.settings.setRenderPriority(android.webkit.WebSettings.RenderPriority.HIGH)
        web.webViewClient = object : WebViewClient() {
            @Deprecated("Deprecated in Java")
            override fun onReceivedError(view: WebView, code: Int, description: String, url: String) {
                failed = true
                view.loadData(getString(R.string.board_waiting, address()), "text/html", "utf-8")
                handler.postDelayed({ load() }, RETRY_MS)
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
        if (address().isEmpty()) askAddress() else load()
    }

    private fun address() = settings.getString(Prefs.BOARD, "") ?: ""

    private fun load() {
        failed = false
        web.loadUrl("http://" + address() + ":8765/")
    }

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
        if (failed) load()
    }

    // While a book is open the board page gets no CPU: no timers, no long poll.
    override fun onPause() {
        web.onPause()
        web.pauseTimers()
        super.onPause()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    private companion object {
        const val RETRY_MS = 10_000L
    }
}
