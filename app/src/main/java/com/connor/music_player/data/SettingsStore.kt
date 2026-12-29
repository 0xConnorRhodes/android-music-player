package com.connor.music_player.data

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import com.connor.music_player.tags.ReplayGain
import com.connor.music_player.tags.ReplayGainMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** App-wide color theme. SYSTEM follows the device dark mode. */
enum class AppTheme { SYSTEM, DARK, LIGHT }

/** SharedPreferences-backed settings, Podcasts-store style. */
class SettingsStore(context: Context, cipher: SecretCipher = KeystoreCipher()) {
    private val prefs: SharedPreferences =
        context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val cipher = cipher

    /** Swipe down on the full player to dismiss it: commit distance in dp. */
    private val _dismissSwipeDp = MutableStateFlow(
        prefs.getInt(KEY_DISMISS_SWIPE_DP, DEFAULT_DISMISS_SWIPE_DP)
    )
    val dismissSwipeDp: StateFlow<Int> = _dismissSwipeDp
    fun setDismissSwipeDp(distanceDp: Int) {
        _dismissSwipeDp.value = distanceDp
        prefs.edit { putInt(KEY_DISMISS_SWIPE_DP, distanceDp) }
    }

    private val _replayGainMode = MutableStateFlow(
        runCatching {
            ReplayGainMode.valueOf(prefs.getString(KEY_RG_MODE, ReplayGainMode.SMART.name)!!)
        }.getOrDefault(ReplayGainMode.SMART)
    )
    val replayGainMode: StateFlow<ReplayGainMode> = _replayGainMode
    fun setReplayGainMode(mode: ReplayGainMode) {
        _replayGainMode.value = mode
        prefs.edit { putString(KEY_RG_MODE, mode.name) }
    }

    /** Preamp (dB) applied when a track has no ReplayGain tags. Default 0.
     *  Values are clamped to the preamp range on read and on write, so a
     *  stored value outside the range can never reach the slider or the
     *  gain path out of bounds. */
    private val _preampWithoutDb = MutableStateFlow(
        prefs.getFloat(KEY_PREAMP_WITHOUT, 0f)
            .coerceIn(ReplayGain.PREAMP_MIN_DB, ReplayGain.PREAMP_MAX_DB)
    )
    val preampWithoutDb: StateFlow<Float> = _preampWithoutDb
    fun setPreampWithoutDb(db: Float) {
        val clamped = db.coerceIn(ReplayGain.PREAMP_MIN_DB, ReplayGain.PREAMP_MAX_DB)
        _preampWithoutDb.value = clamped
        prefs.edit { putFloat(KEY_PREAMP_WITHOUT, clamped) }
    }

    private val _theme = MutableStateFlow(
        runCatching {
            AppTheme.valueOf(prefs.getString(KEY_THEME, AppTheme.SYSTEM.name)!!)
        }.getOrDefault(AppTheme.SYSTEM)
    )
    val theme: StateFlow<AppTheme> = _theme
    fun setTheme(theme: AppTheme) {
        _theme.value = theme
        prefs.edit { putString(KEY_THEME, theme.name) }
    }

    // ---- server settings, entered once in Settings -----------------------
    // The CouchDB connection: sync (playlists, the track catalog, the
    // now-playing document) runs only when all four fields are set. The
    // stored password is Keystore-encrypted; a value that fails to decrypt
    // (a restored-from-backup prefs file, a Keystore reset) reads as unset,
    // which just means sync stays off until it is entered again.
    private val _couchUrl = MutableStateFlow(prefs.getString(KEY_COUCH_URL, "").orEmpty())
    val couchUrl: StateFlow<String> = _couchUrl
    // The database name is part of the sync contract (CouchApi.DB_NAME,
    // shared with the web player), not a credential, so it starts
    // prefilled; the user can still change or clear it.
    private val _couchDbName = MutableStateFlow(prefs.getString(KEY_COUCH_DB, null) ?: DEFAULT_SYNC_DB)
    val couchDbName: StateFlow<String> = _couchDbName
    private val _couchUser = MutableStateFlow(prefs.getString(KEY_COUCH_USER, "").orEmpty())
    val couchUser: StateFlow<String> = _couchUser
    private val _couchPassword = MutableStateFlow(decryptSecret(prefs.getString(KEY_COUCH_PASSWORD, null)))
    val couchPassword: StateFlow<String> = _couchPassword

