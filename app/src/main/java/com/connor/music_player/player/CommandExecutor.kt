package com.connor.music_player.player

import androidx.media3.common.Player
import com.connor.music_player.App
import com.connor.music_player.data.QueueContext
import com.connor.music_player.data.QueueContextType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** Outcome of one remote command: status is "started" or "failed". */
data class CommandResult(val status: String, val reason: String = "") {
    companion object {
        val STARTED = CommandResult("started")
        fun failed(reason: String) = CommandResult("failed", reason)
    }
}

/**
 * Executes a verified remote command (the cmd object of a signed push)
 * against the player and stores. Runs in whatever process the push woke:
 * the Application and its stores already exist; the controller connects
 * on demand. Playlist *edits* never arrive here - those are CouchDB
 * writes the agent makes directly; only playback and queue commands do.
 */
object CommandExecutor {

    /**
     * The MediaController is bound to the main looper, and Media3 throws
     * "called from a wrong thread" for controller calls from anywhere
     * else (found by the push spike: every direct in-process attempt
     * failed on exactly this). The whole dispatch therefore runs on the
     * main dispatcher; the awaits suspend rather than block.
     */
    suspend fun execute(app: App, cmd: JSONObject): CommandResult =
        withContext(Dispatchers.Main) { executeOnMain(app, cmd) }

    private suspend fun executeOnMain(app: App, cmd: JSONObject): CommandResult {
        val action = cmd.optString("action", "")
        return try {
            when (action) {
                "play_track" -> playTrack(app, cmd)
                "play_playlist" -> playPlaylist(app, cmd)
                "play_album" -> playAlbum(app, cmd)
                "play_artist" -> playArtist(app, cmd)
                "pause" -> transport(app) { it.pause() }
                "resume" -> {
                    PlaybackService.startForCommand(app)
                    transport(app) { it.resume() }
                }
                "next" -> transport(app) { it.next() }
                "previous" -> transport(app) { it.previous() }
                "stop" -> transport(app) { it.stopPlayback() }
                "queue_play_next" -> queueEdit(app, cmd) { player, id -> player.queuePlayNext(id) }
                "queue_play_last" -> queueEdit(app, cmd) { player, id -> player.queuePlayLast(id) }
                "queue_remove" -> {
                    if (!app.player.awaitReady()) return CommandResult.failed("player unavailable")
                    val index = cmd.optInt("index", -1)
                    if (index < 0) return CommandResult.failed("missing queue index")
                    app.player.queueRemoveAt(index)
                    CommandResult.STARTED
                }
                "queue_move" -> {
                    if (!app.player.awaitReady()) return CommandResult.failed("player unavailable")
                    val from = cmd.optInt("from", -1)
                    val to = cmd.optInt("to", -1)
                    if (from < 0 || to < 0) return CommandResult.failed("missing from/to")
                    app.player.queueMove(from, to)
                    CommandResult.STARTED
                }
                "queue_clear" -> {
                    if (!app.player.awaitReady()) return CommandResult.failed("player unavailable")
                    app.player.queueClear()
                    CommandResult.STARTED
                }
                "set_repeat" -> {
                    if (!app.player.awaitReady()) return CommandResult.failed("player unavailable")
                    val mode = when (cmd.optString("mode")) {
                        "one" -> Player.REPEAT_MODE_ONE
                        "all" -> Player.REPEAT_MODE_ALL
                        "off" -> Player.REPEAT_MODE_OFF
                        else -> return CommandResult.failed("unknown repeat mode")
                    }
                    app.player.setRepeatMode(mode)
                    CommandResult.STARTED
                }
                "set_shuffle" -> {
                    if (!app.player.awaitReady()) return CommandResult.failed("player unavailable")
                    app.player.setShuffle(cmd.optBoolean("enabled", false))
                    CommandResult.STARTED
                }
                else -> CommandResult.failed("unknown action: $action")
            }
        } catch (e: Exception) {
            CommandResult.failed(e.message ?: "command failed")
        }
    }

    private suspend fun playAndConfirm(
        app: App,
        ids: List<String>,
        startIndex: Int,
        context: QueueContext
    ): CommandResult {
        if (ids.isEmpty()) return CommandResult.failed("nothing to play")
        // Pre-start the service in foreground mode: from a background
        // state ExoPlayer's audio-focus request is denied and playback
        // silently never begins (v1 spike finding).
        PlaybackService.startForCommand(app)
        if (!app.player.awaitReady()) return CommandResult.failed("player unavailable")
        app.player.playQueue(ids, startIndex, context)
        // 4s is generous for a local file start; the focus-denied case
        // (the usual background failure) settles as paused almost
        // immediately, so a shorter wait mostly cuts fallback latency.
        return if (app.player.awaitPlaying(4_000)) {
            CommandResult.STARTED
        } else {
            CommandResult.failed("playback did not start")
        }
    }

    private suspend fun playTrack(app: App, cmd: JSONObject): CommandResult {
        val relPath = cmd.optString("relPath", "")
        val track = app.library.track(relPath)
            ?: return CommandResult.failed("track not in library: $relPath")
        // A bare track command plays the track inside its album context.
        val albumTracks = app.library.albumTracks(track.albumArtist, track.album)
        val ids = albumTracks.map { it.relPath }
        val start = ids.indexOf(relPath).coerceAtLeast(0)
        return playAndConfirm(
            app, ids, start,
            QueueContext(QueueContextType.ALBUM, track.album, track.albumArtist + "|" + track.album)
        )
    }

    private suspend fun playPlaylist(app: App, cmd: JSONObject): CommandResult {
        val playlistId = cmd.optString("playlistId", "")
        val playlist = app.playlists.byId(playlistId)
            ?: return CommandResult.failed("unknown playlist: $playlistId")
        val ids = playlist.trackIds.filter { app.library.track(it) != null }
        if (ids.isEmpty()) return CommandResult.failed("playlist is empty")
        return playAndConfirm(
            app, ids, 0,
            QueueContext(QueueContextType.PLAYLIST, playlist.name, playlist.id)
        )
    }

    private suspend fun playAlbum(app: App, cmd: JSONObject): CommandResult {
        val artist = cmd.optString("artist", "")
        val album = cmd.optString("album", "")
        val tracks = app.library.albumTracks(artist, album)
        if (tracks.isEmpty()) return CommandResult.failed("album not in library: $artist / $album")
        return playAndConfirm(
            app, tracks.map { it.relPath }, 0,
            QueueContext(QueueContextType.ALBUM, album, "$artist|$album")
        )
    }

    private suspend fun playArtist(app: App, cmd: JSONObject): CommandResult {
        val artist = cmd.optString("artist", "")
        val tracks = app.library.artistTracks(artist)
        if (tracks.isEmpty()) return CommandResult.failed("artist not in library: $artist")
        return playAndConfirm(
            app, tracks.map { it.relPath }, 0,
            QueueContext(QueueContextType.ARTIST, artist, artist)
        )
    }

    private suspend fun transport(app: App, op: (PlayerConnection) -> Unit): CommandResult {
        if (!app.player.awaitReady()) return CommandResult.failed("player unavailable")
        op(app.player)
        return CommandResult.STARTED
    }

    private suspend fun queueEdit(
        app: App,
        cmd: JSONObject,
        op: (PlayerConnection, String) -> Unit
    ): CommandResult {
        val relPath = cmd.optString("relPath", "")
        if (app.library.track(relPath) == null) {
            return CommandResult.failed("track not in library: $relPath")
        }
        if (!app.player.awaitReady()) return CommandResult.failed("player unavailable")
        op(app.player, relPath)
        return CommandResult.STARTED
    }
}
