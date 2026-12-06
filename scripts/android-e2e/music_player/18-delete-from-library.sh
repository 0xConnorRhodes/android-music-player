#!/usr/bin/env bash
# Music Player delete-from-library (the app side of the flow).
#
# Legs:
#   1. Two seeded tracks in one album. The first track's overflow menu
#      offers "Delete from library"; the confirmation dialog names the
#      song ("Delete Tone") and says the archive copy is kept.
#   2. Cancel: the dialog closes, the track stays in the list, and NO
#      library_delete_request doc exists in CouchDB.
#   3. Delete: the track leaves the list at once (the other track
#      stays), and exactly one request doc lands in CouchDB with the
#      executor's contract: type library_delete_request, status
#      pending, the track's relPath and its Uri.encode track doc id.
#   4. Restart: force-stop + relaunch, and the track is still gone
#      (the pending mark persisted; the scan keeps it hidden while
#      its file is still on the phone).
#
# Sync isolation follows 14: a scratch database
# (infra-music_player_e2e) via the debug e2e_couch_db marker, so the
# request lands where the production executor never looks, deleted at
# the end, and pm clear so no fixture can leak into production data.
# The server half (file deletion, playlist cleanup, archive refusal)
# is covered by api-example-com's tests/test_music_delete.py.
# Only seeded fixture tracks are ever deleted here.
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
# storage is writable; wait until /sdcard answers before seeding.
for i in $(seq 1 30); do
    adb_e shell "mkdir -p /sdcard/Music" >/dev/null 2>&1 && break
    sleep 2
done
adb_e shell "mkdir -p /sdcard/Music" >/dev/null

seed() { # RELPATH TITLE FREQ
    local tmp="/tmp/e2e-music-delete.mp3"
    ffmpeg -v error -y -f lavfi -i "sine=frequency=$3:duration=30" \
        -metadata title="$2" -metadata artist="Delete Artist" \
        -metadata album="Delete Album" -metadata album_artist="Delete Artist" \
        -id3v2_version 3 "$tmp"
    adb_e shell "mkdir -p '/sdcard/Music/$(dirname "$1")'" >/dev/null
    adb_e push "$tmp" "/sdcard/Music/$1" >/dev/null
    sleep 2
}
seed "Delete Artist/Delete Album/01 - Delete Tone.mp3" "Delete Tone" 440
seed "Delete Artist/Delete Album/02 - Keeper Tone.mp3" "Keeper Tone" 550

# --- scratch database + sync-override marker, before the first launch ------
delcode=$(curl -s -o /dev/null -w '%{http_code}' -u "connor:$(cat "$COUCH_PASS_FILE")" -X DELETE "$COUCH")
[ "$delcode" = "200" ] || [ "$delcode" = "404" ] || { echo "scenario: cannot drop stale scratch DB ($delcode)"; exit 1; }
code=$(curl -s -o /dev/null -w '%{http_code}' -u "connor:$(cat "$COUCH_PASS_FILE")" -X PUT "$COUCH")
[ "$code" = "201" ] || [ "$code" = "412" ] || { echo "scenario: cannot create scratch DB ($code)"; exit 1; }

adb_e shell pm clear "$PKG" >/dev/null
adb_e shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true
adb_e shell "run-as $PKG sh -c 'mkdir -p files && echo infra-music_player_e2e > files/e2e_couch_db'"

# Under concurrent host load the Pixel Launcher ANR dialog can appear
# over the freshly launched app; tap Wait and carry on (the 14
# discipline).
dismiss_anr() {
    if e2e_text_on_screen "isn't responding"; then
        echo "scenario: ANR dialog up, tapping Wait"
        e2e_tap_text "Wait" || true
        sleep 2
    fi
}

fetch_requests() {
    curl -s -u "connor:$(cat "$COUCH_PASS_FILE")" \
        "$COUCH/_all_docs?include_docs=true" | python3 -c '
import json, sys
d = json.load(sys.stdin)
docs = [r["doc"] for r in d.get("rows", [])
        if r.get("doc", {}).get("type") == "library_delete_request"]
print(json.dumps(docs))
'
}

request_count() { fetch_requests | python3 -c 'import json, sys; print(len(json.load(sys.stdin)))'; }

