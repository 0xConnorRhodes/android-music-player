#!/usr/bin/env bash
# Music Player Recently Added (v17): the dynamic playlist.
#
# Legs:
#   1. Seed three tracks in a known order (Delta, Epsilon, Zeta, with
#      increasing mtimes). First rescan seeds firstSeen from mtime, so
#      Recently Added appears pinned on the Playlists tab with the
#      membership newest first: Zeta, Epsilon, Delta.
#   2. Its row menu offers Play but NOT Rename/Delete, and its detail
#      screen has NO "Add tracks" action and no Reorder handles. Play
#      from the detail starts playback (mini player Pause appears).
#      Tapping a track ROW (not just the header Play) also starts
#      playback, of the tapped track: the queue page's Now playing
#      marker sits on the tapped row.
#   3. A normal playlist still works: create "Normal Mix", its detail
#      HAS "Add tracks", add Delta to it, and it syncs to the scratch
#      CouchDB. On the tab, Recently Added stays pinned above it.
#   4. Drop a new file (Eta), force-stop, relaunch (onCreate rescan):
#      Eta is at the top of Recently Added. The CouchDB document
#      playlist:recently-added carries dynamic:"recentlyAdded" and
#      the same ordered trackIds.
#   5. Change-only write: record the doc's updatedAt, relaunch again
#      with no library change, and the doc's updatedAt is unchanged
#      (no churn). Screenshots in folded and unfolded postures, with
#      status-bar legibility asserted on each.
#   6. Cold start straight into the detail: force-stop, relaunch, and
#      open Recently Added the moment the tab shows it (the playlist
#      snapshot lands before the library index finishes loading).
#      The rows must resolve to real track rows on their own once the
#      index lands, without leaving the screen, and a row tap then
#      plays (the dead-rows fix).
#
# Sync isolation follows 08: a scratch database (infra-music_player_e2e)
# via the debug e2e_couch_db marker, deleted at the end, and pm clear
# so no fixture can leak into production data.
#
# Needs, on the ThinkPad host:
#   MUSIC_E2E_COUCH_PASS_FILE   file with the CouchDB admin password
. "$(dirname "${BASH_SOURCE[0]}")/../lib.sh"

PKG="com.connor.music_player"
COUCH="https://db.example.com/infra-music_player_e2e"
COUCH_PASS_FILE="${MUSIC_E2E_COUCH_PASS_FILE:-/tmp/music-e2e-couch-pass}"
[ -f "$COUCH_PASS_FILE" ] || { echo "missing couch pass file $COUCH_PASS_FILE"; exit 1; }

adb_e shell wm size reset >/dev/null 2>&1 || true
adb_e shell wm density reset >/dev/null 2>&1 || true

# Under host load the emulator can report booted before external
# storage is writable; seeding then fails with Permission denied on
# /sdcard/Music. Wait until /sdcard answers before the first seed.
for i in $(seq 1 30); do
    adb_e shell "mkdir -p /sdcard/Music" >/dev/null 2>&1 && break
    sleep 2
done
adb_e shell "mkdir -p /sdcard/Music" >/dev/null

seed() { # RELPATH TITLE FREQ
    local tmp="/tmp/e2e-music-recent-$3.mp3"
    ffmpeg -v error -y -f lavfi -i "sine=frequency=$3:duration=30" \
        -metadata title="$2" -metadata artist="Recent Artist" \
        -metadata album="Recent Album" -metadata album_artist="Recent Artist" \
        -id3v2_version 3 "$tmp"
    adb_e shell "mkdir -p '/sdcard/Music/$(dirname "$1")'" >/dev/null
    adb_e push "$tmp" "/sdcard/Music/$1" >/dev/null
    sleep 2
}
# Order matters: increasing mtimes, so the mtime seed orders them
# Zeta (newest), Epsilon, Delta on the first scan.
seed "Recent Artist/Recent Album/01 - Delta Tone.mp3" "Delta Tone" 440
seed "Recent Artist/Recent Album/02 - Epsilon Tone.mp3" "Epsilon Tone" 550
seed "Recent Artist/Recent Album/03 - Zeta Tone.mp3" "Zeta Tone" 660

# --- scratch database + sync-override marker, before the first launch ------
delcode=$(curl -s -o /dev/null -w '%{http_code}' -u "connor:$(cat "$COUCH_PASS_FILE")" -X DELETE "$COUCH")
[ "$delcode" = "200" ] || [ "$delcode" = "404" ] || { echo "scenario: cannot drop stale scratch DB ($delcode)"; exit 1; }
code=$(curl -s -o /dev/null -w '%{http_code}' -u "connor:$(cat "$COUCH_PASS_FILE")" -X PUT "$COUCH")
[ "$code" = "201" ] || [ "$code" = "412" ] || { echo "scenario: cannot create scratch DB ($code)"; exit 1; }

