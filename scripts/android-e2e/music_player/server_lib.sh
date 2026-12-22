#!/usr/bin/env bash
# Shared fixture music server for the music_player e2e scenarios.
#
# The catalog is the music server's manifest (the app no longer scans
# a phone folder), so every scenario serves the app API from the build
# host: synthetic tone tracks with real tags, a manifest, album art,
# and audio with Range support. The device reaches the server through
# `adb reverse tcp:PORT tcp:PORT`, so the app's server address is
# http://127.0.0.1:PORT - cleartext is permitted by the app's network
# security config for loopback only.
#
# Server settings land on the device through the silent ADB settings
# import (the v36 surface): arm the import grant with run-as, then
# content-call the provider with the URL/token blob. The app stores
# the token Keystore-encrypted, exactly as if typed.

MUSIC_SERVER_PORT=${MUSIC_SERVER_PORT:-15987}
MUSIC_SERVER_TOKEN="e2e-fixture-token"
MUSIC_SERVER_URL="http://127.0.0.1:${MUSIC_SERVER_PORT}"
MUSIC_FIXTURE_DIR="$(mktemp -d /tmp/music-e2e-fixtures.XXXXXX)"
MUSIC_SERVER_PID=""
MUSIC_RUN_ID="e2e-$$"

# CouchDB sync (playlists, now-playing, delete requests) needs the
# app's four sync fields pointed at the scratch database. The host is
# machine-local (this repo is public; it never names the private
# host): set MUSIC_E2E_COUCH_URL when running the couch-dependent
# scenarios. MUSIC_E2E_COUCH_PASS_FILE carries the admin password
# (sops couchdb.adminPassword) for both the import and the scenarios'
# curl assertions.
MUSIC_E2E_COUCH_URL="${MUSIC_E2E_COUCH_URL:-}"
MUSIC_E2E_COUCH_PASS_FILE="${MUSIC_E2E_COUCH_PASS_FILE:-/tmp/music-e2e-couch-pass}"
MUSIC_E2E_COUCH_DB="${MUSIC_E2E_COUCH_DB:-infra-music_player_e2e}"

music_seed_track() { # REL TITLE ARTIST ALBUM TRACKNO FREQ [NOART]
    local rel="$1" title="$2" artist="$3" album="$4" no="$5" freq="$6" noart="${7:-}" rg="${8:-}"
    local dest="$MUSIC_FIXTURE_DIR/$rel"
    mkdir -p "$(dirname "$dest")"
    local rg_meta=()
    if [ -n "$rg" ]; then rg_meta=(-metadata "REPLAYGAIN_TRACK_GAIN=$rg dB"); fi
    # Fifteen-minute tones: with repeat one active (the launch
    # default), a short tone would re-open its source mid-scenario, and
    # a stream re-open has HTTP latency that flickers isPlaying and
    # flakes the notification and gesture assertions. Fifteen minutes
    # outlasts every leg.
    ffmpeg -v error -y -f lavfi -i "sine=frequency=${freq}:duration=900" \
        -metadata title="$title" -metadata artist="$artist" \
        -metadata album="$album" -metadata album_artist="$artist" \
        -metadata track="$no" "${rg_meta[@]}" -id3v2_version 3 "$dest"
    printf '%s\t%s\t%s\t%s\t%s\t%s\t%s\n' "$rel" "$title" "$artist" "$album" "$no" "$noart" "$rg" \
        >> "$MUSIC_FIXTURE_DIR/tracks.tsv"
    if [ -z "$noart" ]; then
        local art="$MUSIC_FIXTURE_DIR/art/$(dirname "$rel" | tr '/' '_').jpg"
        if [ ! -f "$art" ]; then
            mkdir -p "$(dirname "$art")"
            ffmpeg -v error -y -f lavfi -i color=c=steelblue:s=96x96 -frames:v 1 "$art"
        fi
    fi
}

music_fixture_write_manifest() {
    MUSIC_MANIFEST_DIR="$MUSIC_FIXTURE_DIR" python3 - <<'PYEOF'
import json, os, sys, datetime
d = os.environ["MUSIC_MANIFEST_DIR"]
tracks = []
for line in open(os.path.join(d, "tracks.tsv")):
    parts = line.rstrip("\n").split("\t")
    rel, title, artist, album, no, noart = parts[:6]
    rg = parts[7] if len(parts) > 7 and parts[7] else None
    st = os.stat(os.path.join(d, rel))
    row = {
        "relPath": rel, "title": title, "artist": artist, "album": album,
        "albumArtist": artist, "genre": "E2E Tone",
        "trackNumber": int(no), "discNumber": None,
        "durationMs": 900000, "sizeBytes": st.st_size,
        "mtimeMs": int(st.st_mtime * 1000), "variant": None,
    }
    if rg:
        row["rgTrackGain"] = float(rg)
    tracks.append(row)
tracks.sort(key=lambda t: t["relPath"])
json.dump({"version": 1, "generatedAt": datetime.datetime.now(datetime.timezone.utc).isoformat(),
           "tracks": tracks}, open(os.path.join(d, "manifest.json"), "w"))
print("manifest:", len(tracks), "tracks")
PYEOF
}

