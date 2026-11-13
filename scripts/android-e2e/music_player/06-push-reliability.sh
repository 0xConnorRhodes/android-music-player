#!/usr/bin/env bash
# Reliability matrix for remote play commands (the 2026-11-12 fix).
#
# States × full-screen-intent permission, two repetitions each:
#   warm      app foreground
#   bg        HOME pressed, process alive, screen on
#   killed    am kill (cached-app process death; never force-stop:
#             stopped state drops REGISTER broadcasts and pushes)
#   asleep    screen off (KEYCODE_SLEEP), device awake only by the push
#
# Every started command is confirmed three ways: the backend record
# carries result=started, the device's media session is playing, and
# the now_playing document in CouchDB moved to the track. Latency
# (created→reported) is recorded per run.
#
# Expected shape (from the v1 spike + this fix): with the full-screen
# intent permission granted, every state reports started (cold states
# via the trampoline, ~7s). Without it, warm still starts (direct
# path, foreground focus) but background/cold states fail with
# "playback did not start" - the degraded mode the app now banners
# about. The scenario asserts the guaranteed invariants and PRINTS the
# full matrix; failures outside the expected shape exit non-zero.
#
# Needs, on the ThinkPad host:
#   MUSIC_E2E_TOKEN_FILE        file holding only the muse token
#   MUSIC_E2E_NTFY_APK          ntfy app apk (default /tmp/ntfy.apk)
#   MUSIC_E2E_COUCH_PASS_FILE   file with the CouchDB admin password
# plus the /music backend live and the 01-library seeds in /sdcard/Music.
. "$(dirname "${BASH_SOURCE[0]}")/../lib.sh"

PKG="com.connor.music_player"
API="https://api.example.com"
COUCH="https://db.example.com/infra-music_player"
TOKEN_FILE="${MUSIC_E2E_TOKEN_FILE:-/tmp/music-e2e-token}"
NTFY_APK="${MUSIC_E2E_NTFY_APK:-/tmp/ntfy.apk}"
COUCH_PASS_FILE="${MUSIC_E2E_COUCH_PASS_FILE:-/tmp/music-e2e-couch-pass}"
[ -f "$TOKEN_FILE" ] || { echo "missing token file $TOKEN_FILE"; exit 1; }
[ -f "$COUCH_PASS_FILE" ] || COUCH_PASS_FILE=""
TOKEN=$(cat "$TOKEN_FILE")

api() { curl -s -H "x-muse-token: $TOKEN" "$@"; }

send_cmd() { # JSON cmd device -> command id
    api -X POST "$API/music/commands" -H 'Content-Type: application/json' \
        -d "{\"cmd\": $1, \"device\": \"$DEVICE\"}" \
        | python3 -c 'import json,sys; print(json.load(sys.stdin)["id"])'
}

