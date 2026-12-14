#!/usr/bin/env bash
# music_player: Muse Launcher delivery into the GUARDED remote front door.
#
# Since the remote-command hardening, .remote.RemoteCommandActivity is
# guarded by the shared signature-level Forge permission
# (com.connor.forge.permission.REMOTE_COMMAND, declared by Muse
# Launcher): uid 2000 shell is DENIED (verified), which is why
# 07-launcher-command's `am start` stand-in runs as adb root.
# This scenario drives the REAL path instead - the launcher's
# GadgetService debug seam, i.e. the same same-signature process that
# delivers on the phone - and asserts the guarded activity accepts the
# start: gadget result `launched_direct` (NOT fallback_notification with
# a SecurityException) and the command activity logging a result.
#
# The executor's outcome (playback started) is 07-launcher-command's
# assertion surface; this scenario pins DELIVERY through the permission.
. "$(dirname "${BASH_SOURCE[0]}")/../lib.sh"

PKG="${E2E_PKG:?}"
LAUNCHER_PKG="com.connor.muse_launcher"
# The launcher lives in its own split repo (0xConnorRhodes/android-muse-launcher).
LAUNCHER_APP_DIR="${LAUNCHER_APP_DIR:-$HOME/code/android-muse-launcher}"
note() { echo "scenario: $*" >&2; }

adb_e root >/dev/null 2>&1; sleep 2; adb_e wait-for-device
adb_e shell svc power stayon true >/dev/null
adb_e shell input keyevent KEYCODE_WAKEUP >/dev/null
adb_e shell cmd statusbar collapse >/dev/null 2>&1 || true

# ---------------------------------------------------------------- sibling launcher APK
LAUNCHER_APK="$LAUNCHER_APP_DIR/app/build/outputs/apk/debug/app-debug.apk"
if [ ! -f "$LAUNCHER_APK" ] || \
   [ -n "$(find "$LAUNCHER_APP_DIR/app/src" -newer "$LAUNCHER_APK" -print -quit 2>/dev/null)" ]; then
    note "building sibling muse_launcher debug apk"
    ( cd "$LAUNCHER_APP_DIR" && \
      MUSE_BUILD_PYTHON="${MUSE_BUILD_PYTHON:-$HOME/builds/python311/bin/python3.11}" \
      JAVA_HOME="${JAVA_HOME}" ./gradlew :app:assembleDebug --no-daemon -q ) \
        || { echo "scenario: sibling launcher build failed" >&2; exit 1; }
fi
adb_e install -r "$LAUNCHER_APK" >/dev/null || { echo "scenario: launcher apk install failed" >&2; exit 1; }
adb_e shell pm grant "$LAUNCHER_PKG" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true
# Activity targets go direct under the draw-over-apps grant (the launcher's
# v8 flow); without it they fall back to a notification, which is the
# failure mode this scenario must never see.
adb_e shell appops set "$LAUNCHER_PKG" SYSTEM_ALERT_WINDOW allow >/dev/null

# ---------------------------------------------------------------- seed a track
if ! adb_e shell "test -f '/sdcard/Music/E2E Artist/First Album/01 - Alpha Tone.mp3'"; then
    ffmpeg -v error -y -f lavfi -i "sine=frequency=440:duration=30" \
        -metadata title="Alpha Tone" -metadata artist="E2E Artist" \
        -metadata album="First Album" -id3v2_version 3 /tmp/e2e-delivery-seed.mp3
    adb_e shell "mkdir -p '/sdcard/Music/E2E Artist/First Album'" >/dev/null
    adb_e push /tmp/e2e-delivery-seed.mp3 "/sdcard/Music/E2E Artist/First Album/01 - Alpha Tone.mp3" >/dev/null
fi

# ---------------------------------------------------------------- deliver through the launcher
adb_e shell am force-stop "$PKG" >/dev/null
adb_e logcat -c
CMD_JSON='{"action":"play_track","relPath":"E2E Artist/First Album/01 - Alpha Tone.mp3"}'
CMD_JSON_ESCAPED=$(printf '%s' "$CMD_JSON" | sed 's/"/\\"/g')
PARAMS="{\"action\":\"com.connor.music_player.remote.COMMAND\",\"component\":\"$PKG/.remote.RemoteCommandActivity\",\"extras\":{\"cmd\":{\"t\":\"s\",\"v\":\"$CMD_JSON_ESCAPED\"},\"command_id\":{\"t\":\"s\",\"v\":\"e2e-guarded-$(date +%s)\"}}}"
adb_e shell "am start-foreground-service -n $LAUNCHER_PKG/.GadgetService \
    --es debug_command intent --es debug_params '$PARAMS'" >/dev/null

i=0
until adb_e logcat -d -s GadgetService:* 2>/dev/null | grep -o '{.*}' | grep -q status; do
    [ "$i" -lt 30 ] || { echo "scenario: gadget result never logged" >&2; return 1; }
    sleep 1; i=$((i + 1))
done
adb_e logcat -d -s GadgetService:* 2>/dev/null | grep -o '{.*}' | python3 -c '
import json, sys
ok = False
for line in sys.stdin.read().splitlines():
    try:
        d = json.loads(line)
    except Exception:
        continue
    # The guarded activity accepted the same-signature start: direct,
    # not the fallback notification a denial would produce.
    if d.get("status") == "launched_direct":
        ok = True
assert ok, f"guarded activity delivery failed: {sys.stdin.read()[:400]}"
print("scenario: launcher -> guarded RemoteCommandActivity delivered direct")
' || { echo "scenario: delivery assertion failed" >&2; exit 1; }

# The command activity must have RUN (it logs every outcome - started or
# a refusal like "track not in library"; either proves the door opened).
i=0
until adb_e logcat -d -s RemoteCommand:* 2>/dev/null | grep -q "remote command id="; do
    [ "$i" -lt 30 ] || { echo "scenario: command activity never logged a result" >&2
                         adb_e logcat -d -s RemoteCommand:* | tail -3 >&2; exit 1; }
    sleep 1; i=$((i + 1))
done
adb_e logcat -d -s RemoteCommand:* | tail -1 >&2
note "guarded front door delivered and executed (executor outcome is 07's surface)"
adb_e shell am force-stop "$PKG" >/dev/null 2>&1 || true
echo "launcher-delivery-guarded OK"
