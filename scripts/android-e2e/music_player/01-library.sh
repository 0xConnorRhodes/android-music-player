#!/usr/bin/env bash
# Music Player, the fresh-install bootstrap: server setup first, then
# the catalog sync, a download, streaming, and offline playback.
#
# The catalog is the music server's manifest (the folder era is gone),
# so this scenario is also the fixture-server contract test:
#
#   leg 1  fresh install, unconfigured: the whole main screen is the
#          server setup prompt, and there is no red error banner.
#   leg 2  server configured (the silent ADB settings import): the
#          catalog syncs from the fixture manifest, all four tabs
#          render, album art is cached app-privately.
#   leg 3  streaming: a track that is not downloaded plays off the
#          server and lands in the rolling stream cache.
#   leg 4  Download everything + Sync catalog: tracks download into
#          app-private storage and the Downloaded badge shows.
#   leg 5  offline: the server goes away entirely, app restarted, a
#          downloaded track and a cached track play from app-private
#          storage.
#
# Seeds three albums with generated tones carrying real tags:
#   E2E Artist/First Album/01 - Alpha Tone.mp3
#   E2E Artist/First Album/02 - Beta Tone.mp3
#   Other Artist/Second Album/01 - Gamma Tone.mp3
. "$(dirname "${BASH_SOURCE[0]}")/../lib.sh"
. "$(dirname "${BASH_SOURCE[0]}")/server_lib.sh"

PKG="com.connor.music_player"

adb_e shell wm size reset >/dev/null 2>&1 || true
adb_e shell wm density reset >/dev/null 2>&1 || true
adb_e shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true

# Hermetic start: pm clear also wipes any grant/prefs a previous run
# armed, so the app really is a fresh install.
adb_e shell pm clear "$PKG" >/dev/null
adb_e shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true

# Sync isolation: the app targets a throwaway CouchDB (see 01's v2
# notes: a unique per-run name never collides with production data).
E2E_DB_NAME="infra-music_player_e2e_$(date +%s)"
adb_e shell "run-as $PKG sh -c 'mkdir -p files && echo $E2E_DB_NAME > files/e2e_couch_db'"

# Fixture server up first: legs 2+ talk to it over adb reverse. The
# app is NOT configured yet - leg 1 runs against the fresh install.
music_seed_track "E2E Artist/First Album/01 - Alpha Tone.mp3" "Alpha Tone" "E2E Artist" "First Album" 1 440
music_seed_track "E2E Artist/First Album/02 - Beta Tone.mp3" "Beta Tone" "E2E Artist" "First Album" 2 550
music_seed_track "Other Artist/Second Album/01 - Gamma Tone.mp3" "Gamma Tone" "Other Artist" "Second Album" 1 660
music_fixture_write_manifest
music_server_start
music_device_reverse
trap music_server_stop EXIT

# --- leg 1: unconfigured fresh install -> server setup ------------------------
e2e_launch "$PKG/.MainActivity"
e2e_wait_text "Welcome to Music" 30
e2e_assert_text "Open Settings"
# No red folder banner - the folder era is gone.
if e2e_text_on_screen "Tap to choose"; then
    echo "FAIL: the folder banner came back"; exit 1
fi
if e2e_text_on_screen "Access to the music folder"; then
    echo "FAIL: the folder banner came back"; exit 1
fi
e2e_screenshot 00-first-run-server-setup

e2e_tap_text "Open Settings"
e2e_wait_text "Player dismiss swipe" 15
# The Settings screen is a scrolling column and clipped nodes are
# invisible to the dump: scroll the server section into view.
scroll_until() { # TEXT [TRIES]
    local tries="${2:-8}"
    for _ in $(seq 1 "$tries"); do
        e2e_text_on_screen "$1" && return 0
        adb_e shell input swipe 540 1900 540 500 300 >/dev/null
        sleep 1
    done
    echo "FAIL: never scrolled to: $1"; return 1
}
scroll_until "Music server"
e2e_assert_text "Server address"
e2e_assert_text "Test connection"
e2e_screenshot 01-server-setup-settings

