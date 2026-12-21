package com.connor.music_player.player

import android.content.ComponentName
import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.connor.music_player.data.QueueContext
import com.connor.music_player.data.QueueStore
import com.connor.music_player.data.SettingsStore
import com.connor.music_player.data.Track
import com.connor.music_player.tags.PlaybackContext
import com.connor.music_player.tags.ReplayGain
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.File
import kotlin.coroutines.resume

/** What's loaded in the player, for now-playing UI and state publishing. */
data class NowPlaying(
    val relPath: String,
    val title: String,
    val artist: String,
    val album: String,
    val albumArtist: String,
    val isPlaying: Boolean,
    val durationMs: Long,
    val artworkPath: String? = null
)

/**
 * MediaController wrapper: owns the timeline (which mirrors QueueStore),
 * repeat/shuffle state, the position ticker, and ReplayGain selection.
 * Repeat one is the default state at every launch (Connor's usual
 * listening); it is deliberately not persisted, so no saved repeat-off
 * state can survive a restart. The player-page button toggles between
 * just repeat one and repeat all ([cycleRepeatMode]); repeat off is not
 * in that cycle. (The Muse remote's explicit set_repeat off command is
 * a separate entry point and still honored; if an off state is ever
 * active when the button is tapped, the tap lands on repeat all.)
 *
 * The queue itself wraps around by default: advancing past the last
 * item returns to the first, and a natural end of the last item under
 * repeat off wraps too - repeat off is driven on the controller as
 * repeat all ([controllerRepeat]), which Media3 wraps natively. Repeat
 * mode only governs natural transitions and looping; the next/previous
 * buttons advance through the queue in either state ([next],
 * [previous]). The previous button first rewinds the current track to
 * its start when it is past the rewind threshold, and only a second
 * press (now at the start) steps back a track.
 *
 * Also the command path's actuator: [awaitReady] lets a caller in a
 * freshly woken process wait for the controller, after which the play /
 * transport / queue functions work exactly as they do from the UI.
 */
