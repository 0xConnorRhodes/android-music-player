#!/usr/bin/env bash
# Music Player cold-start command + queued-result retry (2026-12-05 fixes).
#
# Leg A (library race): a play_track fired as the very first launch
# after a force-stop used to resolve against the still-empty in-memory
# library (the persisted index loads in the background at process
# start) and fail with "track not in library" for a track that IS in
# the library - Connor's Hibari failure, 224ms execution, cold process.
# The command now waits for the initial index load (trace stage
# library_ready) before resolving. Asserts: logcat status=started, a
# PLAYING media session, and the result doc in infra-music_player with
# status started and library_ready + playing_confirmed in its trace.
#
# Leg B (queued result retry): with connectivity off, a command's
# result doc cannot be written and queues on the phone. The queue used
# to flush only on the next remote command or process restart, so a
# result sat for 40+ minutes. Queueing now arms a WorkManager retry
# (network constraint, exponential backoff); this leg fires a command
# offline, watches it queue, restores connectivity, and then - without
# sending another command or opening the app - polls CouchDB until the
# result doc lands. Only the bounded retry can land it.
#
# Same launcher-intent stand-in and root requirement as 07 (the
# activity is guarded by the signature-level Forge permission).
#
# Needs, on the ThinkPad host:
#   MUSIC_E2E_COUCH_PASS_FILE   file with the CouchDB admin password
. "$(dirname "${BASH_SOURCE[0]}")/../lib.sh"

PKG="com.connor.music_player"
COUCH="${MUSIC_E2E_COUCH_URL:-https://db.example.com}/infra-music_player_e2e"
COUCH_PASS_FILE="${MUSIC_E2E_COUCH_PASS_FILE:-/tmp/music-e2e-couch-pass}"
[ -f "$COUCH_PASS_FILE" ] || { echo "missing couch pass file $COUCH_PASS_FILE"; exit 1; }

# The scratch DB must exist for the app's result/ack publishes.
code=$(curl -s -o /dev/null -w '%{http_code}' -u "connor:$(cat "$COUCH_PASS_FILE")" "$COUCH")
if [ "$code" != "200" ]; then
    code=$(curl -s -o /dev/null -w '%{http_code}' -u "connor:$(cat "$COUCH_PASS_FILE")" -X PUT "$COUCH")
    [ "$code" = "201" ] || [ "$code" = "412" ] || { echo "scenario: cannot create scratch DB ($code)"; exit 1; }
fi

COLD_ID="e2e-coldgated-$(date +%s)"
OFFLINE_ID="e2e-offlineq-$(date +%s)"
note() { echo "scenario: $*"; }

cleanup_connectivity() {
    adb_e shell svc wifi enable >/dev/null 2>&1 || true
    adb_e shell svc data enable >/dev/null 2>&1 || true
    adb_e shell wm size reset >/dev/null 2>&1 || true
    adb_e shell wm density reset >/dev/null 2>&1 || true
}
trap cleanup_connectivity EXIT
cleanup_connectivity

adb_e shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true

seed() { music_seed_track "$1" "$2" "$3" "$4" "$5" "$6"; }
. "$(dirname "${BASH_SOURCE[0]}")/server_lib.sh"
seed "E2E Artist/First Album/01 - Alpha Tone.mp3" "Alpha Tone" "E2E Artist" "First Album" 1 440
seed "E2E Artist/First Album/02 - Beta Tone.mp3" "Beta Tone" "E2E Artist" "First Album" 2 550
music_fixture_write_manifest
music_server_start
music_device_reverse
music_app_configure_server "$PKG"
# One EXIT trap chain: the second registration would otherwise replace
# the connectivity cleanup.
trap 'music_server_stop; cleanup_connectivity' EXIT

# --- self-sufficiency: sync the catalog and persist the index ---------------
# The cold leg needs the library index ON DISK (a cold process loads it
# in the background; with no index file at all there is genuinely no
# library). Same dependency 07 documents.
e2e_launch "$PKG/.MainActivity"
e2e_wait_text "Playlists" 30
e2e_tap_text "Tracks"
e2e_wait_text "Alpha Tone" 60

fire_command() { # command_id relpath
    adb_e shell "am start -n $PKG/com.connor.music_player.remote.RemoteCommandActivity \
        -a com.connor.music_player.remote.COMMAND \
        --es cmd '{\"action\":\"play_track\",\"relPath\":\"$2\"}' \
        --es command_id $1" >/dev/null
}

wait_started() { # seconds - the handler's own logcat verdict line
    local i=0
    until adb_e logcat -d -s RemoteCommand:* 2>/dev/null | grep -q "status=started"; do
        [ "$i" -lt "$1" ] || { echo "scenario: remote command never reported started" >&2
                             adb_e logcat -d -s RemoteCommand:* | tail -5 >&2; return 1; }
        sleep 1; i=$((i + 1))
    done
}

session_state() {
    adb_e shell dumpsys media_session 2>/dev/null \
        | grep -A12 "package=$PKG" | grep -o "state=PlaybackState {state=[A-Z]*" | head -1
}

fetch_doc() { # prefix id -> json on stdout
    curl -s -u "connor:$(cat "$COUCH_PASS_FILE")" "$COUCH/$1%3A$2"
}