adb_e shell pm clear "$PKG" >/dev/null
adb_e shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true
adb_e shell "run-as $PKG sh -c 'mkdir -p files && echo infra-music_player_e2e > files/e2e_couch_db'"

assert_order() { # TEXT... in top-to-bottom dump order
    e2e_dump > "$E2E_OUT/order-dump.xml"
    python3 - "$E2E_OUT/order-dump.xml" "$@" <<'PYEOF'
import re, sys
xml = open(sys.argv[1]).read()
def top(text):
    for m in re.finditer(r"<node [^>]*>", xml):
        tag = m.group(0)
        if f'text="{text}"' in tag or f'content-desc="{text}"' in tag:
            bm = re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', tag)
            if bm: return int(bm.group(2))
    return None
tops = [(t, top(t)) for t in sys.argv[2:]]
missing = [t for t, y in tops if y is None]
if missing: sys.exit(f"FAIL: not on screen: {missing}")
ys = [y for _, y in tops]
if ys != sorted(ys): sys.exit(f"FAIL: order {tops}")
print("order OK:", " > ".join(t for t, _ in tops))
PYEOF
}

assert_absent() { # TEXT
    if e2e_text_on_screen "$1"; then
        echo "FAIL: '$1' must not be on screen" >&2; exit 1
    fi
    echo "absent OK: $1"
}

assert_now_playing_on() { # TITLE - the queue page's "Now playing"
    # marker must share the named track's row band.
    e2e_dump > "$E2E_OUT/now-playing-dump.xml"
    python3 - "$E2E_OUT/now-playing-dump.xml" "$1" <<'PYEOF'
import re, sys
xml = open(sys.argv[1]).read()
title = sys.argv[2]
def center_y(pred):
    for m in re.finditer(r"<node [^>]*>", xml):
        tag = m.group(0)
        if pred(tag):
            bm = re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', tag)
            if bm: return (int(bm.group(2)) + int(bm.group(4))) // 2
    return None
ty = center_y(lambda t: f'text="{title}"' in t)
ny = center_y(lambda t: 'content-desc="Now playing"' in t)
if ty is None: sys.exit(f"FAIL: title not on queue page: {title}")
if ny is None: sys.exit("FAIL: no Now playing marker on queue page")
if abs(ny - ty) > 120: sys.exit(f"FAIL: Now playing on the wrong row (title y={ty}, marker y={ny})")
print(f"now playing OK: {title}")
PYEOF
}

wait_exact_title() { # TITLE TIMEOUT_S - poll until a node whose text
    # IS the title exists (only a resolved track row shows the bare
    # title; the dead-row fallback shows the raw file name instead).
    local title="$1" timeout="${2:-20}" waited=0
    while true; do
        if e2e_dump | grep -qF "text=\"$title\""; then return 0; fi
        if [ "$waited" -ge "$timeout" ]; then
            echo "FAIL: rows never resolved to track rows (no exact title: $title)" >&2
            return 1
        fi
        sleep 1; waited=$((waited + 1))
    done
}

# Under concurrent host load the Pixel Launcher ANR dialog can
# appear over the freshly launched app (the runner dismisses ANRs
# once before the scenario, not after our launches). Tap Wait and
# carry on, the podcasts-80 discipline.
dismiss_anr() {
    if e2e_text_on_screen "isn't responding"; then
        echo "scenario: ANR dialog up, tapping Wait"
        e2e_tap_text "Wait" || true
        sleep 2
    fi
}

# --- leg 1: first rescan creates Recently Added, newest first --------------
e2e_launch "$PKG/.MainActivity"
dismiss_anr
e2e_wait_text "Playlists" 30
dismiss_anr
e2e_grant_tree_via_picker "Tap to choose the music folder" "Music"
e2e_wait_text "Recently Added" 40
e2e_screenshot 01-recently-added-folded
e2e_assert_status_bar_legible "$E2E_OUT/01-recently-added-folded.png"

# --- leg 2: no edit actions for it; Play works ------------------------------
# Row menu: Play only (it is the only playlist, so its options button
# is the only "Playlist options" node).
e2e_tap_desc "Playlist options"
e2e_wait_text "Play" 15
assert_absent "Rename"
assert_absent "Delete"
adb_e shell input keyevent BACK; sleep 1