# --- leg 2: configure (silent import) -> catalog sync -------------------------
music_app_configure_server "$PKG"
# Fresh process: the gate reads configured settings and the first sync
# kicks off from app open.
adb_e shell am force-stop "$PKG"; sleep 1
e2e_launch "$PKG/.MainActivity"
# The playlists tab first: the catalog sync also created Recently Added.
e2e_wait_text "Recently Added" 60
e2e_tap_text "Tracks"
e2e_wait_text "Alpha Tone" 30
e2e_assert_text "Beta Tone"
e2e_assert_text "Gamma Tone"
e2e_screenshot 02-catalog-synced-folded

# Tabs: albums and artists render from the manifest catalog.
e2e_tap_text "Albums"
e2e_wait_text "First Album" 15
e2e_assert_text "Second Album"
e2e_screenshot 03-albums-folded
e2e_tap_text "Artists"
e2e_wait_text "E2E Artist" 15
e2e_assert_text "Other Artist"
e2e_screenshot 04-artists-folded

# Album art cached app-privately (one file per album folder).
art_files=$(adb_e shell "run-as $PKG sh -c 'ls files/art 2>/dev/null | wc -l'")
[ "${art_files//[$'\t\r ']/}" -ge 2 ] || { echo "FAIL: album art not cached (art dir: $art_files)"; exit 1; }

# --- leg 3: streaming a track that is not downloaded ---------------------------
# Download everything is still off (the default): a new manifest track
# appears in the catalog with no download, plays off the server, and
# lands in the rolling stream cache as it plays.
music_seed_track "Stream Artist/Stream Album/01 - Stream Tone.mp3" "Stream Tone" "Stream Artist" "Stream Album" 1 880
music_fixture_write_manifest
adb_e shell am force-stop "$PKG"; sleep 1
e2e_launch "$PKG/.MainActivity"
e2e_wait_text "Recently Added" 60
e2e_tap_text "Tracks"
e2e_wait_text "Stream Tone" 60
e2e_screenshot 06-new-track-streamed-in
stream_dl=$(adb_e shell "run-as $PKG sh -c 'ls files/downloads/Stream* 2>/dev/null | wc -l'")
[ "${stream_dl//[$'\t\r ']/}" = "0" ] || { echo "FAIL: Stream Tone was downloaded (expected stream-only)"; exit 1; }
e2e_tap_text "Stream Tone"
e2e_wait_text "Pause" 20
e2e_screenshot 07-streaming-now-playing
# The whole file buffered -> promoted into the stream cache.
cache_hit=0
for i in $(seq 1 30); do
    n=$(adb_e shell "run-as $PKG sh -c 'find files/stream-cache -type f 2>/dev/null | wc -l'")
    [ "${n//[$'\t\r ']/}" -ge 1 ] && { cache_hit=1; break; }
    sleep 1
done
[ "$cache_hit" = "1" ] || { echo "FAIL: streamed track never reached the stream cache"; exit 1; }

# --- leg 4: download everything ------------------------------------------------
# Settings opens at the top; scroll to the Downloads section (same
# clipped-node rule as leg 1).
e2e_tap_text "Settings"
e2e_wait_text "Player dismiss swipe" 15
scroll_until "Download everything"
e2e_tap_text "Download everything"
sleep 1
scroll_until "Sync catalog"
e2e_tap_text "Sync catalog"
adb_e shell input keyevent BACK
sleep 1
e2e_tap_text "Tracks"
# The downloaded badge lands on track rows once files are stored.
e2e_wait_text "Downloaded" 60
e2e_screenshot 05-downloaded-badges
dl_count=$(adb_e shell "run-as $PKG sh -c 'find files/downloads -type f 2>/dev/null | wc -l'")
[ "${dl_count//[$'\t\r ']/}" -ge 4 ] || { echo "FAIL: expected 4 downloads, found: $dl_count"; exit 1; }

# --- leg 5: offline playback from app-private storage --------------------------
# The fixture server goes away entirely: no server, no folder - what
# plays plays from app-private storage (the download and the stream
# cache from legs 3 and 4).
music_server_stop
adb_e shell am force-stop "$PKG"; sleep 1
e2e_launch "$PKG/.MainActivity"
e2e_wait_text "Recently Added" 60
e2e_tap_text "Tracks"
e2e_wait_text "Alpha Tone" 30
e2e_tap_text "Alpha Tone"
e2e_wait_text "Pause" 20
e2e_screenshot 08-offline-playback-download
e2e_tap_text "Stream Tone"
e2e_wait_text "Pause" 20
e2e_screenshot 09-offline-playback-cache

echo "01-library OK"
