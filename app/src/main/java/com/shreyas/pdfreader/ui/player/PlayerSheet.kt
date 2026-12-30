package com.shreyas.pdfreader.ui.player

import android.graphics.BitmapFactory
import android.os.SystemClock
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.shreyas.pdfreader.audio.Listening
import com.shreyas.pdfreader.audio.ListeningState
import com.shreyas.pdfreader.audio.Voice
import com.shreyas.pdfreader.audio.message
import com.shreyas.pdfreader.data.ReaderSettings
import com.shreyas.pdfreader.ui.components.ReaderIcons
import com.shreyas.pdfreader.ui.reader.Choice
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.roundToInt

private val SPEEDS = listOf(0.8f to "0.8×", 1f to "1×", 1.2f to "1.2×", 1.5f to "1.5×", 2f to "2×")

/** The full player. A swipe down or Back leaves the small one, and the voice goes on. */
@Composable
fun PlayerSheet(state: ListeningState, settings: ReaderSettings, listening: Listening, onDismiss: () -> Unit) {
    // Non-null while the thumb is dragged. The voice moves on release.
    var dragged by remember { mutableStateOf<Float?>(null) }
    val position = dragged?.roundToInt() ?: state.position

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp)
                .padding(bottom = 24.dp),
        ) {
            Cover(state.cover, width = 140.dp)
            Text(
                text = state.title,
                style = MaterialTheme.typography.titleLarge,
                fontFamily = FontFamily.Serif,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 16.dp),
            )
            if (state.pages.size > 1) {
                Slider(
                    value = dragged ?: state.position.toFloat(),
                    onValueChange = { dragged = it },
                    onValueChangeFinished = {
                        dragged?.let { listening.goTo(state.pages[it.roundToInt()]) }
                        dragged = null
                    },
                    valueRange = 0f..state.pages.lastIndex.toFloat(),
                    modifier = Modifier.padding(top = 8.dp).semantics { contentDescription = "Page of the voice" },
                )
            }
            Text(
                text = "Page ${position + 1} of ${state.pages.size}",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(24.dp),
                modifier = Modifier.padding(top = 8.dp),
            ) {
                SkipButton(forward = false, size = 56.dp) { listening.skip(-Listening.SKIP_MS) }
                FilledIconButton(onClick = listening::toggle, modifier = Modifier.size(72.dp)) { PlayIcon(state, 36.dp) }
                SkipButton(forward = true, size = 56.dp) { listening.skip(Listening.SKIP_MS) }
            }
            state.problem?.let { problem ->
                Text(
                    text = message(problem),
                    style = MaterialTheme.typography.bodyMedium,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = 12.dp),
                )
            }
            Column(Modifier.fillMaxWidth()) {
                Choice("Speed", SPEEDS, settings.speed, listening::setSpeed)
                Choice("Voice", Voice.entries.map { it to it.id }, settings.voice, listening::setVoice)
                SleepTimer(state.sleepAt, listening::setSleep)
            }
        }
    }
}

@Composable
private fun SleepTimer(sleepAt: Long?, onChange: (Int?) -> Unit) {
    var chosen by remember { mutableStateOf<Int?>(null) }
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(sleepAt) {
        while (sleepAt != null) {
            now = SystemClock.elapsedRealtime()
            delay(1_000)
        }
    }
    val left = sleepAt?.let { ((it - now + 59_999) / 60_000).coerceAtLeast(1) }
    Choice(
        label = if (left == null) "Sleep timer" else "Sleep timer · $left min left",
        options = listOf(null to "Off", 15 to "15", 30 to "30", 60 to "60"),
        // The sheet can close and open again. Then only the time that is left is known.
        selected = if (left == null) null else chosen ?: -1,
        onSelect = {
            chosen = it
            onChange(it)
        },
    )
}

/** The small player. A tap opens the full one. */
@Composable
fun MiniPlayer(state: ListeningState, listening: Listening, onOpen: () -> Unit, modifier: Modifier = Modifier) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.height(64.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .weight(1f)
                    .clickable(onClickLabel = "Open the player", onClick = onOpen)
                    .padding(start = 12.dp, top = 8.dp, bottom = 8.dp),
            ) {
                Cover(state.cover, width = 34.dp)
                Column(Modifier.padding(horizontal = 12.dp)) {
                    Text(state.title, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        text = state.problem?.let { message(it) } ?: "Page ${state.position + 1} of ${state.pages.size}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            SkipButton(forward = false, size = 48.dp) { listening.skip(-Listening.SKIP_MS) }
            IconButton(onClick = listening::toggle) { PlayIcon(state, 28.dp) }
            SkipButton(forward = true, size = 48.dp) { listening.skip(Listening.SKIP_MS) }
            IconButton(onClick = listening::stop) { Icon(Icons.Filled.Close, contentDescription = "Stop listening") }
        }
    }
}

@Composable
private fun PlayIcon(state: ListeningState, size: Dp) = when {
    state.loading -> CircularProgressIndicator(
        color = androidx.compose.material3.LocalContentColor.current,
        strokeWidth = 2.dp,
        modifier = Modifier.size(size * 0.8f).semantics { contentDescription = "Preparing the audio. Tap to pause" },
    )
    state.playing -> Icon(ReaderIcons.Pause, contentDescription = "Pause", modifier = Modifier.size(size))
    else -> Icon(Icons.Filled.PlayArrow, contentDescription = "Play", modifier = Modifier.size(size))
}

@Composable
private fun SkipButton(forward: Boolean, size: Dp, onClick: () -> Unit) {
    val name = if (forward) "Forward 15 seconds" else "Back 15 seconds"
    IconButton(onClick = onClick, modifier = Modifier.size(size).semantics { contentDescription = name }) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                imageVector = ReaderIcons.Turn,
                contentDescription = null,
                modifier = Modifier.size(size * 0.65f).scale(scaleX = if (forward) 1f else -1f, scaleY = 1f),
            )
            Text("15", style = MaterialTheme.typography.labelSmall)
        }
    }
}

@Composable
private fun Cover(file: File, width: Dp) {
    val image by produceState<ImageBitmap?>(null, file) {
        value = withContext(Dispatchers.IO) { BitmapFactory.decodeFile(file.path)?.asImageBitmap() }
    }
    Box(Modifier.width(width).height(width * 1.4f).background(MaterialTheme.colorScheme.surfaceContainerHigh)) {
        image?.let {
            Image(it, contentDescription = null, contentScale = ContentScale.Crop, alignment = Alignment.TopCenter, modifier = Modifier.matchParentSize())
        }
    }
}
