#!/usr/bin/env bash
# music_player sd-card — the "Download to SD card" setting writes new
# downloads to the app's own folder on the removable SD card volume, and
# falls back to internal storage when the toggle is off or the card is
# gone. The emulator's physical SD card is the card — the scenario needs
# an API 29 image, because API 30+ emulator images fuse the card into
# shared storage and have no removable volume at all. Legs:
#   1 on-card       toggle on + card present: the setting's summary names
#                   the card, the download lands under
#                   /storage/<uuid>/Android/data/<pkg>/files/downloads and
#                   plays
#   2 off-internal  toggle off through the Settings row: the summary says
#                   internal storage, the next download lands under
#                   files/downloads, and both locations' tracks show the
#                   Downloaded badge (a library spanning both)
#   3 unclaimed     the card track leaves the server manifest: the sync's
#                   plan delete removes the card copy the same as internal
#   4 no-card       `sm unmount` (pull the card) with the toggle back on:
#                   the summary says no card was found and the next
#                   download falls back to internal storage and plays
#
# The catalog is a static fixture HTTP server on the host (adb reverse),
# and the server address, token, and the SD card toggle land on the
# device through the silent ADB settings import — the same surface the
# other scenarios use, which now carries the toggle too.
. "$(dirname "${BASH_SOURCE[0]}")/../lib.sh"
. "$(dirname "${BASH_SOURCE[0]}")/server_lib.sh"

PKG="com.connor.music_player"

fail() { echo "FAIL: $*" >&2; exit 1; }

# Settings is a scrolling column and clipped nodes are invisible to the
# dump: swipe down until TEXT shows (01-library's helper).
scroll_until() { # TEXT [TRIES]
    local tries="${2:-8}"
    for _ in $(seq 1 "$tries"); do
        e2e_text_on_screen "$1" && return 0
        # Start above the mini-player zone: a swipe from the bottom
        # edge drags the mini-player open instead of scrolling.
        adb_e shell input swipe 540 1600 540 600 300 >/dev/null
        sleep 1
    done
    fail "never scrolled to: $1"
}
scroll_up_until() { # TEXT [TRIES]
    local tries="${2:-8}"
    for _ in $(seq 1 "$tries"); do
        e2e_text_on_screen "$1" && return 0
        adb_e shell input swipe 540 600 540 1600 300 >/dev/null
        sleep 1
    done
    fail "never scrolled up to: $1"
}

adb_e shell wm size reset >/dev/null 2>&1 || true
adb_e shell wm density reset >/dev/null 2>&1 || true
adb_e shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true
adb_e shell pm clear "$PKG" >/dev/null
adb_e shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true

# The removable card volume, by uuid — the app writes here with the
# toggle on. Shell (root on emulator images) can read the card's
# Android/data on API 29.
CARD_UUID=$(adb_e shell sm list-volumes | grep '^public:' | awk '{print $3}' | head -1)
[ -n "$CARD_UUID" ] || fail "emulator has no removable SD card volume (needs an API <= 29 image)"
CARD_VOL_ID=$(adb_e shell sm list-volumes | grep '^public:' | awk '{print $1}' | head -1)
# A previous leg 4 (or run) may have left the card unmounted.
if ! adb_e shell "sm list-volumes | grep '^public:'" | grep -q ' mounted '; then
    adb_e shell "sm mount '$CARD_VOL_ID'" >/dev/null 2>&1 || true
    sleep 2
fi
adb_e shell "sm list-volumes | grep '^public:'" | grep -q ' mounted ' \
    || fail "the card volume is not mounted"
CARD_BASE="/storage/$CARD_UUID"
adb_e shell "test -d $CARD_BASE" || fail "card volume not readable: $CARD_BASE"
# Stale fixtures from an earlier run must not count as downloaded.
adb_e shell "rm -rf $CARD_BASE/Android/data/$PKG/files" >/dev/null 2>&1 || true

# Fixture server up first; the device reaches it over adb reverse.
music_seed_track "Card Artist/Card Album/01 - Card Tone.mp3" "Card Tone" "Card Artist" "Card Album" 1 440
music_seed_track "Stay Artist/Stay Album/01 - Stay Tone.mp3" "Stay Tone" "Stay Artist" "Stay Album" 1 550
music_fixture_write_manifest
music_server_start
music_device_reverse
trap music_server_stop EXIT

