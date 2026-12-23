#!/usr/bin/env bash
# Music Player FLAC playback: a FLAC track must open a real AudioTrack
# on the device, not just report playing. Regression check for the
# MediaPad silence: that tablet's codec list has no FLAC decoder (only
# a FLAC encoder), so Media3 left every FLAC track unselected and the
# player advanced the timeline in silence - state playing, position
# moving, no track in the audio flinger. The app now carries a
# fallback FLAC decoder for exactly that case.
#
# The assertion is the flinger's track table: while the FLAC track
# plays, one track row must be active with this app's pid as its
# client. NOTE: on a device WITH a platform FLAC decoder (the AVD,
# the phone) this scenario passes with or without the fallback
# decoder, because the platform renderer takes the track. It only
# bites on a decoder-less device; run it against the MediaPad
# (ANDROID_SERIAL=<tablet serial>) to check the defect itself.
. "$(dirname "${BASH_SOURCE[0]}")/../lib.sh"

PKG="com.connor.music_player"
note() { echo "scenario(flac-track): $*"; }

adb_e shell wm size reset >/dev/null 2>&1 || true
adb_e shell wm density reset >/dev/null 2>&1 || true
adb_e shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true

. "$(dirname "${BASH_SOURCE[0]}")/server_lib.sh"
music_seed_track "E2E Artist/Flac Album/01 - Gamma Tone.flac" "Gamma Tone" "E2E Artist" "Flac Album" 1 440
music_seed_track "E2E Artist/Flac Album/02 - Delta Tone.mp3" "Delta Tone" "E2E Artist" "Flac Album" 2 550
music_fixture_write_manifest
music_server_start
music_device_reverse
music_app_configure_server "$PKG"
trap music_server_stop EXIT

e2e_launch "$PKG/.MainActivity"
e2e_wait_text "Playlists" 30
e2e_tap_text "Albums"
e2e_wait_text "Flac Album" 20
e2e_tap_text "Flac Album"
e2e_wait_text "Gamma Tone" 20
e2e_tap_text "Gamma Tone"

# The player reports playing (the mini player's toggle shows Pause).
e2e_wait_text "Pause" 20

# The defect's signature was playing-with-no-track, so the session
# state alone proves nothing: the flinger must show an active track
# whose client is this app. Retry briefly; the track appears within
# a second or two of the decoder starting on a healthy path.
app_pid=$(adb_e shell pidof "$PKG" | tr -d '\r')
[ -n "$app_pid" ] || { echo "FAIL: app process not running"; exit 1; }
found=0
for i in $(seq 15); do
    if adb_e shell dumpsys media.audio_flinger 2>/dev/null \
        | awk -v pid="$app_pid" '$1 ~ /^[0-9]+$/ && $2 == "yes" && $3 == pid { f=1 } END { exit !f }'; then
        found=1
        break
    fi
    sleep 1
done
[ "$found" = "1" ] || { echo "FAIL: no active AudioTrack for $PKG (pid $app_pid) while FLAC plays"; exit 1; }
e2e_screenshot 01-flac-playing-with-track

echo "20-flac-track OK"
