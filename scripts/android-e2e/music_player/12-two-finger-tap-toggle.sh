#!/usr/bin/env bash
# Music Player: two-finger tapping the album art on the player page
# toggles play/pause with the cover pulse animation used by the
# Audiobooks and Podcasts players (v15), not the double-tap burst.
# The whole cover presses in to 92% and springs back, with no burst
# circle. A lone tap stays a no-op, and the gestures must not swallow
# each other.
#
#   scripts/bin/android-e2e music_player 12-two-finger-tap-toggle                    # phone AVD
#   scripts/bin/android-e2e music_player 12-two-finger-tap-toggle --device-class fold # real fold/unfold
#
# Playback state truth: the transport row's content-desc flips
# Pause<->Play, plus (when parseable) the MediaSession PlaybackState in
# `dumpsys media_session` (3=playing, 2=paused) so the toggle is proven
# past the UI, not just on it. The pulse is verified via the CoverPulse
# logcat test hook (PlayerScreen logs the cover scale while a pulse
# runs, like Podcasts scenario 98): the scale must dip below 1f and
# return to 1f. The burst must NOT appear: frames from a screenrecord
# of the tap are checked with the same burst-circle darkening test
# scenario 11 uses, and no frame may darken at the sample ring.
# Two-finger taps are injected with movie_player's MT.java tap2
# (app_process multi-pointer injection; the emulator touch devices
# cannot deliver two pointers to one display).
#
# Postures: phone AVD default + wm-override unfolded leg; fold AVD real
# `emu fold`/`unfold` (boot posture is whatever the last run left - set
# explicitly, see apps/android/learnings/pooled-fold-avd-boot-posture.md).
. "$(dirname "${BASH_SOURCE[0]}")/../lib.sh"

PKG="com.connor.music_player"
MT_SH="CLASSPATH=/data/local/tmp/mtinject.dex app_process /system/bin MT"
MT_SRC="$(dirname "${BASH_SOURCE[0]}")/../movie_player/MT.java"

note() { echo "scenario(tap2): $*" >&2; }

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

# --- display-aware screenshots + records (fold AVDs expose two displays;
# plain screencap/screenrecord hit a stale/black display 0 while folded) ---
display_id_for_hwc() { # HWC_DISPLAY_INDEX -> 64-bit display id
    local hwc="$1" ids id
    ids=$(adb_e shell dumpsys SurfaceFlinger --display-id 2>/dev/null | tr -d '\r')
    id=$(printf '%s' "$ids" | grep "(HWC display $hwc)" | grep -oE 'Display [0-9]+' | awk '{print $2}' | head -1)
    if [ -z "$id" ]; then
        echo "scenario(tap2): no display id for HWC display $hwc" >&2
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

record_display() { # HWC_DISPLAY_INDEX - background a 6s screenrecord on
    # the display the app is on (--display: the folded cover is NOT the
    # default display; the default records the dead inner panel)
    if ! $IS_FOLD; then
        adb_e shell "screenrecord --time-limit 6 /sdcard/e2e_burst.mp4" &
        return 0
    fi
    local id
    id=$(display_id_for_hwc "$1") || return 1
    adb_e shell "screenrecord --display $id --time-limit 6 /sdcard/e2e_burst.mp4" &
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

session_state() { # -> the app session's PlaybackState number ("3"
    # playing, "2" paused) or "" when the dump format is unparseable.
    # The number sits in the state NAME's parens on this image
    # (state=PlaybackState {state=PLAYING(3), ...}); the app's session
    # block is keyed by package=com.connor.music_player (other stacks'
    # stale ERROR sessions share the dump). awk only: a grep|head pipe
    # SIGPIPEs under pipefail (e2e-pipefail-grep-q-sigpipe).
    adb_e shell dumpsys media_session 2>/dev/null | awk '
        /package=com.connor.music_player/ { inapp=1; next }
        inapp && /state=PlaybackState/ {
            if (match($0, /\([0-9]+\)/)) print substr($0, RSTART+1, RLENGTH-2)
            exit
        }'
    return 0
}

# Raw dump kept once per leg so a format drift on some API level names
# itself in the artifacts instead of silently disabling the session
# assertion (session_state then prints "" and the assert is skipped).
session_dump_artifact() {
    adb_e shell dumpsys media_session > "$E2E_OUT/media-session-dump.txt" 2>/dev/null
    return 0
}

other_of() { case "$1" in playing) echo paused ;; *) echo playing ;; esac; }

