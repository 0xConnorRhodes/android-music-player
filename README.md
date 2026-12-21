# Music Player

A local music player for Android that reads its catalog from a music
server's manifest, with optional CouchDB sync for playlists and the
now-playing document.

## What it does

- The catalog is your music server's manifest: the app fetches it
  over a token-authenticated app API and caches it on device for
  offline browsing, with album art cached alongside it. Track
  identity is the manifest's relPath.
- First run with no server configured opens on a setup screen that
  points at Settings, where the server address and token are entered
  or imported and checked with Test connection. Settings bundles
  (in-app or over ADB) fill the same fields.
- Audio lives in app-private storage or streams from the server: a
  track plays from its download first, then the rolling stream cache
  (a streamed file is cached as it plays), then the server, which
  supports Range. ReplayGain tags are read from stored files, or
  from the manifest when the server declares them.
- Playback is Media3/ExoPlayer with a media session: a queue,
  playlists you can create, edit and reorder, shuffle and repeat,
  ReplayGain volume leveling (smart, track, or album gain, with
  preamp controls), a mini player and a full player, double-tap and
  two-finger-tap gestures on the artwork, fuzzy search across the
  library, and a Recently Added playlist maintained from first-seen
  dates.
- Optional sync: enter a CouchDB server URL, database, username and
  password in Settings and the app syncs playlists (two-way,
  last-writer-wins) and publishes a now-playing document. Any other
  client that reads and writes the same document shapes can share
  the library state; a web player is one example. Sync stays off
  until all four fields are set, and the password is stored
  Keystore-encrypted.
- Delete from library: from the player you can ask for a track to be
  deleted. The app files a request document in the sync database; a
  companion service watching the database performs the actual file
  deletion on the machine that hosts the files.
- Remote control: an exported command activity accepts playback
  commands from a companion launcher app (guarded by a shared
  signature-level permission), executes them against the player, and
  publishes result documents to the sync database.

## Setup

You need JDK 17 and the Android SDK for platform 35 with build-tools
35.0.0. `shell.nix` in this repo pins both (`nix-shell`), or use your
own SDK install.

The build reads one machine-local config file (never committed):

```sh
cp local.properties.example ~/.config/music-player/local.properties
# edit it: point musicplayer.debugKeystore at your debug keystore
```

The build fails while that file is missing, rather than silently
signing with a default key: the keystore is the app's install
identity, and an APK signed with a different key cannot update an
installed copy.

```sh
./gradlew :app:assembleDebug
```

## Sync setup

Run any CouchDB instance reachable from the phone. Create a database
and a user whose access is limited to that database, then enter the
server URL, database name, username and password under Settings >
Sync (CouchDB). The app creates the documents it needs; no server-side
setup beyond the database and the user is required. The default
database name is `infra-music_player`.

## Development

```sh
./gradlew :app:testDebugUnitTest   # unit tests (Robolectric + MockWebServer)
```

End-to-end scenarios live in `scripts/android-e2e/music_player/` with
the shared harness in `scripts/android-e2e/lib.sh`; they drive a real
device or emulator over adb.

Releases are versioned by `version.properties` at the repo root.

## Settings import over ADB

The same settings bundle the in-app import takes (Settings > Import
settings) can be applied over adb, so a script or agent can bootstrap a
fresh install without touching the screen. Two surfaces, both explicit
component only (no intent filters):

```sh
# silent path (needs the one-time grant; result bundle + logcat):
adb shell content call --uri content://com.connor.music_player.adbimport \
    --method import --arg "$(cat settings-blob.json)"

# or the approval screen (field names only, one Import tap):
adb shell am start -n com.connor.music_player/.AdbImportActivity \
    --es content "$(cat settings-blob.json)"

adb logcat -d -s AdbSettingsImport
```

(The blob is passed as one device-side command with the JSON in single
quotes; `--es path /path/on/device` also works when the file is
somewhere the app can read — its own dirs only, on modern Android.)

How it stays safe:

- Only the adb shell (or root) can reach the silent path: a provider
  call carries the sender's Binder uid, and the provider refuses every
  other caller outright, so no other app on the device can trigger an
  import, silently or with a tap.
- The silent path additionally needs the one-time grant: "Allow future
  ADB imports without asking" on the approval screen (or Allow/Revoke
  in the import section), flipped in person once. Without it the
  provider refuses with `reason=needs_grant`, and the screen always
  shows the field-names-only summary and the same one approval tap as
  the in-app import — an activity cannot verify who started it, so
  the tap is the gate there.
- Values never reach the screen or the log: summaries name fields,
  results name sections plus the raw probe outcome (OK (HTTP 200) or
  the same error the section's own Test connection button shows).
  A malformed file's error is shown raw on screen; the logcat line
  carries the reason only.
- After applying, the filled sections are probed exactly like the
  in-app import and the raw outcomes are shown; the content call
  returns `result=applied|rejected`, `reason=…`, `fields=…` (sorted),
  and `test.<section>=ok|fail`, and logcat carries `RESULT APPLIED
  fields=…`, `TEST <section> ok|fail`, and `RESULT REJECTED reason=…`
  under the `AdbSettingsImport` tag for scripts to read.

Threat model, plainly: ADB access on an unlocked, authorized device is
already game over for anything on it, so the gate is not against adb
itself — it is against every other app on the device (which can never
reach this surface) and against a rogue adb host applying settings
silently (which needs the one-time grant, granted on the screen, in
person). Rotate a token, revoke the grant, and a stale host is back to
needing the tap.