music_server_start() {
    # A stale fixture server (a killed run whose EXIT trap never fired)
    # holds the port and would answer pings with ITS old fixture dir -
    # the failure mode this guard exists for. Kill it first.
    pkill -f "fixture_server.py.*${MUSIC_SERVER_PORT}" 2>/dev/null || true
    sleep 0.5
    FIXTURE_DIR="$MUSIC_FIXTURE_DIR" FIXTURE_TOKEN="$MUSIC_SERVER_TOKEN" \
        FIXTURE_RUN_ID="$MUSIC_RUN_ID" \
        python3 "$(dirname "${BASH_SOURCE[0]}")/fixture_server.py" "$MUSIC_SERVER_PORT" \
        > "$MUSIC_FIXTURE_DIR/server.log" 2>&1 &
    MUSIC_SERVER_PID=$!
    local pong=""
    for _ in $(seq 1 50); do
        # || true: under errexit a connection-refused curl (rc 7) before
        # the server is up would otherwise kill the scenario itself.
        pong=$(curl -s -H "Authorization: Bearer $MUSIC_SERVER_TOKEN" \
            "$MUSIC_SERVER_URL/api/app/ping" 2>/dev/null) || true
        if printf '%s' "$pong" | grep -q "\"run\": \"$MUSIC_RUN_ID\""; then
            return 0
        fi
        sleep 0.2
    done
    echo "FAIL: fixture server did not start (last pong: $pong)" >&2
    cat "$MUSIC_FIXTURE_DIR/server.log" >&2
    exit 1
}

music_device_reverse() {
    adb_e reverse --remove "tcp:$MUSIC_SERVER_PORT" >/dev/null 2>&1 || true
    adb_e reverse "tcp:$MUSIC_SERVER_PORT" "tcp:$MUSIC_SERVER_PORT"
}

music_app_configure_server() { # PKG
    local pkg="$1" tmp
    tmp="$(mktemp)"
    printf "<?xml version='1.0' encoding='utf-8' standalone='yes' ?>\n<map><boolean name=\"approved\" value=\"true\" /></map>\n" > "$tmp"
    adb_e shell "run-as $pkg sh -c 'mkdir -p shared_prefs && cat > shared_prefs/adb_import.xml'" < "$tmp" >/dev/null
    rm -f "$tmp"
    local fields="\"Music server URL\":\"$MUSIC_SERVER_URL\",\"Music server token\":\"$MUSIC_SERVER_TOKEN\""
    if [ -n "$MUSIC_E2E_COUCH_URL" ] && [ -f "$MUSIC_E2E_COUCH_PASS_FILE" ]; then
        local pass
        pass="$(cat "$MUSIC_E2E_COUCH_PASS_FILE")"
        fields="$fields,\"Server URL\":\"$MUSIC_E2E_COUCH_URL\",\"Database\":\"$MUSIC_E2E_COUCH_DB\",\"Username\":\"connor\",\"Password\":\"$pass\""
    fi
    local blob
    blob="{\"appId\":\"$pkg\",\"formatVersion\":1,\"fields\":{$fields}}"
    # A running process may have already cached the (empty) adb_import
    # prefs instance - leg 1's Settings screen reads it - and the cached
    # value would beat the on-disk grant. A fresh process reads the file.
    adb_e shell am force-stop "$pkg" >/dev/null
    sleep 1
    adb_e logcat -c
    adb_e shell "content call --uri content://$pkg.adbimport --method import --arg '$blob'" >/dev/null
    sleep 1
    if ! adb_e logcat -d -s AdbSettingsImport 2>/dev/null | grep -q "RESULT APPLIED"; then
        echo "FAIL: silent server settings import did not apply" >&2
        adb_e logcat -d -s AdbSettingsImport >&2 || true
        exit 1
    fi
}

music_server_stop() {
    if [ -n "$MUSIC_SERVER_PID" ]; then
        kill "$MUSIC_SERVER_PID" 2>/dev/null || true
        MUSIC_SERVER_PID=""
    fi
    adb_e reverse --remove "tcp:$MUSIC_SERVER_PORT" >/dev/null 2>&1 || true
}

# One-call setup for the standard library (Alpha/Beta/Gamma): manifest,
# server, reverse, app settings. Call AFTER any pm clear, so the
# import grant arm survives.
music_e2e_library_ready() { # PKG [WITH_GAMMA=1]
    local pkg="$1" gamma="${2:-1}"
    music_seed_track "E2E Artist/First Album/01 - Alpha Tone.mp3" "Alpha Tone" "E2E Artist" "First Album" 1 440
    music_seed_track "E2E Artist/First Album/02 - Beta Tone.mp3" "Beta Tone" "E2E Artist" "First Album" 2 550
    if [ "$gamma" = "1" ]; then
        music_seed_track "Other Artist/Second Album/01 - Gamma Tone.mp3" "Gamma Tone" "Other Artist" "Second Album" 1 660
    fi
    music_fixture_write_manifest
    music_server_start
    music_device_reverse
    music_app_configure_server "$pkg"
    trap music_server_stop EXIT
}
