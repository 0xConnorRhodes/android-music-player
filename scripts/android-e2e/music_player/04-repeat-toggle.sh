#!/usr/bin/env bash
# Music Player: the player-page repeat button toggles between exactly two
# states - repeat one <-> repeat queue (repeat all) - and repeat off is
# unreachable from it (v6; the old one -> all -> off cycle is gone).
#
#   scripts/bin/android-e2e music_player 04-repeat-toggle                    # phone AVD
#   scripts/bin/android-e2e music_player 04-repeat-toggle --device-class fold # real fold/unfold
#
# On the pooled fold AVD (pixel_9_pro_fold) the postures are real: boot is
# the unfolded inner display, `adb emu fold` moves to the cover, per-display
# screenshots (plain screencap grabs a stale display 0 there). On the phone
# AVD the unfolded leg is the wm-size override, the music_player convention.
# Each posture taps the button FOUR times and asserts the content-desc
# alternates exactly "Repeat one" <-> "Repeat queue" with "Repeat off"
# never on screen, screenshotting each displayed state.
. "$(dirname "${BASH_SOURCE[0]}")/../lib.sh"

PKG="com.connor.music_player"

note() { echo "scenario(repeat): $*" >&2; }

adb_e shell wm size reset >/dev/null 2>&1 || true
adb_e shell wm density reset >/dev/null 2>&1 || true
adb_e shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true

# Seed the two-track album (same fixtures as 02-playback). Pooled AVD boots
# are pristine, so this always seeds there; the guard keeps standalone runs
# against a kept emulator from re-seeding.
if ! adb_e shell "test -f '/sdcard/Music/E2E Artist/First Album/01 - Alpha Tone.mp3'"; then
    seed() {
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
fi

AVD_NAME=$(adb_e emu avd name 2>/dev/null | head -1 | tr -d '\r')
IS_FOLD=false
case "$AVD_NAME" in *fold*) IS_FOLD=true ;; esac
note "avd=$AVD_NAME fold=$IS_FOLD"

# --- display-aware screenshots (fold AVDs expose two displays; plain
# screencap grabs a stale/black display 0 - see clock/stopwatch-multi-fold) ---
shot() { # HWC_DISPLAY_INDEX NAME
    if ! $IS_FOLD; then e2e_screenshot "$2"; return; fi
    local hwc="$1" id out ids
    ids=$(adb_e shell dumpsys SurfaceFlinger --display-id 2>/dev/null | tr -d '\r')
    id=$(printf '%s' "$ids" | grep "(HWC display $hwc)" | grep -oE 'Display [0-9]+' | awk '{print $2}' | head -1)
    [ -n "$id" ] || { echo "scenario(repeat): no display id for HWC display $hwc" >&2; return 1; }
    out="$E2E_OUT/$2.png"
    adb_e shell "screencap -d $id -p /sdcard/e2e_shot.png"
    adb_e pull /sdcard/e2e_shot.png "$out" >/dev/null
    adb_e shell rm -f /sdcard/e2e_shot.png >/dev/null
    head -c 8 "$out" | od -An -tx1 | grep -q "89 50 4e 47" || note "WARN: $out is not a PNG"
    note "screenshot: $out"
}

# --- repeat state helpers ------------------------------------------------
repeat_state_now() { # -> "Repeat one" | "Repeat queue" | "Repeat off" | ""
    if [ "$(e2e_desc_count "Repeat one")" -ge 1 ]; then echo "Repeat one"
    elif [ "$(e2e_desc_count "Repeat queue")" -ge 1 ]; then echo "Repeat queue"
    elif [ "$(e2e_desc_count "Repeat off")" -ge 1 ]; then echo "Repeat off"
    else echo ""; fi
}

assert_no_off() {
    [ "$(e2e_desc_count "Repeat off")" -eq 0 ] \
        || { echo "FAIL: Repeat off on screen (must be unreachable)"; exit 1; }
}

other_of() { case "$1" in "Repeat one") echo "Repeat queue" ;; *) echo "Repeat one" ;; esac; }

wait_dumpable() { # [TIMEOUT_S] - retry until the tree idles (spinner gone)
    local i
    for i in $(seq "${1:-30}"); do
        e2e_dump >/dev/null 2>&1 && return 0
        sleep 1
    done
    echo "FAIL: UI never became dumpable (idle)"; exit 1
}

toggle_repeat() { # FROM -> prints NEW state; asserts the flip and no off
    local from="$1" to i
    to=$(other_of "$from")
    e2e_tap_desc "$from"
    for i in $(seq 10); do
        [ "$(e2e_desc_count "$to")" -ge 1 ] && break
        sleep 1
    done
    [ "$(e2e_desc_count "$to")" -ge 1 ] \
        || { echo "FAIL: tap on '$from' never produced '$to'"; exit 1; }
    [ "$(e2e_desc_count "$from")" -eq 0 ] \
        || { echo "FAIL: '$from' still on screen after tap"; exit 1; }
    assert_no_off
    printf '%s' "$to"
}