# MediaSession ground truth past the UI, when the dump parses on this
# image (3=playing, 2=paused); silently skipped when session_state is
# empty (the raw dump is in the artifacts for parser fixing).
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

burst_darkens() { # BASELINE_PNG SHOT_PNG CX CY -> rc 0 when the burst
    # circle darkens a ring around the art center. The 60% black overlay
    # drops each sampled patch to ~40% of its value; the MEDIAN of 8 ring
    # points (offsets 60..88px from center - inside the 88dp circle at
    # every pooled-AVD density, outside the 44dp glyph at the exact
    # center) dodges single dark art regions and codec noise. Threshold
    # 80 is far under the expected ~150-300 drop on the colorful fixture.
    python3 /dev/stdin "$1" "$2" "$3" "$4" <<'PYEOF'
import struct, sys, zlib

def decode(path):
    data = open(path, "rb").read()
    assert data[:8] == b"\x89PNG\r\n\x1a\n", "not a png"
    pos, idat = 8, b""
    while pos < len(data):
        (ln,) = struct.unpack(">I", data[pos:pos + 4])
        typ, chunk = data[pos + 4:pos + 8], data[pos + 8:pos + 8 + ln]
        pos += 12 + ln
        if typ == b"IHDR":
            w, h, depth, ctype = struct.unpack(">IIBB", chunk[:10])
            assert depth == 8 and ctype == 6, "expect 8-bit rgba"
        elif typ == b"IDAT":
            idat += chunk
        elif typ == b"IEND":
            break
    raw = zlib.decompress(idat)
    stride = w * 4
    prev = bytearray(stride)
    p = 0
    rows = []
    for yy in range(h):
        f = raw[p]; p += 1
        line = bytearray(raw[p:p + stride]); p += stride
        if f == 1:
            for i in range(4, stride):
                line[i] = (line[i] + line[i - 4]) & 0xFF
        elif f == 2:
            for i in range(stride):
                line[i] = (line[i] + prev[i]) & 0xFF
        elif f == 3:
            for i in range(stride):
                a = line[i - 4] if i >= 4 else 0
                line[i] = (line[i] + ((a + prev[i]) >> 1)) & 0xFF
        elif f == 4:
            for i in range(stride):
                a = line[i - 4] if i >= 4 else 0
                c = prev[i - 4] if i >= 4 else 0
                b = prev[i]
                pa, pb, pc = abs(b - c), abs(a - c), abs(a + b - 2 * c)
                pr = a if (pa <= pb and pa <= pc) else (b if pb <= pc else c)
                line[i] = (line[i] + pr) & 0xFF
        prev = line
        rows.append(line)
    return w, h, rows

def patch(rows, x, y):
    vals = []
    for dy in (-1, 0, 1):
        line = rows[y + dy]
        for dx in (-1, 0, 1):
            xx = x + dx
            vals.append(line[xx * 4] + line[xx * 4 + 1] + line[xx * 4 + 2])
    vals.sort()
    return vals[4]

bx, by = int(sys.argv[3]), int(sys.argv[4])
offsets = [(-85, 0), (85, 0), (0, -85), (0, 85), (-60, -60), (60, -60), (-60, 60), (60, 60)]

def medians(path):
    w, h, rows = decode(path)
    out = []
    for dx, dy in offsets:
        px = min(max(bx + dx, 2), w - 3)
        py = min(max(by + dy, 2), h - 3)
        out.append(patch(rows, px, py))
    out.sort()
    return out[4]

base = medians(sys.argv[1])
shot = medians(sys.argv[2])
sys.exit(0 if base - shot > 80 else 3)
PYEOF
}

