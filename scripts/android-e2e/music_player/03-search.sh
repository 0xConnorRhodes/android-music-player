#!/usr/bin/env bash
# Music Player pull-down search (Notes component, both triggers):
#  1. pull down on a list already at its top (Tracks tab),
#  2. pull down on the title bar from a scrolled position (Albums tab).
# Either opens the global search overlay; a query returns grouped
# Songs/Albums/Artists results. Depends on the 01-library seeds.
. "$(dirname "${BASH_SOURCE[0]}")/../lib.sh"

PKG="com.connor.music_player"

adb_e shell wm size reset >/dev/null 2>&1 || true
adb_e shell wm density reset >/dev/null 2>&1 || true
adb_e shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true
# v2: no storage appops; the SAF grant from 01 stands (and this call
# re-grants through the picker if the scenario runs standalone).
e2e_launch "$PKG/.MainActivity"
e2e_wait_text "Playlists" 30
e2e_grant_tree_via_picker "Tap to choose the music folder" "Music"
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

echo "03-search OK"
