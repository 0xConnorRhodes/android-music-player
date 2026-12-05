#!/usr/bin/env bash
# Music Player: the player page's play/pause gestures work on a track
# with NO album art. The double-tap (burst) and two-finger tap (cover
# pulse) used to attach only when the track had artwork - the pane's
# whole gesture chain lived inside the artworkPath != null branch of
# ArtworkPane's modifier - so on a no-art track the artwork area (the
# placeholder letter tile) was dead to both gestures, and the pane
# carried no "Album art" node at all. The gestures now hang on the
# pane itself; this scenario pins it end to end on a track with no
# folder cover and no embedded art:
#
#   scripts/bin/android-e2e music_player 15-no-art-gestures                    # phone AVD
#   scripts/bin/android-e2e music_player 15-no-art-gestures --device-class fold # real fold/unfold
#
# Playback state truth: the transport row's content-desc flips
# Pause<->Play, plus (when parseable) the MediaSession PlaybackState
# in `dumpsys media_session` (3=playing, 2=paused), so the toggle is
# proven past the UI. Gestures are injected with movie_player's
# MT.java (dtap / tap2 - one process, exact timing inside Compose's
# double-tap window). The burst/pulse animations themselves are
# verified by 11/12 on a with-art track; here the toggle is the
# assertion, plus the "Album art" node existing at all (pre-fix it
# did not, which is what made the area untappable).
#
# Postures: phone AVD default + wm-override unfolded leg; fold AVD
# real `emu fold`/`unfold` (boot posture is whatever the last run
# left - set explicitly, see
# apps/android/learnings/pooled-fold-avd-boot-posture.md).
. "$(dirname "${BASH_SOURCE[0]}")/../lib.sh"

PKG="com.connor.music_player"
MT_SH="CLASSPATH=/data/local/tmp/mtinject.dex app_process /system/bin MT"
MT_SRC="$(dirname "${BASH_SOURCE[0]}")/../movie_player/MT.java"

note() { echo "scenario(noart): $*" >&2; }

adb_e shell wm size reset >/dev/null 2>&1 || true
adb_e shell wm density reset >/dev/null 2>&1 || true
adb_e shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true

# Seed the no-art album: one tone with text metadata only - no
# cover.jpg in the folder and no embedded picture, so the scanner
# finds no artwork for it. Guarded like 11/12 so a kept emulator is
# not re-seeded; a stray cover in the folder is removed so the
# fixture stays a no-art fixture.
if ! adb_e shell "test -f '/sdcard/Music/E2E Artist/No Art Album/01 - Gamma Tone.mp3'"; then
    tmp="/tmp/e2e-music-seed.mp3"
    ffmpeg -v error -y -f lavfi -i "sine=frequency=660:duration=30" \
        -metadata title="Gamma Tone" -metadata artist="E2E Artist" \
        -metadata album="No Art Album" -metadata album_artist="E2E Artist" \
        -metadata track=1 -id3v2_version 3 "$tmp"
    adb_e shell "mkdir -p '/sdcard/Music/E2E Artist/No Art Album'" >/dev/null
    adb_e push "$tmp" "/sdcard/Music/E2E Artist/No Art Album/01 - Gamma Tone.mp3" >/dev/null
fi
adb_e shell "rm -f '/sdcard/Music/E2E Artist/No Art Album/cover.jpg'" >/dev/null 2>&1 || true

