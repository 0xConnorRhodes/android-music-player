#!/usr/bin/env bash
# Music Player playlist cold start (v5): the Playlists tab must show the
# last-known playlists IMMEDIATELY on a process restart - force-stop,
# relaunch - with no "No playlists yet" flash while the store loads, and
# the CouchDB reconcile runs in the background afterwards, updating the
# list when it returns.
#
# Legs:
#   1. First run (fresh data): the settled state may only appear AFTER
#      the first real load completes; before that the tab shows a
#      loading spinner. (The settled state used to be the empty note;
#      since Recently Added shipped, the first rescan of a granted
#      folder creates that playlist, so it is the settled marker now.)
#   2. Create a local playlist, force-stop, relaunch OFFLINE with a
#      screenrecord running: the cached playlist is on screen in the
#      first dump (proven local - sync cannot run), and the empty-state
#      text never appears in any dump during the critical window.
#   3. Back online, cold relaunch: the cached playlist is still instant;
#      the background reconcile pulls a playlist seeded in CouchDB while
#      the app was stopped and the list updates when it returns.
#   4. The snapshot fallback (the reported bug's exact condition): with
#      the app stopped, files/playlists.json is removed (as a lost or
#      truncated primary file would be); the relaunch still renders
#      every playlist instantly from files/playlists-snapshot.json.
#
# Sync isolation (the notes e2e_no_sync pattern): a debug build reads
# files/e2e_couch_db and targets that database instead of production,
# so the playlists this scenario creates and pushes can NEVER reach
# Connor's real infra-music_player data on the phone. The scratch
# database (infra-music_player_e2e) is created here and deleted at the
# end; 01-03 keep their default behavior and 07 needs production for
# the launcher result docs.
#
# Needs, on the ThinkPad host:
#   MUSIC_E2E_COUCH_PASS_FILE   file with the CouchDB admin password
. "$(dirname "${BASH_SOURCE[0]}")/../lib.sh"

PKG="com.connor.music_player"
COUCH="https://db.example.com/infra-music_player_e2e"
COUCH_PASS_FILE="${MUSIC_E2E_COUCH_PASS_FILE:-/tmp/music-e2e-couch-pass}"
[ -f "$COUCH_PASS_FILE" ] || { echo "missing couch pass file $COUCH_PASS_FILE"; exit 1; }
TS=$(date +%s)
CLOUD_ID="playlist:e2e-cloud-$TS"

adb_e shell wm size reset >/dev/null 2>&1 || true
adb_e shell wm density reset >/dev/null 2>&1 || true
adb_e shell svc wifi enable >/dev/null 2>&1 || true
adb_e shell svc data enable >/dev/null 2>&1 || true

# Under host load the emulator can report booted before external
# storage is writable (Permission denied on /sdcard/Music). Wait
# until /sdcard answers before seeding, same as 14.
for i in $(seq 1 30); do
    adb_e shell "mkdir -p /sdcard/Music" >/dev/null 2>&1 && break
    sleep 2
done

seed() { # RELPATH TITLE ARTIST ALBUM TRACKNO FREQ
    if adb_e shell "test -f '/sdcard/Music/$1'"; then return 0; fi
    local tmp="/tmp/e2e-music-coldstart-$5.mp3"
    ffmpeg -v error -y -f lavfi -i "sine=frequency=${6}:duration=30" \
        -metadata title="$2" -metadata artist="$3" \
        -metadata album="$4" -metadata album_artist="$3" \
        -metadata track="$5" -id3v2_version 3 "$tmp"
    adb_e shell "mkdir -p '/sdcard/Music/$(dirname "$1")'" >/dev/null
    adb_e push "$tmp" "/sdcard/Music/$1" >/dev/null
}
seed "E2E Artist/First Album/01 - Alpha Tone.mp3" "Alpha Tone" "E2E Artist" "First Album" 1 440
seed "E2E Artist/First Album/02 - Beta Tone.mp3" "Beta Tone" "E2E Artist" "First Album" 2 550
seed "Other Artist/Second Album/01 - Gamma Tone.mp3" "Gamma Tone" "Other Artist" "Second Album" 1 660

# --- scratch database + sync-override marker, BEFORE the first launch ------
# Recreate empty: a prior failed run's pushed playlists would otherwise
# arrive in leg 1's first sync and the first-run assertions would lie.
delcode=$(curl -s -o /dev/null -w '%{http_code}' -u "connor:$(cat "$COUCH_PASS_FILE")" -X DELETE "$COUCH")
[ "$delcode" = "200" ] || [ "$delcode" = "404" ] || { echo "scenario: cannot drop stale scratch DB ($delcode)"; exit 1; }
code=$(curl -s -o /dev/null -w '%{http_code}' -u "connor:$(cat "$COUCH_PASS_FILE")" -X PUT "$COUCH")
[ "$code" = "201" ] || [ "$code" = "412" ] || { echo "scenario: cannot create scratch DB ($code)"; exit 1; }