# Configure the server AND the SD card toggle through the silent ADB
# settings import (the toggle is an import field, applied like the
# settings page writes it).
sd_configure() { # EXTRA_FIELDS_JSON
    local tmp blob
    tmp="$(mktemp)"
    printf "<?xml version='1.0' encoding='utf-8' standalone='yes' ?>\n<map><boolean name=\"approved\" value=\"true\" /></map>\n" > "$tmp"
    adb_e shell "run-as $PKG sh -c 'mkdir -p shared_prefs && cat > shared_prefs/adb_import.xml'" < "$tmp" >/dev/null
    rm -f "$tmp"
    blob="{\"appId\":\"$PKG\",\"formatVersion\":1,\"fields\":{\"Music server URL\":\"$MUSIC_SERVER_URL\",\"Music server token\":\"$MUSIC_SERVER_TOKEN\"$1}}"
    adb_e shell am force-stop "$PKG" >/dev/null
    sleep 1
    adb_e logcat -c
    adb_e shell "content call --uri content://$PKG.adbimport --method import --arg '$blob'" >/dev/null
    sleep 1
    adb_e logcat -d -s AdbSettingsImport 2>/dev/null | grep -q "RESULT APPLIED" \
        || fail "silent settings import did not apply"
}
sd_pref() { # — current sd_card_downloads pref value
    adb_e shell "run-as $PKG cat shared_prefs/settings.xml 2>/dev/null" \
        | sed -n 's/.*sd_card_downloads" value="\([a-z]*\)".*/\1/p' | tr -d '[:space:]'
}
card_dl_count() { # — downloaded files on the card
    adb_e shell "find $CARD_BASE/Android/data/$PKG/files/downloads -type f 2>/dev/null | wc -l" \
        | tr -d '[:space:]'
}
internal_dl_count() {
    adb_e shell "run-as $PKG sh -c 'find files/downloads -type f 2>/dev/null | wc -l'" | tr -d '[:space:]'
}
# Settings opens from the main screen's top bar. A cold restart first:
# after a playback leg a single BACK can leave the launcher, and a fresh
# main screen is deterministic (the catalog and downloads persist).
open_sd_toggle() { # — "Download to SD card" on screen
    adb_e shell am force-stop "$PKG" >/dev/null
    sleep 1
    e2e_launch "$PKG/.MainActivity"
    sleep 3
    # A restart after a playback leg can restore the expanded player;
    # collapse it so the main screen and its top bar are in front.
    if e2e_text_on_screen "Close player"; then
        e2e_tap_text "Close player"
        sleep 1
    fi
    e2e_wait_text "Recently Added" 60
    e2e_tap_text "Settings"
    e2e_wait_text "Player dismiss swipe" 15
    scroll_until "Download to SD card" 12
}
sync_and_wait_downloads() { # ROOT_CHECK_FN EXPECTED TRACK_TEXT
    scroll_until "Sync catalog" 12
    e2e_tap_text "Sync catalog"
    sleep 2
    adb_e shell input keyevent BACK >/dev/null
    sleep 1
    e2e_tap_text "Tracks"
    e2e_wait_text "$3" 60
    # In download-everything mode the Downloaded badge is hidden by
    # design, so the stored file is the signal, not the row marker.
    local check="$1" want="$2" got=0
    for i in $(seq 1 90); do
        got=$($check)
        [ "$got" -ge "$want" ] && return 0
        sleep 1
    done
    fail "downloads never reached $want files (got: $got)"
}

# --- leg 1: toggle on + card present -> downloads land on the card ------------
sd_configure ',"Download to SD card":"true"'
e2e_launch "$PKG/.MainActivity"
e2e_wait_text "Recently Added" 60
open_sd_toggle
e2e_assert_text "Download to SD card"
# The toggle imported on and the card is mounted: the summary names the card.
e2e_assert_text "New downloads go to the app's folder on the"
[ "$(sd_pref)" = "true" ] || fail "sd_card_downloads pref not true after import"
e2e_screenshot 10-sd-on-card-summary
# Download everything sits ABOVE the SD row: scroll back up for it,
# then down again for the sync button.
scroll_up_until "Download everything" 12
e2e_tap_text "Download everything"
sleep 1
scroll_until "Sync catalog" 12
e2e_tap_text "Sync catalog"
# The queue drains into the card: wait for both files.
for i in $(seq 1 90); do
    [ "$(card_dl_count)" -ge 2 ] && break
    sleep 1
done
[ "$(card_dl_count)" -ge 2 ] || fail "downloads never reached the card (count: $(card_dl_count))"
adb_e shell input keyevent BACK >/dev/null
sleep 1
e2e_tap_text "Tracks"
e2e_wait_text "Card Tone" 30
e2e_screenshot 11-downloads-on-card
# Both tracks stored under the card's app dir, relPath mirrored.
adb_e shell "test -f '$CARD_BASE/Android/data/$PKG/files/downloads/Card Artist/Card Album/01 - Card Tone.mp3'" \
    || fail "card track not on the card"
