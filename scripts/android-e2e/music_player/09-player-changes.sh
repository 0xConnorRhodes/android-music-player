#!/usr/bin/env bash
# Music Player player-page changes (v7), one scenario, five behaviors:
#   1. ReplayGain readout removed from the player page (the RG-tagged
#      fixture WOULD have shown "ReplayGain -6.0 dB" before v7; the
#      playback behavior itself is untouched).
#   2. Long-press on the album art opens the zoomable viewer; system
#      back returns to the player page.
#   3. Queue wrap-around: Next at the last queue item wraps to the
#      first (with the launch-default repeat one active).
#   4. Previous two-stage: past the 3s threshold the first press
#      rewinds the current track (position resets, same track); the
#      second press goes to the previous queue track.
#   5. Pull-down starting at the player page's top header opens the
#      search overlay directly (no dismiss-first bounce).
#
#   scripts/bin/android-e2e music_player 09-player-changes                    # phone AVD
#   scripts/bin/android-e2e music_player 09-player-changes --device-class fold # real fold/unfold
#
# Postures: on the phone AVD the unfolded leg is the wm-size override
# (music_player convention); on the pooled fold AVD the boot posture is
# the unfolded inner display and `adb emu fold` moves to the cover.
# Every leg runs the full behavior sequence and screenshots each state.
. "$(dirname "${BASH_SOURCE[0]}")/../lib.sh"

PKG="com.connor.music_player"

note() { echo "scenario(player-changes): $*" >&2; }

adb_e shell wm size reset >/dev/null 2>&1 || true
adb_e shell wm density reset >/dev/null 2>&1 || true
adb_e shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true

# Sync isolation (01-library's pattern): without a marker the app syncs
# playlists against PRODUCTION infra-music_player, and a cold start
# pushes whatever the local store holds. Running right after 08, that
# is how 08's Cold Start Mix / Cloud Arrives fixtures kept landing in
# Connor's real data (8 pairs by 2026-11-20; 08 now also pm clears at
# cleanup, this is the second wall). A unique per-run name names a DB
# that does not exist: the pull 404s to an empty list and pushes go
# nowhere. Force-stop first so the next launch is a cold start that
# actually reads the marker.
E2E_DB_NAME="infra-music_player_e2e_$(date +%s)"
adb_e shell am force-stop "$PKG" >/dev/null 2>&1 || true
adb_e shell "run-as $PKG sh -c 'mkdir -p files && echo $E2E_DB_NAME > files/e2e_couch_db'"

# Seeds: the two First Album tones (same as 02/04), a third tone with a
# real ReplayGain track gain (the readout-removal probe), and a folder
# cover so the album art pane has a real image to long-press.
if ! adb_e shell "test -f '/sdcard/Music/E2E Artist/First Album/03 - RG Tone.mp3'" || \
   ! adb_e shell "test -f '/sdcard/Music/E2E Artist/First Album/cover.jpg'"; then
    seed() {
        local rel="$1" title="$2" no="$3" freq="$4"
        local tmp="/tmp/e2e-music-seed.mp3"
        ffmpeg -v error -y -f lavfi -i "sine=frequency=${freq}:duration=30" \
            -metadata title="$title" -metadata artist="E2E Artist" \
            -metadata album="First Album" -metadata album_artist="E2E Artist" \
            -metadata track="$no" -id3v2_version 3 "$tmp"
        adb_e shell "mkdir -p '/sdcard/Music/$(dirname "$rel")'" >/dev/null
        adb_e push "$tmp" "/sdcard/Music/$rel" >/dev/null
    }
    seed "E2E Artist/First Album/01 - Alpha Tone.mp3" "Alpha Tone" 1 440
    seed "E2E Artist/First Album/02 - Beta Tone.mp3" "Beta Tone" 2 550
    # REPLAYGAIN_TRACK_GAIN=-6.0 dB -> SMART mode + repeat-one context
    # yields -6.0 dB effective; before v7 the player page showed
    # "ReplayGain -6.0 dB" for this track (TagReader's TXXX path is
    # unit-pinned in TagReaderTest).
    tmp="/tmp/e2e-music-seed.mp3"
    ffmpeg -v error -y -f lavfi -i "sine=frequency=770:duration=30" \
        -metadata title="RG Tone" -metadata artist="E2E Artist" \
        -metadata album="First Album" -metadata album_artist="E2E Artist" \
        -metadata track=3 -metadata REPLAYGAIN_TRACK_GAIN="-6.0 dB" \
        -id3v2_version 3 "$tmp"
    adb_e shell "mkdir -p '/sdcard/Music/E2E Artist/First Album'" >/dev/null
    adb_e push "$tmp" "/sdcard/Music/E2E Artist/First Album/03 - RG Tone.mp3" >/dev/null
    ffmpeg -v error -y -f lavfi -i testsrc2=size=512x512 -frames:v 1 /tmp/e2e-cover.jpg
    adb_e push /tmp/e2e-cover.jpg "/sdcard/Music/E2E Artist/First Album/cover.jpg" >/dev/null
