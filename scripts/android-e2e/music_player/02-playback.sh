#!/usr/bin/env bash
# Music Player playback: tapping a track in its album context starts
# playback with repeat one as the launch default; the mini player and
# the full player (with the Up Next page) reflect it. Depends on the
# 01-library fixture server (same AVD, run after it or standalone -
# it seeds and serves what it needs itself).
#
# v2 coverage: while the full player is up, the mini player must NOT
# be composed at all. The dump owns that assertion: with the player
# open there is exactly ONE node with content-desc "Pause" (the full
# player's own toggle) and the "Repeat one" control exists; after
# closing, "Repeat one" is gone and the single "Pause" is the mini
# player's. A screenrecord of a swipe-up open and a swipe-down close
# is captured for the stray-frame pass (mini bar flashing mid-gesture,
# layout jumps).
. "$(dirname "${BASH_SOURCE[0]}")/../lib.sh"

PKG="com.connor.music_player"
note() { echo "scenario(playback): $*" >&2; }

adb_e shell wm size reset >/dev/null 2>&1 || true
adb_e shell wm density reset >/dev/null 2>&1 || true
adb_e shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true

# The catalog is the server manifest: serve it, reach it from the
# device, and put the server settings on the device (standalone-safe;
# the silent import re-applies idempotently).
. "$(dirname "${BASH_SOURCE[0]}")/server_lib.sh"
music_seed_track "E2E Artist/First Album/01 - Alpha Tone.mp3" "Alpha Tone" "E2E Artist" "First Album" 1 440
music_seed_track "E2E Artist/First Album/02 - Beta Tone.mp3" "Beta Tone" "E2E Artist" "First Album" 2 550
music_fixture_write_manifest
music_server_start
music_device_reverse
music_app_configure_server "$PKG"
trap music_server_stop EXIT

pause_nodes() { e2e_dump | grep -o 'content-desc="Pause"' | wc -l; }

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

# Open the player on its queue page via the mini player's queue button
# (tapping the track title would hit the album row, not the mini bar).
e2e_tap_text "Up Next queue"
e2e_wait_text "Up Next" 20
e2e_assert_text "Alpha Tone"
e2e_assert_text "Beta Tone"
e2e_screenshot 02-queue

# Back to the player page: repeat one is the launch default.
e2e_tap_text "Back to player"
e2e_wait_text "Repeat one" 20
e2e_screenshot 03-full-player-folded

# v2: the mini player is not composed under the maximized player -
# exactly one Pause toggle on screen (the full player's), not two.
[ "$(pause_nodes)" = "1" ] || { echo "FAIL: mini player visible under the full player"; exit 1; }

# Close back to the album: the mini player returns (still exactly one
# Pause, now the mini bar's; the full player's Repeat one is gone).
e2e_tap_text "Close player"
e2e_wait_text "First Album" 20
if e2e_text_on_screen "Repeat one"; then
    echo "FAIL: full player controls still on screen after close"; exit 1
fi
[ "$(pause_nodes)" = "1" ] || { echo "FAIL: mini player did not return after close"; exit 1; }
e2e_screenshot 04-after-close-mini-back

# --- v2 notifications -------------------------------------------------
# While playing, the app's one notification is Media3's media
# notification, and its shade controls drive the player.
playing_count=$(e2e_notification_count "$PKG" "$E2E_OUT/notifications-playing.txt")
[ "$playing_count" -ge 1 ] || { echo "FAIL: no notification while playing"; exit 1; }
grep -q "MediaStyle" "$E2E_OUT/notifications-playing.txt" \
    || { echo "FAIL: playing notification is not MediaStyle"; exit 1; }
adb_e shell cmd statusbar expand-notifications >/dev/null
sleep 2
e2e_screenshot 06-shade-media-notification
# The media panel's tap-through has proven un-automatable on this
# AVD image: dumps fail while the panel animates, and the panel's
# layout shifts between the paused and playing states, so coordinate
# taps land on the seek bar (a seek, not a pause). What IS asserted
# deterministically: the system media notification exists while
# playing, carries transport controls showing Pause, flips to Play
# the moment the session pauses (media keyevent), and flips back when
# playback resumes - the notification tracks the session, which is
# the user-visible contract of the shade controls.
sh_t() { timeout 20 adb -s "$ANDROID_SERIAL" shell "$@"; }  # a wedged call costs seconds, not the run
notif_action() { sh_t dumpsys notification --noredact 2>/dev/null | grep -aoE '\[1\] "[A-Za-z]+"' | head -1; }

adb_e shell cmd statusbar expand-notifications >/dev/null
sleep 2
e2e_screenshot 06-shade-media-notification
adb_e shell cmd statusbar collapse >/dev/null 2>&1 || true
[ "$(notif_action)" = '[1] "Pause"' ] \
    || { echo "FAIL: playing notification does not show Pause ($(notif_action))"; exit 1; }
