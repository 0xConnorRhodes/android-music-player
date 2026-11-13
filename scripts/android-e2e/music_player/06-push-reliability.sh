#!/usr/bin/env bash
# Reliability matrix for remote play commands (the 2026-11-12 fix).
#
# States × full-screen-intent permission, two repetitions each:
#   warm      app foreground
#   bg        HOME pressed, process alive, screen ON, unlocked
#   killed    am kill after backgrounding (process death; verified via
#             pidof - never force-stop: stopped state drops broadcasts)
#   asleep    screen OFF (KEYCODE_SLEEP, verified), push must wake it
#
# Every started command is confirmed three ways: the backend record
# carries result=started, the device's media session is PLAYING, and
# the now_playing document in CouchDB moved to the track. Latency
# (created→reported) and the screen state are recorded per row.
#
# Expected shape (measured 2026-11-12 on this rig + the v1 spike):
#   - warm always starts (direct path, foreground focus).
#   - asleep with FSI granted always starts (the full-screen intent
#     fires over the keyguard, the trampoline runs the command in the
#     foreground - the ~7s cold path).
#   - bg and killed with the screen ON are inherently probabilistic:
#     a full-screen intent degrades to a heads-up notification on an
#     unlocked, screen-on device, so those states succeed only when
#     the direct path wins the audio-focus lottery (it depends on the
#     process state the woken app carries - sometimes allowed, often
#     denied). The matrix records the rate; it does not assert it.
#   - Without the FSI grant, asleep cold commands fail with
#     "playback did not start" - the degraded mode the app now banners.
# The scenario asserts the guaranteed invariants and PRINTS the full
# matrix; anything outside the expected shape exits non-zero.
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
[ -f "$COUCH_PASS_FILE" ] || { echo "missing couch pass file $COUCH_PASS_FILE"; exit 1; }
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

media_playing() { # -> 0 if the app's media session reports PLAYING
    adb_e shell dumpsys media_session 2>/dev/null \
        | grep -A12 "$PKG" | grep -q "state=PLAYING"
}

now_playing_relpath() {
    curl -s -u "connor:$(cat "$COUCH_PASS_FILE")" "$COUCH/now_playing" \
        | python3 -c 'import json,sys
try: print(json.load(sys.stdin).get("relPath", ""))
except Exception: print("")'
}

our_device_id() {
    adb_e shell "run-as $PKG cat shared_prefs/music_push.xml" 2>/dev/null \
        | grep -oE '<string name="device_id">[^<]+' | sed 's/.*>//' | tr -d '\r'
}

