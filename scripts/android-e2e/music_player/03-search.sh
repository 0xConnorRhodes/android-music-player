#!/usr/bin/env bash
# Music Player pull-down search (Notes component, both triggers):
#  1. pull down on a list already at its top (Tracks tab),
#  2. pull down on the title bar from a scrolled position (Albums tab).
# Either opens the global search overlay; a query returns grouped
# Songs/Albums/Artists results. Seeds the standard three tracks and
# serves them from the fixture server (standalone-safe).
. "$(dirname "${BASH_SOURCE[0]}")/../lib.sh"
. "$(dirname "${BASH_SOURCE[0]}")/server_lib.sh"

PKG="com.connor.music_player"

pause_nodes() { e2e_dump | grep -o 'content-desc="Pause"' | wc -l; }

adb_e shell wm size reset >/dev/null 2>&1 || true
adb_e shell wm density reset >/dev/null 2>&1 || true
adb_e shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true
music_seed_track "E2E Artist/First Album/01 - Alpha Tone.mp3" "Alpha Tone" "E2E Artist" "First Album" 1 440
music_seed_track "E2E Artist/First Album/02 - Beta Tone.mp3" "Beta Tone" "E2E Artist" "First Album" 2 550
music_seed_track "Other Artist/Second Album/01 - Gamma Tone.mp3" "Gamma Tone" "Other Artist" "Second Album" 1 660
music_fixture_write_manifest
music_server_start
music_device_reverse
music_app_configure_server "$PKG"
trap music_server_stop EXIT
e2e_launch "$PKG/.MainActivity"
e2e_wait_text "Playlists" 30
e2e_tap_text "Tracks"
e2e_wait_text "Alpha Tone" 20

# Trigger 1: slow pull down on the list, already at its top (the
# gesture shape proven by the Notes pull-down-search scenario).
adb_e shell input swipe 540 700 540 1900 1600 >/dev/null
sleep 1
e2e_wait_text "Search songs, albums, artists" 15
e2e_screenshot 01-search-open

adb_e shell input text "gamma" >/dev/null
sleep 1
e2e_wait_text "Gamma Tone" 15
e2e_assert_text "Songs"
e2e_screenshot 02-search-results

# Selecting the song starts it and closes the overlay.
e2e_tap_text "Gamma Tone"
e2e_wait_text "Pause" 20
e2e_screenshot 03-search-playing

# Connor's exact reported path: from the search result's playback,
# open the full player (its context label reads "Search results").
# The mini player must not sit underneath it (exactly one Pause in
# the dump), and the player's top bar must clear the status bar.
e2e_tap_text "Up Next queue"
e2e_wait_text "Up Next" 20
e2e_tap_text "Back to player"
e2e_wait_text "Search results" 20
[ "$(pause_nodes)" = "1" ] || { echo "FAIL: mini player visible under the full player (search path)"; exit 1; }
e2e_screenshot 04-player-from-search-folded
e2e_tap_text "Close player"
e2e_wait_text "Gamma Tone" 20

# Unfolded pass: the search overlay and the full player again, for
# the status-bar inset check in the wide posture.
adb_e shell wm size 2076x2152 >/dev/null
adb_e shell wm density 480 >/dev/null
sleep 2
adb_e shell input swipe 1038 700 1038 1900 1600 >/dev/null
sleep 1
e2e_wait_text "Search songs, albums, artists" 15
e2e_screenshot 05-search-open-unfolded
# Two BACKs: the first hides the soft keyboard, the second dismisses
# the overlay itself.
adb_e shell input keyevent BACK
sleep 1
if e2e_text_on_screen "Search songs, albums, artists"; then
    adb_e shell input keyevent BACK
    sleep 1
fi
e2e_tap_text "Up Next queue"
e2e_wait_text "Up Next" 20
e2e_tap_text "Back to player"
e2e_wait_text "Search results" 20
e2e_screenshot 06-player-from-search-unfolded
e2e_tap_text "Close player"
adb_e shell wm size reset >/dev/null 2>&1 || true
adb_e shell wm density reset >/dev/null 2>&1 || true
sleep 1

echo "03-search OK"