# --- leg A: cold start, library gate -----------------------------------------
adb_e root >/dev/null 2>&1; sleep 2; adb_e wait-for-device
music_device_reverse  # adb root restarted adbd; reverse rules are gone
adb_e shell am force-stop "$PKG"
sleep 1
adb_e logcat -c
fire_command "$COLD_ID" "E2E Artist/First Album/01 - Alpha Tone.mp3"
wait_started 40 || exit 1
note "cold intent -> playback started"
[ "$(session_state)" = "state=PlaybackState {state=PLAYING" ] \
    || { echo "scenario: no PLAYING session for $PKG ($(session_state))" >&2; exit 1; }

i=0
until fetch_doc command "$COLD_ID" | python3 -c 'import json,sys; d=json.load(sys.stdin); assert d.get("status")=="started", d' 2>/dev/null; do
    [ "$i" -lt 30 ] || { echo "scenario: cold result doc never reported started" >&2; exit 1; }
    sleep 2; i=$((i + 1))
done
fetch_doc command "$COLD_ID" | python3 -c '
import json,sys; d=json.load(sys.stdin)
t=d.get("trace") or {}; st=t.get("stages") or {}
assert "library_ready" in st, f"library gate stage missing from trace: {st}"
assert "playing_confirmed" in st and "execution_done" in st, st
print("cold result doc: status started, stages:", ", ".join(sorted(st)))'
fetch_doc ack "$COLD_ID" | python3 -c '
import json,sys; d=json.load(sys.stdin)
assert d.get("type")=="command_ack" and d.get("coldStart") is True, d
print("cold ack doc: coldStart True, processAgeMs", d.get("processAgeMs"))'
note "leg A passed: cold command waited for the library and started"

# the UI reflects it, both postures, status bar legible
e2e_launch "$PKG/.MainActivity"
e2e_wait_text "Playlists" 30
e2e_wait_text "Pause" 30
e2e_assert_text "Alpha Tone"
e2e_screenshot 01-cold-command-playing
e2e_assert_status_bar_legible "$E2E_OUT/01-cold-command-playing.png"
adb_e shell wm size 2076x2152; adb_e shell wm density 480; sleep 3
if ! e2e_text_on_screen "Alpha Tone"; then
    e2e_launch "$PKG/.MainActivity"
    e2e_wait_text "Alpha Tone" 20
fi
e2e_wait_text "Pause" 20
e2e_screenshot 02-cold-command-playing-unfolded
e2e_assert_status_bar_legible "$E2E_OUT/02-cold-command-playing-unfolded.png"
adb_e shell wm size reset; adb_e shell wm density reset; sleep 2

# --- leg B: offline queue, bounded retry lands it ----------------------------
adb_e shell am force-stop "$PKG"; sleep 1
adb_e shell svc wifi disable; adb_e shell svc data disable; sleep 2
adb_e logcat -c
fire_command "$OFFLINE_ID" "E2E Artist/First Album/02 - Beta Tone.mp3"
wait_started 40 || exit 1
note "offline intent -> playback started locally"
i=0
until adb_e logcat -d -s RemoteCommand:* 2>/dev/null | grep -q "result publish failed, queued: id=$OFFLINE_ID"; do
    [ "$i" -lt 30 ] || { echo "scenario: result doc was not queued while offline" >&2
                         adb_e logcat -d -s RemoteCommand:* | tail -8 >&2; exit 1; }
    sleep 1; i=$((i + 1))
done
note "result doc queued on the phone (offline)"
# Connectivity back. NO further command, NO app open: only the armed
# WorkManager retry can deliver the queued docs now.
adb_e shell svc wifi enable; adb_e shell svc data enable; sleep 2
i=0
until fetch_doc command "$OFFLINE_ID" | python3 -c 'import json,sys; d=json.load(sys.stdin); assert d.get("status")=="started", d' 2>/dev/null; do
    [ "$i" -lt 120 ] || { echo "scenario: queued result doc never landed after reconnect (240s)" >&2; exit 1; }
    sleep 2; i=$((i + 1))
done
note "queued result doc landed after ~$((i * 2))s with no further command"
fetch_doc ack "$OFFLINE_ID" | python3 -c '
import json,sys; d=json.load(sys.stdin)
assert d.get("type")=="command_ack", d
print("offline ack doc landed too")'
e2e_screenshot 03-offline-retry-landed

# --- cleanup: remove the e2e docs from prod couch ----------------------------
for id in "$COLD_ID" "$OFFLINE_ID"; do
    for prefix in "command%3A" "ack%3A"; do
        REV=$(curl -s -u "connor:$(cat "$COUCH_PASS_FILE")" "$COUCH/$prefix$id" | python3 -c 'import json,sys; print(json.load(sys.stdin).get("_rev",""))' 2>/dev/null)
        if [ -n "$REV" ]; then
            curl -s -X DELETE -u "connor:$(cat "$COUCH_PASS_FILE")" "$COUCH/$prefix$id?rev=$REV" >/dev/null
        fi
    done
done
note "result + ack docs cleaned up"
echo "17-cold-start-command OK"
