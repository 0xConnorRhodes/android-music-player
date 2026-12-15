# Music Player

A folder-based local music player for Android, with optional CouchDB sync for playlists, the track catalog, and now-playing.

## What it does

- You pick a music folder with the system folder picker; the app scans
  it into an on-device catalog (title, artist, album, track number and
  ReplayGain tags read from the files themselves) and plays from that
  folder only. Nothing else on the phone is indexed.
- Playback is Media3/ExoPlayer with a media session: a queue,
  playlists you can create, edit and reorder, shuffle and repeat,
  ReplayGain volume leveling (smart, track, or album gain, with
  preamp controls), a mini player and a full player, double-tap and
  two-finger-tap gestures on the artwork, fuzzy search across the
  library, and a Recently Added playlist maintained from first-seen
  dates.
- Optional sync: enter a CouchDB server URL, database, username and
  password in Settings and the app syncs playlists (two-way,
  last-writer-wins), publishes the track catalog after each scan, and
  publishes a now-playing document. Any other client that reads and
  writes the same document shapes can share the library state; a web
  player is one example. Sync stays off until all four fields are
  set, and the password is stored Keystore-encrypted.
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
