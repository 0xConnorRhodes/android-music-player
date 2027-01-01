package com.connor.music_player.data

import android.content.Context
import android.os.Build
import android.util.Log
import okhttp3.OkHttpClient
import org.conscrypt.Conscrypt
import java.io.InputStream
import java.security.KeyStore
import java.security.Provider
import java.security.Security
import java.security.cert.CertificateFactory
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/**
 * Modern TLS for the API 24 floor (Android 7): the Conscrypt provider as
 * the process-wide TLS implementation, and a trust manager built from the
 * bundled Mozilla root CA set (assets/cacert.pem).
 *
 * Two independent gaps make this necessary on Android 7, and both must be
 * fixed for a connection to work: the platform TLS stack cannot negotiate
 * current ECDSA server certificates (the handshake dies before any HTTP),
 * and the platform root store shipped with Android 7 lacks the current
 * generation of roots. Conscrypt alone fixes only the first; the trust
 * manager must come from the bundled roots.
 *
 * Gated by Android version: on API 29 and above neither piece is applied,
 * so the platform TLS stack and platform root store stay exactly as they
 * are, and a modern device is unaffected beyond APK size. Below API 29
 * both are installed.
 *
 * The app talks HTTPS three ways: OkHttp clients ([ConnectionTest],
 * [AgentSend], the sync engine's CouchDB client) get the bundled factory
 * through [configure]; everything riding HttpsURLConnection (the music
 * server API in MusicServerClient, the player's stream data source) gets
 * it as the process default set in [install]. Hostname verification is
 * touched nowhere in either path; nothing here accepts all certificates
 * or names.
 *
 * See docs/bundled-tls-roots.md for where the bundle comes from and how
 * to refresh it.
 */
object Tls {

    private const val TAG = "Tls"
    private const val ROOTS_ASSET = "cacert.pem"
    private const val PROVIDER_NAME = "Conscrypt"

    /** API 29+ (Android 10) keeps the platform TLS stack untouched. */
    private const val PLATFORM_STACK_MIN_API = 29

    @Volatile private var socketFactory: SSLSocketFactory? = null
    @Volatile private var trustManager: X509TrustManager? = null

    /**
     * Below API 29: insert Conscrypt ahead of every platform provider and
     * build the bundled-roots trust manager. Call once from
     * Application.onCreate, before any network code runs, so every
     * connection in the process picks it up. Never throws: a failed setup
     * logs and leaves the platform stack in place. On API 29+ this
     * returns immediately and the platform stack stays exactly as it is.
     */
    fun install(context: Context) {
        if (Build.VERSION.SDK_INT >= PLATFORM_STACK_MIN_API) return
        try {
            insertConscryptProvider()
            context.applicationContext.assets.open(ROOTS_ASSET).use { stream ->
                val tm = bundledRootsTrustManager(stream)
                val ctx = SSLContext.getInstance("TLS")
                ctx.init(null, arrayOf(tm), null)
                trustManager = tm
                socketFactory = ctx.socketFactory
                // The HttpURLConnection-based clients do not go through
                // OkHttp, so they need the process default; the default
                // hostname verifier stays active.
                HttpsURLConnection.setDefaultSSLSocketFactory(ctx.socketFactory)
            }
            Log.i(TAG, "TLS ready: $PROVIDER_NAME provider active, bundled CA roots loaded")
        } catch (t: Throwable) {
            // Startup must not depend on the TLS setup succeeding: on
            // devices where the platform stack works, the app still
            // connects without it.
            Log.w(TAG, "bundled TLS setup failed; keeping the platform stack", t)
        }
    }

    private fun insertConscryptProvider() {
        if (Security.getProvider(PROVIDER_NAME) != null) return
        val provider: Provider = Conscrypt.newProvider()
        Security.insertProviderAt(provider, 1)
    }

    /**
     * Point an OkHttp builder at the bundled-roots socket factory. OkHttp's
     * own default hostname verifier stays active; nothing here relaxes
     * verification. A no-op when [install] failed.
     */
    fun configure(builder: OkHttpClient.Builder) {
        val sf = socketFactory ?: return
        val tm = trustManager ?: return
        builder.sslSocketFactory(sf, tm)
    }
}

/**
 * The trust manager for the PEM bundle: parse every certificate into a
 * KeyStore of trusted roots, then take the platform X509TrustManager for
 * it (with Conscrypt installed this is Conscrypt's implementation, so
 * chain building uses it too). Kept free of Android types so the unit
 * test can run it on the JVM.
 */
internal fun bundledRootsTrustManager(
    pem: InputStream,
    factory: CertificateFactory = CertificateFactory.getInstance("X.509"),
): X509TrustManager {
    val certs = factory.generateCertificates(pem)
    require(certs.isNotEmpty()) { "no certificates in the bundled CA roots" }
    val store = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
        load(null, null)
        certs.forEachIndexed { i, cert ->
            setEntry("root$i", KeyStore.TrustedCertificateEntry(cert), null)
        }
    }
    val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
    tmf.init(store)
    return tmf.trustManagers.first { it is X509TrustManager } as X509TrustManager
}
