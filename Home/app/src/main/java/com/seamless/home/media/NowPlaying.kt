package com.seamless.home.media

import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.core.app.NotificationManagerCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class NowPlayingState(
    /** Has the user granted notification access? Without it Android hides other apps' media. */
    val hasAccess: Boolean = false,
    /** Is there a media session at all? */
    val active: Boolean = false,
    val title: String = "",
    val artist: String = "",
    val appName: String = "",
    val art: Bitmap? = null,
    val playing: Boolean = false,
)

/**
 * Mirrors whatever media app is playing on this device (Apple Music, Spotify, YouTube…) via
 * Android media sessions, and sends transport commands back. Call start()/stop() from the
 * main thread (the activity's onStart/onStop).
 */
class NowPlayingMonitor(private val context: Context) {
    private val manager = context.getSystemService(MediaSessionManager::class.java)
    private val component = ComponentName(context, MediaListenerService::class.java)

    private val _state = MutableStateFlow(NowPlayingState())
    val state: StateFlow<NowPlayingState> = _state.asStateFlow()

    private var controller: MediaController? = null
    private var listening = false

    private val handler = Handler(Looper.getMainLooper())
    private val retry = Runnable { attach() }

    private val callback = object : MediaController.Callback() {
        override fun onMetadataChanged(metadata: MediaMetadata?) = publish()
        override fun onPlaybackStateChanged(state: PlaybackState?) = publish()
        override fun onSessionDestroyed() = pick(activeSessions())
    }

    private val sessionsListener = MediaSessionManager.OnActiveSessionsChangedListener { pick(it) }

    fun hasAccess(): Boolean =
        NotificationManagerCompat.getEnabledListenerPackages(context).contains(context.packageName)

    fun start() = attach()

    fun stop() {
        handler.removeCallbacks(retry)
        detach()
    }

    /**
     * Connects to the media sessions. If access isn't granted yet, or was granted a moment ago and
     * Android hasn't bound our listener service yet, try again shortly. That way the card updates
     * by itself when the user comes back from the Settings screen.
     */
    private fun attach() {
        handler.removeCallbacks(retry)
        detach()
        if (!hasAccess()) {
            _state.value = NowPlayingState(hasAccess = false)
            handler.postDelayed(retry, RETRY_MS)
            return
        }
        try {
            manager.addOnActiveSessionsChangedListener(sessionsListener, component)
            listening = true
            pick(manager.getActiveSessions(component))
        } catch (e: SecurityException) {
            _state.value = NowPlayingState(hasAccess = true)
            handler.postDelayed(retry, RETRY_MS)
        }
    }

    private fun detach() {
        if (listening) {
            runCatching { manager.removeOnActiveSessionsChangedListener(sessionsListener) }
            listening = false
        }
        controller?.unregisterCallback(callback)
        controller = null
    }

    fun playPause() {
        val c = controller ?: return
        if (c.playbackState?.state == PlaybackState.STATE_PLAYING) c.transportControls.pause()
        else c.transportControls.play()
    }

    fun next() {
        controller?.transportControls?.skipToNext()
    }

    fun previous() {
        controller?.transportControls?.skipToPrevious()
    }

    private fun activeSessions(): List<MediaController>? =
        try {
            manager.getActiveSessions(component)
        } catch (e: SecurityException) {
            null
        }

    private fun isPlaying(c: MediaController) = c.playbackState?.state == PlaybackState.STATE_PLAYING

    private fun pick(sessions: List<MediaController>?) {
        val list = sessions.orEmpty()
        val playing = list.filter(::isPlaying)
        // Something that's actually playing wins (Apple Music first); otherwise show Apple Music
        // paused; otherwise whatever session exists.
        val best = playing.firstOrNull { it.packageName == APPLE_MUSIC_PACKAGE }
            ?: playing.firstOrNull()
            ?: list.firstOrNull { it.packageName == APPLE_MUSIC_PACKAGE }
            ?: list.firstOrNull()
        if (best?.sessionToken != controller?.sessionToken) {
            controller?.unregisterCallback(callback)
            controller = best
            best?.registerCallback(callback)
        }
        publish()
    }

    private fun publish() {
        val c = controller
        if (c == null) {
            _state.value = NowPlayingState(hasAccess = true)
            return
        }
        val m = c.metadata
        _state.value = NowPlayingState(
            hasAccess = true,
            active = true,
            title = m?.getString(MediaMetadata.METADATA_KEY_TITLE).orEmpty(),
            artist = (m?.getString(MediaMetadata.METADATA_KEY_ARTIST)
                ?: m?.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)).orEmpty(),
            appName = appLabel(c.packageName),
            art = m?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
                ?: m?.getBitmap(MediaMetadata.METADATA_KEY_ART)
                ?: m?.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON),
            playing = isPlaying(c),
        )
    }

    private fun appLabel(pkg: String): String {
        if (pkg == APPLE_MUSIC_PACKAGE) return "Apple Music"
        return runCatching {
            val pm = context.packageManager
            pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
        }.getOrDefault(pkg.substringAfterLast('.'))
    }

    companion object {
        const val APPLE_MUSIC_PACKAGE = "com.apple.android.music"
        private const val RETRY_MS = 2_000L

        /** Opens the Apple Music app, or apple.com's web player if it isn't installed. */
        fun openAppleMusic(context: Context) {
            val launch = context.packageManager.getLaunchIntentForPackage(APPLE_MUSIC_PACKAGE)
                ?: Intent(Intent.ACTION_VIEW, Uri.parse("https://music.apple.com"))
            try {
                context.startActivity(launch)
            } catch (e: ActivityNotFoundException) {
                // No Apple Music app and no browser to fall back to: do nothing rather than crash.
            }
        }
    }
}