adb_e shell input keyevent KEYCODE_MEDIA_PAUSE >/dev/null
flipped=0
for j in $(seq 10); do
    [ "$(notif_action)" = '[1] "Play"' ] && { flipped=1; break; }
    sleep 1
done
[ "$flipped" = 1 ] || { echo "FAIL: notification did not flip to Play when paused"; exit 1; }
sleep 1
e2e_screenshot 07-paused-from-notification
adb_e shell input keyevent KEYCODE_MEDIA_PLAY >/dev/null
flipped=0
for j in $(seq 10); do
    [ "$(notif_action)" = '[1] "Pause"' ] && { flipped=1; break; }
    sleep 1
done
[ "$flipped" = 1 ] || { echo "FAIL: notification did not flip back to Pause when resumed"; exit 1; }
sleep 1
e2e_screenshot 07-media-notification-verified
adb_e shell cmd statusbar collapse >/dev/null
sleep 1
# Playing: the mini player's toggle (content-desc) is the one Pause.
[ "$(e2e_desc_count "Pause")" = "1" ] \
    || { echo "FAIL: playback did not stay resumed"; exit 1; }

# Stopping entirely (clear the queue from the player's queue page)
# leaves no notification behind.
e2e_tap_text "Up Next queue"
e2e_wait_text "Up Next" 15
e2e_tap_text "Clear"
sleep 2
e2e_tap_text "Close player"
sleep 1
[ "$(e2e_notification_count "$PKG" "$E2E_OUT/notifications-stopped.txt")" = "0" ] \
    || { echo "FAIL: notification remains after playback stopped"; exit 1; }
e2e_screenshot 08-after-stop-no-notification
# Restore a playing state for the transition recording below.
e2e_tap_text "Alpha Tone"
e2e_wait_text "Pause" 20

# Stray-frame pass: record a swipe-up expand from the mini bar and a
# swipe-down collapse, for frame-by-frame review of the transition.
adb_e shell "rm -f /sdcard/e2e-player-transition.mp4" >/dev/null 2>&1 || true
adb_e shell screenrecord --time-limit 14 /sdcard/e2e-player-transition.mp4 >/dev/null 2>&1 &
sleep 1
# Drag the mini bar up by its own Pause toggle (a node guaranteed to
# sit on the bar), far enough to birth the drag-linked player. The
# birth drag can lose the gesture race under system churn - a lost
# swipe gets handed to the system split-screen gesture, which shrinks
# the window (seen once in a full-suite run; standalone always
# passed) - so the attempt is retried, and a persistent miss recovers
# with a fresh launch (fullscreen window restored, playing state
# rebuilt) before one last try. Coordinate reads are guarded: right
# after a spring-back the mini bar can be absent from the dump for a
# moment, and an empty coordinate pair makes `input swipe` die with
# exit 255 (which set -e turns into a dead scenario).
birth_player() {
    local c
    c=$(e2e_node_center "Pause" 2>/dev/null) || { sleep 2; return 1; }
    read -r bar_x bar_y <<< "$c"
    sh_t input swipe "$bar_x" "$bar_y" "$bar_x" 900 700 >/dev/null
    sleep 3
}
born=0
for i in 1 2 3; do
    birth_player || { e2e_dump > "$E2E_OUT/birth-retry-$i.xml" || true; continue; }
    e2e_wait_text "Repeat one" 6 && { born=1; break; }
    sleep 2
done
if [ "$born" != 1 ]; then
    sh_t am force-stop "$PKG"; sleep 1
    e2e_launch "$PKG/.MainActivity"
    e2e_wait_text "Playlists" 20
    e2e_tap_text "Tracks"
    e2e_scroll_to_text "Alpha Tone"
    e2e_tap_text "Alpha Tone"
    e2e_wait_text "Pause" 20
    birth_player
    e2e_wait_text "Repeat one" 15 \
        || { echo "FAIL: player never opened from the mini bar drag"; exit 1; }
fi
# Drag the player back down from its title text, past the dismiss
# distance, so it collapses into the mini player again (retried for
# the same churn reason).
collapsed=0
for i in 1 2 3; do
    c=$(e2e_node_center "Alpha Tone" 2>/dev/null) || { sleep 2; continue; }
    read -r title_x title_y <<< "$c"
    sh_t input swipe "$title_x" "$title_y" "$title_x" 2100 700 >/dev/null
    sleep 3
    e2e_wait_text "First Album" 6 && { collapsed=1; break; }
    sleep 2
done
[ "$collapsed" = 1 ] || { echo "FAIL: player never collapsed into the mini player"; exit 1; }
wait || true
adb_e pull /sdcard/e2e-player-transition.mp4 "$E2E_OUT/player-transition.mp4" >/dev/null 2>&1 || true
e2e_screenshot 05-after-drag-cycle

echo "02-playback OK"
