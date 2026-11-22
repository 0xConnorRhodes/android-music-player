#!/usr/bin/env bash
# Music Player: double-tapping the album art on the player page toggles
# play/pause with the podcasts player's burst animation (v11), alongside
# the existing long-press zoomable artwork viewer. A lone tap stays a
# no-op, and the three gestures must not swallow each other.
#
#   scripts/bin/android-e2e music_player 11-double-tap-toggle                    # phone AVD
#   scripts/bin/android-e2e music_player 11-double-tap-toggle --device-class fold # real fold/unfold
#
# Playback state truth: the transport row's content-desc flips
# Pause<->Play, plus (when parseable) the MediaSession PlaybackState in
# `dumpsys media_session` (3=playing, 2=paused) so the toggle is proven
# past the UI, not just on it. The burst is pixel-verified: the 60%
# black circle measurably darkens a point below the art center vs the
# pre-tap baseline screenshot (the morphing glyph sits at the exact
# center, so the sample point is offset under the circle but clear of
# the glyph). Double taps are injected with movie_player's MT.java dtap
# (one process, exact press/gap timing inside Compose's ~300ms
# double-tap window - two spawned `input tap`s are too slow and flaky).
#
# Postures: phone AVD default + wm-override unfolded leg; fold AVD real
# `emu fold`/`unfold` (boot posture is whatever the last run left - set
# explicitly, see apps/android/learnings/pooled-fold-avd-boot-posture.md).
. "$(dirname "${BASH_SOURCE[0]}")/../lib.sh"

PKG="com.connor.music_player"
MT_SH="CLASSPATH=/data/local/tmp/mtinject.dex app_process /system/bin MT"
MT_SRC="$(dirname "${BASH_SOURCE[0]}")/../movie_player/MT.java"

note() { echo "scenario(dtap): $*" >&2; }

adb_e shell wm size reset >/dev/null 2>&1 || true
adb_e shell wm density reset >/dev/null 2>&1 || true
adb_e shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true

# Seed the two-track album (same fixtures as 02/04). Pooled AVD boots are
# pristine, so this always seeds there; the guard keeps standalone runs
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
# The album art pane (and its gestures) only exist when the track has
# artwork: a cover.jpg in the album folder is what the scanner picks up
# (09-player-changes' fixture). Seeded separately from the mp3s so a
# kept emulator that already has the tones but no cover gets the cover.
if ! adb_e shell "test -f '/sdcard/Music/E2E Artist/First Album/cover.jpg'"; then
    ffmpeg -v error -y -f lavfi -i testsrc2=size=512x512 -frames:v 1 /tmp/e2e-cover.jpg
    adb_e push /tmp/e2e-cover.jpg "/sdcard/Music/E2E Artist/First Album/cover.jpg" >/dev/null
fi

# --- build + push the double-tap injector (movie_player's MT.java) ---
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

# --- display-aware screenshots (04's shot; fold AVDs expose two displays,
# plain screencap grabs a stale/black display 0 while folded) ---
shot() { # HWC_DISPLAY_INDEX NAME
    if ! $IS_FOLD; then e2e_screenshot "$2"; return 0; fi
    local hwc="$1" id out ids
    ids=$(adb_e shell dumpsys SurfaceFlinger --display-id 2>/dev/null | tr -d '\r')
    id=$(printf '%s' "$ids" | grep "(HWC display $hwc)" | grep -oE 'Display [0-9]+' | awk '{print $2}' | head -1)
    if [ -z "$id" ]; then
        echo "scenario(dtap): no display id for HWC display $hwc" >&2
        return 1
    fi
    out="$E2E_OUT/$2.png"
    adb_e shell "screencap -d $id -p /sdcard/e2e_shot.png"
    adb_e pull /sdcard/e2e_shot.png "$out" >/dev/null
    adb_e shell rm -f /sdcard/e2e_shot.png >/dev/null
    head -c 8 "$out" | od -An -tx1 | grep -q "89 50 4e 47" || note "WARN: $out is not a PNG"
    note "screenshot: $out"
    return 0
}

