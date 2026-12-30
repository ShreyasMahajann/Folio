package com.shreyas.pdfreader.audio

import android.content.Context
import com.shreyas.pdfreader.data.Sync
import com.shreyas.pdfreader.sync.BookSync
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Google Chirp voices. The website takes the names in [id] only. */
enum class Voice(val id: String) { AOEDE("Aoede"), KORE("Kore"), CHARON("Charon") }

/** Why there is no audio. */
sealed interface SpeechProblem {
    /** The free characters of the month are used. [resets] is when the next month starts, in milliseconds. */
    data class Limit(val resets: Long) : SpeechProblem
    data object NoInternet : SpeechProblem
    data object NotSignedIn : SpeechProblem
    data object WrongPassword : SpeechProblem
    data object Unavailable : SpeechProblem
    data object NotEnglish : SpeechProblem
    data object NoText : SpeechProblem
    data object NoFile : SpeechProblem

    /** True when the same request can work a moment later. */
    val passes: Boolean get() = this is NoInternet || this is Unavailable
}

class SpeechException(val problem: SpeechProblem) : IOException(problem.toString())

private val RESET = DateTimeFormatter.ofPattern("d MMMM, h:mm a", Locale.ENGLISH)

/** The words for the reader. The time of the reset is in the time zone of the phone. */
fun message(problem: SpeechProblem, zone: ZoneId = ZoneId.systemDefault()): String = when (problem) {
    is SpeechProblem.Limit -> {
        val time = RESET.format(Instant.ofEpochMilli(problem.resets).atZone(zone)).replace("AM", "am").replace("PM", "pm")
        "Monthly limit reached. New audio resumes on $time. Pages already prepared still play."
    }
    SpeechProblem.NoInternet -> "No connection to your website. Pages already prepared still play."
    SpeechProblem.NotSignedIn -> "Listening uses your website. Sign in under Sync in the library."
    SpeechProblem.WrongPassword -> "The website does not accept the password. Sign in again under Sync in the library."
    SpeechProblem.Unavailable -> "The voice service does not answer. Try again in a few minutes."
    SpeechProblem.NotEnglish -> "Listening works for English books only."
    SpeechProblem.NoText -> "No text to read from here to the end of the book."
    SpeechProblem.NoFile -> "The file of this book cannot be opened."
}

/** The reason in an answer of /api/speech that is not audio. */
fun problemOf(status: Int, body: String): SpeechProblem {
    val json = runCatching { JSONObject(body) }.getOrNull()
    val resets = json?.optLong("resets") ?: 0
    return when {
        status == 401 -> SpeechProblem.WrongPassword
        // Without the word of the website, 429 can come from somewhere else.
        status == 429 && json?.optString("error") == "limit" && resets > 0 -> SpeechProblem.Limit(resets)
        else -> SpeechProblem.Unavailable
    }
}

/**
 * Turns text into audio through the reader's own website, which holds the key and counts the characters.
 * Each piece is requested once and stays on the phone until its book leaves the library.
 */
class Speech(context: Context, private val sync: Sync) {

    private val root = File(context.filesDir, FOLDER)

    /** @throws SpeechException when the audio is not on the phone and cannot be made */
    suspend fun audio(documentId: Long, voice: Voice, text: String): File = withContext(Dispatchers.IO) {
        val name = BookSync.sha256("${voice.id}\n$text".byteInputStream())
        val file = File(root, "$documentId/$name.mp3")
        if (file.length() > 0) return@withContext file
        val (site, password) = sync.account() ?: throw SpeechException(SpeechProblem.NotSignedIn)
        val audio = try {
            request(site, password, JSONObject().put("text", text).put("voice", voice.id))
        } catch (e: SpeechException) {
            throw e
        } catch (e: IOException) {
            throw SpeechException(SpeechProblem.NoInternet)
        }
        file.parentFile?.mkdirs()
        // Written under another name first, so a stop in the middle leaves no half piece.
        val partial = File(file.path + ".part")
        partial.writeBytes(audio)
        if (!partial.renameTo(file)) throw SpeechException(SpeechProblem.Unavailable)
        file
    }

    private fun request(site: String, password: String, body: JSONObject): ByteArray {
        val connection = URL("$site/api/speech").openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = 15_000
            connection.readTimeout = 60_000
            connection.instanceFollowRedirects = false  // the password goes to one address only
            connection.setRequestProperty("Authorization", "Bearer $password")
            connection.setRequestProperty("Content-Type", "application/json")
            connection.doOutput = true
            connection.outputStream.use { it.write(body.toString().toByteArray()) }
            val status = connection.responseCode
            if (status == 200) {
                return connection.inputStream.use { it.readBytes() }.takeIf { it.isNotEmpty() }
                    ?: throw SpeechException(SpeechProblem.Unavailable)
            }
            val answer = connection.errorStream?.use { it.readBytes().decodeToString() }.orEmpty()
            throw SpeechException(problemOf(status, answer))
        } finally {
            connection.disconnect()
        }
    }

    companion object {
        /** In the app storage, with one folder for each document. */
        const val FOLDER = "speech"
    }
}
