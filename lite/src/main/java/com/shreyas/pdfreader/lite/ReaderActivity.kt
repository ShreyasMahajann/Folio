package com.shreyas.pdfreader.lite

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.text.InputType
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import java.io.File

class ReaderActivity : Activity(), PageView.Listener, Sync.Listener {

    private lateinit var renderer: PageRenderer
    private lateinit var pageView: PageView
    private lateinit var footer: TextView
    private lateinit var label: TextView
    private lateinit var seek: SeekBar
    private lateinit var key: String

    private val progress by lazy { getSharedPreferences(Prefs.PROGRESS, MODE_PRIVATE) }
    private val settings by lazy { getSharedPreferences(Prefs.SETTINGS, MODE_PRIVATE) }
    private val handler = Handler()

    private var page = -1
    private var pageCount = 0
    private var chapters: List<Chapter> = emptyList()
    private var margins: Box? = null
    private var trim = true
    private var zoom = ZOOM_STEPS[0]
    private var marks = sortedSetOf<Int>()

    // Where the reader was before a jump, for the way back.
    private var returnTo = -1

    // Time on the current page, for the time that is left.
    private var pageSince = 0L

    // The current page and its neighbours, so a page turn in both directions has no wait.
    private val drawn = HashMap<Int, Bitmap>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uri = intent.data ?: return finish()
        key = uri.toString()

        setContentView(R.layout.reader)
        pageView = findViewById(R.id.page)
        footer = findViewById(R.id.footer)
        label = findViewById(R.id.label)
        seek = findViewById(R.id.seek)
        findViewById<TextView>(R.id.title).text = uri.lastPathSegment.orEmpty().removeSuffix(".pdf")

        zoom = settings.getFloat(Prefs.ZOOM, zoom)
        trim = settings.getBoolean(Prefs.TRIM, true)
        val oldTheme = if (settings.getBoolean(Prefs.NIGHT, false)) Theme.NIGHT else Theme.DAY
        setTheme(Theme.values().getOrElse(settings.getInt(Prefs.THEME, oldTheme.ordinal)) { oldTheme })
        progress.getString(Prefs.MARKS + key, "")!!.split(',').mapNotNullTo(marks) { it.toIntOrNull() }
        pageView.listener = this
        // Android 4 tablets cannot hide the system bar. This makes its buttons dim dots.
        pageView.systemUiVisibility = View.SYSTEM_UI_FLAG_LOW_PROFILE

