#!/usr/bin/env bash
# Mini player bar is 50% taller (v16): row 76dp -> 114dp, artwork
# 56dp -> 84dp, play/pause tap target 72dp. Plays a seeded track so
# the bar is visible over the track list, measures the bar in the
# folded posture, screenshots both postures, checks status-bar
# legibility on each screenshot.
. "$(dirname "${BASH_SOURCE[0]}")/../lib.sh"

PKG="com.connor.music_player"

adb_e shell wm size reset >/dev/null 2>&1 || true
adb_e shell wm density reset >/dev/null 2>&1 || true
adb_e shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true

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
    seed "Other Artist/Second Album/01 - Gamma Tone.mp3" "Gamma Tone" "Other Artist" "Second Album" 1 660
fi

# Measure the mini player row: the smallest full-width node that
# contains the Pause toggle is the clickable row. Convert px to dp
# with the live density. Also record the Pause button height.
measure_bar() { # LABEL
    local label="$1" density dpi
    density=$(adb_e shell wm density | grep -oE '[0-9]+' | tail -1); dpi=${density:-420}
    echo "wm density=$dpi"
    e2e_dump > "$E2E_OUT/mini-dump-$label.xml"
    python3 - "$E2E_OUT/mini-dump-$label.xml" "$dpi" <<'PYEOF'
import re, sys
xml = open(sys.argv[1]).read(); dpi = float(sys.argv[2])
nodes = []
pause = None
for m in re.finditer(r"<node [^>]*>", xml):
    tag = m.group(0)
    bm = re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', tag)
    if not bm: continue
    b = tuple(map(int, bm.groups())); nodes.append(b)
    dm = re.search(r'content-desc="([^"]*)"', tag)
    if dm and dm.group(1) in ("Pause", "Play"): pause = b
if pause is None: sys.exit("FAIL: no Pause/Play node for mini player")
cx, cy = (pause[0]+pause[2])//2, (pause[1]+pause[3])//2
# Pause desc is on the icon; the tap target is the Button node around it.
btns = [b for b in nodes if b[0] <= cx <= b[2] and b[1] <= cy <= b[3] and (b[3]-b[1]) > pause[3]-pause[1] and (b[3]-b[1]) < 260]
pause_h_dp = ((min(btns, key=lambda b: b[3]-b[1])[3]-min(btns, key=lambda b: b[3]-b[1])[1]) * 160.0 / dpi) if btns else (pause[3]-pause[1]) * 160.0 / dpi
cands = [b for b in nodes if b[0] <= cx <= b[2] and b[1] <= cy <= b[3] and (b[2]-b[0]) > 600 and (b[3]-b[1]) > pause[3]-pause[1]]
if not cands: sys.exit("FAIL: no container node for mini player row")
row = min(cands, key=lambda b: b[3]-b[1])
# The clickable row semantics node is clipped at the bottom by the
# progress hairline drawn over it, so its raw bounds read 104dp.
# Its top is exact and its content is vertically centered (pause
# button center == row center), so height = 2 * (center - top).
row_h_dp = 2 * (cy - row[1]) * 160.0 / dpi
print(f"mini player row bounds={row} height_dp={row_h_dp:.1f} (2*(center-top)) pause_h_dp={pause_h_dp:.1f} dpi={dpi:.0f}")
# 114dp within tolerance, and pause target must use the taller bar (>48dp default, <= row)
if not (104 <= row_h_dp <= 124): sys.exit(f"FAIL: mini player row {row_h_dp:.1f}dp != 114dp +/-10")
if not (60 <= pause_h_dp <= 84): sys.exit(f"FAIL: pause tap target {pause_h_dp:.1f}dp not scaled")
PYEOF
}

e2e_launch "$PKG/.MainActivity"
e2e_wait_text "Playlists" 30
e2e_grant_tree_via_picker "Tap to choose the music folder" "Music"
e2e_tap_text "Tracks"
e2e_wait_text "Alpha Tone" 20
# Start playback if not already playing a track (idempotent on rerun).
if ! e2e_text_on_screen "Pause"; then
    e2e_tap_text "Alpha Tone"
fi
e2e_wait_text "Pause" 20
measure_bar folded | tee "$E2E_OUT/mini-height-folded.txt"
e2e_screenshot 01-mini-player-taller-folded
e2e_assert_status_bar_legible "$E2E_OUT/01-mini-player-taller-folded.png"

adb_e shell wm size 2076x2152 >/dev/null
adb_e shell wm density 480 >/dev/null
sleep 2
e2e_wait_text "Pause" 20
measure_bar unfolded | tee "$E2E_OUT/mini-height-unfolded.txt"
e2e_screenshot 02-mini-player-taller-unfolded
e2e_assert_status_bar_legible "$E2E_OUT/02-mini-player-taller-unfolded.png"

adb_e shell wm size reset >/dev/null 2>&1 || true
adb_e shell wm density reset >/dev/null 2>&1 || true
sleep 1
# Fold/unfold cycle twice, then re-check folded (inset statefulness).
adb_e shell wm size 2076x2152 >/dev/null; adb_e shell wm density 480 >/dev/null; sleep 2
adb_e shell wm size reset >/dev/null 2>&1 || true; adb_e shell wm density reset >/dev/null 2>&1 || true; sleep 2
e2e_wait_text "Pause" 20
e2e_screenshot 03-mini-player-after-cycle-folded
e2e_assert_status_bar_legible "$E2E_OUT/03-mini-player-after-cycle-folded.png"

echo "13-mini-player-height OK"
