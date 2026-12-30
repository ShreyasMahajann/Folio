package com.shreyas.pdfreader.audio

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.SystemClock
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.CommandButton
import androidx.media3.session.MediaSession
import com.shreyas.pdfreader.MainActivity
import com.shreyas.pdfreader.data.LibraryItem
import com.shreyas.pdfreader.data.LibraryRepository
import com.shreyas.pdfreader.data.SettingsStore
import com.shreyas.pdfreader.data.Sync
import com.shreyas.pdfreader.pdf.OcrScript
import com.shreyas.pdfreader.pdf.PageSource
import com.shreyas.pdfreader.pdf.PageTexts
import com.shreyas.pdfreader.pdf.positionOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/** The book that is read aloud. */
data class ListeningState(
    val documentId: Long,
    val title: String,
    val cover: File,
    /** Zero-based page numbers of the file that the reader shows. */
    val pages: List<Int>,
    /** Zero-based page of the file that the voice is on. */
    val page: Int,
    /** True while the reader wants to listen, also while the audio is still made. */
    val playing: Boolean = true,
    /** The reader wants to listen, and no audio is ready. */
    val loading: Boolean = true,
    val problem: SpeechProblem? = null,
    /** When the sleep timer stops the voice, on the clock of [SystemClock.elapsedRealtime]. */
    val sleepAt: Long? = null,
) {
    val position: Int get() = positionOf(pages, page)
}

/**
 * Reads a book aloud. One for the app, so the voice goes on while screens come and go.
 * It prepares pages a little ahead and adds their pieces to the player. Main thread only.
 */
