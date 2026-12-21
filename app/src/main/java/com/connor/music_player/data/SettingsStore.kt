package com.connor.music_player.data

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import com.connor.music_player.tags.ReplayGainMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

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

    /** Preamp (dB) added when a ReplayGain gain exists. Default 0. */
    private val _preampWithDb = MutableStateFlow(prefs.getFloat(KEY_PREAMP_WITH, 0f))
    val preampWithDb: StateFlow<Float> = _preampWithDb
    fun setPreampWithDb(db: Float) {
        _preampWithDb.value = db
        prefs.edit { putFloat(KEY_PREAMP_WITH, db) }
    }

    /** Preamp (dB) applied when a track has no ReplayGain tags. Default 0. */
    private val _preampWithoutDb = MutableStateFlow(prefs.getFloat(KEY_PREAMP_WITHOUT, 0f))
    val preampWithoutDb: StateFlow<Float> = _preampWithoutDb
    fun setPreampWithoutDb(db: Float) {
        _preampWithoutDb.value = db
        prefs.edit { putFloat(KEY_PREAMP_WITHOUT, db) }
    }

    /**
     * The music folder the user picked with the system folder picker
     * (ACTION_OPEN_DOCUMENT_TREE), as a persisted tree URI string, with
     * its display name alongside. v1 read a raw file path under
     * all-files access instead; a path cannot be converted into a SAF
     * grant, so an upgraded install has no URI here until the user
     * picks the folder once - the UI prompts for exactly that.
     */
    private val _musicRootUri = MutableStateFlow(prefs.getString(KEY_MUSIC_ROOT_URI, null))
    val musicRootUri: StateFlow<String?> = _musicRootUri

    private val _musicRootName = MutableStateFlow(
        prefs.getString(KEY_MUSIC_ROOT_NAME, null) ?: ""
    )
    val musicRootName: StateFlow<String> = _musicRootName

    fun setMusicRoot(treeUri: String, displayName: String) {
        _musicRootUri.value = treeUri
        _musicRootName.value = displayName
        prefs.edit {
            putString(KEY_MUSIC_ROOT_URI, treeUri)
            putString(KEY_MUSIC_ROOT_NAME, displayName)
        }
    }

    /** v1's raw-path setting, kept readable for the upgrade path only. */
    val legacyMusicRootPath: String?
        get() = prefs.getString(KEY_MUSIC_ROOT, null)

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

    var serverUrl: String
        get() = prefs.getString("serverUrl", "") ?: ""
        set(v) { prefs.edit { putString("serverUrl", v) } }
    var serverToken: String
        get() = decryptSecret(prefs.getString("serverToken", null))
        set(v) { prefs.edit { putString("serverToken", cipher.encrypt(v)) } }
    var downloadEverything: Boolean
        get() = prefs.getBoolean("downloadEverything", false)
        set(v) { prefs.edit { putBoolean("downloadEverything", v) } }
    var lowStorage: Boolean
        get() = prefs.getBoolean("lowStorage", false)
        set(v) { prefs.edit { putBoolean("lowStorage", v) } }
    var cacheLimitMb: Int
        get() = prefs.getInt("cacheLimitMb", 300)
        set(v) { prefs.edit { putInt("cacheLimitMb", v) } }

    companion object {
        val DISMISS_SWIPE_OPTIONS = intArrayOf(50, 100, 150, 200)
        const val DEFAULT_DISMISS_SWIPE_DP = 150

        private const val KEY_DISMISS_SWIPE_DP = "dismissSwipeDp"
        private const val KEY_RG_MODE = "replayGainMode"
        private const val KEY_PREAMP_WITH = "preampWithDb"
        private const val KEY_PREAMP_WITHOUT = "preampWithoutDb"
        private const val KEY_MUSIC_ROOT = "musicRootPath"
        private const val KEY_MUSIC_ROOT_URI = "musicRootUri"
        private const val KEY_MUSIC_ROOT_NAME = "musicRootName"
        private const val KEY_DEVICE_NAME = "deviceName"
        const val DEFAULT_SYNC_DB = "infra-music_player"
        private const val KEY_COUCH_URL = "couchUrl"
        private const val KEY_COUCH_DB = "couchDbName"
        private const val KEY_COUCH_USER = "couchUser"
        private const val KEY_COUCH_PASSWORD = "couchPassword"
    }
}