fi

AVD_NAME=$(adb_e emu avd name 2>/dev/null | head -1 | tr -d '\r')
IS_FOLD=false
case "$AVD_NAME" in *fold*) IS_FOLD=true ;; esac
note "avd=$AVD_NAME fold=$IS_FOLD"

# Display-aware screenshots on the fold AVD (plain screencap grabs a
# stale/black display 0 there - see 04-repeat-toggle).
shot() { # HWC_DISPLAY_INDEX NAME
    if ! $IS_FOLD; then e2e_screenshot "$2"; return; fi
    local hwc="$1" id out ids
    ids=$(adb_e shell dumpsys SurfaceFlinger --display-id 2>/dev/null | tr -d '\r')
    id=$(printf '%s' "$ids" | grep "(HWC display $hwc)" | grep -oE 'Display [0-9]+' | awk '{print $2}' | head -1)
    [ -n "$id" ] || { echo "scenario(player-changes): no display id for HWC display $hwc" >&2; return 1; }
    out="$E2E_OUT/$2.png"
    adb_e shell "screencap -d $id -p /sdcard/e2e_shot.png"
    adb_e pull /sdcard/e2e_shot.png "$out" >/dev/null
    adb_e shell rm -f /sdcard/e2e_shot.png >/dev/null
    head -c 8 "$out" | od -An -tx1 | grep -q "89 50 4e 47" || note "WARN: $out is not a PNG"
    note "screenshot: $out"
}

wait_dumpable() { # [TIMEOUT_S] - cold-start loaded-gate spinner keeps
                  # uiautomator from idling (see music_player learnings)
    local i
    for i in $(seq "${1:-45}"); do
        e2e_dump >/dev/null 2>&1 && return 0
        sleep 1
    done
    echo "FAIL: UI never became dumpable (idle)"; exit 1
}

# The position text on the player page: the SeekBar row shows the
# current time and the "0:30" duration; the position is the other one.
position_seconds() {
    e2e_dump | grep -oE 'text="[0-9]+:[0-9]{2}"' | tr -d '"' | sed 's/text=//' |
        grep -v '^0:30$' | head -1 | awk -F: '{ print ($1 * 60) + $2 }'
}

assert_player_page() {
    [ "$(e2e_desc_count "Repeat one")" -ge 1 ] || e2e_desc_count "Repeat queue" >/dev/null 2>&1
    if [ "$(e2e_desc_count "Repeat one")" -eq 0 ] && [ "$(e2e_desc_count "Repeat queue")" -eq 0 ]; then
        echo "FAIL: player page controls not on screen"; exit 1
    fi
}

# Get back to the library root from wherever the app restored: a
# posture change recreates the activity and the nav stack can come back
# on the album detail (deepest destination), the player page, etc.
go_library() {
    local i
    for i in $(seq 12); do
        e2e_text_on_screen "Playlists" && return 0
        if [ "$(e2e_desc_count "Repeat one")" -ge 1 ] || [ "$(e2e_desc_count "Repeat queue")" -ge 1 ]; then
            e2e_tap_desc "Close player"
        else
            adb_e shell input keyevent BACK
        fi
        sleep 1
    done
    echo "FAIL: never reached the library root"; exit 1
}