screen_state() {
    adb_e shell dumpsys power 2>/dev/null | grep -oE "mWakefulness=[A-Za-z]+" | head -1 | cut -d= -f2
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
TRACK='{"action": "play_track", "relPath": "E2E Artist/First Album/01 - Alpha Tone.mp3"}'

# --- state transitions (each verifies it achieved the state) ------------

prep_warm() {
    adb_e shell input keyevent 224 >/dev/null 2>&1 # WAKEUP
    sleep 1
    e2e_launch "$PKG/.MainActivity"
    e2e_wait_text "Playlists" 20
}

prep_bg() {
    adb_e shell input keyevent 224 >/dev/null 2>&1
    sleep 1
    e2e_launch "$PKG/.MainActivity"
    e2e_wait_text "Playlists" 20
    adb_e shell input keyevent HOME >/dev/null
    sleep 3
    # bg means: process alive, app NOT foreground
    adb_e shell pidof "$PKG" >/dev/null || return 1
    adb_e shell dumpsys activity lru 2>/dev/null | grep -q "TOP.*$PKG" && return 1
    return 0
}

prep_killed() {
    adb_e shell input keyevent 224 >/dev/null 2>&1
    sleep 1
    e2e_launch "$PKG/.MainActivity"
    e2e_wait_text "Playlists" 20
    adb_e shell input keyevent HOME >/dev/null
    sleep 3
    # am kill only takes cached processes: verify it actually died, retry once
    for i in 1 2; do
        adb_e shell am kill "$PKG" >/dev/null 2>&1 || true
        sleep 3
        adb_e shell pidof "$PKG" >/dev/null || return 0
    done
    return 1
}

prep_asleep() {
    adb_e shell input keyevent HOME >/dev/null
    sleep 2
    for i in 1 2 3; do
        adb_e shell input keyevent 223 >/dev/null 2>&1 # SLEEP
        sleep 3
        adb_e shell dumpsys power | grep -q "mWakefulness=Asleep" && return 0
        adb_e shell input keyevent 224 >/dev/null 2>&1 # wake, settle, retry
        sleep 2
    done
    return 1
}

cleanup_playback() { # wake + stop command, leave no session behind
    adb_e shell input keyevent 224 >/dev/null 2>&1
    sleep 1
    local cid
    cid=$(send_cmd '{"action": "stop"}' "$DEVICE") || return 0
    wait_result "$cid" 45 >/dev/null || true
    sleep 1
}

run_one() { # fsi state rep -> emits a MATRIX row
    local fsi="$1" state="$2" rep="$3" cid out status reason lat triple scr before_np after_np
    adb_e shell cmd appops set "$PKG" USE_FULL_SCREEN_INTENT "$fsi" >/dev/null 2>&1
    if ! "prep_$state"; then
        echo "MATRIX|$fsi|$state|$rep|PREP_FAILED||-|$(screen_state)" | tee -a "$E2E_OUT/matrix.txt"
        cleanup_playback
        return 1
    fi
    adb_e logcat -c >/dev/null 2>&1 || true
    scr=$(screen_state)
    before_np=$(now_playing_relpath)
    cid=$(send_cmd "$TRACK" "$DEVICE")
    out=$(wait_result "$cid" 90) || out=""
    if [ -n "$out" ]; then
        status=$(printf '%s' "$out" | cut -d'|' -f1)
        reason=$(printf '%s' "$out" | cut -d'|' -f2)
        lat=$(printf '%s' "$out" | cut -d'|' -f3)
    else
        status="NO_RESULT"; reason=""; lat="-"
    fi
    triple="ok"
    if [ "$status" = "started" ]; then
        sleep 2
        if ! media_playing; then triple="media-session-not-playing"; fi
        after_np=$(now_playing_relpath)
        [ "$after_np" = "E2E Artist/First Album/01 - Alpha Tone.mp3" ] || triple="$triple now_playing=$after_np"
    else
        triple="n/a ($status)"
        adb_e logcat -d -s MusicCommandHandler 2>/dev/null | tail -4 \
            > "$E2E_OUT/logcat-$fsi-$state-$rep.txt"
    fi
    echo "MATRIX|$fsi|$state|$rep|$status|$reason|$lat|$triple|screen=$scr" | tee -a "$E2E_OUT/matrix.txt"
    cleanup_playback
}

: > "$E2E_OUT/matrix.txt"
FAILED_PREPS=0
for fsi in allow deny; do
    for state in warm bg killed asleep; do
        for rep in 1 2; do
            run_one "$fsi" "$state" "$rep" || FAILED_PREPS=$((FAILED_PREPS+1))
        done
    done
done

# --- assertions: only the guaranteed invariants -------------------------
FAILS=0
while IFS='|' read -r _ fsi state rep status reason lat triple scr; do
    [ "$status" = "PREP_FAILED" ] && continue   # counted separately
    # invariant 1: asleep + FSI granted must start (the trampoline path)
    if [ "$fsi" = "allow" ] && [ "$state" = "asleep" ] && [ "$status" != "started" ]; then
        echo "ASSERT FAIL: allow/asleep/$rep -> $status ($reason)"; FAILS=$((FAILS+1))
    fi
    # invariant 2: warm always starts, permission or not
    if [ "$state" = "warm" ] && [ "$status" != "started" ]; then
        echo "ASSERT FAIL: $fsi/warm/$rep -> $status ($reason)"; FAILS=$((FAILS+1))
    fi
    # invariant 3: every started command passed the triple check
    if [ "$status" = "started" ] && [ "$triple" != "ok" ]; then
        echo "ASSERT FAIL: $fsi/$state/$rep started but triple=$triple"; FAILS=$((FAILS+1))
    fi
    # invariant 4: with FSI denied, non-warm states may fail but must REPORT
    if [ "$fsi" = "deny" ] && [ "$state" != "warm" ] && [ "$status" = "NO_RESULT" ]; then
        echo "ASSERT FAIL: deny/$state/$rep produced no result at all"; FAILS=$((FAILS+1))
    fi
done < "$E2E_OUT/matrix.txt"

echo "---- matrix:"
cat "$E2E_OUT/matrix.txt"
[ "$FAILED_PREPS" -eq 0 ] || { echo "$FAILED_PREPS state-prep failure(s)"; exit 1; }
[ "$FAILS" -eq 0 ] || { echo "$FAILS matrix assertion(s) failed"; exit 1; }
echo "06-push-reliability OK"
