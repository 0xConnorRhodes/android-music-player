#!/usr/bin/env bash
# THE SPIKE + end-to-end command path, against the LIVE backend:
# the app registers its UnifiedPush endpoint with /music on
# api.example.com (ntfy as distributor), its process is then
# KILLED (am kill - process death, not force-stop; force-stopped apps
# receive nothing by platform rule), and a signed play command must
# wake it and start playback. The app logs which start path carried
# the command (path=direct vs path=trampoline, tag MusicCommandHandler);
# the scenario records the path, the foreground activity afterwards,
# and the POST-to-result latency into $E2E_OUT for the changelog.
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

our_device_id() {
    local model
    model=$(adb_e shell getprop ro.product.model | tr -d '\r')
    api "$API/music/devices" | MODEL="$model" python3 -c '
import json, os, sys
devs = json.load(sys.stdin)["devices"]
for d in devs:
    if d["name"] == os.environ["MODEL"]:
        print(d["device_id"]); break
else:
    print(devs[-1]["device_id"] if devs else "")'
}

# --- distributor up, app launched, endpoint registered -----------------
if ! adb_e shell pm list packages | grep -q io.heckel.ntfy; then
    adb_e install -r "$NTFY_APK" >/dev/null
fi
adb_e shell pm grant io.heckel.ntfy android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true
# Launch ntfy once so its UnifiedPush connector initializes. monkey's
# exit code is unreliable here, so resolve the launcher activity and
# start it directly, non-fatally: the real gate is the app registering
# an endpoint with the backend below.
NTFY_ACT=$(adb_e shell cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.LAUNCHER io.heckel.ntfy 2>/dev/null | tail -1 | tr -d '\r')
if [ -n "$NTFY_ACT" ]; then
    adb_e shell am start -n "$NTFY_ACT" >/dev/null 2>&1 || true
fi
sleep 4
adb_e shell input keyevent HOME >/dev/null

adb_e shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true
adb_e shell appops set --uid "$PKG" MANAGE_EXTERNAL_STORAGE allow >/dev/null 2>&1 \
    || adb_e shell cmd appops set --uid "$PKG" MANAGE_EXTERNAL_STORAGE allow >/dev/null
e2e_launch "$PKG/.MainActivity"
e2e_wait_text "Playlists" 30

DEVICE=""
for i in $(seq 1 30); do
    DEVICE=$(our_device_id)
    [ -n "$DEVICE" ] && break
    sleep 3
done
[ -n "$DEVICE" ] || { echo "app never registered an endpoint"; e2e_screenshot spike-noreg; exit 1; }
echo "registered device: $DEVICE"

# --- kill the process (not force-stop), then send the command ----------
adb_e shell input keyevent HOME >/dev/null
sleep 1
adb_e shell am kill "$PKG" >/dev/null 2>&1 || true
sleep 1
if adb_e shell pidof "$PKG" >/dev/null 2>&1; then
    echo "process still alive after am kill"; exit 1
fi
adb_e logcat -c >/dev/null 2>&1 || true

BODY=$(python3 -c '
import json
print(json.dumps({"cmd": {"action": "play_track",
  "relPath": "E2E Artist/First Album/01 - Alpha Tone.mp3"}}))')
START_MS=$(python3 -c 'import time; print(int(time.time()*1000))')
RESP=$(api -X POST "$API/music/commands" -H 'Content-Type: application/json' -d "$BODY")
CMD_ID=$(echo "$RESP" | python3 -c 'import json,sys; print(json.load(sys.stdin)["id"])')
echo "command: $CMD_ID"

RESULT=""
for i in $(seq 1 30); do
    RESULT=$(api "$API/music/commands/$CMD_ID" | python3 -c '
import json, sys
d = json.load(sys.stdin); r = d.get("result") or {}
print(r.get("status", ""))')
    [ -n "$RESULT" ] && break
    sleep 3
done
END_MS=$(python3 -c 'import time; print(int(time.time()*1000))')
[ "$RESULT" = "started" ] || { echo "command result: '$RESULT' (wanted started)"; \
    adb_e logcat -d -s MusicCommandHandler MusicPush 2>/dev/null | tail -20; exit 1; }
echo "result: started after $((END_MS - START_MS)) ms (poll granularity 3 s)"
echo "$((END_MS - START_MS))" > "$E2E_OUT/latency_ms.txt"

# --- which path carried it, and what is in front? ----------------------
sleep 2
adb_e logcat -d -s MusicCommandHandler 2>/dev/null | grep "path=" | tail -3 \
    | tee "$E2E_OUT/start-path.txt"
adb_e shell dumpsys activity activities 2>/dev/null | grep -m1 topResumedActivity \
    | tee "$E2E_OUT/foreground.txt" || true
adb_e shell dumpsys media_session 2>/dev/null | grep -A2 "$PKG" | head -10 \
    | tee "$E2E_OUT/media-session.txt" || true
e2e_screenshot spike-after-command

echo "04-push-command OK"
