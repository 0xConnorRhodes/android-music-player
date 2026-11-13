#!/usr/bin/env bash
# THE SPIKE + end-to-end command path, against the LIVE backend.
#
# What the spike established (2026-11-12, this AVD + live backend; the
# full logcat evidence is in apps/android/music_player/changelog.org):
#  - The signed UnifiedPush command reaches the app in about a second.
#  - In-process ("direct") execution works while the app is warm, but
#    from a cold/background state Android's audio-focus hardening
#    DENIES ExoPlayer's focus request and playback never begins.
#  - A plain startActivity for the trampoline is BAL-blocked from the
#    woken process. The shipped fallback launches the translucent
#    trampoline through a full-screen-intent notification (system
#    launched, BAL-allowed), which wakes a sleeping device, runs the
#    command in the foreground, and starts playback.
# This scenario drives the cold path: register, stop whatever is
# playing, put the device to sleep, send play_track, and require a
# "started" result. It records the backend-measured latency
# (reported_at_ms - created_at_ms) and the handler's path= line.
#
# Needs, on the ThinkPad host:
#   MUSIC_E2E_TOKEN_FILE  file holding only the muse token
#   MUSIC_E2E_NTFY_APK    ntfy app apk (default /tmp/ntfy.apk)
# and the /music backend live, plus the 01-library seeds in /sdcard/Music.
. "$(dirname "${BASH_SOURCE[0]}")/../lib.sh"

PKG="com.connor.music_player"
API="https://api.example.com"
TOKEN_FILE="${MUSIC_E2E_TOKEN_FILE:-/tmp/music-e2e-token}"
NTFY_APK="${MUSIC_E2E_NTFY_APK:-/tmp/ntfy.apk}"
[ -f "$TOKEN_FILE" ] || { echo "missing token file $TOKEN_FILE"; exit 1; }
TOKEN=$(cat "$TOKEN_FILE")

api() { curl -s -H "x-muse-token: $TOKEN" "$@"; }

send_cmd() { # JSON cmd object -> prints command id
    # Addressed to the emulator (DEVICE, set below): with no device
    # field the backend routes to the PRIMARY registered device,
    # which is Connor's real phone once he has the app installed -
    # the v1-era version of this scenario predates his install.
    api -X POST "$API/music/commands" -H 'Content-Type: application/json' \
        -d "{\"cmd\": $1, \"device\": \"$DEVICE\"}" | python3 -c 'import json,sys; print(json.load(sys.stdin)["id"])'
}