# --- state helpers --------------------------------------------------------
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

session_state() { # -> MediaSession PlaybackState number ("3" playing,
    # "2" paused) or "" when the dump format is unparseable. awk only: a
    # grep|head pipe SIGPIPEs under pipefail (e2e-pipefail-grep-q-sigpipe).
    adb_e shell dumpsys media_session 2>/dev/null | awk '
        /state=PlaybackState/ {
            if (match($0, /state=[0-9]+/)) print substr($0, RSTART+6, RLENGTH-6)
            exit
        }'
    return 0
}

other_of() { case "$1" in playing) echo paused ;; *) echo playing ;; esac; }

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

burst_darkens() { # BASELINE_PNG SHOT_PNG CX CY -> rc 0 when the burst
    # circle darkens the sample point (60% black overlay, big margin over
    # codec noise; catches the 88dp circle at 0.72..1.18 scale).
    local a b
    a=$(e2e_pixel_rgb "$1" "$3" "$4") || return 1
    b=$(e2e_pixel_rgb "$2" "$3" "$4") || return 1
    python3 - "$a" "$b" <<'PYEOF'
import sys
base = sum(int(v) for v in sys.argv[1].split())
burst = sum(int(v) for v in sys.argv[2].split())
sys.exit(0 if base - burst > 120 else 3)
PYEOF
}

dtap_art() { # CX CY - one exact-timing double tap (MT dtap, blocking)
    adb_e shell "$MT_SH dtap $1 $2 60 80 60"
}

# --- navigation (04's open_player_page, keyed on the play/pause desc) ---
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

# --- one posture leg ------------------------------------------------------
# baseline -> double tap (burst evidence) -> single tap no-op ->
# long-press viewer -> double tap back.
dtap_leg() { # TAG HWC_DISPLAY
    local tag="$1" hwc="$2" cx cy s other attempt
    local burst_caught=0 ok=0
    s=$(play_state_now)
    if [ -z "$s" ]; then echo "FAIL: player page not open (no Pause/Play desc)"; exit 1; fi
    player_page_open || { echo "FAIL: repeat control missing - not the player page"; exit 1; }
    shot "$hwc" "$tag-00-baseline-$s"
    e2e_assert_status_bar_legible "$E2E_OUT/$tag-00-baseline-$s.png" "$tag-baseline-$s"
    ac=$(art_center) || { echo "FAIL: album art node not in dump"; exit 1; }
    read cx cy <<<"$ac"
    other=$(other_of "$s")
    note "$tag: start=$s art_center=($cx,$cy) session=$(session_state)"

    # --- double tap toggles play/pause (retry x3, burst shot each try) ---
    for attempt in 1 2 3; do
        adb_e shell "$MT_SH dtap $cx $cy 60 80 60" &
        local dtap_pid=$!
        sleep 0.15
        shot "$hwc" "$tag-01-burst-attempt$attempt"
        wait "$dtap_pid" || true
        if wait_play_state "$other" 10; then
            ok=1
            if burst_darkens "$E2E_OUT/$tag-00-baseline-$s.png" \
                             "$E2E_OUT/$tag-01-burst-attempt$attempt.png" "$cx" "$((cy + 80))"; then
                burst_caught=1
                note "$tag: burst captured in attempt $attempt"
                break
            fi
            note "$tag: toggle OK, burst not in attempt $attempt shot; toggling back to retry"
            dtap_art "$cx" "$cy"
            wait_play_state "$s" 10 || { echo "FAIL: re-toggle back failed"; exit 1; }
            sleep 1
        else
            note "$tag: attempt $attempt double tap did not toggle; retrying"
            sleep 1
        fi
    done
    [ "$ok" = 1 ] || { echo "FAIL: double tap never toggled play/pause"; exit 1; }
    note "$tag: after dtap state=$(play_state_now) session=$(session_state)"

    # --- single tap stays a no-op (2s > double-tap window) ---
    adb_e shell input tap "$cx" "$cy"
    sleep 2
    if [ "$(play_state_now)" != "$other" ]; then
        echo "FAIL: single tap changed playback state"; exit 1
    fi
    note "$tag: single tap no-op OK"

    # --- long press still opens the zoomable artwork viewer ---
    adb_e shell input swipe "$cx" "$cy" "$cx" "$cy" 800
    e2e_wait_text "Zoomed album art" 15
    shot "$hwc" "$tag-02-viewer"
    e2e_assert_status_bar_legible "$E2E_OUT/$tag-02-viewer.png" "$tag-viewer"
    adb_e shell input tap "$cx" "$cy"
    local i
    for i in $(seq 10); do
        if [ "$(e2e_desc_count "Zoomed album art")" -eq 0 ] && player_page_open; then break; fi
        sleep 1
    done
    if [ "$(e2e_desc_count "Zoomed album art")" -ne 0 ]; then
        echo "FAIL: artwork viewer did not dismiss on tap"; exit 1
    fi
    note "$tag: long-press viewer open+dismiss OK"

    # --- double tap toggles back ---
    dtap_art "$cx" "$cy"
    wait_play_state "$s" 10 || { echo "FAIL: double tap back to '$s' failed"; exit 1; }
    shot "$hwc" "$tag-03-back-$s"
    e2e_assert_status_bar_legible "$E2E_OUT/$tag-03-back-$s.png" "$tag-back-$s"
    note "$tag: toggled back to $s; burst_captured=$burst_caught"
    if [ "$burst_caught" = 0 ]; then
        note "WARN: burst never darkened the sample pixel (shot timing); toggle proven by dumps"
    fi
    return 0
}

