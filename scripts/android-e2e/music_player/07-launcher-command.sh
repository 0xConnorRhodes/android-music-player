#!/usr/bin/env bash
# Music Player remote commands via the Muse Launcher intent path (v4).
#
# Fires the EXACT intent spec Muse Launcher's `intent` gadget command
# builds (docs/muse-launcher-intents.md): explicit component
# <pkg>/.remote.RemoteCommandActivity, custom action, `cmd` string extra
# (same JSON vocabulary the signed push carried) and `command_id`. The
# old signed UnifiedPush path and its live backend are gone; am start
# from adb is the stand-in for the launcher's direct start (same
# startActivity call, same extras). The activity is guarded by the
# shared signature-level Forge permission
# (com.connor.forge.permission.REMOTE_COMMAND, declared in Muse
# Launcher) since the remote-command hardening, so the stand-in runs as
# adb ROOT - uid 2000 shell is denied; root is what the same-signature
# launcher effectively is.
#
# Cold path on purpose: the app is force-stopped first, so the intent
# must wake the process, run the translucent command activity in the
# foreground (audio focus granted), start playback, write a result doc,
# and finish. Asserts playback three ways: logcat status=started, an
# active media session, the mini player showing Pause. Then verifies
# the result doc in infra-music_player (needs the couch pass file) and
# cleans it up. Screenshots in both postures (folded override + reset).
#
# Needs, on the ThinkPad host:
#   MUSIC_E2E_COUCH_PASS_FILE   file with the CouchDB admin password
# and the 01-library seeds (this scenario seeds what it needs itself).
. "$(dirname "${BASH_SOURCE[0]}")/../lib.sh"

PKG="com.connor.music_player"
COUCH="https://db.example.com/infra-music_player"
COUCH_PASS_FILE="${MUSIC_E2E_COUCH_PASS_FILE:-/tmp/music-e2e-couch-pass}"
[ -f "$COUCH_PASS_FILE" ] || { echo "missing couch pass file $COUCH_PASS_FILE"; exit 1; }
COMMAND_ID="e2e-launcher-$(date +%s)"
note() { echo "scenario: $*" >&2; }

adb_e shell wm size reset >/dev/null 2>&1 || true
adb_e shell wm density reset >/dev/null 2>&1 || true
adb_e shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true

seed() { # rel title artist album no freq
    local rel="$1" title="$2" artist="$3" album="$4" no="$5" freq="$6"
    if adb_e shell "test -f '/sdcard/Music/$rel'"; then return 0; fi
    local tmp="/tmp/e2e-music-seed-$no.mp3"
    ffmpeg -v error -y -f lavfi -i "sine=frequency=${freq}:duration=30" \
        -metadata title="$title" -metadata artist="$artist" \
        -metadata album="$album" -metadata album_artist="$artist" \
        -metadata track="$no" -id3v2_version 3 "$tmp"
    adb_e shell "mkdir -p '/sdcard/Music/$(dirname "$rel")'" >/dev/null
    adb_e push "$tmp" "/sdcard/Music/$rel" >/dev/null
}
seed "E2E Artist/First Album/01 - Alpha Tone.mp3" "Alpha Tone" "E2E Artist" "First Album" 1 440
seed "E2E Artist/First Album/02 - Beta Tone.mp3" "Beta Tone" "E2E Artist" "First Album" 2 550

# --- make the command leg self-sufficient -----------------------------------
# The cold command below needs the library index on disk (a cold process
# loads it at construction - LibraryStore.loadIndex). A pooled AVD boots
# pristine (no folder grant, empty index), so grant the folder and let
# one scan persist the index BEFORE the cold leg; otherwise this only
# passes in-suite behind 01-library's grant (same dependency 03-search
# documents).
e2e_launch "$PKG/.MainActivity"
e2e_wait_text "Playlists" 30
e2e_grant_tree_via_picker "Tap to choose the music folder" "Music"
# the scan persists the library index; confirm via the Tracks tab (the
# default Playlists tab never lists track titles)
e2e_tap_text "Tracks"
e2e_wait_text "Alpha Tone" 60

# --- cold start via the launcher's intent ----------------------------------
# Root only now (the shell stand-in needs the permission); the seed files
# above were pushed as shell so MediaProvider reads them as before.
adb_e root >/dev/null 2>&1; sleep 2; adb_e wait-for-device
adb_e shell am force-stop "$PKG"
sleep 1
adb_e logcat -c

# Exactly what the gadget intent command fires (component + action + typed
# extras). One device-side command string, payload single-quoted: adb shell
# re-quotes args, and bare double quotes would split the JSON on its spaces
# (am would then read fragments as the data URI).
adb_e shell "am start -n $PKG/com.connor.music_player.remote.RemoteCommandActivity \
    -a com.connor.music_player.remote.COMMAND \
    --es cmd '{\"action\":\"play_track\",\"relPath\":\"E2E Artist/First Album/01 - Alpha Tone.mp3\"}' \
    --es command_id $COMMAND_ID"

# the command activity executes in-process: wait for the handler's own line
i=0
until adb_e logcat -d -s RemoteCommand:* 2>/dev/null | grep -q "status=started"; do
    [ "$i" -lt 40 ] || { echo "scenario: remote command never reported started" >&2
                         adb_e logcat -d -s RemoteCommand:* | tail -5 >&2; exit 1; }
    sleep 1; i=$((i + 1))
done
note "cold intent -> playback started ($((i))s)"

