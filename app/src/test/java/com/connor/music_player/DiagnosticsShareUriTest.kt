package com.connor.music_player

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.core.content.FileProvider
import androidx.test.core.app.ApplicationProvider
import com.connor.music_player.telemetry.Telemetry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** Share diagnostics resolves FileProvider URIs for the real
 *  telemetry and crash file locations, exactly the way the
 *  SettingsScreen handler does. Regression: diagnostics_paths.xml
 *  once declared last_crash.json itself as a root, so FileProvider
 *  took path.substring(root.length() + 1) on a path equal to the
 *  root and threw StringIndexOutOfBoundsException (length=78,
 *  index=79) on the Pixel 8a the moment Share diagnostics ran.
 *  Roots must be ancestor directories of the shared files.
 *
 *  Both locations resolve in one test method: FileProvider caches
 *  its parsed roots statically per authority, which cannot follow
 *  Robolectric's per-method tmp dirs. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class DiagnosticsShareUriTest {

    private fun context(): Context = ApplicationProvider.getApplicationContext()

    private fun writeDiagnostics(dir: File) {
        File(dir, "telemetry").mkdirs()
        File(dir, "telemetry/events.jsonl").writeText("""{"type":"t"}""")
        File(dir, "telemetry/events.1.jsonl").writeText("""{"type":"r"}""")
        File(dir, "last_crash.json").writeText("""{"type":"crash"}""")
    }

    private fun shareUris(dir: File): List<Uri> {
        val files = Telemetry.shareableDiagnosticsFiles(dir)
        assertEquals(3, files.size.toLong())
        return files.map { file ->
            FileProvider.getUriForFile(
                context(),
                context().packageName + ".diagnosticsprovider",
                file,
            )
        }
    }

    @Test
    fun shareUrisResolveForRealDiagnosticsLocations() {
        // What the handler passes on a device where the external
        // files dir is available, as on the Pixel 8a.
        val external = context().getExternalFilesDir(null)!!
        writeDiagnostics(external)
        val uris = shareUris(external)
        for (uri in uris) {
            assertTrue("no content scheme: $uri", uri.scheme == "content")
            assertTrue("empty path: $uri", uri.path!!.length > 1)
        }
        assertTrue(uris.any { it.path!!.endsWith("/last_crash.json") })
        assertTrue(uris.any { it.path!!.endsWith("/telemetry/events.jsonl") })

        // The internal fallback when external storage is unavailable.
        val internal = context().filesDir
        writeDiagnostics(internal)
        shareUris(internal)
    }
}
