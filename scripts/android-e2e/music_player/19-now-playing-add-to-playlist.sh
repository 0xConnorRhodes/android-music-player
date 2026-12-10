#!/usr/bin/env bash
# Music Player Now Playing add-to-playlist (top-bar dots menu, option 1).
#
# Legs:
#   1. Play a seeded track and open the player page from the mini
#      player; the Now Playing top bar shows the three vertical dots
#      button ("Now Playing options") at the top right, next to the
#      queue icon (screenshot + status bar contrast).
#   2. Tapping the dots opens the menu: "Add to playlist" first, then
#      the greyed placeholders Share / View album / Sleep timer.
#   3. Tapping "Add to playlist" opens the existing playlist picker;
#      "New playlist" creates "NP Mix" and adds the current song (the
#      sheet dismisses, the app's existing confirmation).
#   4. The new playlist contains the song (Playlists tab -> NP Mix).
#   5. The queue icon still opens the queue.
#   6. Unfolded posture (wm-size override on the phone AVD): the dots
#      button is visible on the player page again (screenshot).
#
# Sync isolation follows 09: a unique per-run scratch DB name via the
# debug e2e_couch_db marker, so no fixture reaches production data.
. "$(dirname "${BASH_SOURCE[0]}")/../lib.sh"

PKG="com.connor.music_player"
note() { echo "scenario(now-playing-add-to-playlist): $*" >&2; }

adb_e shell wm size reset >/dev/null 2>&1 || true
adb_e shell wm density reset >/dev/null 2>&1 || true
adb_e shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true

E2E_DB_NAME="infra-music_player_e2e_$(date +%s)"
adb_e shell am force-stop "$PKG" >/dev/null 2>&1 || true
adb_e shell "run-as $PKG sh -c 'mkdir -p files && echo $E2E_DB_NAME > files/e2e_couch_db'"

if ! adb_e shell "test -f '/sdcard/Music/E2E Artist/First Album/01 - Alpha Tone.mp3'"; then
    tmp="/tmp/e2e-music-seed.mp3"
    ffmpeg -v error -y -f lavfi -i "sine=frequency=440:duration=30" \
        -metadata title="Alpha Tone" -metadata artist="E2E Artist" \
        -metadata album="First Album" -metadata album_artist="E2E Artist" \
        -metadata track=1 -id3v2_version 3 "$tmp"
    adb_e shell "mkdir -p '/sdcard/Music/E2E Artist/First Album'" >/dev/null
    adb_e push "$tmp" "/sdcard/Music/E2E Artist/First Album/01 - Alpha Tone.mp3" >/dev/null
fi

e2e_launch "$PKG/.MainActivity"
e2e_wait_text "Playlists" 30
e2e_grant_tree_via_picker "Tap to choose the music folder" "Music"
e2e_wait_text "Recently Added" 40
e2e_tap_text "Tracks"
e2e_wait_text "Alpha Tone" 30
e2e_tap_text "Alpha Tone"
# Tapping a track plays it in the mini player, NOT on the player page.
# Open the player page the suite's established way (02-playback): the
# mini player's queue button opens the player on its queue page, and
# "Back to player" lands on the player page. (Tapping the track title
# again would hit the list row, not the mini bar.)
e2e_wait_text "Pause" 20
e2e_tap_desc "Up Next queue"
e2e_wait_text "Up Next" 15
e2e_tap_text "Back to player"
for i in $(seq 20); do
    [ "$(e2e_desc_count "Now Playing options")" -ge 1 ] && break
    sleep 1
done
[ "$(e2e_desc_count "Now Playing options")" -ge 1 ] || { echo "FAIL: dots button not on Now Playing top bar"; exit 1; }
[ "$(e2e_desc_count "Up Next queue")" -ge 1 ] || { echo "FAIL: queue icon missing from top bar"; exit 1; }
e2e_screenshot 01-now-playing-dots
e2e_assert_status_bar_legible "$E2E_OUT/01-now-playing-dots.png"
note "dots button + queue icon visible"

e2e_tap_desc "Now Playing options"
e2e_wait_text "Add to playlist" 15
e2e_assert_text "Share"
e2e_assert_text "View album"
e2e_assert_text "Sleep timer"
e2e_screenshot 02-menu-open
note "menu opened with placeholders"

e2e_tap_text "Add to playlist"
e2e_wait_text "New playlist" 15
e2e_tap_text "New playlist"
e2e_wait_text "Playlist name" 15
e2e_tap_text "Playlist name"
sleep 1
adb_e shell input text 'NP%sMix' >/dev/null
sleep 1
e2e_assert_text "NP Mix"
e2e_tap_text "Save"
e2e_wait_gone "New playlist" 15
e2e_screenshot 03-after-add
note "picker added current song to new playlist NP Mix"

# The playlist now contains the song.
e2e_tap_desc "Close player"
e2e_wait_text "Playlists" 15
e2e_tap_text "Playlists"
e2e_wait_text "NP Mix" 15
e2e_tap_text "NP Mix"
e2e_wait_text "Alpha Tone" 15
e2e_screenshot 04-playlist-contains-song
note "NP Mix contains Alpha Tone"

# Queue icon still opens the queue: play the song from the playlist,
# then use the top-bar queue icon.
e2e_tap_text "Alpha Tone"
e2e_wait_text "Alpha Tone" 15
e2e_tap_desc "Up Next queue"
e2e_wait_text "Up Next" 15
e2e_screenshot 05-queue-open
e2e_tap_text "Back to player"
note "queue icon still opens the queue"

# Unfolded posture via the wm-size override (phone AVD convention).
adb_e shell wm size 2076x2152 >/dev/null; adb_e shell wm density 480 >/dev/null; sleep 3
e2e_launch "$PKG/.MainActivity"
for i in $(seq 20); do
    [ "$(e2e_desc_count "Now Playing options")" -ge 1 ] && break
    sleep 1
done
if [ "$(e2e_desc_count "Now Playing options")" -eq 0 ]; then
    # The relaunch can restore the library + mini player (or the queue
    # page) instead of the player page; open the player page from
    # wherever it landed, the same way as leg 1.
    if e2e_text_on_screen "Back to player"; then
        e2e_tap_text "Back to player"
    else
        e2e_tap_desc "Up Next queue"
        e2e_wait_text "Up Next" 15
        e2e_tap_text "Back to player"
    fi
    for i in $(seq 20); do
        [ "$(e2e_desc_count "Now Playing options")" -ge 1 ] && break
        sleep 1
    done
fi
[ "$(e2e_desc_count "Now Playing options")" -ge 1 ] || { echo "FAIL: dots button not visible unfolded"; exit 1; }
e2e_screenshot 06-unfolded-dots
e2e_assert_status_bar_legible "$E2E_OUT/06-unfolded-dots.png"
adb_e shell wm size reset >/dev/null; adb_e shell wm density reset >/dev/null; sleep 2

note "PASS: dots menu, add to playlist via picker, queue icon, unfolded dots"
echo "19-now-playing-add-to-playlist OK"