    /** True when sync has everything it needs. The sync gate reads this
     *  per call, so filling the fields in turns sync on without a process
     *  restart. */
    fun syncConfigured(): Boolean =
        _couchUrl.value.isNotBlank() && _couchDbName.value.isNotBlank() &&
            _couchUser.value.isNotBlank() && _couchPassword.value.isNotBlank()

    fun setCouchUrl(url: String) {
        _couchUrl.value = url.trim().trimEnd('/')
        prefs.edit { putString(KEY_COUCH_URL, _couchUrl.value) }
    }

    fun setCouchDbName(db: String) {
        _couchDbName.value = db.trim()
        prefs.edit { putString(KEY_COUCH_DB, _couchDbName.value) }
    }

    fun setCouchUser(user: String) {
        _couchUser.value = user.trim()
        prefs.edit { putString(KEY_COUCH_USER, _couchUser.value) }
    }

    fun setCouchPassword(password: String) {
        _couchPassword.value = password
        prefs.edit { putString(KEY_COUCH_PASSWORD, cipher.encrypt(password)) }
    }

    private fun decryptSecret(stored: String?): String {
        if (stored.isNullOrBlank()) return ""
        return runCatching { cipher.decrypt(stored) }.getOrDefault("")
    }

    /** Device name stamped on CouchDB documents this phone writes. */
    val deviceName: String
        get() = prefs.getString(KEY_DEVICE_NAME, null)
            ?: android.os.Build.MODEL?.takeIf { it.isNotBlank() }
            ?: "phone"

    fun setDeviceName(name: String) {
        prefs.edit { putString(KEY_DEVICE_NAME, name) }
    }

    // The music server (manifest, downloads, streaming) address and
    // bearer token, as reactive flows: the first-run gate reads them, so
    // saving the settings page turns the library on without a restart.
    // A stored token that fails to decrypt (restored prefs, Keystore
    // reset) reads as blank, which is just "not configured".
    private val _serverUrl = MutableStateFlow(prefs.getString("serverUrl", "").orEmpty())
    val serverUrl: StateFlow<String> = _serverUrl
    private val _serverToken = MutableStateFlow(decryptSecret(prefs.getString("serverToken", null)))
    val serverToken: StateFlow<String> = _serverToken

    /** True when the music server has both an address and a token. The
     *  catalog, downloads, and streaming all key on this. */
    fun serverConfigured(): Boolean =
        _serverUrl.value.isNotBlank() && _serverToken.value.isNotBlank()

    fun setServerUrl(url: String) {
        val v = url.trim().trimEnd('/')
        _serverUrl.value = v
        prefs.edit { putString("serverUrl", v) }
    }

    fun setServerToken(token: String) {
        _serverToken.value = token
        prefs.edit { putString("serverToken", cipher.encrypt(token)) }
    }

    // The agent (Ask agent) send endpoint: the same notes/send endpoint
    // the other apps' agent flows use. The token is Keystore-encrypted
    // like every other stored secret; a value that fails to decrypt
    // reads as unset, which just means the flow reports unconfigured.
    private val _agentUrl = MutableStateFlow(
        prefs.getString(KEY_AGENT_URL, "").orEmpty().trim().trimEnd('/')
    )
    val agentUrl: StateFlow<String> = _agentUrl
    private val _agentToken = MutableStateFlow(decryptSecret(prefs.getString(KEY_AGENT_TOKEN_ENC, null)))
    val agentToken: StateFlow<String> = _agentToken