# --- build + push the gesture injector (movie_player's MT.java) ------
build_mt() {
    : "${ANDROID_HOME:?ANDROID_HOME not set}"
    local w jar d8
    w=$(mktemp -d)
    jar="$ANDROID_HOME/platforms/android-35/android.jar"
    d8=$(ls "$ANDROID_HOME"/build-tools/*/d8 | sort -V | tail -1)
    javac --release 11 -cp "$jar" -d "$w" "$MT_SRC" || return 1
    "$d8" --lib "$jar" --release "$w"/MT.class --output "$w" || return 1
    adb_e push "$w/classes.dex" /data/local/tmp/mtinject.dex >/dev/null || return 1
}
build_mt || { echo "mt injector build failed"; exit 1; }

AVD_NAME=$(adb_e emu avd name 2>/dev/null | head -1 | tr -d '\r')
IS_FOLD=false
case "$AVD_NAME" in *fold*) IS_FOLD=true ;; esac
note "avd=$AVD_NAME fold=$IS_FOLD"

# --- display-aware screenshots (fold AVDs expose two displays; plain
# screencap hits a stale/black display 0 while folded) -----------------
display_id_for_hwc() { # HWC_DISPLAY_INDEX -> 64-bit display id
    local hwc="$1" ids id
    ids=$(adb_e shell dumpsys SurfaceFlinger --display-id 2>/dev/null | tr -d '\r')
    id=$(printf '%s' "$ids" | grep "(HWC display $hwc)" | grep -oE 'Display [0-9]+' | awk '{print $2}' | head -1)
    if [ -z "$id" ]; then
        echo "scenario(noart): no display id for HWC display $hwc" >&2
        return 1
    fi
    echo "$id"
    return 0
}

shot() { # HWC_DISPLAY_INDEX NAME
    if ! $IS_FOLD; then e2e_screenshot "$2"; return 0; fi
    local hwc="$1" id out
    id=$(display_id_for_hwc "$hwc") || return 1
    out="$E2E_OUT/$2.png"
    adb_e shell "screencap -d $id -p /sdcard/e2e_shot.png"
    adb_e pull /sdcard/e2e_shot.png "$out" >/dev/null
    adb_e shell rm -f /sdcard/e2e_shot.png >/dev/null
    head -c 8 "$out" | od -An -tx1 | grep -q "89 50 4e 47" || note "WARN: $out is not a PNG"
    note "screenshot: $out"
    return 0
}

# --- state helpers (11/12's, verbatim) --------------------------------
wait_dumpable() { # [TIMEOUT_S] - retry until the tree idles (spinner gone)
    local i
    for i in $(seq "${1:-30}"); do
        e2e_dump >/dev/null 2>&1 && return 0
        sleep 1
    done
    echo "FAIL: UI never became dumpable (idle)"; exit 1
}

player_page_open() { # the repeat control exists only on the player page
    if [ "$(e2e_desc_count "Repeat one")" -ge 1 ]; then return 0; fi
    if [ "$(e2e_desc_count "Repeat queue")" -ge 1 ]; then return 0; fi
    if [ "$(e2e_desc_count "Repeat off")" -ge 1 ]; then return 0; fi
    return 1
}

play_state_now() { # -> "playing" | "paused" | "" ("" = not on player page)
    if [ "$(e2e_desc_count "Pause")" -ge 1 ]; then echo playing
    elif [ "$(e2e_desc_count "Play")" -ge 1 ]; then echo paused
    else echo ""
    fi
    return 0
}

session_state() { # -> the app session's PlaybackState number ("3"
    # playing, "2" paused) or "" when the dump format is unparseable.
    adb_e shell dumpsys media_session 2>/dev/null | awk '
        /package=com.connor.music_player/ { inapp=1; next }
        inapp && /state=PlaybackState/ {
            if (match($0, /\([0-9]+\)/)) print substr($0, RSTART+1, RLENGTH-2)
            exit
        }'
    return 0
}

session_dump_artifact() {
    adb_e shell dumpsys media_session > "$E2E_OUT/media-session-dump.txt" 2>/dev/null
    return 0
}

other_of() { case "$1" in playing) echo paused ;; *) echo playing ;; esac; }

assert_session_matches() { # EXPECTED_STATE_NUMBER DESC
    local v
    v=$(session_state)
    if [ -n "$v" ] && [ "$v" != "$1" ]; then
        echo "FAIL: session PlaybackState=$v, want $1 ($2)"
        exit 1
    fi
    return 0
}

wait_play_state() { # EXPECTED [TIMEOUT_S] -> rc 1 if never reached
    local want="$1" t
    for t in $(seq "${2:-10}"); do
        if [ "$(play_state_now)" = "$want" ]; then return 0; fi
        sleep 1
    done
    return 1
}

art_center() { # -> "cx cy" from one dump; rc 1 (message on stderr) when missing
    local b
    b=$(e2e_node_bounds "Album art") || { echo "Album art node not in dump" >&2; return 1; }
    set -- $b
    echo "$(( ($1 + $3) / 2 )) $(( ($2 + $4) / 2 ))"
    return 0
}

dtap_art() { # CX CY - one exact-timing double tap (MT dtap, blocking)
    adb_e shell "$MT_SH dtap $1 $2 60 80 60"
}

tap2_art() { # CX CY - one two-finger tap on the art (MT tap2, blocking);
    # fingers land either side of the art center, both on the art.
    adb_e shell "$MT_SH tap2 $(( $1 - 50 )) $(( $2 - 40 )) $(( $1 + 50 )) $(( $2 + 40 ))"
}

# --- navigation (04's open_player_page, keyed on the play/pause desc) -
open_player_page() {
    e2e_launch "$PKG/.MainActivity"
    local i navigated=""
    for i in $(seq 30); do
        if player_page_open; then return 0; fi
        if [ -z "$navigated" ] && e2e_text_on_screen "Playlists"; then
            navigated=1
            e2e_tap_text "Up Next queue"
            e2e_wait_text "Up Next" 15
            e2e_tap_text "Back to player"
        fi
        sleep 1
    done
    echo "FAIL: player page never appeared"; exit 1
}

# --- one posture leg ---------------------------------------------------
# baseline -> double tap toggles -> two-finger tap toggles back, all on
# the no-art track.
gesture_leg() { # TAG HWC_DISPLAY
    local tag="$1" hwc="$2" cx cy s other ac
    s=$(play_state_now)
    if [ -z "$s" ]; then echo "FAIL: player page not open (no Pause/Play desc)"; exit 1; fi
    player_page_open || { echo "FAIL: repeat control missing - not the player page"; exit 1; }
    shot "$hwc" "$tag-00-baseline-$s"
    e2e_assert_status_bar_legible "$E2E_OUT/$tag-00-baseline-$s.png" "$tag-baseline-$s"
    # The regression pin: a no-art track's pane must still carry the
    # "Album art" node - pre-fix there was no node and no gesture.
    ac=$(art_center) || { echo "FAIL: album art node missing on a no-art track"; exit 1; }
    read cx cy <<<"$ac"
    other=$(other_of "$s")
    session_dump_artifact
    note "$tag: start=$s art_center=($cx,$cy) session=$(session_state)"

    dtap_art "$cx" "$cy"
    wait_play_state "$other" 10 || { echo "FAIL: double tap did not toggle to '$other' on a no-art track"; exit 1; }
    if [ "$other" = paused ]; then assert_session_matches 2 "after dtap (paused)"; else assert_session_matches 3 "after dtap (playing)"; fi
    shot "$hwc" "$tag-01-after-dtap-$other"
    note "$tag: double tap toggled to $other"

    tap2_art "$cx" "$cy"
    wait_play_state "$s" 10 || { echo "FAIL: two-finger tap did not toggle back to '$s' on a no-art track"; exit 1; }
    if [ "$s" = paused ]; then assert_session_matches 2 "after tap2 (paused)"; else assert_session_matches 3 "after tap2 (playing)"; fi
    shot "$hwc" "$tag-02-after-tap2-$s"
    e2e_assert_status_bar_legible "$E2E_OUT/$tag-02-after-tap2-$s.png" "$tag-back-$s"
    note "$tag: two-finger tap toggled back to $s"
    return 0
}

# --- posture switching (04's helpers) ----------------------------------
unfold_wm()    { adb_e shell wm size 2076x2152; adb_e shell wm density 480; sleep 3; }
posture_reset(){ adb_e shell wm size reset; adb_e shell wm density reset; sleep 3; }
fold_device()  { adb_e emu fold >/dev/null 2>&1 || adb_e shell cmd device_state state set 1 >/dev/null 2>&1; sleep 4; }
unfold_device(){ adb_e emu unfold >/dev/null 2>&1 || true; sleep 4; }

# --- leg 1: first posture, cold app -------------------------------------
e2e_launch "$PKG/.MainActivity"
e2e_wait_text "Playlists" 30
wait_dumpable 45
e2e_grant_tree_via_picker "Tap to choose the music folder" "Music"
e2e_tap_text "Albums"
e2e_wait_text "No Art Album" 20
e2e_tap_text "No Art Album"
e2e_wait_text "Gamma Tone" 20
e2e_tap_text "Gamma Tone"
e2e_wait_text "Pause" 20
e2e_tap_text "Up Next queue"
e2e_wait_text "Up Next" 15
e2e_tap_text "Back to player"
e2e_wait_text "Repeat one" 20   # launch default
if $IS_FOLD; then
    unfold_device               # pooled fold AVD boots in its LAST posture
    gesture_leg "01-unfolded" 0
    fold_device
    open_player_page
    gesture_leg "02-folded" 1
    unfold_device
else
    gesture_leg "01-folded" 0
    unfold_wm
    open_player_page
    gesture_leg "02-unfolded" 0
    posture_reset
fi

posture_reset
unfold_device
note "PASS: double-tap and two-finger tap toggle play/pause on a track with no album art"
echo "15-no-art-gestures OK"