e2e_tap_text "Recently Added"
e2e_wait_text "Zeta Tone" 20
assert_absent "Add tracks"
assert_absent "Reorder"
assert_order "Zeta Tone" "Epsilon Tone" "Delta Tone"
e2e_screenshot 02-recently-added-detail-folded
e2e_assert_status_bar_legible "$E2E_OUT/02-recently-added-detail-folded.png"
# Row tap (the dead-rows fix): tapping the Epsilon ROW, not the
# header Play, starts playback of Epsilon with the list queued in
# shown order. The queue page marks the playing row "Now playing".
e2e_tap_text "Epsilon Tone"
e2e_wait_text "Pause" 20
e2e_tap_desc "Up Next queue"
e2e_wait_text "Up Next" 20
assert_now_playing_on "Epsilon Tone"
e2e_tap_text "Back to player"
e2e_wait_text "Repeat one" 20
e2e_tap_text "Close player"
e2e_wait_text "Zeta Tone" 20
echo "row tap from Recently Added OK"
# Play from the detail, through the normal playback path.
e2e_tap_text "Play"
e2e_wait_text "Pause" 20
echo "playback from Recently Added OK"
# Leave via the top-bar Back arrow: a system BACK from a detail
# reached through the create flow can finish the activity instead.
e2e_tap_desc "Back"; sleep 1
e2e_wait_gone "Epsilon Tone" 15

# --- leg 3: a normal playlist still creates, edits, and syncs --------------
# Same type-verify-retry discipline as 08: `input text` races the
# create dialog, so verify the typed name landed before tapping Save.
create_named_playlist() { # TYPED-WITH-%s DISPLAY-NAME
    local attempt
    for attempt in 1 2 3 4 5; do
        e2e_tap_desc "New playlist"
        e2e_wait_text "Playlist name" 15
        e2e_tap_text "Playlist name"
        sleep 1
        adb_e shell input text "$1" >/dev/null
        sleep 1
        if e2e_text_on_screen "$2"; then
            e2e_tap_text "Save"
            return 0
        fi
        echo "scenario: playlist name truncated (attempt $attempt), retrying" >&2
        # Dismiss with the dialog's own Cancel button: BACK is not
        # deterministic here (one press may only hide the keyboard,
        # and a press too many leaves the Playlists tab entirely).
        e2e_tap_text "Cancel"; sleep 1
        e2e_wait_gone "Playlist name" 10 || true
    done
    echo "e2e: FAIL - could not type the playlist name" >&2
    return 1
}
create_named_playlist 'Normal%sMix' 'Normal Mix'
e2e_wait_text "Add tracks" 20
e2e_tap_desc "Add tracks"
e2e_wait_text "Search songs, albums, artists" 20
adb_e shell input text 'Delta' >/dev/null; sleep 1
e2e_wait_text "Delta Tone" 20
e2e_tap_text "Delta Tone"
sleep 1
# Picking a track in the detail's add flow adds it AND closes the
# overlay (onPickTrack). Verify the overlay is actually gone before
# asserting on the detail: while it is up, "Normal Mix"/"1 tracks"
# also appear as a playlist row and would pass spuriously.
e2e_wait_gone "Search songs, albums, artists" 15
e2e_wait_text "Normal Mix" 15
e2e_assert_text "1 tracks"
e2e_screenshot 03-normal-playlist-detail-folded
e2e_tap_desc "Back"; sleep 1
e2e_wait_text "Normal Mix" 15
# Pinned: Recently Added above Normal Mix on the tab.
assert_order "Recently Added" "Normal Mix"
e2e_screenshot 04-playlists-pinned-folded
e2e_assert_status_bar_legible "$E2E_OUT/04-playlists-pinned-folded.png"

# --- unfolded posture --------------------------------------------------------
adb_e shell wm size 2076x2152 >/dev/null
adb_e shell wm density 480 >/dev/null
sleep 2
e2e_tap_text "Recently Added"
e2e_wait_text "Zeta Tone" 20
assert_order "Zeta Tone" "Epsilon Tone" "Delta Tone"
e2e_screenshot 05-recently-added-detail-unfolded
e2e_assert_status_bar_legible "$E2E_OUT/05-recently-added-detail-unfolded.png"
e2e_tap_desc "Back"; sleep 1
e2e_wait_gone "Epsilon Tone" 15
adb_e shell wm size reset >/dev/null 2>&1 || true
adb_e shell wm density reset >/dev/null 2>&1 || true
sleep 2
# Fold/unfold cycle, then re-check the folded detail (inset statefulness).
adb_e shell wm size 2076x2152 >/dev/null; adb_e shell wm density 480 >/dev/null; sleep 2
adb_e shell wm size reset >/dev/null 2>&1 || true; adb_e shell wm density reset >/dev/null 2>&1 || true; sleep 2