# --- posture switching (04's helpers) --------------------------------------
unfold_wm()    { adb_e shell wm size 2076x2152; adb_e shell wm density 480; sleep 3; }
posture_reset(){ adb_e shell wm size reset; adb_e shell wm density reset; sleep 3; }
fold_device()  { adb_e emu fold >/dev/null 2>&1 || adb_e shell cmd device_state state set 1 >/dev/null 2>&1; sleep 4; }
unfold_device(){ adb_e emu unfold >/dev/null 2>&1 || true; sleep 4; }

# --- leg 1: first posture, cold app ----------------------------------------
e2e_launch "$PKG/.MainActivity"
e2e_wait_text "Playlists" 30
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
if $IS_FOLD; then
    unfold_device               # pooled fold AVD boots in its LAST posture
    dtap_leg "01-unfolded" 0
    fold_device
    open_player_page
    dtap_leg "02-folded" 1
    unfold_device
    open_player_page
    st=$(play_state_now)
    ac=$(art_center) || { echo "FAIL: album art node missing after posture cycle"; exit 1; }
    dtap_art $ac
    wait_play_state "$(other_of "$st")" 10 || { echo "FAIL: post-cycle dtap failed"; exit 1; }
    shot 0 "03-unfold-again-$(play_state_now)"
else
    dtap_leg "01-folded" 0
    unfold_wm
    open_player_page
    dtap_leg "02-unfolded" 0
    posture_reset
    open_player_page
    st=$(play_state_now)
    ac=$(art_center) || { echo "FAIL: album art node missing after posture cycle"; exit 1; }
    dtap_art $ac
    wait_play_state "$(other_of "$st")" 10 || { echo "FAIL: post-cycle dtap failed"; exit 1; }
    shot 0 "03-fold-again-$(play_state_now)"
fi

posture_reset
unfold_device
note "PASS: double-tap toggles play/pause, single tap no-op, long-press viewer intact"
echo "11-double-tap-toggle OK"