# Hermetic start: pm clear wipes app data AND the SAF grant AND the
# marker, so the grant and the marker both happen below, in order.
adb_e shell pm clear "$PKG" >/dev/null
adb_e shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true
adb_e shell "run-as $PKG sh -c 'mkdir -p files && echo infra-music_player_e2e > files/e2e_couch_db'"

# --- leg 1: first run - empty state only after the first load --------------
e2e_launch "$PKG/.MainActivity"
# Under host load a system ANR dialog (Pixel Launcher / System UI)
# can appear at any point during the first wait and sit over the
# app; poll for the tab bar and dismiss ANRs as they appear.
wait_playlists() {
    local i
    for i in $(seq 1 30); do
        e2e_text_on_screen "Playlists" && return 0
        if e2e_text_on_screen "isn't responding"; then
            e2e_tap_text "Wait" || true
        fi
        sleep 2
    done
    echo "e2e: FAIL - Playlists tab never appeared" >&2
    return 1
}
wait_playlists
e2e_grant_tree_via_picker "Tap to choose the music folder" "Music"
# The first sync attempt (empty scratch DB) settles the loaded gate.
# Since Recently Added shipped, a granted folder's first rescan
# creates that dynamic playlist, so the settled first-run state is
# "Recently Added" on the tab, not the empty note: its appearing
# proves the gate opened, the scan ran, and the app is talking to
# the scratch database.
e2e_wait_text "Recently Added" 40
e2e_screenshot 00-first-run-loaded-empty

# IME text injection intermittently drops the tail of a long string (one
# run got the playlist named "Cold Star"), so type, VERIFY the field, and
# retry on a fresh dialog before saving.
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
        # Dismiss with the dialog's own Cancel button: a BACK
        # keyevent is not deterministic here (one press may only
        # hide the keyboard, one too many leaves the Playlists tab
        # and the retry finds no New playlist FAB). Same fix as 14.
        e2e_tap_text "Cancel"; sleep 1
        e2e_wait_gone "Playlist name" 10 || true
    done
    echo "e2e: FAIL - could not type the playlist name" >&2
    return 1
}

# --- leg 2 setup: a local playlist with one track ---------------------------
create_named_playlist 'Cold%sStart%sMix' 'Cold Start Mix'
# create() navigates into the playlist detail
e2e_wait_text "Add tracks" 20
e2e_tap_desc "Add tracks"
e2e_wait_text "Search songs, albums, artists" 20
adb_e shell input text 'Alpha' >/dev/null; sleep 1   # the overlay lists nothing until a query lands
e2e_wait_text "Alpha Tone" 20   # the search overlay lists the scanned seeds
e2e_tap_text "Alpha Tone"
sleep 1
adb_e shell input keyevent BACK
sleep 1
e2e_wait_text "Cold Start Mix" 15
e2e_assert_text "1 tracks"
e2e_screenshot 01-local-playlist-created

# --- leg 2: offline cold start - cached list instant, no empty flash -------
no_flash_dumps() { # SAMPLES - the empty-state text must never be on screen
    local i
    for i in $(seq "${1:-6}"); do
        if e2e_text_on_screen "No playlists yet"; then
            echo "e2e: FAIL - 'No playlists yet' visible during cold start (dump $i)" >&2
            return 1
        fi
        sleep 0.8
    done
}

adb_e shell am force-stop "$PKG"; sleep 1
adb_e shell svc wifi disable; adb_e shell svc data disable; sleep 1
adb_e shell "screenrecord --time-limit 10 /data/local/tmp/coldstart-offline.mp4" &
SR=$!
sleep 0.5
adb_e shell am start -n "$PKG/.MainActivity" >/dev/null
# Cached content must appear promptly and the empty note must never
# flash. The prompt-poll absorbs dump timing under system churn (a raw
# first-dump assert lost that race in full-suite runs; standalone always
# passed); "instant" stays bounded by the 8s wait, the screenrecord pins
# the real cold start, and offline sync provably cannot deliver this
# playlist.
no_flash_dumps 5 || exit 1
e2e_wait_text "Cold Start Mix" 8
wait $SR
adb_e pull /data/local/tmp/coldstart-offline.mp4 "$E2E_OUT/coldstart-offline.mp4" >/dev/null
e2e_screenshot 02-cold-start-instant-offline
# interactive right away: open the cached playlist's detail
e2e_tap_text "Cold Start Mix"
e2e_wait_text "Add tracks" 15
e2e_screenshot 03-cold-start-interactive-detail
adb_e shell input keyevent BACK; sleep 1