# --- leg 4: a new file lands at the top after a rescan -----------------------
seed "Recent Artist/Recent Album/04 - Eta Tone.mp3" "Eta Tone" 770
adb_e shell am force-stop "$PKG"; sleep 1
adb_e shell am start -n "$PKG/.MainActivity" >/dev/null
dismiss_anr
e2e_wait_text "Recently Added" 40
e2e_tap_text "Recently Added"
e2e_wait_text "Eta Tone" 30
assert_order "Eta Tone" "Zeta Tone" "Epsilon Tone" "Delta Tone"
e2e_screenshot 06-recently-added-after-new-file-folded
e2e_assert_status_bar_legible "$E2E_OUT/06-recently-added-after-new-file-folded.png"
e2e_tap_desc "Back"; sleep 1

fetch_doc() {
    curl -s -u "connor:$(cat "$COUCH_PASS_FILE")" \
        "$COUCH/playlist%3Arecently-added"
}
# The synced document: marker, name, and the same ordered membership.
i=0
until fetch_doc | grep -q '"dynamic":"recentlyAdded"'; do
    [ "$i" -lt 30 ] || { echo "scenario: recently-added doc never synced" >&2; fetch_doc; exit 1; }
    sleep 1; i=$((i + 1))
done
fetch_doc > "$E2E_OUT/recently-added-doc.json"
python3 - "$E2E_OUT/recently-added-doc.json" <<'PYEOF'
import json, sys
doc = json.load(open(sys.argv[1]))
assert doc["name"] == "Recently Added", doc
assert doc["dynamic"] == "recentlyAdded", doc
assert doc["trackIds"][0] == "Recent Artist/Recent Album/04 - Eta Tone.mp3", doc["trackIds"]
assert doc["trackIds"][1] == "Recent Artist/Recent Album/03 - Zeta Tone.mp3", doc["trackIds"]
print("couch doc OK:", doc["trackIds"])
PYEOF
UPDATED_AT_1=$(python3 -c 'import json,sys; print(json.load(open(sys.argv[1]))["updatedAt"])' "$E2E_OUT/recently-added-doc.json")
echo "synced updatedAt=$UPDATED_AT_1"

# --- leg 5: no-change rescan does not churn the document ---------------------
adb_e shell am force-stop "$PKG"; sleep 1
adb_e shell am start -n "$PKG/.MainActivity" >/dev/null
dismiss_anr
e2e_wait_text "Recently Added" 40
sleep 5
fetch_doc > "$E2E_OUT/recently-added-doc-2.json"
UPDATED_AT_2=$(python3 -c 'import json,sys; print(json.load(open(sys.argv[1]))["updatedAt"])' "$E2E_OUT/recently-added-doc-2.json")
[ "$UPDATED_AT_1" = "$UPDATED_AT_2" ] || { echo "FAIL: updatedAt churned on a no-change rescan: $UPDATED_AT_1 -> $UPDATED_AT_2"; exit 1; }
echo "change-only write OK: updatedAt stable at $UPDATED_AT_2"

# --- leg 6: cold start straight into the detail ------------------------------
# The playlist snapshot lands before the library index on a cold
# start. Open the detail the moment the tab shows Recently Added and
# stay on it: the rows must resolve to real track rows by themselves
# once the index lands (an exact-title node exists only on a track
# row; the dead fallback shows the raw file name), and a row tap
# must then play.
adb_e shell am force-stop "$PKG"; sleep 1
adb_e shell am start -n "$PKG/.MainActivity" >/dev/null
dismiss_anr
e2e_wait_text "Recently Added" 40
e2e_tap_text "Recently Added"
wait_exact_title "Eta Tone" 30
e2e_tap_text "Delta Tone"
e2e_wait_text "Pause" 20
echo "cold-start row resolution + tap OK"
e2e_tap_desc "Back"; sleep 1

# --- cleanup -------------------------------------------------------------------
delcode=$(curl -s -o /dev/null -w '%{http_code}' -u "connor:$(cat "$COUCH_PASS_FILE")" -X DELETE "$COUCH")
[ "$delcode" = "200" ] || [ "$delcode" = "404" ] || echo "scenario: scratch DB delete returned $delcode (harmless, but tidy up)"
adb_e shell pm clear "$PKG" >/dev/null 2>&1 || true

echo "14-recently-added OK"
