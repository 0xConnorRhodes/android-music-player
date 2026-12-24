package com.connor.music_player.media

import android.app.SearchManager
import android.content.Intent
import android.os.Bundle
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import com.connor.music_player.App
import com.connor.music_player.player.PlaybackService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The standard media play-from-search front door: the Muse app, set
 * as the phone's default digital assistant, sends its media.play
 * command as this intent (targeted at this app by package), with the
 * query in [SearchManager.QUERY] and the focus (artist, album, song,
 * or playlist) in [MediaStore.EXTRA_MEDIA_FOCUS] plus the focus
 * extras. A translucent trampoline: being an activity puts the app in
 * the foreground, where Android grants audio focus, and it finishes
 * as soon as playback starts, so a search starts playback without
 * opening the app UI.
 *
 * Resolution is [PlayFromSearch] against the app's own catalog: exact
 * matches play immediately, otherwise the best search match plays.
 * There is no gadget or launcher protocol here and no result document
 * is written for anyone; a request that matches nothing simply
 * finishes.
 */
class PlayFromSearchActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val request = requestFrom(intent)
        if (request == null) {
            finish()
            return
        }
        val app = applicationContext as App
        lifecycleScope.launch {
            // A cold process must not read the still-empty index and
            // report the track missing; wait for the initial load.
            if (!app.library.awaitIndexLoaded(LIBRARY_LOAD_TIMEOUT_MS)) {
                finish()
                return@launch
            }
            withContext(Dispatchers.IO) { app.playlists.awaitDiskLoad() }
            val target = PlayFromSearch.resolve(
                request = request,
                tracks = app.library.tracks.value,
                albums = app.library.albums(),
                artists = app.library.artists(),
                playlists = app.playlists.live()
            )
            if (target == null) {
                finish()
                return@launch
            }
            // Pre-start the service in foreground mode: from a
            // background state ExoPlayer's audio-focus request is
            // denied and playback silently never begins.
            PlaybackService.startForExternalPlay(app)
            if (!app.player.awaitReady()) {
                finish()
                return@launch
            }
            app.player.playQueue(target.ids, target.startIndex, target.context)
            app.player.awaitPlaying(PLAY_CONFIRM_TIMEOUT_MS)
            finish()
        }
    }

    companion object {
        private const val LIBRARY_LOAD_TIMEOUT_MS = 10_000L
        private const val PLAY_CONFIRM_TIMEOUT_MS = 4_000L

        /** The request an intent carries, or null when it has no
         *  query to resolve. Pure intent reading, kept here so the
         *  parsing half is the only Android-shaped part. */
        fun requestFrom(intent: Intent?): PlayFromSearchRequest? {
            if (intent == null) return null
            val query = intent.getStringExtra(SearchManager.QUERY)
                ?: intent.getStringExtra("query")
                ?: return null
            if (query.isBlank()) return null
            return PlayFromSearchRequest(
                query = query,
                focus = PlayFromSearch.parseFocus(
                    intent.getStringExtra(MediaStore.EXTRA_MEDIA_FOCUS)
                ),
                artist = intent.getStringExtra(MediaStore.EXTRA_MEDIA_ARTIST).orEmpty(),
                album = intent.getStringExtra(MediaStore.EXTRA_MEDIA_ALBUM).orEmpty()
            )
        }
    }
}
