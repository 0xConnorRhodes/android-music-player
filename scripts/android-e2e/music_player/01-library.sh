#!/usr/bin/env bash
# Music Player library surfaces: seeded files under /sdcard/Music are
# granted to the app through the SAF system picker (v2 replaced
# all-files access with ACTION_OPEN_DOCUMENT_TREE), scanned and
# indexed; the four tabs render; folded AND unfolded screenshots are
# captured for the layout pass (status-bar overlap is checked by eye
# from these, per the android-dev skill).
#
# Also covered here (v2): the folder-pick prompt on a fresh install,
# and swipe navigation between the pager tabs in both directions,
# synced with the bottom navigation bar.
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
# No storage appops grant: v2 holds no storage permission at all. The
# fixture folder is granted through the real picker below.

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

# Hermetic start: a persistent AVD carries a dirty shade (a paused media
# session's notification, or a stale command-failure notification from an
# earlier run) and the idle-notification assertion below counts the
# package's records. pm clear cancels them and the picker re-grants below.
adb_e shell pm clear "$PKG" >/dev/null
adb_e shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true

# Sync isolation: without the marker the app targets PRODUCTION and
# pulls every e2e playlist row left there by pre-marker runs (Cold
# Start Mix / Cloud Arrives copies accumulate) - on the tracks tab's
# Add-to-playlist sheet those rows pushed "New playlist" below the
# sheet fold and the scenario could never find it (flake, runs 3-5).
# A unique per-run name names a DB that does not exist: the pull 404s
# to an empty list and the loaded gate settles offline-style, with no
# credentials and nothing written to the server. 08 overwrites the
# marker with its own scratch DB setup when it runs later.
E2E_DB_NAME="infra-music_player_e2e_$(date +%s)"
adb_e shell "run-as $PKG sh -c 'mkdir -p files && echo $E2E_DB_NAME > files/e2e_couch_db'"

e2e_launch "$PKG/.MainActivity"
# Playlists is the start tab; the five migrated playlists only exist on
# the real backend, so here assert the tab chrome and the New button.
e2e_wait_text "Playlists" 30
e2e_assert_text "Tracks"
e2e_assert_text "Albums"
e2e_assert_text "Artists"
e2e_screenshot 00-start-folded

# The folder prompt + the real picker, granting /sdcard/Music. On a
# fresh AVD this is the v1-to-v2 upgrade shape too: no grant yet, the
# app asks for the pick once. No-op when a grant already exists.
e2e_grant_tree_via_picker "Tap to choose the music folder" "Music"
e2e_screenshot 01-after-grant-folded

# v2 notifications: an idle app holds NO notification (v1's playback
# service left a plain ongoing one in the shade permanently).
[ "$(e2e_notification_count "$PKG" "$E2E_OUT/notifications-idle.txt")" = "0" ] \
    || { echo "FAIL: idle app holds a notification"; exit 1; }

e2e_tap_text "Tracks"
e2e_wait_text "Alpha Tone" 20
e2e_assert_text "Beta Tone"
e2e_assert_text "Gamma Tone"
e2e_screenshot 02-tracks-folded

# Insets audit: the add-to-playlist sheet (a bottom sheet; it must
# never reach the status bar), folded here and unfolded below.
e2e_tap_text "Track options"
e2e_wait_text "Add to playlist" 15
e2e_tap_text "Add to playlist"
e2e_wait_text "New playlist" 45 || { e2e_dump > "$E2E_OUT/sheet-timeout-dump.xml" 2>/dev/null || true; exit 1; }
# Overlay reachability (lib.sh): the sheet's fixed bottom row must be
# fully on screen with no scrolling, in this posture.
e2e_assert_fully_visible "New playlist"
e2e_screenshot 09-add-to-playlist-sheet-folded
adb_e shell input keyevent BACK
sleep 1

# v2 tab swiping: swipe left across the list moves Tracks -> Albums,
# and the Albums page content proves the pager (and with it the
# bottom-bar selection) moved. Swipe right comes back to Tracks.
adb_e shell input swipe 900 1200 180 1200 300 >/dev/null
e2e_wait_text "First Album" 15
e2e_assert_text "Second Album"
e2e_screenshot 03-albums-after-swipe-folded
adb_e shell input swipe 180 1200 900 1200 300 >/dev/null
e2e_wait_text "Alpha Tone" 15
e2e_screenshot 04-tracks-after-swipe-back-folded

# A bottom-bar tap still lands on the same pager page.
e2e_tap_text "Albums"
e2e_wait_text "First Album" 15
e2e_screenshot 05-albums-folded

e2e_tap_text "Artists"
e2e_wait_text "E2E Artist" 20
e2e_assert_text "Other Artist"
e2e_screenshot 06-artists-folded

# Unfolded pass (near-square window override; the fold AVD pass is a
# separate manual check when layout changes warrant it).
adb_e shell wm size 2076x2152 >/dev/null
adb_e shell wm density 480 >/dev/null
sleep 2
e2e_tap_text "Tracks"
e2e_wait_text "Alpha Tone" 20
e2e_screenshot 07-tracks-unfolded
e2e_tap_text "Track options"
e2e_wait_text "Add to playlist" 15
e2e_tap_text "Add to playlist"
e2e_wait_text "New playlist" 45 || { e2e_dump > "$E2E_OUT/sheet-timeout-dump.xml" 2>/dev/null || true; exit 1; }
e2e_assert_fully_visible "New playlist"
e2e_screenshot 10-add-to-playlist-sheet-unfolded
adb_e shell input keyevent BACK
sleep 1
e2e_tap_text "Playlists"
e2e_screenshot 08-playlists-unfolded

adb_e shell wm size reset >/dev/null 2>&1 || true
adb_e shell wm density reset >/dev/null 2>&1 || true
sleep 1
echo "01-library OK"
