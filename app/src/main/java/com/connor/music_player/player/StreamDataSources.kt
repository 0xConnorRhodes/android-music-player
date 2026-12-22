package com.connor.music_player.player

import android.content.Context
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.TransferListener
import com.connor.music_player.App
import com.connor.music_player.data.DownloadStore
import com.connor.music_player.data.audioRelPathFromUrl
import kotlinx.coroutines.launch
import java.io.File
import java.io.OutputStream

/**
 * The data source for server audio streams: authenticated with the
 * music server token (read fresh per source, so a settings change
 * applies at the next track load), and writing through to the rolling
 * stream cache. A captured file promotes to the cache only when the
 * full response length arrived, so an interrupted stream can never
 * leave a truncated file that reads as cached; partial captures are
 * discarded (the next play captures again).
 *
 * Media items never point here when a cached copy exists already:
 * playback resolution prefers the download, then the cache file, and
 * streams only what is missing (PlayerConnection).
 */
@UnstableApi
class CachingServerDataSource(
    private val store: DownloadStore,
    private val onCached: (relPath: String, file: File) -> Unit
) : BaseDataSource(/* isNetwork = */ true) {

    private var upstream: DefaultHttpDataSource? = null
    private var relPath: String? = null
    private var cacheFile: File? = null
    private var partFile: File? = null
    private var sink: OutputStream? = null
    private var bytesWritten = 0L
    private var contentLength = C.LENGTH_UNSET.toLong()

    private val upstreamListener = object : TransferListener {
        override fun onTransferInitializing(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {
            transferInitializing(dataSpec)
        }
        override fun onTransferStart(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {
            transferStarted(dataSpec)
        }
        override fun onBytesTransferred(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean, bytesTransferred: Int) {
            bytesTransferred(bytesTransferred)
        }
        override fun onTransferEnd(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {
            transferEnded()
        }
    }

    override fun open(dataSpec: DataSpec): Long {
        val path = audioRelPathFromUrl(dataSpec.uri.toString())
            ?: throw java.io.IOException("Not a server audio URL: ${dataSpec.uri}")
        relPath = path
        // The token is read per open: a token saved after the player
        // process started still authenticates the next track.
        val token = App.get().settings.serverToken.value
        val h = DefaultHttpDataSource.Factory()
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(15_000)
            .setReadTimeoutMs(30_000)
            .setDefaultRequestProperties(mapOf("Authorization" to "Bearer $token"))
            .createDataSource()
        h.addTransferListener(upstreamListener)
        upstream = h
        val opened = h.open(dataSpec)
        val responseLength = h.responseHeaders["Content-Length"]?.firstOrNull()?.toLongOrNull()
        contentLength = if (dataSpec.length != C.LENGTH_UNSET.toLong()) dataSpec.length
        else responseLength ?: C.LENGTH_UNSET.toLong()
        // Capture whole-file reads only: from position 0, and with a
        // known total length to compare against.
        if (dataSpec.position == 0L &&
            contentLength != C.LENGTH_UNSET.toLong() && contentLength > 0 &&
            (dataSpec.length == C.LENGTH_UNSET.toLong() || dataSpec.length == contentLength) &&
            !store.cacheFileFor(path).exists()
        ) {
            cacheFile = store.cacheFileFor(path)
            cacheFile!!.parentFile?.mkdirs()
            partFile = File(cacheFile!!.path + ".part")
            sink = partFile!!.outputStream()
            bytesWritten = 0
        }
        return opened
    }

    override fun read(buffer: ByteArray, offset: Int, readLength: Int): Int {
        val n = checkNotNull(upstream).read(buffer, offset, readLength)
        if (n > 0) {
            sink?.let {
                it.write(buffer, offset, n)
                bytesWritten += n
            }
        }
        return n
    }

    override fun getUri(): android.net.Uri? = upstream?.uri

    override fun close() {
        val u = upstream
        upstream = null
        val out = sink
        sink = null
        val part = partFile
        partFile = null
        val cache = cacheFile
        cacheFile = null
        val path = relPath
        relPath = null
        var failure: Exception? = null
        try {
            u?.close()
        } catch (e: Exception) {
            failure = e
        }
        try {
            out?.flush()
            out?.close()
        } catch (_: Exception) {}
        if (part != null && cache != null && path != null) {
            val complete = contentLength != C.LENGTH_UNSET.toLong() && bytesWritten == contentLength
            if (complete && part.renameTo(cache)) {
                onCached(path, cache)
            } else {
                part.delete()
            }
        }
        contentLength = C.LENGTH_UNSET.toLong()
        bytesWritten = 0
        failure?.let { throw it }
    }
}

/** Factory producing the authenticated, cache-writing server data
 *  source. PlaybackService wires it under DefaultDataSource, which
 *  keeps handling file URIs (downloads and cached tracks) itself. */
@UnstableApi
class ServerStreamDataSourceFactory(private val context: Context) : DataSource.Factory {
    override fun createDataSource(): DataSource =
        CachingServerDataSource(DownloadStore(context)) { relPath, file ->
            App.get().applicationScope.launch {
                App.get().library.applyReplayGainFromFile(relPath, file)
            }
        }
}

/** Playback data sources: file URIs (downloads, cached tracks) through
 *  the platform file source, server audio URLs through the caching
 *  authenticated source above. */
@UnstableApi
class PlayerDataSourceFactory(private val context: Context) : DataSource.Factory {
    private val delegate = DefaultDataSource.Factory(
        context, ServerStreamDataSourceFactory(context)
    )

    override fun createDataSource(): DataSource = delegate.createDataSource()
}