repeat_leg() { # TAG HWC_DISPLAY - 4 taps, alternating exactly, shots of each state
    local tag="$1" hwc="$2" state i
    state=$(repeat_state_now)
    case "$state" in
        "Repeat one"|"Repeat queue") ;;
        *) echo "FAIL: player page repeat control missing (state='$state')"; exit 1 ;;
    esac
    assert_no_off
    for i in 1 2 3 4; do
        state=$(toggle_repeat "$state")
        note "$tag tap $i -> $state"
    done
    # Screenshot both displayed states, reading the state fresh from the dump
    # right before each shot so the filename matches what is on screen. After
    # the even tap count the state equals the leg's start; one toggle lands on
    # the other.
    shot_current "$tag" "$hwc"
    state=$(toggle_repeat "$state")
    shot_current "$tag" "$hwc"
}

shot_current() { # TAG HWC_DISPLAY - fresh-dump read, then screenshot that state
    local tag="$1" hwc="$2" s
    s=$(repeat_state_now)
    case "$s" in
        "Repeat one") shot "$hwc" "$tag-state-repeat-one" ;;
        "Repeat queue") shot "$hwc" "$tag-state-repeat-all" ;;
        *) echo "FAIL: unexpected repeat state '$s' at screenshot time"; exit 1 ;;
    esac
}

# --- posture switching ----------------------------------------------------
unfold_wm()    { adb_e shell wm size 2076x2152; adb_e shell wm density 480; sleep 3; }
posture_reset(){ adb_e shell wm size reset; adb_e shell wm density reset; sleep 3; }
fold_device()  { adb_e emu fold >/dev/null 2>&1 || adb_e shell cmd device_state state set 1 >/dev/null 2>&1; sleep 4; }
unfold_device(){ adb_e emu unfold >/dev/null 2>&1 || true; sleep 4; }

# Re-open the player page after an activity-recreating posture change: the
# process (and its MediaController, repeat state included) survives - and in
# practice the player page itself survives too (nav state is kept), so the
# app may already be there. If it instead landed on the library with the
# mini bar, navigate in via the queue page. Whichever state the service
# kept, it must be one of the two.
open_player_page() {
    e2e_launch "$PKG/.MainActivity"
    local i s navigated=""
    for i in $(seq 30); do
        s=$(repeat_state_now)
        case "$s" in "Repeat one"|"Repeat queue") printf '%s' "$s"; return 0 ;; esac
        if [ -z "$navigated" ] && e2e_text_on_screen "Playlists"; then
            navigated=1
            e2e_tap_text "Up Next queue"
            e2e_wait_text "Up Next" 15
            e2e_tap_text "Back to player"
        fi
        sleep 1
    done
    echo "FAIL: player page repeat control never appeared"; exit 1
}

# --- leg 1: first posture, cold app --------------------------------------
e2e_launch "$PKG/.MainActivity"
e2e_wait_text "Playlists" 30
# The cold-start loaded-gate spinner (see music_player learnings) animates
# until the first playlist sync attempt settles, keeping uiautomator from
# idling - wait for a dumpable tree before the first tap.
wait_dumpable 45
e2e_grant_tree_via_picker "Tap to choose the music folder" "Music"
e2e_tap_text "Albums"
e2e_wait_text "First Album" 20
e2e_tap_text "First Album"
e2e_wait_text "Alpha Tone" 20
e2e_tap_text "Alpha Tone"
e2e_wait_text "Pause" 20
e2e_tap_text "Up Next queue"
e2e_wait_text "Up Next" 15
e2e_tap_text "Back to player"
e2e_wait_text "Repeat one" 20   # launch default
assert_no_off

if $IS_FOLD; then
    repeat_leg "01-unfolded" 0
    fold_device
    open_player_page >/dev/null
    repeat_leg "02-folded" 1
    unfold_device
    open_player_page >/dev/null
    # transition cycle: one toggle, still exactly two states, no off
    st=$(repeat_state_now)
    st=$(toggle_repeat "$st")
    shot 0 "03-unfold-again-$st"
else
    repeat_leg "01-folded" 0
    unfold_wm
    open_player_page >/dev/null
    repeat_leg "02-unfolded" 0
    posture_reset
    open_player_page >/dev/null
    st=$(repeat_state_now)
    st=$(toggle_repeat "$st")
    shot 0 "03-fold-again-$st"
fi

posture_reset
unfold_device
note "PASS: repeat button alternates Repeat one <-> Repeat queue, off unreachable"
echo "04-repeat-toggle OK"
