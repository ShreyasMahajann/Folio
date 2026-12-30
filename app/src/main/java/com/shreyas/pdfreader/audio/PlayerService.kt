package com.shreyas.pdfreader.audio

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.shreyas.pdfreader.ReaderApp

/** Keeps the voice alive with the screen off, and shows it on the lock screen. The work is in [Listening]. */
@OptIn(UnstableApi::class)
class PlayerService : MediaSessionService() {

    private val session get() = (application as ReaderApp).container.listening.session

    override fun onCreate() {
        super.onCreate()
        addSession(session)
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession = session

    override fun onDestroy() {
        // The session belongs to the app and is used again.
        removeSession(session)
        super.onDestroy()
    }
}
