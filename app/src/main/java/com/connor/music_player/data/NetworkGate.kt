package com.connor.music_player.data

import android.net.NetworkCapabilities

/**
 * The Wi-Fi-only rule for background music data (Connor, 2026-12-22:
 * the app used 2.72 GB of mobile data in one cycle, nearly all of it
 * the fresh-install full-catalog download). Background downloads run
 * only on an unmetered connection: Wi-Fi in practice. Playing a track
 * over the network when it is not downloaded is Connor's own action
 * in the moment and is NOT gated here.
 *
 * Brought over from sess-8ee962e91b8a (branch
 * native/music-wifi-only-sync, commit 54a6a4f), where the rule gated
 * the whole sync pass. In the queue rebuild the rule lives on the
 * download queue instead: a queued record waits for Wi-Fi, with a
 * per-record "download now" override.
 */
object NetworkGate {

    /** Pure form, for tests: background music data needs a connection
     *  that is up and unmetered. Anything else waits for Wi-Fi. */
    fun allowsBackgroundData(connected: Boolean, unmetered: Boolean): Boolean =
        connected && unmetered

    /** Android form: INTERNET capability present, the NOT_METERED
     *  capability present, and the system does not report the active
     *  network as metered. All three must agree it is unmetered. */
    fun allowsBackgroundData(capabilities: NetworkCapabilities?, metered: Boolean): Boolean {
        if (capabilities == null) return false
        val unmetered = capabilities.hasCapability(
            NetworkCapabilities.NET_CAPABILITY_NOT_METERED
        ) && !metered
        return allowsBackgroundData(
            connected = capabilities.hasCapability(
                NetworkCapabilities.NET_CAPABILITY_INTERNET
            ),
            unmetered = unmetered
        )
    }
}
