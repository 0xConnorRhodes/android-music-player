package com.connor.music_player

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The folder era is over: the catalog is the server manifest and audio
 * lives in app-private storage or streams from the server. This test
 * pins that removal - if folder-picker or shared-folder access code
 * ever returns under the app sources or the dependency list, these
 * assertions fail the build before it ships. Every forbidden symbol
 * was load-bearing in the removed implementation: the tree picker
 * contract, the persisted grant, the prefs keys that pointed at it,
 * and the document-file dependency that backed the walk.
 */
class NoFolderAccessTest {

    private val forbidden = listOf(
        "OpenDocumentTree",
        "ACTION_OPEN_DOCUMENT",
        "takePersistableUriPermission",
        "persistedUriPermissions",
        "DocumentFile",
        "documentfile",
        "musicRoot",
        "MusicRoot",
        "openDocumentTree",
    )

    private val roots = listOf(
        File("src/main"),
        File("../app/build.gradle.kts"),
        File("../build.gradle.kts"),
        File("../settings.gradle.kts"),
    )

    @Test
    fun noFolderPickerOrSharedFolderCodeAnywhere() {
        val sourceFiles = roots.first().walkTopDown()
            .filter { it.isFile && it.extension in setOf("kt", "java", "xml") }
            .toList()
        assertTrue("source scan found nothing; the layout changed", sourceFiles.size > 20)
        val buildFiles = roots.drop(1).filter { it.isFile }
        assertTrue("build files missing; the layout changed", buildFiles.size >= 2)
        for (file in sourceFiles + buildFiles) {
            val text = file.readText()
            for (needle in forbidden) {
                assertTrue(
                    "$file mentions \"$needle\": folder access code has returned",
                    !text.contains(needle)
                )
            }
        }
    }
}