@androidx.annotation.OptIn(UnstableApi::class)
class Listening(
    private val context: Context,
    private val repository: LibraryRepository,
    private val settings: SettingsStore,
    private val sync: Sync,
    private val speech: Speech,
    private val scope: CoroutineScope,
) {
    /** A piece in the player: number [piece] of [page]. */
    private class Placed(val page: Int, val piece: Int, val duration: Long)

    private val _state = MutableStateFlow<ListeningState?>(null)

    /** Null when no book is open for listening. */
    val state: StateFlow<ListeningState?> = _state.asStateFlow()

    private val placed = mutableListOf<Placed>()
    private var loader: Job? = null
    private var sleep: Job? = null
    private var watcher: Job? = null

    /** The next piece to prepare. The place where the loader goes on after a problem. */
    private var nextPage = 0
    private var nextPiece = 0

    /** Every page to the end of the book is in the player. */
    private var complete = false

    private val exo: ExoPlayer by lazy {
        ExoPlayer.Builder(context)
            // Speech: another app that wants to speak pauses the voice and does not talk over it.
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_SPEECH).build(),
                /* handleAudioFocus = */ true,
            )
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()
            .also { it.addListener(Events()) }
    }

    /** What the lock screen, the notification and headphones control. */
    val session: MediaSession by lazy {
        val open = Intent(context, MainActivity::class.java)
        MediaSession.Builder(context, Controls(exo))
            .setId("listening")
            .setSessionActivity(PendingIntent.getActivity(context, 0, open, PendingIntent.FLAG_IMMUTABLE))
            .setMediaButtonPreferences(
                listOf(
                    CommandButton.Builder(CommandButton.ICON_SKIP_BACK_15).setPlayerCommand(Player.COMMAND_SEEK_BACK)
                        .setDisplayName("Back 15 seconds").setSlots(CommandButton.SLOT_BACK).build(),
                    CommandButton.Builder(CommandButton.ICON_SKIP_FORWARD_15).setPlayerCommand(Player.COMMAND_SEEK_FORWARD)
                        .setDisplayName("Forward 15 seconds").setSlots(CommandButton.SLOT_FORWARD).build(),
                ),
            )
            .build()
    }

    /** Reads [documentId] aloud from [page]. */
    fun start(documentId: Long, page: Int) {
        stop()
        watcher = scope.launch {
            val library = repository.observeLibrary()
            val item = library.first().firstOrNull { it.document.id == documentId } ?: return@launch
            open(item, page)
            // A book that leaves the library stops.
            library.first { list -> list.none { it.document.id == documentId } }
            watcher = null
            stop()
        }
    }

    private suspend fun open(item: LibraryItem, page: Int) {
        val document = item.document
        val pages = repository.observePageEdits(document.id).first().visiblePages(document.pageCount)
        _state.value = ListeningState(document.id, document.title, item.cover, pages, pages.getOrElse(positionOf(pages, page)) { page })
        exo.setPlaybackSpeed(settings.settings.first().speed)
        goTo(page)
        play()
    }

    /** Goes on from the first piece of [page], or from [piece]. [beforeEnd] starts that many ms before the end of the page. */
    fun goTo(page: Int, piece: Int = 0, beforeEnd: Long = 0) {
        val current = _state.value ?: return
        val target = current.pages.getOrNull(positionOf(current.pages, page)) ?: return
        loader?.cancel()
        placed.clear()
        exo.clearMediaItems()
        nextPage = target
        nextPiece = piece
        moveTo(target)
        load(beforeEnd)
    }

    private fun load(beforeEnd: Long = 0) {
        complete = false
        _state.update { it?.copy(problem = null) }
        report()
        loader = scope.launch {
            try {
                prepare(beforeEnd)
                complete = true
                if (placed.isEmpty()) fail(SpeechProblem.NoText)
                report()
            } catch (e: CancellationException) {
                throw e
            } catch (e: SpeechException) {
                fail(e.problem)
            } catch (e: Exception) {
                // The PDF is gone, or access to it was removed.
                android.util.Log.w("FolioListening", e)
                fail(SpeechProblem.NoFile)
            }
        }
    }

    private fun fail(problem: SpeechProblem) {
        _state.update { it?.copy(problem = problem) }
        report()
    }

    /** Prepares from [nextPage] to the end of the book, and waits when it is [AHEAD] pages before the voice. */
    private suspend fun prepare(beforeEnd: Long) {
        val book = _state.value ?: return
        val document = repository.get(book.documentId) ?: return
        val script = OcrScript.of(document.ocrScript)
        if (script != OcrScript.LATIN) throw SpeechException(SpeechProblem.NotEnglish)
        val voice = settings.settings.first().voice
        val source = PageSource.open(context, Uri.parse(document.uri))
        val texts = PageTexts(repository)
        val raw = HashMap<Int, String>()
        try {
            var remaining = beforeEnd
            for (position in positionOf(book.pages, nextPage)..book.pages.lastIndex) {
                _state.first { it == null || it.loading || position <= it.position + AHEAD }
                val page = book.pages[position]
                val edits = repository.observePageEdits(document.id).first()

                val near = (position - 2)..(position + 2)
                raw.keys.retainAll(near.toSet())
                for (p in near) {
                    val other = book.pages.getOrNull(p) ?: continue
                    if (p !in raw && other !in edits.hidden) {
                        raw[p] = texts.read(source, document.id, other, script) { edits.cropFor(other) }.orEmpty()
                    }
                }
                fun clean(p: Int) = withoutFurniture(raw[p].orEmpty(), near.filter { it != p }.mapNotNull { raw[it] })
                // A page that the reader deleted in the meantime has no text here, so it is not read.
                val parts = pieces(narration(clean(position - 1), clean(position), clean(position + 1)))

                val first = if (page == nextPage) nextPiece else 0
                nextPage = page
                for (number in first..parts.lastIndex) {
                    nextPiece = number
                    val file = speak(document.id, voice, parts[number])
                    val duration = withContext(Dispatchers.IO) { durationOf(file) }
                    add(Placed(page, number, duration), file, book, hold = remaining > 0)
                }
                nextPiece = parts.size
                if (remaining > 0 && placed.isNotEmpty()) {
                    val spot = jump(placed.map { it.duration }, Spot(placed.lastIndex, placed.last().duration), -remaining)
                    exo.seekTo(spot.index, spot.position.coerceAtLeast(0))
                    exo.prepare()
                }
                remaining = 0
            }
        } finally {
            source.close()
            texts.close()
        }
    }

    /** Tries again by itself for a while: a short gap in the connection must not stop the voice. */
    private suspend fun speak(documentId: Long, voice: Voice, text: String): File {
        repeat(RETRIES) {
            try {
                return speech.audio(documentId, voice, text)
            } catch (e: SpeechException) {
                // Nobody waits in silence: without audio in the player the reason shows at once.
                if (!e.problem.passes || _state.value?.loading == true) throw e
            }
            delay(RETRY_MS)
        }
        return speech.audio(documentId, voice, text)
    }

    /** [hold] leaves the player empty-handed until the loader knows where to start. */
    private fun add(piece: Placed, file: File, book: ListeningState, hold: Boolean) {
        val waiting = exo.playbackState == Player.STATE_ENDED
        val number = positionOf(book.pages, piece.page) + 1
        placed += piece
        exo.addMediaItem(
            MediaItem.Builder().setUri(Uri.fromFile(file)).setMediaMetadata(
                MediaMetadata.Builder().setTitle(book.title).setArtist("Page $number of ${book.pages.size}")
                    .setArtworkUri(Uri.fromFile(book.cover)).build(),
            ).build(),
        )
        if (hold) return
        // The player came to the end of what was ready. It does not go on by itself.
        if (waiting) exo.seekTo(placed.lastIndex, 0)
        if (exo.playbackState == Player.STATE_IDLE) exo.prepare()
    }

    private fun durationOf(file: File): Long {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(file.path)
            return retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLong() ?: 0
        } catch (e: RuntimeException) {
            // Not audio. Without the file the next try asks for it again.
            file.delete()
            throw SpeechException(SpeechProblem.Unavailable)
        } finally {
            try { retriever.release() } catch (_: IOException) { }
        }
    }

    fun toggle() = if (_state.value?.playing == true) exo.pause() else play()

    private fun play() {
        val current = _state.value ?: return
        // Not possible from the background. Then the service still runs, or the system shows no controls.
        runCatching { context.startService(Intent(context, PlayerService::class.java)) }
        if (current.problem != null) {
            load()
        } else if (complete && exo.playbackState == Player.STATE_ENDED) {
            goTo(current.page)
        }
        exo.play()
        report()
    }

    /** Moves the voice by [delta] milliseconds, over pieces and pages. */
    fun skip(delta: Long) {
        val current = _state.value ?: return
        if (placed.isEmpty()) return
        val spot = jump(placed.map { it.duration }, Spot(exo.currentMediaItemIndex, exo.currentPosition), delta)
        val first = placed.first()
        when {
            spot.position >= 0 -> exo.seekTo(spot.index, spot.position)
            // The start of a page is not in the player when the voice began in the middle of it.
            first.piece > 0 -> goTo(first.page)
            current.pages.indexOf(first.page) > 0 ->
                goTo(current.pages[current.pages.indexOf(first.page) - 1], beforeEnd = -spot.position)
            else -> exo.seekTo(0, 0)
        }
    }

    fun setVoice(voice: Voice) {
        scope.launch {
            val stored = settings.settings.first()
            if (stored.voice == voice) return@launch
            settings.update(stored.copy(voice = voice))
            val here = placed.getOrNull(exo.currentMediaItemIndex)
            if (here != null) goTo(here.page, here.piece) else _state.value?.let { goTo(it.page) }
        }
    }

    fun setSpeed(speed: Float) {
        exo.setPlaybackSpeed(speed)
        scope.launch { settings.update(settings.settings.first().copy(speed = speed)) }
    }

    /** Stops the voice after [minutes]. Null turns the timer off. */
    fun setSleep(minutes: Int?) {
        sleep?.cancel()
        val length = minutes?.let { it * 60_000L }
        _state.update { it?.copy(sleepAt = length?.plus(SystemClock.elapsedRealtime())) }
        if (length == null) return
        sleep = scope.launch {
            delay(length)
            exo.pause()
            _state.update { it?.copy(sleepAt = null) }
        }
    }

    /** Closes the player. The page stays stored. */
    fun stop() {
        if (_state.value == null) return
        watcher?.cancel()
        loader?.cancel()
        sleep?.cancel()
        _state.value = null
        placed.clear()
        exo.stop()
        exo.clearMediaItems()
        context.stopService(Intent(context, PlayerService::class.java))
        sync.request()
    }

    /** The voice is on [page] now. That is a page turn, on this device and for the others. */
    private fun moveTo(page: Int) {
        val current = _state.value ?: return
        _state.value = current.copy(page = page)
        sync.turned(current.documentId)
        scope.launch { repository.saveProgress(current.documentId, page) }
    }

    /** Brings the state in line with the player. */
    private fun report() {
        val current = _state.value ?: return
        val ended = exo.playbackState == Player.STATE_ENDED
        // Nothing left to say, and nothing on its way.
        if (exo.playWhenReady && (ended || placed.isEmpty()) && (complete || current.problem != null)) exo.pause()
        val playing = exo.playWhenReady
        _state.update { it?.copy(playing = playing, loading = playing && (placed.isEmpty() || ended)) }
    }

    private inner class Events : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            val page = placed.getOrNull(player.currentMediaItemIndex)?.page
            if (page != null && page != _state.value?.page) moveTo(page)
            report()
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            // The other devices open the book where the voice stopped, also when this app is not on the screen.
            if (!playWhenReady) sync.request()
        }

        override fun onPlayerError(error: PlaybackException) {
            // A damaged piece: remove it, so "Try again" gets a new one.
            exo.currentMediaItem?.localConfiguration?.uri?.path?.let { File(it).delete() }
            val here = placed.getOrNull(exo.currentMediaItemIndex) ?: return
            loader?.cancel()
            placed.clear()
            exo.clearMediaItems()
            nextPage = here.page
            nextPiece = here.piece
            fail(SpeechProblem.Unavailable)
        }
    }

    /** The player as the system sees it: back and forward are 15 seconds, not one piece. */
    private inner class Controls(player: Player) : ForwardingPlayer(player) {
        override fun getAvailableCommands(): Player.Commands = super.getAvailableCommands().buildUpon()
            .removeAll(COMMAND_SEEK_TO_NEXT_MEDIA_ITEM, COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM, COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)
            .addAll(COMMAND_SEEK_BACK, COMMAND_SEEK_FORWARD, COMMAND_SEEK_TO_NEXT, COMMAND_SEEK_TO_PREVIOUS)
            .build()

        override fun isCommandAvailable(command: Int) = availableCommands.contains(command)
        override fun play() = this@Listening.play()
        override fun setPlayWhenReady(playWhenReady: Boolean) = if (playWhenReady) play() else pause()
        override fun getSeekBackIncrement() = SKIP_MS
        override fun getSeekForwardIncrement() = SKIP_MS
        override fun seekBack() = skip(-SKIP_MS)
        override fun seekForward() = skip(SKIP_MS)

        // Two and three presses on headphones.
        override fun seekToNext() = skip(SKIP_MS)
        override fun seekToPrevious() = skip(-SKIP_MS)
    }

    companion object {
        const val SKIP_MS = 15_000L

        /** Pages prepared before the voice gets to them. More would spend characters on pages nobody hears. */
        private const val AHEAD = 2
        private const val RETRIES = 4
        private const val RETRY_MS = 10_000L
    }
}
