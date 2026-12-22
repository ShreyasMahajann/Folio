package com.shreyas.pdfreader.lite

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.view.Menu
import android.view.MenuItem
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.GridView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import com.shreyas.pdfreader.sync.BookSync
import java.io.File

/** Shows the PDF files on the storage with their covers. The last opened book is first. */
class LibraryActivity : Activity(), Sync.Listener {

    private val progress by lazy { getSharedPreferences(Prefs.PROGRESS, MODE_PRIVATE) }
    private val covers by lazy { Covers(this) }
    private var files: List<File> = emptyList()
    private var scanning = false
    private var lastMessage = ""
    private val settings by lazy { getSharedPreferences(Prefs.SETTINGS, MODE_PRIVATE) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.library)
        grid().emptyView = emptyText()
        pullToSync()
        grid().setOnItemClickListener { list, _, position, _ ->
            val file = list.getItemAtPosition(position) as File
            startActivity(Intent(this, ReaderActivity::class.java).setData(Uri.fromFile(file)))
        }
    }

    override fun onResume() {
        super.onResume()
        showFiles()
        // Finds books that came in since the last look, such as a download from the board.
        scan()
        Sync.listener = this
        Sync.request(this)
    }

    override fun onPause() {
        if (Sync.listener === this) Sync.listener = null
        super.onPause()
    }

    override fun onMoved(key: String, page: Int) = showFiles()

    override fun onSynced(message: String, newBooks: Boolean) {
        if (newBooks) scan()
        if (message != lastMessage) Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
        lastMessage = message
    }

    private fun refresh() {
        lastMessage = ""  // someone asked, so the answer shows even when it is the same
        scan()
        if (Account.of(this) == null) askAccount() else Sync.request(this)
    }

    /** Pull the books down to sync. Android 4.0 has no such view of its own. */
    @SuppressLint("ClickableViewAccessibility")  // "Scan again" does the same without the gesture
    private fun pullToSync() {
        val hint = findViewById<TextView>(R.id.pull)
        val far = resources.displayMetrics.density * 70
        var from = -1f
        grid().setOnTouchListener { view, event ->
            val top = grid().childCount == 0 ||
                (grid().firstVisiblePosition == 0 && grid().getChildAt(0).top >= grid().paddingTop)
            val pulled = if (from < 0) 0f else (event.y + view.translationY - from) / 2
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> from = if (top) event.y else -1f
                MotionEvent.ACTION_MOVE -> if (!top) {
                    from = -1f
                    view.translationY = 0f
                    hint.visibility = View.GONE
                } else if (pulled > 0) {
                    view.translationY = pulled.coerceAtMost(far)
                    hint.visibility = View.VISIBLE
                    hint.setText(if (pulled >= far) R.string.pull_release else R.string.pull_more)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (event.actionMasked == MotionEvent.ACTION_UP && pulled >= far) refresh()
                    from = -1f
                    view.animate().translationY(0f)
                    hint.visibility = View.GONE
                }
            }
            false
        }
    }

    /** The account is optional: without it the app works as before. */
    private fun askAccount() {
        val account = Account.of(this)
        val site = EditText(this).apply {
            hint = getString(R.string.sync_site)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setText(account?.site.orEmpty())
        }
        val password = EditText(this).apply {
            hint = getString(R.string.sync_password_hint)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setText(account?.password.orEmpty())
        }
        val form = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(site)
            addView(password)
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.sync)
            .setMessage(R.string.sync_about)
            .setView(form)
            .setPositiveButton(R.string.sync_sign_in) { _, _ ->
                val address = BookSync.site(site.text.toString())
                if (address == null) {
                    Toast.makeText(this, R.string.sync_bad_site, Toast.LENGTH_LONG).show()
                } else {
                    settings.edit().putString(Prefs.SITE, address).putString(Prefs.PASSWORD, password.text.toString()).apply()
                    lastMessage = ""
                    Sync.request(this)
                }
            }
            .apply {
                if (account != null) setNeutralButton(R.string.sync_sign_out) { _, _ ->
                    settings.edit().remove(Prefs.SITE).remove(Prefs.PASSWORD).apply()
                }
            }
            .show()
    }

    private fun scan() {
        if (scanning) return
        scanning = true
        emptyText().setText(R.string.scanning)
        Thread {
            val found = Books.find()
            runOnUiThread {
                scanning = false
                val changed = found != files
                files = found
                emptyText().setText(R.string.no_files)
                if (changed) showFiles()
            }
        }.start()
    }

    private fun key(file: File) = Uri.fromFile(file).toString()

    private fun emptyText() = findViewById<TextView>(R.id.empty)

    private fun grid() = findViewById<GridView>(R.id.books)

    private fun showFiles() {
        val sorted = files.sortedWith(
            compareByDescending<File> { progress.getLong(Prefs.TIME + key(it), 0) }.thenBy { it.name.lowercase() }
        )
        grid().adapter = object : ArrayAdapter<File>(this, R.layout.book, R.id.name, sorted) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val card = super.getView(position, convertView, parent)
                val file = sorted[position]
                val count = progress.getInt(Prefs.COUNT + key(file), 0)
                val page = progress.getInt(Prefs.PAGE + key(file), 0) + 1
                card.findViewById<TextView>(R.id.name).text = file.name.dropLast(4)
                card.findViewById<TextView>(R.id.place).text = if (count > 0) {
                    getString(R.string.page_of, page, count)
                } else {
                    getString(R.string.size_mb, file.length() / 1_048_576.0)
                }
                card.findViewById<ProgressBar>(R.id.read).progress = if (count > 0) page * 100 / count else 0
                val cover = covers.ready(file)
                card.findViewById<ImageView>(R.id.cover).setImageBitmap(cover)
                if (cover == null && asked.add(file)) covers.load(file) { notifyDataSetChanged() }
                return card
            }

            // A book without a cover is asked for once, not at every draw.
            private val asked = HashSet<File>()
        }
    }

    override fun onDestroy() {
        covers.stop()
        super.onDestroy()
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menu.add(0, R.string.sync, 0, R.string.sync).setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
        menu.add(0, R.string.rescan, 1, R.string.rescan).setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == R.string.sync) {
            askAccount()
        } else {
            refresh()
        }
        return true
    }
}