class PlayerConnection(
    private val appContext: Context,
    private val settings: SettingsStore,
    private val queueStore: QueueStore,
    private val trackFor: (String) -> Track?,
    /** What the player opens for a track: the download file, the
     *  stream-cache file, or the server stream URL. Null when the
     *  track is stored nowhere and no server is configured. */
    private val resolveUri: (Track) -> android.net.Uri?,
    private val onNowPlayingChanged: () -> Unit
) {
    private val _controller = MutableStateFlow<MediaController?>(null)
    val controller: StateFlow<MediaController?> = _controller

    private val _nowPlaying = MutableStateFlow<NowPlaying?>(null)
    val nowPlaying: StateFlow<NowPlaying?> = _nowPlaying

    private val _positionMs = MutableStateFlow(0L)
    val positionMs: StateFlow<Long> = _positionMs

    private val _repeatMode = MutableStateFlow(Player.REPEAT_MODE_ONE)
    val repeatMode: StateFlow<Int> = _repeatMode

    private val _shuffle = MutableStateFlow(false)
    val shuffle: StateFlow<Boolean> = _shuffle

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var ticker: Job? = null
    private var restored = false

    fun connect() {
        if (_controller.value != null) return
        val token = SessionToken(appContext, ComponentName(appContext, PlaybackService::class.java))
        val future = MediaController.Builder(appContext, token).buildAsync()
        future.addListener({
            try {
                val c = future.get()
                c.addListener(object : Player.Listener {
                    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                        val idx = c.currentMediaItemIndex
                        if (idx >= 0) queueStore.setCurrentIndex(idx)
                        publish()
                        updateReplayGain()
                        onNowPlayingChanged()
                    }

                    override fun onIsPlayingChanged(isPlaying: Boolean) {
                        publish()
                        onNowPlayingChanged()
                    }

                    override fun onPlaybackStateChanged(playbackState: Int) {
                        publish()
                    }

                    override fun onRepeatModeChanged(repeatMode: Int) {
                        // The controller's mode is a translated view of the
                        // app-level one (repeat off runs as repeat all); the
                        // app-level state is the truth and is written only by
                        // setRepeatMode/cycleRepeatMode, so nothing to mirror
                        // here - mirroring would clobber an active repeat-off.
                        updateReplayGain()
                        onNowPlayingChanged()
                    }

                    override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
                        _shuffle.value = shuffleModeEnabled
                        updateReplayGain()
                        onNowPlayingChanged()
                    }

                    override fun onEvents(player: Player, events: Player.Events) {
                        publish()
                    }
                })
                _controller.value = c
                c.repeatMode = Player.REPEAT_MODE_ONE
                _repeatMode.value = Player.REPEAT_MODE_ONE
                restoreIfNeeded(c)
                publish()
                startTicker()
            } catch (e: Exception) {
                Log.w(TAG, "controller connect failed", e)
            }
        }, ContextCompat.getMainExecutor(appContext))
    }

    /** Suspend until the controller is connected (command path). */
    suspend fun awaitReady(timeoutMs: Long = 10_000): Boolean {
        connect()
        val deadline = System.currentTimeMillis() + timeoutMs
        while (_controller.value == null && System.currentTimeMillis() < deadline) {
            delay(50)
        }
        return _controller.value != null
    }

    suspend fun awaitPlaying(timeoutMs: Long = 10_000): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val np = _nowPlaying.value
            if (np != null && np.isPlaying) return true
            delay(100)
        }
        return _nowPlaying.value?.isPlaying == true
    }

    private fun restoreIfNeeded(c: MediaController) {
        if (restored) return
        restored = true
        if (c.mediaItemCount > 0) return
        val s = queueStore.state.value
        if (s.items.isEmpty() || s.currentIndex < 0) return
        val items = s.items.mapNotNull { id -> trackFor(id)?.let { mediaItem(it) } }
        if (items.isEmpty()) return
        c.setMediaItems(items, s.currentIndex.coerceIn(0, items.size - 1), 0)
        c.prepare()
    }

    private fun mediaItem(track: Track): MediaItem? {
        // Playback resolves to app-private storage first (download,
        // then stream cache) and streams from the server only when
        // neither exists; a track with no source anywhere is skipped
        // by the mapNotNull callers.
        val uri = resolveUri(track) ?: return null
        val metadata = MediaMetadata.Builder()
            .setTitle(track.title)
            .setArtist(track.artist)
            .setAlbumTitle(track.album)
            .setAlbumArtist(track.albumArtist)
            .apply {
                track.artworkPath?.let { setArtworkUri(Uri.fromFile(File(it))) }
            }
            .build()
        return MediaItem.Builder()
            .setMediaId(track.relPath)
            .setUri(uri)
            .setMediaMetadata(metadata)
            .build()
    }

    /** Load a whole context as the queue and start at [startIndex]. */
    fun playQueue(ids: List<String>, startIndex: Int, context: QueueContext) {
        val c = _controller.value ?: run { connect(); return }
        val items = ids.mapNotNull { id -> trackFor(id)?.let { mediaItem(it) } }
        if (items.isEmpty()) return
        queueStore.setQueue(ids, startIndex, context)
        c.setMediaItems(items, startIndex.coerceIn(0, items.size - 1), 0)
        c.prepare()
        c.play()
        publish()
        updateReplayGain()
        onNowPlayingChanged()
    }

    fun playIndex(index: Int) {
        val c = _controller.value ?: return
        if (index in 0 until c.mediaItemCount) {
            queueStore.setCurrentIndex(index)
            c.seekTo(index, 0)
            c.play()
        }
    }

    fun togglePlayPause() {
        val c = _controller.value ?: run { connect(); return }
        if (c.isPlaying) c.pause() else {
            c.prepare()
            c.play()
        }
    }

    fun pause() { _controller.value?.pause() }
    fun resume() {
        val c = _controller.value ?: run { connect(); return }
        c.prepare()
        c.play()
    }
    fun stopPlayback() {
        val c = _controller.value ?: return
        c.stop()
        publish()
        onNowPlayingChanged()
    }
    /**
     * Advance one queue position, wrapping around at the end of the
     * queue (wrap-around is the queue's default shape). Repeat mode
     * governs natural transitions only: under repeat one the plain
     * order advances (Media3's own seek under one would restart the
     * current item); otherwise the controller is in repeat all (repeat
     * off is driven as repeat all), whose seek follows the shuffle
     * order and wraps at the end by itself.
     */
    fun next() {
        val c = _controller.value ?: return
        val count = c.mediaItemCount
        if (count == 0) return
        if (_repeatMode.value == Player.REPEAT_MODE_ONE) {
            c.seekTo((c.currentMediaItemIndex + 1) % count, 0)
        } else {
            c.seekToNextMediaItem()
        }
    }

    /**
     * The previous button's two-stage behavior: past the rewind
     * threshold the first press rewinds the current track to its start;
     * a second press (now at the start) goes to the previous track,
     * wrapping around at the queue's start.
     */
    fun previous() {
        val c = _controller.value ?: return
        val count = c.mediaItemCount
        if (count == 0) return
        if (c.currentPosition > PREVIOUS_REWIND_THRESHOLD_MS) {
            c.seekTo(0)
            return
        }
        if (_repeatMode.value == Player.REPEAT_MODE_ONE) {
            c.seekTo((c.currentMediaItemIndex - 1 + count) % count, 0)
        } else {
            c.seekToPreviousMediaItem()
        }
    }
    fun seekTo(positionMs: Long) { _controller.value?.seekTo(positionMs) }

    fun setRepeatMode(mode: Int) {
        val c = _controller.value ?: return
        _repeatMode.value = mode
        c.repeatMode = controllerRepeat(mode)
        updateReplayGain()
        onNowPlayingChanged()
    }

    /** Toggle the button's two states: repeat one <-> repeat all. */
    fun cycleRepeatMode() {
        val c = _controller.value ?: return
        val mode = when (_repeatMode.value) {
            Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
            else -> Player.REPEAT_MODE_ALL
        }
        _repeatMode.value = mode
        c.repeatMode = controllerRepeat(mode)
        updateReplayGain()
    }

    /**
     * The controller's repeat mode is a translated view of the app-level
     * one: repeat off is driven as repeat all, so the queue wraps around
     * at the end instead of stopping (wrap-around is the queue's default
     * shape). The app-level state in [repeatMode] stays the source of
     * truth for the button UI and ReplayGain context.
     */
    private fun controllerRepeat(appMode: Int): Int =
        if (appMode == Player.REPEAT_MODE_OFF) Player.REPEAT_MODE_ALL else appMode

    fun setShuffle(enabled: Boolean) {
        val c = _controller.value ?: return
        c.shuffleModeEnabled = enabled
        _shuffle.value = enabled
        updateReplayGain()
    }

    // --- Queue edits: controller timeline and QueueStore move together. ---

    fun queuePlayNext(id: String) {
        val c = _controller.value ?: return
        val track = trackFor(id) ?: return
        val item = mediaItem(track) ?: return
        val at = queueStore.playNext(id)
        c.addMediaItem(at, item)
    }

    fun queuePlayLast(id: String) {
        val c = _controller.value ?: return
        val track = trackFor(id) ?: return
        val item = mediaItem(track) ?: return
        queueStore.playLast(id)
        c.addMediaItem(item)
    }

    fun queueRemoveAt(index: Int) {
        val c = _controller.value ?: return
        if (index !in 0 until c.mediaItemCount) return
        queueStore.removeAt(index)
        c.removeMediaItem(index)
    }

    fun queueMove(from: Int, to: Int) {
        val c = _controller.value ?: return
        if (from !in 0 until c.mediaItemCount || to !in 0 until c.mediaItemCount) return
        queueStore.move(from, to)
        c.moveMediaItem(from, to)
    }

    /** Delete-from-library: take a track out of the queue everywhere
     *  it appears. When it is the current track, playback stops first
     *  (the file is going away); the queue's current index lands on
     *  the following track per QueueStore's removal math, and nothing
     *  auto-plays. */
    fun removeTrackEverywhere(id: String) {
        val c = _controller.value
        if (c == null) {
            queueStore.removeAllOccurrences(id)
            return
        }
        val indices = queueStore.items.indices.filter { queueStore.items[it] == id }
        if (indices.isEmpty()) return
        if (queueStore.currentId() == id) c.stop()
        queueStore.removeAllOccurrences(id)
        for (index in indices.sortedDescending()) {
            if (index in 0 until c.mediaItemCount) c.removeMediaItem(index)
        }
        if (queueStore.items.isEmpty()) queueStore.clear()
        publish()
        onNowPlayingChanged()
    }

    fun queueClear() {
        val c = _controller.value ?: return
        queueStore.clear()
        c.clearMediaItems()
        publish()
        onNowPlayingChanged()
    }

    // --- State publishing and ReplayGain ---

    private fun publish() {
        val c = _controller.value
        val item = c?.currentMediaItem
        if (c == null || item == null) {
            _nowPlaying.value = null
            return
        }
        val track = trackFor(item.mediaId)
        _nowPlaying.value = NowPlaying(
            relPath = item.mediaId,
            title = track?.title ?: item.mediaMetadata.title?.toString() ?: item.mediaId,
            artist = track?.artist ?: item.mediaMetadata.artist?.toString() ?: "",
            album = track?.album ?: item.mediaMetadata.albumTitle?.toString() ?: "",
            albumArtist = track?.albumArtist ?: item.mediaMetadata.albumArtist?.toString() ?: "",
            isPlaying = c.isPlaying,
            durationMs = if (c.duration == androidx.media3.common.C.TIME_UNSET) (track?.durationMs ?: 0) else c.duration,
            artworkPath = track?.artworkPath
        )
        _positionMs.value = c.currentPosition.coerceAtLeast(0)
    }

    /** The SMART context for the current state of play. */
    fun playbackContext(): PlaybackContext {
        if (_repeatMode.value == Player.REPEAT_MODE_ONE) return PlaybackContext.REPEAT_ONE
        val ctx = queueStore.context
        if (ctx?.type == com.connor.music_player.data.QueueContextType.ALBUM && !_shuffle.value) {
            return PlaybackContext.OWN_ALBUM
        }
        return PlaybackContext.OTHER
    }

    fun updateReplayGain() {
        val c = _controller.value
        val id = c?.currentMediaItem?.mediaId ?: queueStore.currentId()
        val track = id?.let { trackFor(it) }
        val db = if (track == null) 0f else ReplayGain.effectiveGainDb(
            tags = track.replayGain,
            mode = settings.replayGainMode.value,
            context = playbackContext(),
            preampWithDb = settings.preampWithDb.value,
            preampWithoutDb = settings.preampWithoutDb.value
        )
        ReplayGainState.effectiveDb = db
        ReplayGainState.linearGain = ReplayGain.dbToLinear(db)
    }

    private fun startTicker() {
        ticker?.cancel()
        ticker = scope.launch {
            while (true) {
                val c = _controller.value
                if (c != null && c.isPlaying) {
                    _positionMs.value = c.currentPosition.coerceAtLeast(0)
                }
                delay(500)
            }
        }
    }

    companion object {
        private const val TAG = "PlayerConnection"

        /**
         * Positions past this count as mid-track: the previous button
         * rewinds to the start instead of stepping back a track. The
         * platform's own default maxSeekToPreviousPosition.
         */
        const val PREVIOUS_REWIND_THRESHOLD_MS = 3000L
    }
}