wait_result() { # command id -> prints "<status> <latency_ms>" or empty
    local id="$1" i out
    for i in $(seq 1 45); do
        out=$(api "$API/music/commands/$id" | python3 -c '
import json, sys
d = json.load(sys.stdin); r = d.get("result")
if r:
    print(r["status"], r["reported_at_ms"] - d["created_at_ms"])' 2>/dev/null) || out=""
        if [ -n "$out" ]; then printf '%s' "$out"; return 0; fi
        sleep 2
    done
    return 1
}

our_device_id() {
    # The app's own deviceId, read from its prefs with run-as: exact,
    # and immune to stale same-named rows. (2026-11-12: the prune job
    # wiped the AVD, the app minted a fresh deviceId, the OLD row stayed
    # behind on the backend under the same model name, and matching by
    # name addressed the dead one - the scenario silently reproduced the
    # real-phone incident on itself: push 200, record stuck at "sent".)
    adb_e shell "run-as $PKG cat shared_prefs/music_push.xml" 2>/dev/null \
        | grep -oE '<string name="device_id">[^<]+' | sed 's/.*>'// | tr -d '\r'
}

# --- distributor up, app launched, endpoint registered -----------------
if ! adb_e shell pm list packages | grep -q io.heckel.ntfy; then
    adb_e install -r "$NTFY_APK" >/dev/null
fi
adb_e shell pm grant io.heckel.ntfy android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true
NTFY_ACT=$(adb_e shell cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.LAUNCHER io.heckel.ntfy 2>/dev/null | tail -1 | tr -d '\r')
if [ -n "$NTFY_ACT" ]; then
    adb_e shell am start -n "$NTFY_ACT" >/dev/null 2>&1 || true
fi
# ntfy needs its subscriber websocket up before the first push; a push
# that lands before that sits in its local store and dispatches late.
sleep 10
adb_e shell input keyevent HOME >/dev/null

adb_e shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true
# v2: no all-files appops (the permission is gone from the manifest).
# The library the command resolves against comes from the SAF grant;
# 01 normally granted it, and the picker call after launch covers a
# standalone run.
# The trampoline's full-screen intent needs this grant (a one-time
# Settings toggle on a real phone; an appop here).
adb_e shell cmd appops set "$PKG" USE_FULL_SCREEN_INTENT allow >/dev/null 2>&1 || true
e2e_launch "$PKG/.MainActivity"
e2e_wait_text "Playlists" 30
e2e_grant_tree_via_picker "Tap to choose the music folder" "Music"

DEVICE=""
for i in $(seq 1 30); do
    DEVICE=$(our_device_id)
    [ -n "$DEVICE" ] && break
    sleep 3
done
[ -n "$DEVICE" ] || { echo "app never registered an endpoint"; e2e_screenshot spike-noreg; exit 1; }
echo "registered device: $DEVICE"

# --- quiet state: stop playback, background the app, sleep -------------
STOP_ID=$(send_cmd '{"action": "stop"}')
wait_result "$STOP_ID" >/dev/null || echo "note: stop command unreported (continuing)"
# v2: with playback stopped, the app holds no notification, and
# command reception does not depend on one (the distributor wakes
# the app per push). So at the moment the cold play command below is
# sent, no notification exists. (A media notification for a loaded,
# paused queue while the app is open is Media3's normal state and
# is not what this asserts: the stop above ended the session.)
sleep 2
[ "$(e2e_notification_count "$PKG" "$E2E_OUT/notifications-before-command.txt")" = "0" ] \
    || { echo "FAIL: app holds a notification with playback stopped, before the cold command"; exit 1; }
adb_e shell input keyevent HOME >/dev/null
sleep 2
adb_e shell input keyevent 223 >/dev/null  # KEYCODE_SLEEP
sleep 3
adb_e shell dumpsys power | grep -q "mWakefulness=Asleep" \
    || { echo "device did not fall asleep"; exit 1; }
adb_e logcat -c >/dev/null 2>&1 || true

# --- the cold command ----------------------------------------------------
CMD_ID=$(send_cmd '{"action": "play_track", "relPath": "E2E Artist/First Album/01 - Alpha Tone.mp3"}')
echo "command: $CMD_ID"
OUT=$(wait_result "$CMD_ID") || { echo "no result reported"; \
    adb_e logcat -d -s MusicCommandHandler MusicPush 2>/dev/null | tail -20; exit 1; }
STATUS=${OUT%% *}
LATENCY=${OUT##* }
echo "result: $STATUS, backend-measured latency ${LATENCY} ms"
[ "$STATUS" = "started" ] || { echo "command failed"; \
    adb_e logcat -d -s MusicCommandHandler MusicPush 2>/dev/null | tail -20; exit 1; }
echo "$LATENCY" > "$E2E_OUT/latency_ms.txt"

# Push-started playback carries the Media3 media notification too.
sleep 2
[ "$(e2e_notification_count "$PKG" "$E2E_OUT/notifications-after-command.txt")" -ge 1 ] \
    || { echo "FAIL: no media notification for push-started playback"; exit 1; }
grep -q "MediaStyle" "$E2E_OUT/notifications-after-command.txt" \
    || { echo "FAIL: push-playback notification is not MediaStyle"; exit 1; }

sleep 2
adb_e logcat -d -s MusicCommandHandler 2>/dev/null | grep "path=" | tail -3 \
    | tee "$E2E_OUT/start-path.txt"
adb_e shell dumpsys media_session 2>/dev/null | grep -A2 "$PKG" | head -10 \
    | tee "$E2E_OUT/media-session.txt" || true
e2e_screenshot spike-after-command

echo "04-push-command OK"