        onClick(R.id.zoom_out) { changeZoom(-1) }
        onClick(R.id.zoom_in) { changeZoom(1) }
        onClick(R.id.theme) {
            setTheme(pageView.theme.next())
            settings.edit().putInt(Prefs.THEME, pageView.theme.ordinal).apply()
        }
        onClick(R.id.trim) {
            trim = !trim
            settings.edit().putBoolean(Prefs.TRIM, trim).apply()
            onResize()
        }
        onClick(R.id.contents) { showContents() }
        onClick(R.id.go_to) { askPage() }
        onClick(R.id.mark) { toggleMark() }
        onClick(R.id.marks) { showMarks() }
        onClick(R.id.back_to) {
            val target = returnTo
            returnTo = -1
            showPage(target)
        }
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar, value: Int, fromUser: Boolean) = showLabel(value)
            override fun onStartTrackingTouch(bar: SeekBar) = Unit
            override fun onStopTrackingTouch(bar: SeekBar) = jumpTo(bar.progress)
        })
        setUpBrightness()

        renderer = PageRenderer(this) { openFile(uri) }
        renderer.start(
            margins = Box.parse(progress.getString(Prefs.MARGINS + key, null)),
            onReady = { book ->
                chapters = book.chapters
                margins = book.margins
                if (margins != null) progress.edit().putString(Prefs.MARGINS + key, margins.toString()).apply()
                pageCount = book.pageCount
                seek.max = pageCount - 1
                openAtLastPage()
            },
            onError = {
                Toast.makeText(this, R.string.cannot_open, Toast.LENGTH_LONG).show()
                finish()
            },
        )
    }

    private fun onClick(id: Int, action: () -> Unit) = findViewById<View>(id).setOnClickListener { action() }

    private fun openFile(uri: Uri): ParcelFileDescriptor =
        if (uri.scheme == "file") {
            ParcelFileDescriptor.open(File(uri.path!!), ParcelFileDescriptor.MODE_READ_ONLY)
        } else {
            contentResolver.openFileDescriptor(uri, "r")!!
        }

    // --- pages ---

    private fun pageWidth() = (pageView.width * zoom).toInt()

    private fun showPage(number: Int, atBottom: Boolean = false) {
        // The first call can come before the layout, or the layout before the page count.
        val width = pageWidth()
        if (width == 0 || pageCount == 0) return
        if (number != page) {
            pageSince = SystemClock.elapsedRealtime()
            // Opening a book is not reading on: only a page turn may win over the other devices.
            val moved = if (page >= 0) System.currentTimeMillis() else progress.getLong(Prefs.TIME + key, 0)
            if (page >= 0 || !progress.contains(Prefs.MOVED + key)) progress.edit().putLong(Prefs.MOVED + key, moved).apply()
        }
        page = number
        seek.progress = number
        progress.edit()
            .putInt(Prefs.PAGE + key, number)
            .putInt(Prefs.COUNT + key, pageCount)
            .putLong(Prefs.TIME + key, System.currentTimeMillis())
            .apply()
        showLabel(number)
        showFooter()
        showBackTo()
        pageView.marked = number in marks
        findViewById<Button>(R.id.mark).setText(if (number in marks) R.string.unmark else R.string.mark)

        renderer.cancelPending()
        drawn.keys.retainAll { it in number - 1..number + 1 }
        val ready = drawn[number]
        if (ready != null) {
            pageView.show(ready, atBottom)
        } else {
            draw(number, width) { if (page == number) pageView.show(it, atBottom) }
        }
        for (next in listOf(number + 1, number - 1)) {
            if (next in 0 until pageCount && next !in drawn) draw(next, width) {}
        }
    }

    private fun draw(number: Int, width: Int, done: (Bitmap) -> Unit) {
        val part = if (trim) margins else null
        renderer.render(number, width, part) { bitmap ->
            // The zoom, the trim or the screen can change while a page is drawn.
            if (width == pageWidth() && part == (if (trim) margins else null) && number in page - 1..page + 1) {
                drawn[number] = bitmap
                done(bitmap)
            }
        }
    }

    private fun openAtLastPage() {
        if (pageCount > 0) showPage(progress.getInt(Prefs.PAGE + key, 0).coerceIn(0, pageCount - 1))
    }

    private fun redraw() {
        drawn.clear()
        showPage(page)
    }

    /** Opens a page out of order and keeps the way back. */
    private fun jumpTo(number: Int) {
        if (number == page || page < 0) return
        returnTo = page
        showPage(number)
    }

    private fun changeZoom(direction: Int) {
        val index = (ZOOM_STEPS.indexOfFirst { it == zoom } + direction).coerceIn(0, ZOOM_STEPS.size - 1)
        if (ZOOM_STEPS[index] == zoom) return
        zoom = ZOOM_STEPS[index]
        settings.edit().putFloat(Prefs.ZOOM, zoom).apply()
        onResize()
    }

    override fun onTurn(direction: Int, atBottom: Boolean) {
        val target = page + direction
        if (target !in 0 until pageCount) return
        if (direction > 0) learnPace()
        showPage(target, atBottom)
    }

    override fun onCentreTap() {
        val menu = findViewById<View>(R.id.menu)
        menu.visibility = if (menu.visibility == View.VISIBLE) View.GONE else View.VISIBLE
    }

    override fun onResize() {
        if (page >= 0) redraw() else openAtLastPage()
    }

    // --- text around the page ---

    private fun learnPace() {
        val time = SystemClock.elapsedRealtime() - pageSince
        if (!Pace.counts(time)) return
        val turns = progress.getInt(Prefs.TURNS + key, 0)
        progress.edit()
            .putLong(Prefs.PACE + key, Pace.learn(progress.getLong(Prefs.PACE + key, 0), turns, time))
            .putInt(Prefs.TURNS + key, turns + 1)
            .apply()
    }

    private fun showLabel(number: Int) {
        val chapter = chapters.lastOrNull { it.page <= number }
        val place = getString(R.string.page_of, number + 1, pageCount)
        label.text = if (chapter == null) place else place + "  ·  " + chapter.title
    }

    private fun showFooter() {
        var text = getString(R.string.footer, page + 1, pageCount, (page + 1) * 100 / pageCount)
        if (progress.getInt(Prefs.TURNS + key, 0) >= Pace.ENOUGH_TURNS) {
            val pace = progress.getLong(Prefs.PACE + key, 0)
            val nextChapter = chapters.firstOrNull { it.depth == 0 && it.page > page }
            if (nextChapter != null) text += getString(R.string.left_in_chapter, Pace.text(nextChapter.page - page, pace))
            text += getString(R.string.left_in_book, Pace.text(pageCount - page, pace))
        }
        footer.text = text
    }

    private fun showBackTo() {
        val button = findViewById<Button>(R.id.back_to)
        button.visibility = if (returnTo >= 0 && returnTo != page) View.VISIBLE else View.GONE
        button.text = getString(R.string.back_to, returnTo + 1)
    }

    private fun setTheme(theme: Theme) {
        pageView.theme = theme
        footer.setBackgroundColor(theme.paper)
        footer.setTextColor(theme.ink and 0xFFFFFF or (0x99 shl 24))
    }

    // --- contents, go to page, bookmarks ---

    private fun showContents() {
        if (chapters.isEmpty()) return Toast.makeText(this, R.string.no_contents, Toast.LENGTH_SHORT).show()
        val lines = chapters.map { "      ".repeat(it.depth) + it.title + "  ·  " + (it.page + 1) }
        choose(R.string.contents, lines, chapters.indexOfLast { it.page <= page }) { jumpTo(chapters[it].page) }
    }

    private fun showMarks() {
        if (marks.isEmpty()) return Toast.makeText(this, R.string.no_marks, Toast.LENGTH_SHORT).show()
        val pages = marks.toList()
        val lines = pages.map { number ->
            val chapter = chapters.lastOrNull { it.page <= number }
            getString(R.string.page_of, number + 1, pageCount) + if (chapter == null) "" else "  ·  " + chapter.title
        }
        choose(R.string.marks, lines, pages.indexOf(page)) { jumpTo(pages[it]) }
    }

    private fun choose(title: Int, lines: List<String>, current: Int, onChoice: (Int) -> Unit) {
        AlertDialog.Builder(this)
            .setTitle(title)
            .setSingleChoiceItems(lines.toTypedArray(), current) { dialog, index ->
                dialog.dismiss()
                onChoice(index)
            }
            .show()
    }

    private fun toggleMark() {
        if (page < 0) return
        if (!marks.remove(page)) marks.add(page)
        progress.edit().putString(Prefs.MARKS + key, marks.joinToString(",")).apply()
        pageView.marked = page in marks
        findViewById<Button>(R.id.mark).setText(if (page in marks) R.string.unmark else R.string.mark)
    }

    private fun askPage() {
        val field = EditText(this).apply { inputType = InputType.TYPE_CLASS_NUMBER }
        val dialog = AlertDialog.Builder(this)
            .setTitle(getString(R.string.go_to_title, pageCount))
            .setView(field)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val number = field.text.toString().toIntOrNull()
                if (number != null && pageCount > 0) jumpTo(number.coerceIn(1, pageCount) - 1)
            }
            .create()
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        dialog.show()
    }

    // --- light ---

    private fun setUpBrightness() {
        val bar = findViewById<SeekBar>(R.id.brightness)
        val stored = settings.getInt(Prefs.BRIGHTNESS, -1)
        bar.max = 100 - MIN_BRIGHTNESS
        bar.progress = if (stored < 0) bar.max / 2 else stored - MIN_BRIGHTNESS
        // Without a choice of the reader the screen keeps the brightness of the tablet.
        if (stored >= 0) setBrightness(stored)
        bar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar, value: Int, fromUser: Boolean) {
                if (fromUser) setBrightness(value + MIN_BRIGHTNESS)
            }
            override fun onStartTrackingTouch(bar: SeekBar) = Unit
            override fun onStopTrackingTouch(bar: SeekBar) =
                settings.edit().putInt(Prefs.BRIGHTNESS, bar.progress + MIN_BRIGHTNESS).apply()
        })
    }

    private fun setBrightness(percent: Int) {
        window.attributes = window.attributes.apply { screenBrightness = percent / 100f }
    }

    // A long page takes longer than the screen timeout of the tablet. The screen stays on while someone
    // reads, and may go off some minutes after the last touch, so a forgotten book does not empty the battery.
    private val letSleep = Runnable { window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }

    override fun onUserInteraction() {
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        handler.removeCallbacks(letSleep)
        handler.postDelayed(letSleep, AWAKE_MS)
    }

    override fun onResume() {
        super.onResume()
        pageSince = SystemClock.elapsedRealtime()
        onUserInteraction()
        Sync.listener = this
        Sync.request(this)
    }

    /** Someone read on with another device. The way back stays in the menu. */
    override fun onMoved(key: String, page: Int) {
        if (key != this.key || page !in 0 until pageCount || page == this.page) return
        jumpTo(page)
        Toast.makeText(this, getString(R.string.sync_moved, page + 1), Toast.LENGTH_LONG).show()
    }

    override fun onPause() {
        if (Sync.listener === this) Sync.listener = null
        Sync.request(this)
        handler.removeCallbacks(letSleep)
        super.onPause()
    }

    // The volume keys turn pages, as on an e-reader with page buttons.
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean = when (keyCode) {
        KeyEvent.KEYCODE_VOLUME_DOWN -> true.also { pageView.step(1) }
        KeyEvent.KEYCODE_VOLUME_UP -> true.also { pageView.step(-1) }
        else -> super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean =
        keyCode == KeyEvent.KEYCODE_VOLUME_DOWN || keyCode == KeyEvent.KEYCODE_VOLUME_UP || super.onKeyUp(keyCode, event)

    override fun onDestroy() {
        if (::renderer.isInitialized) renderer.stop()
        super.onDestroy()
    }

    private companion object {
        // The largest step keeps a page bitmap near 7 MB on an 800 pixel wide screen.
        val ZOOM_STEPS = floatArrayOf(1f, 1.25f, 1.5f, 2f)
        const val MIN_BRIGHTNESS = 4
        const val AWAKE_MS = 5 * 60_000L
    }
}
