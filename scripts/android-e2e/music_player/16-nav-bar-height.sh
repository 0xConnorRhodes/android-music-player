#!/usr/bin/env bash
# Bottom navigation bar hugs its content at the 80dp spec height: the
# stock NavigationBar applied the navigationBars window inset as
# internal padding even though the mini player below it owns that
# inset (its spacer runs behind the gesture strip), inflating the bar
# to ~108dp. The bar now opts out of window insets. Also re-measures
# the mini player row: it must stay 91dp (the fix must not touch the
# now playing bar).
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

# Measure the navigation bar: the smallest near-full-width node that
# contains the "Tracks" tab label. At spec it is 80dp; with the inset
# double-count it measures ~108dp. Also measure the mini player row
# (same method as scenario 13) to prove it is unchanged at 91dp.
measure_bars() { # LABEL
    local label="$1" density dpi
    density=$(adb_e shell wm density | grep -oE '[0-9]+' | tail -1); dpi=${density:-420}
    echo "wm density=$dpi"
    e2e_dump > "$E2E_OUT/nav-dump-$label.xml"
    python3 - "$E2E_OUT/nav-dump-$label.xml" "$dpi" <<'PYEOF'
import re, sys
xml = open(sys.argv[1]).read(); dpi = float(sys.argv[2])
nodes = []
label = None
pause = None
for m in re.finditer(r"<node [^>]*>", xml):
    tag = m.group(0)
    bm = re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', tag)
    if not bm: continue
    b = tuple(map(int, bm.groups())); nodes.append(b)
    tm = re.search(r'text="([^"]*)"', tag)
    if tm and tm.group(1) == "Tracks": label = b
    dm = re.search(r'content-desc="([^"]*)"', tag)
    if dm and dm.group(1) in ("Pause", "Play"): pause = b
if label is None: sys.exit("FAIL: no Tracks tab label node")
lx, ly = (label[0]+label[2])//2, (label[1]+label[3])//2
cands = [b for b in nodes if b[0] <= lx <= b[2] and b[1] <= ly <= b[3]
         and (b[2]-b[0]) > 600 and 100 < (b[3]-b[1]) < 600]
if not cands: sys.exit("FAIL: no container node for navigation bar")
bar = min(cands, key=lambda b: b[3]-b[1])
bar_h = (bar[3]-bar[1]) * 160.0 / dpi
print(f"nav bar bounds={bar} height_dp={bar_h:.1f} dpi={dpi:.0f}")
if not (72 <= bar_h <= 88): sys.exit(f"FAIL: nav bar {bar_h:.1f}dp != 80dp +/-8")
if pause is None: sys.exit("FAIL: no Pause/Play node for mini player")
cx, cy = (pause[0]+pause[2])//2, (pause[1]+pause[3])//2
rows = [b for b in nodes if b[0] <= cx <= b[2] and b[1] <= cy <= b[3] and (b[2]-b[0]) > 600 and (b[3]-b[1]) > pause[3]-pause[1]]
if not rows: sys.exit("FAIL: no container node for mini player row")
row = min(rows, key=lambda b: b[3]-b[1])
row_h = 2 * (cy - row[1]) * 160.0 / dpi
print(f"mini player row bounds={row} height_dp={row_h:.1f} (2*(center-top))")
if not (81 <= row_h <= 101): sys.exit(f"FAIL: mini player row {row_h:.1f}dp != 91dp +/-10 (now playing bar must be unchanged)")
PYEOF
}

e2e_launch "$PKG/.MainActivity"
e2e_wait_text "Playlists" 30
e2e_grant_tree_via_picker "Tap to choose the music folder" "Music"
e2e_tap_text "Tracks"
e2e_wait_text "Alpha Tone" 20
if ! e2e_text_on_screen "Pause"; then
    e2e_tap_text "Alpha Tone"
fi
e2e_wait_text "Pause" 20
measure_bars folded | tee "$E2E_OUT/nav-height-folded.txt"
e2e_screenshot 01-nav-bar-folded
e2e_assert_status_bar_legible "$E2E_OUT/01-nav-bar-folded.png"

adb_e shell wm size 2076x2152 >/dev/null
adb_e shell wm density 480 >/dev/null
sleep 2
e2e_wait_text "Pause" 20
measure_bars unfolded | tee "$E2E_OUT/nav-height-unfolded.txt"
e2e_screenshot 02-nav-bar-unfolded
e2e_assert_status_bar_legible "$E2E_OUT/02-nav-bar-unfolded.png"

adb_e shell wm size reset >/dev/null 2>&1 || true
adb_e shell wm density reset >/dev/null 2>&1 || true

echo "16-nav-bar-height OK"