# --- one full behavior sequence per posture; HWC index for shots ---------
leg() { # TAG HWC
    local tag="$1" hwc="$2" pos pos2 i

    e2e_launch "$PKG/.MainActivity"
    wait_dumpable 45
    # Whatever the recreation restored (player page, album detail) is
    # unwound to the library root so every leg starts deterministically.
    go_library
    e2e_wait_text "Playlists" 10
    e2e_grant_tree_via_picker "Tap to choose the music folder" "Music"
    # Wait, then tap: right after the standalone-picker grant the tree
    # can stay busy (DocumentsUI teardown + rescan publish) and dumps
    # fail for several seconds (seen standalone on the pooled phone AVD).
    e2e_wait_text "Albums" 20
    e2e_tap_text "Albums"
    e2e_wait_text "First Album" 20
    e2e_tap_text "First Album"
    e2e_wait_text "RG Tone" 20
    e2e_tap_text "RG Tone"
    e2e_wait_text "Pause" 20
    e2e_tap_desc "Up Next queue"
    e2e_wait_text "Up Next" 20
    e2e_assert_text "Alpha Tone"
    e2e_assert_text "Beta Tone"
    e2e_assert_text "RG Tone"
    e2e_tap_text "Back to player"
    e2e_wait_text "First Album" 20   # context label = player page open
    assert_player_page
    shot "$hwc" "$tag-01-player-page"

    # 1. ReplayGain readout removed: the RG-tagged track is playing, the
    #    label the pre-v7 build rendered is gone.
    if e2e_text_on_screen "ReplayGain"; then
        echo "FAIL: ReplayGain readout still on the player page"; exit 1
    fi

    # 4. Previous two-stage. Pause FIRST and read the FROZEN position:
    #    pausing after a position read races the 30s wrap (repeat one),
    #    and a pause landing just after a wrap leaves the position below
    #    the rewind threshold - Previous then SKIPS to Beta instead of
    #    rewinding (in-suite flake under load, runs 3+4). If the frozen
    #    position is under the threshold, resume and try again.
    pos=""
    for i in $(seq 6); do
        e2e_tap_desc "Pause"
        for i in $(seq 10); do
            [ "$(e2e_desc_count "Play")" -ge 1 ] && break
            sleep 1
        done
        [ "$(e2e_desc_count "Play")" -ge 1 ] || { echo "FAIL: playback did not pause"; exit 1; }
        pos=$(position_seconds)
        [ -n "$pos" ] && [ "$pos" -ge 5 ] && break
        e2e_tap_desc "Play"   # landed just after a wrap; resume and retry
        sleep 2
    done
    [ -n "$pos" ] && [ "$pos" -ge 5 ] || { echo "FAIL: position never passed the rewind threshold (pos='$pos')"; exit 1; }
    note "$tag rewind leg: frozen position ${pos}s"
    e2e_tap_desc "Previous track"
    for i in $(seq 10); do
        pos2=$(position_seconds)
        [ -n "$pos2" ] && [ "$pos2" -lt 3 ] && break
        sleep 1
    done
    [ -n "$pos2" ] && [ "$pos2" -lt 3 ] \
        || { echo "FAIL: first previous press did not rewind (was ${pos}s, now '${pos2}s')"; exit 1; }
    e2e_assert_text "RG Tone"   # same track, rewound to its start
    note "$tag rewind ok: ${pos}s -> ${pos2}s"
    # Second press (position below the threshold) -> previous track.
    e2e_tap_desc "Previous track"
    e2e_wait_text "Beta Tone" 15
    note "$tag second press -> previous track Beta"

    # 3. Queue wrap-around: Beta -> RG (advance), RG (last item) -> Alpha.
    e2e_tap_desc "Next track"
    e2e_wait_text "RG Tone" 15
    e2e_tap_desc "Next track"
    e2e_wait_text "Alpha Tone" 15
    note "$tag next at end of queue wrapped to Alpha"
    shot "$hwc" "$tag-02-after-wrap"

    # 2. Long-press the album art -> zoomable viewer; back returns.
    read -r art_x art_y <<< "$(e2e_node_center "Album art")"
    adb_e shell input swipe "$art_x" "$art_y" "$art_x" "$art_y" 1200 >/dev/null
    for i in $(seq 10); do
        [ "$(e2e_desc_count "Zoomed album art")" -ge 1 ] && break
        sleep 1
    done
    [ "$(e2e_desc_count "Zoomed album art")" -ge 1 ] \
        || { echo "FAIL: artwork viewer did not open on long-press"; exit 1; }
    shot "$hwc" "$tag-03-artwork-viewer"
    adb_e shell input keyevent BACK
    for i in $(seq 10); do
        [ "$(e2e_desc_count "Zoomed album art")" -eq 0 ] && break
        sleep 1
    done
    [ "$(e2e_desc_count "Zoomed album art")" -eq 0 ] \
        || { echo "FAIL: artwork viewer did not close on back"; exit 1; }
    assert_player_page
    shot "$hwc" "$tag-04-after-viewer-back"
    note "$tag artwork viewer open/back ok"

    # 5. Pull-down from the top header region -> search overlay directly
    #    (no dismiss first). Slow pull from the Close player button.
    read -r hdr_x hdr_y <<< "$(e2e_node_center "Close player")"
    adb_e shell input swipe "$hdr_x" "$hdr_y" "$hdr_x" $((hdr_y + 1300)) 1600 >/dev/null
    e2e_wait_text "Search songs, albums, artists" 15
    shot "$hwc" "$tag-05-search-from-header"
    note "$tag header pull opened search"
    # Two BACKs: the first hides the soft keyboard, the second dismisses
    # the overlay (03-search's dance). The player page must remain.
    adb_e shell input keyevent BACK
    sleep 1
    if e2e_text_on_screen "Search songs, albums, artists"; then
        adb_e shell input keyevent BACK
        sleep 1
    fi
    if e2e_text_on_screen "Search songs, albums, artists"; then
        echo "FAIL: search overlay did not dismiss"; exit 1
    fi
    assert_player_page
    shot "$hwc" "$tag-06-after-search-back"
    note "$tag search overlay dismissed back to player"
}

