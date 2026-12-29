package com.connor.music_player.data

import android.content.Context
import android.os.storage.StorageManager
import java.io.File

/**
 * Where new downloads are written.
 *
 * Internal storage means the app's downloads folder (files/downloads),
 * the same place downloads have always landed. When the SD card toggle
 * is on and the device has a removable volume, new downloads land in
 * the app's own downloads folder on that volume
 * (Android/data/<pkg>/files/downloads on the card), which needs no
 * storage permission. Files already downloaded stay where they are; a
 * library can hold tracks in both locations.
 */
object DownloadLocation {

    /**
     * The storage-location decision, shared by the download store and
     * the Settings summary: toggle state and card presence in, chosen
     * directory out. The card wins only when the toggle is on and a
     * card dir exists; otherwise downloads fall back to internal
     * storage.
     */
    fun choose(
        sdCardDownloads: Boolean,
        cardDir: File?,
        internalDir: File,
    ): File = if (sdCardDownloads && cardDir != null) cardDir else internalDir

    /**
     * The app's files directory on a removable volume, or null when no
     * removable volume is mounted. The removable check goes through
     * StorageManager so an emulated or USB volume counts and the
     * primary external storage never does.
     */
    fun cardRoot(context: Context): File? {
        val dirs = runCatching { context.getExternalFilesDirs(null) }.getOrNull()
            ?: return null
        val sm = context.getSystemService(StorageManager::class.java)
        for (dir in dirs) {
            if (dir == null) continue
            val removable = runCatching { sm?.getStorageVolume(dir)?.isRemovable }
                .getOrNull()
            if (removable != true) continue
            // getExternalFilesDirs usually creates the directory; a
            // card inserted since the last call may not have it yet.
            val ready = runCatching { dir.isDirectory || dir.mkdirs() }
                .getOrDefault(false) && dir.isDirectory
            if (ready) return dir
        }
        return null
    }
}
