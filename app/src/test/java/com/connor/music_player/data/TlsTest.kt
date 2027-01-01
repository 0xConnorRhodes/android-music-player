package com.connor.music_player.data

import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.Base64
import javax.net.ssl.X509TrustManager

/**
 * The bundled Mozilla root CA set (app/src/main/assets/cacert.pem) parses
 * into a working trust manager and carries the current generation of
 * roots. This is the refresh guard from docs/bundled-tls-roots.md: a
 * stale, empty, or truncated asset fails here.
 */
class TlsTest {

    private fun rootsFile(): File =
        listOf("app/src/main/assets/cacert.pem", "src/main/assets/cacert.pem")
            .map(::File)
            .first { it.isFile }

    private fun trustManagerOver(certs: List<X509Certificate>): X509TrustManager {
        val pem = ByteArrayOutputStream().also { out ->
            val b64 = Base64.getMimeEncoder(64, "\n".toByteArray())
            for (cert in certs) {
                out.write("-----BEGIN CERTIFICATE-----\n".toByteArray())
                out.write(b64.encode(cert.encoded))
                out.write("\n-----END CERTIFICATE-----\n\n".toByteArray())
            }
        }.toByteArray()
        return bundledRootsTrustManager(pem.inputStream(), jvmCertFactory())
    }

    /** The plain JDK X.509 factory. Robolectric's earlier tests in the
     *  same JVM leave Android-flavored providers registered, whose PEM
     *  parsing returns zero certificates; naming the provider makes the
     *  test deterministic regardless of test order. */
    private fun jvmCertFactory() = CertificateFactory.getInstance("X.509", "SUN")

    @Test
    fun bundledRootsParseIntoATrustManager() {
        val file = rootsFile()
        val certs = CertificateFactory.getInstance("X.509", "SUN")
            .generateCertificates(file.inputStream())
            .map { it as X509Certificate }
        assertTrue("expected a real CA bundle, found ${certs.size} certificates", certs.size > 100)
        val tm = bundledRootsTrustManager(file.inputStream(), jvmCertFactory())
        assertTrue(tm is X509TrustManager)

        val subjects = certs.map { it.subjectX500Principal.name }
        // Android 7's platform store misses exactly these; the bundle must
        // keep carrying them.
        assertTrue("ISRG Root X1 missing from the bundle", subjects.any { "ISRG Root X1" in it })
        assertTrue("no Google Trust Services root in the bundle", subjects.any { "GTS Root R" in it })
    }

    @Test
    fun trustManagerTrustsOnlyWhatTheBundleContains() {
        val file = rootsFile()
        val all = CertificateFactory.getInstance("X.509", "SUN")
            .generateCertificates(file.inputStream())
            .map { it as X509Certificate }
        val isrg = all.first { "ISRG Root X1" in it.subjectX500Principal.name }

        // The full bundle trusts its own root: the anchor validates as the
        // leaf of its own chain.
        bundledRootsTrustManager(file.inputStream(), jvmCertFactory())
            .checkServerTrusted(arrayOf(isrg), isrg.publicKey.algorithm)

        // A store that excludes the root refuses exactly that root, so the
        // manager really gates trust on the bundled set.
        val withoutIsrg = trustManagerOver(all.filter { it != isrg })
        try {
            withoutIsrg.checkServerTrusted(arrayOf(isrg), isrg.publicKey.algorithm)
            fail("a root absent from the store must not validate")
        } catch (_: CertificateException) {
            // expected
        }
    }
}