# Posture switching (see 04-repeat-toggle).
unfold_wm()    { adb_e shell wm size 2076x2152 >/dev/null; adb_e shell wm density 480 >/dev/null; sleep 3; }
posture_reset(){ adb_e shell wm size reset >/dev/null; adb_e shell wm density reset >/dev/null; sleep 3; }
fold_device()  { adb_e emu fold >/dev/null 2>&1 || adb_e shell cmd device_state state set 1 >/dev/null 2>&1; sleep 4; }
unfold_device(){ adb_e emu unfold >/dev/null 2>&1 || true; sleep 4; }

# Re-open the player page after an activity-recreating posture change:
# playback (and the queue) live in the service and survive; the player
# page usually restores too, otherwise navigate in via the mini bar.
reopen_player() {
    e2e_launch "$PKG/.MainActivity"
    local i
    for i in $(seq 30); do
        if [ "$(e2e_desc_count "Repeat one")" -ge 1 ] || [ "$(e2e_desc_count "Repeat queue")" -ge 1 ]; then
            return 0
        fi
        if e2e_text_on_screen "Playlists" && e2e_text_on_screen "Pause"; then
            e2e_tap_desc "Up Next queue"
            e2e_wait_text "Up Next" 15
            e2e_tap_text "Back to player"
        fi
        sleep 1
    done
    echo "FAIL: player page never reappeared after posture change"; exit 1
}

if $IS_FOLD; then
    leg "01-unfolded" 0
    fold_device
    reopen_player >/dev/null
    leg "02-folded" 1
    unfold_device
    reopen_player >/dev/null
    # Transition cycle: the wrap state persisted through unfold.
    assert_player_page
    e2e_assert_text "Alpha Tone"
    shot 0 "03-unfold-again"
else
    leg "01-folded" 0
    unfold_wm
    reopen_player >/dev/null
    leg "02-unfolded" 0
    posture_reset
    reopen_player >/dev/null
    assert_player_page
    e2e_assert_text "Alpha Tone"
    shot 0 "03-fold-again"
fi

posture_reset
unfold_device
note "PASS: readout gone, viewer + back, wrap-around, previous two-stage, header pull search"
echo "09-player-changes OK"