assert_absent() { # TEXT
    if e2e_text_on_screen "$1"; then
        echo "FAIL: '$1' must not be on screen" >&2; exit 1
    fi
    echo "absent OK: $1"
}

# --- launch, grant, land on the Tracks tab -----------------------------------
e2e_launch "$PKG/.MainActivity"
dismiss_anr
e2e_wait_text "Playlists" 30
dismiss_anr
e2e_grant_tree_via_picker "Tap to choose the music folder" "Music"
e2e_wait_text "Recently Added" 40
e2e_tap_text "Tracks"
e2e_wait_text "Delete Tone" 30
e2e_wait_text "Keeper Tone" 15
e2e_screenshot 01-tracks-before-delete
e2e_assert_status_bar_legible "$E2E_OUT/01-tracks-before-delete.png"

# --- leg 1+2: menu offers Delete; the dialog names the song; Cancel ---------
# The first "Track options" node in dump order is the top row's, and
# the top row is Delete Tone (file-name order within the album). The
# dialog asserting its name proves the right row's menu opened.
e2e_tap_desc "Track options"
e2e_wait_text "Delete from library" 15
e2e_tap_text "Delete from library"
e2e_wait_text "will be deleted" 15
e2e_assert_text "Delete Tone"
e2e_assert_text "The archive copy is kept."
e2e_screenshot 02-delete-confirm-dialog
e2e_assert_status_bar_legible "$E2E_OUT/02-delete-confirm-dialog.png"
e2e_tap_text "Cancel"
e2e_wait_gone "will be deleted" 15
e2e_wait_text "Delete Tone" 15
[ "$(request_count)" = "0" ] || { echo "FAIL: Cancel filed a delete request"; fetch_requests; exit 1; }
echo "cancel OK: track kept, no request filed"

# --- leg 3: confirm; the track leaves and one request doc lands -------------
e2e_tap_desc "Track options"
e2e_wait_text "Delete from library" 15
e2e_tap_text "Delete from library"
e2e_wait_text "will be deleted" 15
e2e_tap_text "Delete"
e2e_wait_gone "Delete Tone" 20
e2e_wait_text "Keeper Tone" 15
echo "track hidden OK"

i=0
until [ "$(request_count)" = "1" ]; do
    [ "$i" -lt 20 ] || { echo "FAIL: delete request never reached CouchDB"; fetch_requests; exit 1; }
    sleep 1; i=$((i + 1))
done
fetch_requests > "$E2E_OUT/delete-request.json"
python3 - "$E2E_OUT/delete-request.json" <<'PYEOF'
import json, sys
docs = json.load(open(sys.argv[1]))
assert len(docs) == 1, docs
doc = docs[0]
assert doc["type"] == "library_delete_request", doc
assert doc["status"] == "pending", doc
assert doc["relPath"] == "Delete Artist/Delete Album/01 - Delete Tone.mp3", doc
assert doc["trackId"] == \
    "track:Delete%20Artist%2FDelete%20Album%2F01%20-%20Delete%20Tone.mp3", doc
assert doc["title"] == "Delete Tone", doc
print("request doc OK:", doc["_id"])
PYEOF
e2e_screenshot 03-tracks-after-delete
e2e_assert_status_bar_legible "$E2E_OUT/03-tracks-after-delete.png"

# --- leg 4: restart; the pending mark keeps the track hidden -----------------
adb_e shell am force-stop "$PKG"; sleep 1
adb_e shell am start -n "$PKG/.MainActivity" >/dev/null
dismiss_anr
e2e_wait_text "Playlists" 30
e2e_tap_text "Tracks"
e2e_wait_text "Keeper Tone" 30
assert_absent "Delete Tone"
echo "restart OK: deleted track stays hidden"

# --- cleanup -------------------------------------------------------------------
delcode=$(curl -s -o /dev/null -w '%{http_code}' -u "connor:$(cat "$COUCH_PASS_FILE")" -X DELETE "$COUCH")
[ "$delcode" = "200" ] || [ "$delcode" = "404" ] || echo "scenario: scratch DB delete returned $delcode (harmless, but tidy up)"
adb_e shell pm clear "$PKG" >/dev/null 2>&1 || true

echo "18-delete-from-library OK"
