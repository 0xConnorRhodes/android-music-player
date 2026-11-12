#!/usr/bin/env bash
# Music Player library surfaces: seeded files in the synced folder are
# scanned and indexed; the four tabs render; folded AND unfolded
# screenshots are captured for the layout pass (status-bar overlap is
# checked by eye from these, per the android-dev skill).
#
# Seeds two albums with generated tones carrying real tags, so the
# Tracks/Albums/Artists tabs show known content:
#   E2E Artist/First Album/01 - Alpha Tone.mp3
#   E2E Artist/First Album/02 - Beta Tone.mp3
#   Other Artist/Second Album/01 - Gamma Tone.mp3
. "$(dirname "${BASH_SOURCE[0]}")/../lib.sh"

PKG="com.connor.music_player"

adb_e shell wm size reset >/dev/null 2>&1 || true
adb_e shell wm density reset >/dev/null 2>&1 || true
adb_e shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true
# All-files access (the app reads the file-sync folder by path).
adb_e shell appops set --uid "$PKG" MANAGE_EXTERNAL_STORAGE allow >/dev/null 2>&1 \
    || adb_e shell cmd appops set --uid "$PKG" MANAGE_EXTERNAL_STORAGE allow >/dev/null

seed() { # RELPATH TITLE ARTIST ALBUM TRACKNO FREQ
    local rel="$1" title="$2" artist="$3" album="$4" no="$5" freq="$6"
    local tmp="/tmp/e2e-music-seed.mp3"
    ffmpeg -v error -y -f lavfi -i "sine=frequency=${freq}:duration=30" \
        -metadata title="$title" -metadata artist="$artist" \
        -metadata album="$album" -metadata album_artist="$artist" \
        -metadata track="$no" -id3v2_version 3 "$tmp"
    adb_e shell "mkdir -p '/sdcard/Music/$(dirname "$rel")'" >/dev/null
    adb_e push "$tmp" "/sdcard/Music/$rel" >/dev/null
}
seed "E2E Artist/First Album/01 - Alpha Tone.mp3" "Alpha Tone" "E2E Artist" "First Album" 1 440
seed "E2E Artist/First Album/02 - Beta Tone.mp3" "Beta Tone" "E2E Artist" "First Album" 2 550
seed "Other Artist/Second Album/01 - Gamma Tone.mp3" "Gamma Tone" "Other Artist" "Second Album" 1 660

e2e_launch "$PKG/.MainActivity"
# Playlists is the start tab; the five migrated playlists only exist on
# the real backend, so here assert the tab chrome and the New button.
e2e_wait_text "Playlists" 30
e2e_assert_text "Tracks"
e2e_assert_text "Albums"
e2e_assert_text "Artists"
e2e_screenshot 01-playlists-folded

e2e_tap_text "Tracks"
e2e_wait_text "Alpha Tone" 20
e2e_assert_text "Beta Tone"
e2e_assert_text "Gamma Tone"
e2e_screenshot 02-tracks-folded

e2e_tap_text "Albums"
e2e_wait_text "First Album" 20
e2e_assert_text "Second Album"
e2e_screenshot 03-albums-folded

e2e_tap_text "Artists"
e2e_wait_text "E2E Artist" 20
e2e_assert_text "Other Artist"
e2e_screenshot 04-artists-folded

# Unfolded pass (near-square window override; the fold AVD pass is a
# separate manual check when layout changes warrant it).
adb_e shell wm size 2076x2152 >/dev/null
adb_e shell wm density 480 >/dev/null
sleep 2
e2e_tap_text "Tracks"
e2e_wait_text "Alpha Tone" 20
e2e_screenshot 05-tracks-unfolded
e2e_tap_text "Playlists"
e2e_screenshot 06-playlists-unfolded

adb_e shell wm size reset >/dev/null 2>&1 || true
adb_e shell wm density reset >/dev/null 2>&1 || true
sleep 1
echo "01-library OK"
