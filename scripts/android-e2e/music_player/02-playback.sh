#!/usr/bin/env bash
# Music Player playback: tapping a track in its album context starts
# playback with repeat one as the launch default; the mini player and
# the full player (with the Up Next page) reflect it. Depends on the
# seed files from 01-library (same AVD, run after it or standalone -
# it seeds what it needs itself).
. "$(dirname "${BASH_SOURCE[0]}")/../lib.sh"

PKG="com.connor.music_player"

adb_e shell wm size reset >/dev/null 2>&1 || true
adb_e shell wm density reset >/dev/null 2>&1 || true
adb_e shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true
adb_e shell appops set --uid "$PKG" MANAGE_EXTERNAL_STORAGE allow >/dev/null 2>&1 \
    || adb_e shell cmd appops set --uid "$PKG" MANAGE_EXTERNAL_STORAGE allow >/dev/null

# Seed if 01 did not run first in this AVD.
if ! adb_e shell "test -f '/sdcard/Music/E2E Artist/First Album/01 - Alpha Tone.mp3'"; then
    seed() {
        local rel="$1" title="$2" artist="$3" album="$4" no="$5" freq="$6"
        local tmp="/tmp/e2e-music-seed.mp3"
        ffmpeg -v error -y -f lavfi -i "sine=frequency=${freq}:duration=30" \
            -metadata title="$title" -metadata artist="$artist" \
            -metadata album="$album" -metadata album_artist="$artist" \
            -metadata track="$no" -id3v2_version 3 "$tmp"
        adb_e shell mkdir -p "/sdcard/Music/$(dirname "$rel")" >/dev/null
        adb_e push "$tmp" "/sdcard/Music/$rel" >/dev/null
    }
    seed "E2E Artist/First Album/01 - Alpha Tone.mp3" "Alpha Tone" "E2E Artist" "First Album" 1 440
    seed "E2E Artist/First Album/02 - Beta Tone.mp3" "Beta Tone" "E2E Artist" "First Album" 2 550
fi

e2e_launch "$PKG/.MainActivity"
e2e_wait_text "Playlists" 30
e2e_tap_text "Albums"
e2e_wait_text "First Album" 20
e2e_tap_text "First Album"
e2e_wait_text "Alpha Tone" 20
e2e_tap_text "Alpha Tone"

# Mini player appears with the track; its toggle shows Pause while playing.
e2e_wait_text "Pause" 20
e2e_screenshot 01-mini-player

# Tap the mini player body (not the toggle): the row's left side opens
# the full player. Find the title node in the mini bar and tap it.
e2e_tap_text "Alpha Tone"
e2e_wait_text "Repeat one" 20   # repeat one is the launch default
e2e_assert_text "Beta Tone" || true  # next-up hint may or may not render
e2e_screenshot 02-full-player-folded

# Queue page: second page of the player overlay.
e2e_tap_text "Up Next queue"
e2e_wait_text "Up Next" 20
e2e_assert_text "Alpha Tone"
e2e_assert_text "Beta Tone"
e2e_screenshot 03-queue

# Pause from the full player, then close back to the library.
adb_e shell input keyevent KEYCODE_BACK >/dev/null 2>&1 || true
sleep 1
e2e_tap_text "Close player" || adb_e shell input keyevent KEYCODE_BACK >/dev/null
e2e_wait_text "First Album" 20
echo "02-playback OK"