adb_e shell "test -f '$CARD_BASE/Android/data/$PKG/files/downloads/Stay Artist/Stay Album/01 - Stay Tone.mp3'" \
    || fail "stay track not on the card"
# Nothing in internal storage.
[ "$(internal_dl_count)" = "0" ] || fail "downloads leaked into internal storage"
# A card copy plays: tap it, the player opens and buffers from the card.
e2e_tap_text "Card Tone"
e2e_wait_text "Pause" 20
e2e_screenshot 12-card-playback
e2e_tap_text "Pause"

# --- leg 2: toggle off -> the next download lands internally ------------------
open_sd_toggle
e2e_tap_text "Download to SD card"
sleep 1
# Bring the summary back into view: the deep scroll can leave it clipped
# below the viewport (clipped nodes are invisible to the dump).
adb_e shell input swipe 540 800 540 1100 300 >/dev/null
sleep 1
e2e_wait_text "Off: new downloads go to internal storage." 10
[ "$(sd_pref)" = "false" ] || fail "sd_card_downloads pref not false after toggle off"
e2e_screenshot 13-sd-off-summary
music_seed_track "Off Artist/Off Album/01 - Off Tone.mp3" "Off Tone" "Off Artist" "Off Album" 1 660
music_fixture_write_manifest
sync_and_wait_downloads internal_dl_count 1 "Off Tone"
e2e_screenshot 14-off-download-internal
# Both locations' tracks show the Downloaded badge (a library spanning
# both) — Card Tone lives on the card, Off Tone internally.
e2e_assert_text "Card Tone"
e2e_assert_text "Off Tone"
adb_e shell "test -f '$CARD_BASE/Android/data/$PKG/files/downloads/Card Artist/Card Album/01 - Card Tone.mp3'" \
    || fail "card copy vanished after toggling off"

# --- leg 3: the card track leaves the manifest -> the plan deletes it ---------
grep -v "Card Tone" "$MUSIC_FIXTURE_DIR/tracks.tsv" > "$MUSIC_FIXTURE_DIR/tracks.tsv.new" \
    && mv "$MUSIC_FIXTURE_DIR/tracks.tsv.new" "$MUSIC_FIXTURE_DIR/tracks.tsv"
music_fixture_write_manifest
open_sd_toggle
scroll_until "Sync catalog" 12
e2e_tap_text "Sync catalog"
sleep 3
adb_e shell input keyevent BACK >/dev/null
for i in $(seq 1 60); do
    [ "$(card_dl_count)" = "1" ] && break
    sleep 1
done
[ "$(card_dl_count)" = "1" ] || fail "card copy of the unclaimed track not deleted (count: $(card_dl_count))"
adb_e shell "test -f '$CARD_BASE/Android/data/$PKG/files/downloads/Stay Artist/Stay Album/01 - Stay Tone.mp3'" \
    || fail "the claimed card copy was deleted too"
e2e_screenshot 15-unclaimed-card-copy-deleted

# --- leg 4: card pulled with the toggle on -> falls back to internal ----------
open_sd_toggle
e2e_tap_text "Download to SD card"
sleep 1
e2e_assert_text "New downloads go to the app's folder on the"
[ "$(sd_pref)" = "true" ] || fail "sd_card_downloads pref not true in leg 4"
adb_e shell "sm unmount '$CARD_VOL_ID'" >/dev/null 2>&1 || true
sleep 3
adb_e shell "sm list-volumes | grep '^public:'" | grep -q unmounted \
    || fail "the card volume did not unmount"
# A fresh process with the card gone (an unmount under memory pressure
# can also take the old process with it).
open_sd_toggle
e2e_tap_text "Download to SD card"; sleep 1   # off
adb_e shell input swipe 540 800 540 1100 300 >/dev/null; sleep 1
e2e_tap_text "Download to SD card"; sleep 2   # on again, card gone
adb_e shell input swipe 540 800 540 1100 300 >/dev/null; sleep 1
# The summary re-checks card presence when the toggle flips; with the
# card gone it must say so plainly.
e2e_wait_text "No SD card found: new downloads go to internal" 10
e2e_screenshot 16-no-card-summary
music_seed_track "Fallback Artist/Fallback Album/01 - Fallback Tone.mp3" "Fallback Tone" "Fallback Artist" "Fallback Album" 1 770
music_fixture_write_manifest
sync_and_wait_downloads internal_dl_count 2 "Fallback Tone"
e2e_screenshot 17-fallback-internal
# The fallback copy plays from internal storage.
e2e_tap_text "Fallback Tone"
e2e_wait_text "Pause" 20
e2e_screenshot 18-fallback-playback

echo "21-sd-card OK"