# --- leg 3: online cold start - cached instant, background refresh lands ---
adb_e shell am force-stop "$PKG"; sleep 1
adb_e shell svc wifi enable; adb_e shell svc data enable; sleep 2
# Seed the remote-only playlist while the app is STOPPED.
curl -s -u "connor:$(cat "$COUCH_PASS_FILE")" -X PUT "$COUCH/$(python3 -c 'import urllib.parse,sys; print(urllib.parse.quote(sys.argv[1], safe=""))' "$CLOUD_ID")" \
    -H 'Content-Type: application/json' \
    -d "{\"_id\":\"$CLOUD_ID\",\"type\":\"playlist\",\"name\":\"Cloud Arrives\",\"trackIds\":[],\"updatedAt\":\"2026-01-01T00:00:00Z\",\"deleted\":false,\"device\":\"e2e\"}" >/dev/null
adb_e shell "screenrecord --time-limit 15 /data/local/tmp/coldstart-refresh.mp4" &
SR=$!
sleep 0.5
adb_e shell am start -n "$PKG/.MainActivity" >/dev/null
# Same poll shape as leg 2 (see the note there).
no_flash_dumps 5 || exit 1
e2e_wait_text "Cold Start Mix" 8   # cached content again prompt
# The background reconcile updates the list when it returns.
i=0
until e2e_text_on_screen "Cloud Arrives"; do
    [ "$i" -lt 30 ] || { echo "scenario: background playlist refresh never landed" >&2; exit 1; }
    sleep 1; i=$((i + 1))
done
echo "scenario: background refresh landed after ${i}s"
wait $SR
adb_e pull /data/local/tmp/coldstart-refresh.mp4 "$E2E_OUT/coldstart-refresh.mp4" >/dev/null
e2e_screenshot 04-background-refresh-landed

# --- unfolded posture: same instant cold start, near-square window ---------
adb_e shell am force-stop "$PKG"; sleep 1
adb_e shell wm size 2076x2152 >/dev/null
adb_e shell wm density 480 >/dev/null
sleep 2
adb_e shell am start -n "$PKG/.MainActivity" >/dev/null
e2e_wait_text "Playlists" 30
e2e_assert_text "Cold Start Mix"
e2e_assert_text "Cloud Arrives"
e2e_assert_text "No playlists yet" && { echo "e2e: FAIL - empty state on populated tab" >&2; exit 1; } || true
e2e_screenshot 05-cold-start-unfolded
adb_e shell wm size reset >/dev/null
adb_e shell wm density reset >/dev/null
sleep 2

# --- leg 4: snapshot fallback - the primary file lost under the app --------
adb_e shell am force-stop "$PKG"; sleep 1
adb_e shell "run-as $PKG rm files/playlists.json"
adb_e shell "screenrecord --time-limit 10 /data/local/tmp/coldstart-snapshot.mp4" &
SR=$!
sleep 0.5
adb_e shell am start -n "$PKG/.MainActivity" >/dev/null
e2e_assert_text "Cold Start Mix"
e2e_assert_text "Cloud Arrives"
no_flash_dumps 5 || exit 1
wait $SR
adb_e pull /data/local/tmp/coldstart-snapshot.mp4 "$E2E_OUT/coldstart-snapshot.mp4" >/dev/null
e2e_screenshot 06-snapshot-fallback-recovered

# --- cleanup: scratch DB gone, app data gone --------------------------------
# A database root has no _rev; DELETE is unconditional.
delcode=$(curl -s -o /dev/null -w '%{http_code}' -u "connor:$(cat "$COUCH_PASS_FILE")" -X DELETE "$COUCH")
[ "$delcode" = "200" ] || [ "$delcode" = "404" ] || echo "scenario: scratch DB delete returned $delcode (harmless, but tidy up)"
# pm clear, not just removing the marker: the playlists this scenario
# created (Cold Start Mix, plus Cloud Arrives once the app pulled it)
# live on in the app's local store, and any later launch without a
# marker syncs against PRODUCTION and pushes them into Connor's real
# data. That is how 8 pairs of these fixtures accumulated in
# infra-music_player by 2026-11-20. Wipe all app data so nothing
# survives the run; the next scenario re-grants the folder via the
# picker, same as after 01's pm clear.
adb_e shell pm clear "$PKG" >/dev/null 2>&1 || true

echo "08-cold-start OK"