    fun setAgentUrl(url: String) {
        _agentUrl.value = url.trim().trimEnd('/')
        prefs.edit { putString(KEY_AGENT_URL, _agentUrl.value) }
    }

    fun setAgentToken(token: String) {
        _agentToken.value = token
        prefs.edit { putString(KEY_AGENT_TOKEN_ENC, cipher.encrypt(token)) }
    }

    // --- Diagnostics logging (local-only telemetry) ---

    /** Gates everything the telemetry/logging code writes to disk
     *  (Telemetry). Default OFF; while off, no diagnostics file is
     *  written and the crash handler changes nothing. */
    private val _diagnosticsEnabled = MutableStateFlow(prefs.getBoolean(KEY_DIAGNOSTICS, false))
    val diagnosticsEnabled: StateFlow<Boolean> = _diagnosticsEnabled
    fun setDiagnosticsEnabled(enabled: Boolean) {
        _diagnosticsEnabled.value = enabled
        prefs.edit { putBoolean(KEY_DIAGNOSTICS, enabled) }
    }

    /** Download everything mode: every track in the catalog downloads
     *  during catalog sync. Reactive so list screens can respond (the
     *  Tracks tab hides its Downloaded only filter in this mode) without
     *  a restart. */
    private val _downloadEverything = MutableStateFlow(
        prefs.getBoolean("downloadEverything", false)
    )
    val downloadEverything: StateFlow<Boolean> = _downloadEverything
    fun setDownloadEverything(v: Boolean) {
        _downloadEverything.value = v
        prefs.edit { putBoolean("downloadEverything", v) }
    }
    var lowStorage: Boolean
        get() = prefs.getBoolean("lowStorage", false)
        set(v) { prefs.edit { putBoolean("lowStorage", v) } }

    // New downloads land on the removable SD card (the app's own
    // folder on the card, no storage permission needed) instead of
    // internal storage. Default off: downloads have always gone to
    // internal storage. Tracks already downloaded stay where they
    // are; turning this off affects only new downloads.
    private val _sdCardDownloads = MutableStateFlow(
        prefs.getBoolean(KEY_SD_CARD_DOWNLOADS, false)
    )
    val sdCardDownloads: StateFlow<Boolean> = _sdCardDownloads
    fun setSdCardDownloads(on: Boolean) {
        _sdCardDownloads.value = on
        prefs.edit { putBoolean(KEY_SD_CARD_DOWNLOADS, on) }
    }
    var cacheLimitMb: Int
        get() = prefs.getInt("cacheLimitMb", 300)
        set(v) { prefs.edit { putInt("cacheLimitMb", v) } }

    companion object {
        val DISMISS_SWIPE_OPTIONS = intArrayOf(50, 100, 150, 200)
        const val DEFAULT_DISMISS_SWIPE_DP = 150

        private const val KEY_DISMISS_SWIPE_DP = "dismissSwipeDp"
        private const val KEY_RG_MODE = "replayGainMode"
        private const val KEY_PREAMP_WITHOUT = "preampWithoutDb"
        private const val KEY_DEVICE_NAME = "deviceName"
        private const val KEY_DIAGNOSTICS = "diagnosticsEnabled"
        private const val KEY_THEME = "theme"
        private const val KEY_AGENT_URL = "agent_url"
        private const val KEY_AGENT_TOKEN_ENC = "agent_token_enc"
        const val DEFAULT_SYNC_DB = "infra-music_player"
        private const val KEY_COUCH_URL = "couchUrl"
        private const val KEY_COUCH_DB = "couchDbName"
        private const val KEY_COUCH_USER = "couchUser"
        private const val KEY_COUCH_PASSWORD = "couchPassword"
        private const val KEY_SD_CARD_DOWNLOADS = "sd_card_downloads"
    }
}