wait_result() { # id timeout_s -> "status|reason|latency_ms" or ""
    local id="$1" t="$2" i out
    for i in $(seq 1 "$t"); do
        out=$(api "$API/music/commands/$id" | python3 -c '
import json, sys
d = json.load(sys.stdin); r = d.get("result")
if r:
    print(r["status"] + "|" + (r.get("reason") or "") + "|" + str(r["reported_at_ms"] - d["created_at_ms"]))' 2>/dev/null) || out=""
        if [ -n "$out" ]; then printf '%s' "$out"; return 0; fi
        sleep 1
    done
    return 1
}

media_playing() { # -> 0 if the app's media session reports state 3 (playing)
    adb_e shell dumpsys media_session 2>/dev/null \
        | grep -A6 "$PKG" | grep -q "state=PlaybackState.*state=3"
}

now_playing_relpath() { # -> current now_playing relPath or ""
    local pass="$1"
    [ -n "$pass" ] || { echo ""; return; }
    curl -s -u "connor:$pass" "$COUCH/now_playing" \
        | python3 -c 'import json,sys
try: print(json.load(sys.stdin).get("relPath", ""))
except Exception: print("")'
}

our_device_id() {
    adb_e shell "run-as $PKG cat shared_prefs/music_push.xml" 2>/dev/null \
        | grep -oE '<string name="device_id">[^<]+' | sed 's/.*>//' | tr -d '\r'
}

couch_pass() {
    if [ -n "$COUCH_PASS_FILE" ] && [ -f "$COUCH_PASS_FILE" ]; then
        cat "$COUCH_PASS_FILE"
    else
        sops -d --extract '["couchdb"]["adminPassword"]' \
            "$(git -C "$(dirname "${BASH_SOURCE[0]}")/../../../.." rev-parse --show-toplevel)/secrets/secrets-android-apps.yaml" 2>/dev/null || true
    fi
}

# --- distributor up, app launched, endpoint registered -----------------
if ! adb_e shell pm list packages | grep -q io.heckel.ntfy; then
    adb_e install -r "$NTFY_APK" >/dev/null
fi
adb_e shell pm grant io.heckel.ntfy android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true
NTFY_ACT=$(adb_e shell cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.LAUNCHER io.heckel.ntfy 2>/dev/null | tail -1 | tr -d '\r')
[ -n "$NTFY_ACT" ] && adb_e shell am start -n "$NTFY_ACT" >/dev/null 2>&1 || true
sleep 10
adb_e shell input keyevent HOME >/dev/null
adb_e shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true
adb_e shell cmd appops set "$PKG" USE_FULL_SCREEN_INTENT allow >/dev/null 2>&1 || true
e2e_launch "$PKG/.MainActivity"
e2e_wait_text "Playlists" 30
if e2e_text_on_screen "Tap to choose the music folder" 2>/dev/null; then
    e2e_grant_tree_via_picker "Tap to choose the music folder" "Music"
    e2e_wait_text "Tracks" 30
fi
DEVICE=""
for i in $(seq 1 30); do
    DEVICE=$(our_device_id)
    [ -n "$DEVICE" ] && break
    sleep 3
done
[ -n "$DEVICE" ] || { echo "app never registered an endpoint"; e2e_screenshot matrix-noreg; exit 1; }
echo "registered device: $DEVICE"
CPASS=$(couch_pass)
TRACK='{"action": "play_track", "relPath": "E2E Artist/First Album/01 - Alpha Tone.mp3"}'

# --- state transitions --------------------------------------------------

prep_warm() {
    adb_e shell input keyevent 224 >/dev/null 2>&1 # WAKEUP
    sleep 1
    e2e_launch "$PKG/.MainActivity"
    e2e_wait_text "Playlists" 20
}
prep_bg() {
    adb_e shell input keyevent 224 >/dev/null 2>&1
    e2e_launch "$PKG/.MainActivity"
    e2e_wait_text "Playlists" 20
    adb_e shell input keyevent HOME >/dev/null
    sleep 2
}
prep_killed() {
    adb_e shell input keyevent 224 >/dev/null 2>&1
    adb_e shell input keyevent HOME >/dev/null
    sleep 1
    adb_e shell am kill "$PKG" >/dev/null 2>&1 || true
    sleep 3
}
prep_asleep() {
    adb_e shell input keyevent HOME >/dev/null
    sleep 1
    adb_e shell input keyevent 223 >/dev/null 2>&1 # SLEEP
    sleep 3
    adb_e shell dumpsys power | grep -q "mWakefulness=Asleep" \
        || { echo "device did not fall asleep"; return 1; }
}

cleanup_playback() { # stop command + wait, leave no session behind
    local cid out
    cid=$(send_cmd '{"action": "stop"}' "$DEVICE") || return 0
    out=$(wait_result "$cid" 45 || true)
    sleep 1
    adb_e shell input keyevent 224 >/dev/null 2>&1
}

run_one() { # fsi state rep -> prints "status|reason|latency" and checks
    local fsi="$1" state="$2" rep="$3" cid out status reason lat msess before_np after_np
    adb_e shell cmd appops set "$PKG" USE_FULL_SCREEN_INTENT "$fsi" >/dev/null 2>&1
    "prep_$state"
    adb_e logcat -c >/dev/null 2>&1 || true
    before_np=$(now_playing_relpath "$CPASS")
    cid=$(send_cmd "$TRACK" "$DEVICE")
    out=$(wait_result "$cid" 90) || out=""
    if [ -n "$out" ]; then
        status=$(printf '%s' "$out" | cut -d'|' -f1)
        reason=$(printf '%s' "$out" | cut -d'|' -f2)
        lat=$(printf '%s' "$out" | cut -d'|' -f3)
    else
        status="NO_RESULT"; reason=""; lat="-"
    fi
    # the triple check for started commands
    local triple="ok"
    if [ "$status" = "started" ]; then
        sleep 2
        msess=$(media_playing && echo playing || echo not_playing)
        after_np=$(now_playing_relpath "$CPASS")
        [ "$msess" = "playing" ] || triple="media-session-not-playing"
        [ "$after_np" = "E2E Artist/First Album/01 - Alpha Tone.mp3" ] || triple="$triple now_playing=$after_np"
    else
        triple="n/a ($status)"
    fi
    echo "MATRIX|$fsi|$state|$rep|$status|$reason|$lat|$triple" | tee -a "$E2E_OUT/matrix.txt"
    cleanup_playback
}

: > "$E2E_OUT/matrix.txt"
for fsi in allow deny; do
    for state in warm bg killed asleep; do
        for rep in 1 2; do
            run_one "$fsi" "$state" "$rep"
        done
    done
done

# --- assertions on the matrix -------------------------------------------
FAILS=0
while IFS='|' read -r _ fsi state rep status reason lat triple; do
    # invariant 1: allowed FSI must start in every state
    if [ "$fsi" = "allow" ] && [ "$status" != "started" ]; then
        echo "ASSERT FAIL: allow/$state/$rep -> $status ($reason)"; FAILS=$((FAILS+1))
    fi
    # invariant 2: warm always starts, permission or not
    if [ "$state" = "warm" ] && [ "$status" != "started" ]; then
        echo "ASSERT FAIL: $fsi/warm/$rep -> $status ($reason)"; FAILS=$((FAILS+1))
    fi
    # invariant 3: every started command passed the triple check
    if [ "$status" = "started" ] && [ "$triple" != "ok" ]; then
        echo "ASSERT FAIL: $fsi/$state/$rep started but triple=$triple"; FAILS=$((FAILS+1))
    fi
done < "$E2E_OUT/matrix.txt"

echo "---- matrix:"
cat "$E2E_OUT/matrix.txt"
[ "$FAILS" -eq 0 ] || { echo "$FAILS matrix assertion(s) failed"; exit 1; }
echo "05-push-reliability OK"