# media session is live and playing: the app's own session, in dumpsys wording
session_state() { # prints the PlaybackState of the music_player session
    adb_e shell dumpsys media_session 2>/dev/null \
        | grep -A12 "package=$PKG" | grep -o "state=PlaybackState {state=[A-Z]*" | head -1
}
[ "$(session_state)" = "state=PlaybackState {state=PLAYING" ] \
    || { echo "scenario: no PLAYING session for $PKG ($(session_state))" >&2; exit 1; }

# --- the UI reflects it ------------------------------------------------------
e2e_launch "$PKG/.MainActivity"
e2e_wait_text "Playlists" 30
# folder grant happened before the cold leg (self-sufficiency above)
e2e_wait_text "Pause" 30   # mini player toggle = playing
e2e_assert_text "Alpha Tone"
e2e_screenshot 01-cold-intent-playing

# --- unfolded posture: same state, near-square window ------------------------
adb_e shell wm size 2076x2152
adb_e shell wm density 480
sleep 3
# the activity recreates on the size change; the mini player is on the
# library screen - re-navigate if needed
if ! e2e_text_on_screen "Alpha Tone"; then
    e2e_launch "$PKG/.MainActivity"
    e2e_wait_text "Alpha Tone" 20
fi
e2e_wait_text "Pause" 20
e2e_screenshot 02-cold-intent-playing-unfolded

# fold transition cycle: back to phone shape, still playing
adb_e shell wm size reset
adb_e shell wm density reset
sleep 3
e2e_wait_text "Alpha Tone" 20
e2e_wait_text "Pause" 20
e2e_screenshot 03-after-unfold-cycle

# --- result document ----------------------------------------------------------
i=0
until curl -s -u "connor:$(cat "$COUCH_PASS_FILE")" "$COUCH/command%3A$COMMAND_ID" \
        | python3 -c 'import json,sys; d=json.load(sys.stdin); assert d.get("status")=="started", d' 2>/dev/null; do
    [ "$i" -lt 30 ] || { echo "scenario: result doc never reported started" >&2; exit 1; }
    sleep 2; i=$((i + 1))
done
curl -s -u "connor:$(cat "$COUCH_PASS_FILE")" "$COUCH/command%3A$COMMAND_ID" \
    | python3 -c 'import json,sys; d=json.load(sys.stdin); print("result doc:", d.get("action"), d.get("status"), d.get("receivedVia"))'
# v9 latency work: the result carries the stage trace, and the receipt
# ack (written BEFORE execution, cold process here - force-stopped first)
# landed under its own ack:<command_id> id.
RESULT_JSON=$(curl -s -u "connor:$(cat "$COUCH_PASS_FILE")" "$COUCH/command%3A$COMMAND_ID")
echo "$RESULT_JSON" | python3 -c '
import json,sys; d=json.load(sys.stdin)
t=d.get("trace") or {}
st=t.get("stages") or {}
assert "activity_created" in st and "execution_done" in st and "playing_confirmed" in st, st
print("trace stages:", ", ".join(f"{k}={v}ms" for k,v in sorted(st.items(), key=lambda x: x[1])))'
ACK_JSON=$(curl -s -u "connor:$(cat "$COUCH_PASS_FILE")" "$COUCH/ack%3A$COMMAND_ID")
echo "$ACK_JSON" | python3 -c '
import json,sys; d=json.load(sys.stdin)
assert d.get("type")=="command_ack", d
assert d.get("coldStart") is True, d
assert d.get("id") and d.get("action")=="play_track" and d.get("receivedVia")=="muse_launcher", d
print("ack doc:", d.get("_id"), "coldStart", d.get("coldStart"), "processAgeMs", d.get("processAgeMs"))'
note "result doc confirmed started (receivedVia=muse_launcher, trace + ack present)"

# transport commands use the same path (constant payload, no CLI needed)
adb_e shell am force-stop "$PKG"; sleep 1
adb_e logcat -c
adb_e shell "am start -n $PKG/com.connor.music_player.remote.RemoteCommandActivity \
    -a com.connor.music_player.remote.COMMAND \
    --es cmd '{\"action\":\"pause\"}' \
    --es command_id $COMMAND_ID-pause"
i=0
until adb_e logcat -d -s RemoteCommand:* 2>/dev/null | grep -q "status=started"; do
    [ "$i" -lt 30 ] || { echo "scenario: pause command never reported started" >&2; exit 1; }
    sleep 1; i=$((i + 1))
done
[ "$(session_state)" = "state=PlaybackState {state=PAUSED" ] \
    || { echo "scenario: pause did not leave PAUSED ($(session_state))" >&2; exit 1; }
note "cold pause intent -> playback paused"

# --- cleanup: remove the e2e result + ack docs from prod couch ----------------
for id in "$COMMAND_ID" "$COMMAND_ID-pause"; do
    for prefix in "command%3A" "ack%3A"; do
        REV=$(curl -s -u "connor:$(cat "$COUCH_PASS_FILE")" "$COUCH/$prefix$id" | python3 -c 'import json,sys; print(json.load(sys.stdin).get("_rev",""))' 2>/dev/null)
        if [ -n "$REV" ]; then
            curl -s -X DELETE -u "connor:$(cat "$COUCH_PASS_FILE")" "$COUCH/$prefix$id?rev=$REV" >/dev/null
        fi
    done
done
note "result + ack docs cleaned up"
e2e_screenshot 04-paused-after-cycle