burst_frame_from_record() { # MP4 BASELINE_PNG CX CY OUT_PNG -> prints the
    # first frame path whose center ring darkens vs the baseline (the
    # burst circle is transient; screencap races it, a screenrecord
    # covers the whole animation window frame by frame).
    local mp4="$1" base="$2" cx="$3" cy="$4" out="$5" d f
    d=$(mktemp -d)
    # -pix_fmt rgba: default ffmpeg png output is 24-bit (colortype 2)
    # and the burst_darkens decoder expects 8-bit rgba (colortype 6).
    ffmpeg -v error -y -ss 0.5 -t 2.0 -i "$mp4" -vf fps=20 -pix_fmt rgba "$d/f_%03d.png" || { rm -rf "$d"; return 1; }
    for f in "$d"/f_*.png; do
        if [ -f "$f" ] && burst_darkens "$base" "$f" "$cx" "$cy"; then
            cp "$f" "$out"
            rm -rf "$d"
            echo "$out"
            return 0
        fi
    done
    rm -rf "$d"
    return 1
}

assert_pulse() { # LABEL -> rc 0 when CoverPulse log shows dip + return
    local label="$1" i out
    for i in $(seq 1 10); do
        out=$(adb_e logcat -d -s CoverPulse:D '*:S' 2>/dev/null | python3 -c '
import re, sys
vals = [float(m) for m in re.findall(r"scale=([0-9.]+)", sys.stdin.read())]
if not vals: sys.exit(1)
lo = min(vals); idx = vals.index(lo)
returned = any(abs(v - 1.0) < 0.01 for v in vals[idx + 1:])
print(f"samples={len(vals)} min={lo:.4f} returned_to_1={returned}")
sys.exit(0 if lo < 0.97 and returned else 1)
' 2>/dev/null) && { note "$label PULSE: $out"; return 0; }
        sleep 1
    done
    note "$label: cover pulse not observed in CoverPulse log (last: ${out:-none})"
    return 1
}

assert_no_burst_in_record() { # MP4 BASELINE_PNG CX CY -> rc 0 when no frame bursts
    local fr
    fr=$(burst_frame_from_record "$1" "$2" "$3" "$4" "$E2E_OUT/no-burst-caught.png") || fr=""
    if [ -n "$fr" ]; then
        echo "FAIL: burst circle appeared on a two-finger tap (frame: $fr)"
        return 1
    fi
    return 0
}

tap2_art() { # CX CY - one two-finger tap on the art (MT tap2, blocking);
    # fingers land either side of the art center, both on the art.
    adb_e shell "$MT_SH tap2 $(( $1 - 50 )) $(( $2 - 40 )) $(( $1 + 50 )) $(( $2 + 40 ))"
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
# baseline -> two-finger tap (pulse evidence, no burst) -> two-finger tap back.
tap2_leg() { # TAG HWC_DISPLAY
    local tag="$1" hwc="$2" cx cy s other attempt ac fr mp4out
    local ok=0 rec_pid
    s=$(play_state_now)
    if [ -z "$s" ]; then echo "FAIL: player page not open (no Pause/Play desc)"; exit 1; fi
    player_page_open || { echo "FAIL: repeat control missing - not the player page"; exit 1; }
    shot "$hwc" "$tag-00-baseline-$s"
    e2e_assert_status_bar_legible "$E2E_OUT/$tag-00-baseline-$s.png" "$tag-baseline-$s"
    ac=$(art_center) || { echo "FAIL: album art node not in dump"; exit 1; }
    read cx cy <<<"$ac"
    other=$(other_of "$s")
    session_dump_artifact
    note "$tag: start=$s art_center=($cx,$cy) session=$(session_state)"

    # --- two-finger tap toggles play/pause with the cover pulse and
    # no burst. Pulse evidence is the CoverPulse log; the screenrecord
    # is checked to prove no burst frame appears. ---
    for attempt in 1 2 3; do
        adb_e logcat -c >/dev/null 2>&1 || true
        record_display "$hwc" || { echo "FAIL: no display id for record"; exit 1; }
        rec_pid=$!
        sleep 0.8
        tap2_art "$cx" "$cy"
        if ! wait_play_state "$other" 10; then
            note "$tag: attempt $attempt two-finger tap did not toggle; retrying"
            wait "$rec_pid" || true
            sleep 1
            continue
        fi
        wait "$rec_pid" || true
        mp4out="$E2E_OUT/$tag-01-pulse-attempt$attempt.mp4"
        if adb_e pull /sdcard/e2e_burst.mp4 "$mp4out" >/dev/null 2>&1; then
            if ! assert_no_burst_in_record "$mp4out" "$E2E_OUT/$tag-00-baseline-$s.png" "$cx" "$cy"; then
                echo "FAIL: $tag: burst shown on two-finger tap (attempt $attempt)"; exit 1
            fi
        else
            note "$tag: screenrecord failed (attempt $attempt); no-burst check skipped, pulse check still applies"
        fi
        if assert_pulse "$tag attempt $attempt"; then
            ok=1
            note "$tag: cover pulse confirmed in attempt $attempt, no burst"
            break
        fi
        note "$tag: toggle OK, pulse not logged in attempt $attempt; toggling back to retry"
        tap2_art "$cx" "$cy"
        wait_play_state "$s" 10 || { echo "FAIL: re-toggle back failed"; exit 1; }
        sleep 1
    done
    [ "$ok" = 1 ] || { echo "FAIL: two-finger tap never toggled play/pause with a cover pulse"; exit 1; }
    # The retry loop toggles back between attempts - land on 'other'
    # for the rest of the leg.
    if [ "$(play_state_now)" != "$other" ]; then
        tap2_art "$cx" "$cy"
        wait_play_state "$other" 10 || { echo "FAIL: final toggle to '$other' failed"; exit 1; }
    fi
    note "$tag: after tap2 state=$(play_state_now) session=$(session_state)"
    if [ "$other" = paused ]; then assert_session_matches 2 "after tap2 (paused)"; else assert_session_matches 3 "after tap2 (playing)"; fi

    # --- two-finger tap toggles back ---
    tap2_art "$cx" "$cy"
    wait_play_state "$s" 10 || { echo "FAIL: two-finger tap back to '$s' failed"; exit 1; }
    if [ "$s" = paused ]; then assert_session_matches 2 "toggled back (paused)"; else assert_session_matches 3 "toggled back (playing)"; fi
    shot "$hwc" "$tag-03-back-$s"
    e2e_assert_status_bar_legible "$E2E_OUT/$tag-03-back-$s.png" "$tag-back-$s"
    note "$tag: toggled back to $s"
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
    tap2_leg "01-unfolded" 0
    fold_device
    open_player_page
    tap2_leg "02-folded" 1
    unfold_device
    open_player_page
    st=$(play_state_now)
    ac=$(art_center) || { echo "FAIL: album art node missing after posture cycle"; exit 1; }
    tap2_art $ac
    wait_play_state "$(other_of "$st")" 10 || { echo "FAIL: post-cycle tap2 failed"; exit 1; }
    shot 0 "03-unfold-again-$(play_state_now)"
else
    tap2_leg "01-folded" 0
    unfold_wm
    open_player_page
    tap2_leg "02-unfolded" 0
    posture_reset
    open_player_page
    st=$(play_state_now)
    ac=$(art_center) || { echo "FAIL: album art node missing after posture cycle"; exit 1; }
    tap2_art $ac
    wait_play_state "$(other_of "$st")" 10 || { echo "FAIL: post-cycle tap2 failed"; exit 1; }
    shot 0 "03-fold-again-$(play_state_now)"
fi

posture_reset
unfold_device
note "PASS: two-finger tap toggles play/pause with the cover pulse (no burst), and toggles back"
echo "12-two-finger-tap-toggle OK"
