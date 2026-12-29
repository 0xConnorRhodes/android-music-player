package com.connor.music_player.data

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/**
 * The storage-location decision: toggle state and card presence in,
 * chosen directory out. The card only wins when the toggle is on and
 * a card dir exists; everything else falls back to internal storage.
 */
class DownloadLocationTest {

    private val internal = File("/data/data/com.connor.music_player/files/downloads")
    private val card =
        File("/storage/0000-0000/Android/data/com.connor.music_player/files/downloads")

    @Test
    fun toggleOnWithCardPresentChoosesTheCard() {
        assertEquals(card, DownloadLocation.choose(true, card, internal))
    }

    @Test
    fun toggleOnWithoutCardFallsBackToInternalStorage() {
        assertEquals(internal, DownloadLocation.choose(true, null, internal))
    }

    @Test
    fun toggleOffChoosesInternalStorageEvenWithCard() {
        assertEquals(internal, DownloadLocation.choose(false, card, internal))
    }
}
