package com.connor.music_player.data

import org.json.JSONObject

/**
 * Settings import: a settings bundle is a small JSON file with this
 * app's server values, so first setup is one file open and one
 * approval tap instead of typing each value by hand. The file lives
 * in the synced settings folder and carries only the values the
 * settings page itself stores.
 *
 * Format (generic across apps, version 1):
 *
 *     {
 *       "appId": "com.connor.music_player",
 *       "formatVersion": 1,
 *       "fields": { "Server URL": "https://…", … }
 *     }
 *
 * Field keys are the settings-page field names, the same names the
 * app's Bitwarden item uses. A bundle for another app is rejected
 * outright: importing the wrong app's file would silently write
 * nonsense into the sync section.
 */
data class ImportBundle(
    val appId: String,
    val formatVersion: Int,
    val fields: Map<String, String>,
)

/** The file exists but is not a readable settings bundle. */
class InvalidBundleException(message: String) : Exception(message)

/** The bundle parses but belongs to a different app. */
class WrongAppException(val bundleAppId: String) : Exception(
    "This settings file is for $bundleAppId, not for this app."
)

object SettingsImport {

    const val FORMAT_VERSION = 1
    const val APP_ID = "com.connor.music_player"

    /** The settings-page fields this app consumes, grouped by the
     *  settings section each one belongs to. The import summary and
     *  the post-import connection probe are driven from this. */
    val FIELD_SECTIONS: Map<String, String> = mapOf(
        "Server URL" to "Playback sync",
        "Database" to "Playback sync",
        "Username" to "Playback sync",
        "Password" to "Playback sync",
        "Music server URL" to "Server",
        "Music server token" to "Server",
        "Agent endpoint URL" to "Ask agent",
        "Agent token" to "Ask agent",
        "Diagnostics enabled" to "Local diagnostics",
        "Download to SD card" to "Downloads",
    )

    /** Parses and validates bundle text. Throws [WrongAppException]
     *  for another app's bundle, [InvalidBundleException] for
     *  anything that is not a version-1 bundle at all. */
    fun parse(text: String): ImportBundle {
        val root = try {
            JSONObject(text)
        } catch (e: Exception) {
            throw InvalidBundleException("Not a settings file: $e")
        }
        val appId = root.optString("appId", "")
        if (appId.isEmpty()) {
            throw InvalidBundleException("The settings file has no appId.")
        }
        if (appId != APP_ID) throw WrongAppException(appId)
        val version = root.optInt("formatVersion", -1)
        if (version != FORMAT_VERSION) {
            throw InvalidBundleException(
                "Unsupported settings format version: $version"
            )
        }
        val fieldsJson = root.optJSONObject("fields")
            ?: throw InvalidBundleException("The settings file has no fields object.")
        val fields = LinkedHashMap<String, String>()
        for (key in fieldsJson.keys()) {
            when (val value = fieldsJson.get(key)) {
                is String -> fields[key] = value
                is Boolean -> fields[key] = value.toString()
                is Int -> fields[key] = value.toString()
                is Long -> fields[key] = value.toString()
                is Double -> fields[key] = value.toString()
                else -> throw InvalidBundleException(
                    "Field \"$key\" is not a simple value."
                )
            }
        }
        return ImportBundle(appId, version, fields)
    }

    /** Writes the bundle's known fields through the same store methods
     *  the settings page uses (the password and the music server token
     *  land Keystore-encrypted through it), and returns the applied
     *  field names. Unknown fields are skipped. Secrets never pass
     *  through any visible state: the section UI shows field names
     *  only. */
    fun apply(bundle: ImportBundle, store: SettingsStore): List<String> {
        val applied = mutableListOf<String>()
        for ((name, value) in bundle.fields) {
            when (name) {
                "Server URL" -> { store.setCouchUrl(value.trim()); applied.add(name) }
                "Database" -> { store.setCouchDbName(value.trim()); applied.add(name) }
                "Username" -> { store.setCouchUser(value.trim()); applied.add(name) }
                "Password" -> { store.setCouchPassword(value); applied.add(name) }
                "Music server URL" -> { store.setServerUrl(value.trim()); applied.add(name) }
                "Music server token" -> { store.setServerToken(value.trim()); applied.add(name) }
                "Agent endpoint URL" -> { store.setAgentUrl(value.trim()); applied.add(name) }
                "Agent token" -> { store.setAgentToken(value.trim()); applied.add(name) }
                // The Local diagnostics toggle from the settings page.
                // Only a plain true or false applies; anything else is
                // skipped, so a malformed value cannot flip the toggle.
                "Diagnostics enabled" -> {
                    val parsed = value.trim().toBooleanStrictOrNull()
                    if (parsed != null) {
                        store.setDiagnosticsEnabled(parsed)
                        applied.add(name)
                    }
                }
                // The Download to SD card toggle from the settings
                // page, the same plain-boolean rule as diagnostics:
                // only a true or false applies.
                "Download to SD card" -> {
                    val parsed = value.trim().toBooleanStrictOrNull()
                    if (parsed != null) {
                        store.setSdCardDownloads(parsed)
                        applied.add(name)
                    }
                }
                else -> continue
            }
        }
        return applied
    }
}

/** One post-import connection probe outcome, shown verbatim: the same
 *  plain text the section's own Test connection button produces. */
data class ImportSectionResult(
    val section: String,
    val ok: Boolean,
    val detail: String,
)
