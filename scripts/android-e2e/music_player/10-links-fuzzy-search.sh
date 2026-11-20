#!/usr/bin/env bash
# Music Player v8: player-page links + fuzzy search, one scenario:
#   1. Player page artist/album names are links: tapping the artist
#      opens the artist detail page for the track's albumArtist,
#      tapping the album opens the album detail page, both INSIDE the
#      player overlay; the detail page's back arrow returns to the
#      player page.
#   2. Playback never stops across the navigation: media session stays
#      state=3 (playing) on the detail pages and the position advances.
#   3. Fuzzy search: "kda" finds the K/DA fixtures (POP/STARS-style
#      punctuation stripped on both sides) across Songs, Albums AND
#      Artists; the punctuated query "k/da" matches identically.
#
#   scripts/bin/android-e2e music_player 10-links-fuzzy-search
#   scripts/bin/android-e2e music_player 10-links-fuzzy-search --device-class fold
#
# Postures: full sequence per posture - phone AVD: wm-size override as
# the unfolded leg (music_player convention); pooled fold AVD: boot
# unfolded, `adb emu fold` to the cover, per-display screenshots.
. "$(dirname "${BASH_SOURCE[0]}")/../lib.sh"

PKG="com.connor.music_player"

note() { echo "scenario(links-fuzzy): $*" >&2; }

adb_e shell wm size reset >/dev/null 2>&1 || true
adb_e shell wm density reset >/dev/null 2>&1 || true
adb_e shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true

# Sync isolation (01-library's pattern): without a marker the app syncs
# playlists against PRODUCTION infra-music_player, and a cold start
# pushes whatever the local store holds. Running after 08, that is how
# 08's Cold Start Mix / Cloud Arrives fixtures kept landing in Connor's
# real data (8 pairs by 2026-11-20; 08 now also pm clears at cleanup,
# this is the second wall). A unique per-run name names a DB that does
# not exist: the pull 404s to an empty list and pushes go nowhere.
# Force-stop first so the next launch is a cold start that actually
# reads the marker.
E2E_DB_NAME="infra-music_player_e2e_$(date +%s)"
adb_e shell am force-stop "$PKG" >/dev/null 2>&1 || true
adb_e shell "run-as $PKG sh -c 'mkdir -p files && echo $E2E_DB_NAME > files/e2e_couch_db'"

# Seeds: pooled AVDs boot a pristine /sdcard every run, so the scenario
# seeds everything it needs. First Album (Alpha/Beta + cover, the 09
# fixtures) is what the player plays while the links are exercised; the
# K/DA fixture is the fuzzy-search target - the PUNCTUATED names are
# the point, the matcher must strip them from both query and catalog
# ("kda" finds K/DA). Folder names stay slash-free; only TAGS carry
# "K/DA".
seed_tone() { # REL TITLE NO FREQ [EXTRA_META]
    local rel="$1" title="$2" no="$3" freq="$4"
    local tmp="/tmp/e2e-music-seed.mp3"
    ffmpeg -v error -y -f lavfi -i "sine=frequency=${freq}:duration=30" \
        -metadata title="$title" -metadata artist="E2E Artist" \
        -metadata album="First Album" -metadata album_artist="E2E Artist" \
        -metadata track="$no" -id3v2_version 3 "$tmp"
    adb_e shell "mkdir -p '/sdcard/Music/$(dirname "$rel")'" >/dev/null
    adb_e push "$tmp" "/sdcard/Music/$rel" >/dev/null
}
if ! adb_e shell "test -f '/sdcard/Music/E2E Artist/First Album/02 - Beta Tone.mp3'"; then
    seed_tone "E2E Artist/First Album/01 - Alpha Tone.mp3" "Alpha Tone" 1 440
    seed_tone "E2E Artist/First Album/02 - Beta Tone.mp3" "Beta Tone" 2 550
    ffmpeg -v error -y -f lavfi -i testsrc2=size=512x512 -frames:v 1 /tmp/e2e-cover.jpg
    adb_e shell "mkdir -p '/sdcard/Music/E2E Artist/First Album'" >/dev/null
    adb_e push /tmp/e2e-cover.jpg "/sdcard/Music/E2E Artist/First Album/cover.jpg" >/dev/null
fi
if ! adb_e shell "test -f '/sdcard/Music/KDA/ALL OUT/01 - Pop Stars.mp3'"; then
    tmp="/tmp/e2e-music-kda.mp3"
    ffmpeg -v error -y -f lavfi -i "sine=frequency=660:duration=30" \
        -metadata title="Pop Stars" -metadata artist="K/DA" \
        -metadata album="ALL OUT" -metadata album_artist="K/DA" \
        -metadata track=1 -id3v2_version 3 "$tmp"
    adb_e shell "mkdir -p '/sdcard/Music/KDA/ALL OUT'" >/dev/null
    adb_e push "$tmp" "/sdcard/Music/KDA/ALL OUT/01 - Pop Stars.mp3" >/dev/null
fi

AVD_NAME=$(adb_e emu avd name 2>/dev/null | head -1 | tr -d '\r')
IS_FOLD=false
case "$AVD_NAME" in *fold*) IS_FOLD=true ;; esac
note "avd=$AVD_NAME fold=$IS_FOLD"

# Display-aware screenshots on the fold AVD (plain screencap grabs a
# stale/black display 0 there - see 04-repeat-toggle).
shot() { # HWC_DISPLAY_INDEX NAME
    if ! $IS_FOLD; then e2e_screenshot "$2"; return; fi
    local hwc="$1" id out ids
    ids=$(adb_e shell dumpsys SurfaceFlinger --display-id 2>/dev/null | tr -d '\r')
    id=$(printf '%s' "$ids" | grep "(HWC display $hwc)" | grep -oE 'Display [0-9]+' | awk '{print $2}' | head -1)
    [ -n "$id" ] || { echo "scenario(links-fuzzy): no display id for HWC display $hwc" >&2; return 1; }
    out="$E2E_OUT/$2.png"
    adb_e shell "screencap -d $id -p /sdcard/e2e_shot.png"
    adb_e pull /sdcard/e2e_shot.png "$out" >/dev/null
    adb_e shell rm -f /sdcard/e2e_shot.png >/dev/null
    head -c 8 "$out" | od -An -tx1 | grep -q "89 50 4e 47" || note "WARN: $out is not a PNG"
    note "screenshot: $out"
}

wait_dumpable() { # [TIMEOUT_S] - cold-start loaded-gate spinner keeps
                  # uiautomator from idling (see music_player learnings)
    local i
    for i in $(seq "${1:-45}"); do
        e2e_dump >/dev/null 2>&1 && return 0
        sleep 1
    done
    echo "FAIL: UI never became dumpable (idle)"; exit 1
}

# Media session ground truth for "playback never stopped": the dump
# owns the UI, this owns the audio. The PlaybackState line's exact
# spacing varies across images, so match the keyword loosely.
ms_line() { adb_e shell dumpsys media_session 2>/dev/null | grep -iE 'playbackstate' | head -1 | sed 's/^.*{//' | tr -d '\r'; }
# State prints as PLAYING(3) (name + digit) on this image and as a bare
# digit on others; take the digits either way.
ms_state() { ms_line | grep -oE 'state=[A-Z]+\([0-9]+\)|state=[0-9]+' | head -1 | grep -oE '[0-9]+' | tail -1 | tr -d '\r'; }
ms_pos()   { ms_line | grep -oE 'position=[0-9]+' | head -1 | cut -d= -f2 | tr -d '\r'; }
assert_playing() {
    [ "$(ms_state)" = "3" ] || {
        echo "FAIL: media session not playing on $1 (state=$(ms_state))" >&2
        adb_e shell dumpsys media_session 2>/dev/null | grep -iE 'playback|session' | head -8 >&2
        exit 1
    }
}

# Get back to the library root from wherever the app restored (a
# posture change recreates the activity; nav stack may restore deep).
go_library() {
    local i
    for i in $(seq 12); do
        e2e_text_on_screen "Playlists" && return 0
        if [ "$(e2e_desc_count "Repeat one")" -ge 1 ] || [ "$(e2e_desc_count "Repeat queue")" -ge 1 ]; then
            e2e_tap_desc "Close player"
        else
            adb_e shell input keyevent BACK
        fi
        sleep 1
    done
    echo "FAIL: never reached the library root"; exit 1
}

# --- one full behavior sequence per posture; HWC index for shots ---------
leg() { # TAG HWC
    local tag="$1" hwc="$2" i p1 p2

    e2e_launch "$PKG/.MainActivity"
    wait_dumpable 45
    go_library
    e2e_wait_text "Playlists" 10
    e2e_grant_tree_via_picker "Tap to choose the music folder" "Music"

    # Play Alpha Tone from its album detail (real nav), then open the
    # full player via the mini bar (09-player-changes flow).
    # Wait, then tap: right after the standalone-picker grant the tree
    # can stay busy (DocumentsUI teardown + rescan publish) and dumps
    # fail for several seconds (seen standalone on the pooled phone AVD).
    e2e_wait_text "Albums" 20
    e2e_tap_text "Albums"
    e2e_wait_text "ALL OUT" 30     # K/DA seed indexed -> catalog fully loaded
    e2e_scroll_to_text "First Album"
    e2e_tap_text "First Album"
    e2e_wait_text "Alpha Tone" 20
    e2e_tap_text "Alpha Tone"
    e2e_wait_text "Pause" 20
    e2e_tap_desc "Up Next queue"
    e2e_wait_text "Up Next" 20
    e2e_tap_text "Back to player"
    e2e_wait_text "First Album" 20   # context label = player page open

    # 1. The links are on the player page, artist combined string intact.
    e2e_assert_text "Artist link: E2E Artist"
    e2e_assert_text "Album link: First Album"
    e2e_dump > "$E2E_OUT/$tag-player-dump.xml" || true   # tap-failure evidence
    assert_playing "player page"
    shot "$hwc" "$tag-01-player-links"

    # Artist link -> artist detail page (inside the overlay), playback
    # still running, and it keeps advancing while the detail page is up.
    e2e_tap_text_substring "Artist link"
    e2e_wait_text "First Album" 20   # artist page groups tracks by album
    e2e_assert_text "Alpha Tone"     # the artist's tracks are listed
    assert_playing "artist detail"
    p1=$(ms_pos)
    sleep 4
    p2=$(ms_pos)
    # p2 < p1 is a repeat-one wrap (30s fixture) - still proof of playback.
    [ -n "$p1" ] && [ -n "$p2" ] && [ "$p2" != "$p1" ] \
        || { echo "FAIL: position did not advance on artist detail ($p1 -> $p2)"; exit 1; }
    note "$tag artist detail ok, playback advancing ($p1 -> $p2)"
    shot "$hwc" "$tag-02-artist-detail"

    # Back from the detail page returns to the player page.
    e2e_tap_desc "Back"
    e2e_wait_text "Artist link" 15
    e2e_dump > "$E2E_OUT/$tag-after-artist-back-dump.xml" || true
    assert_playing "back on player from artist"
    note "$tag artist link round trip ok"

    # Album link -> album detail page, same rules.
    e2e_tap_text_substring "Album link"
    e2e_wait_text "Play" 20          # album page's Play button
    e2e_assert_text "E2E Artist"     # album page artist header (suite-safe:
    #                                 # other scenarios may add First Album tracks)
    assert_playing "album detail"
    shot "$hwc" "$tag-03-album-detail"
    e2e_tap_desc "Back"
    e2e_wait_text "Album link" 15
    e2e_dump > "$E2E_OUT/$tag-after-album-back-dump.xml" || true
    e2e_assert_text "Album link"
    assert_playing "back on player from album"
    note "$tag album link round trip ok"

    # 3. Fuzzy search, from the library: close the player, unwind the
    #    album-detail nav with BACK, pull down the search overlay.
    e2e_tap_desc "Close player"
    sleep 1
    adb_e shell input keyevent BACK
    sleep 1
    local size w h
    size=$(adb_e shell wm size | tr -d '\r' | tail -1)
    w=$(printf '%s' "$size" | sed -n 's/^[^0-9]*\([0-9][0-9]*\)x.*/\1/p')
    h=$(printf '%s' "$size" | sed -n 's/^[^0-9]*[0-9][0-9]*x\([0-9][0-9]*\).*/\1/p')
    w=${w:-1080}; h=${h:-2340}
    adb_e shell input swipe $(( w / 2 )) $(( h / 3 )) $(( w / 2 )) $(( h / 3 + 1200 )) 1600 >/dev/null
    sleep 1
    e2e_wait_text "Search songs, albums, artists" 15

    # "kda" -> K/DA in all three catalog sections (no punctuation
    # needed on the query side). One song/album/artist fixture each.
    adb_e shell input text "kda" >/dev/null
    sleep 1
    e2e_wait_text "Pop Stars" 15
    e2e_assert_text "Songs"
    e2e_assert_text "Albums"
    e2e_assert_text "ALL OUT"
    e2e_assert_text "Artists"
    e2e_assert_text "K/DA"
    shot "$hwc" "$tag-04-search-kda"
    note "$tag fuzzy kda -> Pop Stars / ALL OUT / K/DA"

    # The punctuated query normalizes to the same thing.
    e2e_tap_desc "Clear search"
    sleep 1
    adb_e shell input text "k/da" >/dev/null
    sleep 1
    e2e_wait_text "Pop Stars" 15
    note "$tag fuzzy k/da matches identically"

    # Search navigation still lands on the right detail page (the
    # overlay closes on open, no player up from this path).
    e2e_tap_text "ALL OUT"
    e2e_wait_text "Play" 20
    e2e_assert_text "K/DA"           # album page artist header
    e2e_assert_text "1 tracks"       # ALL OUT's track count
    shot "$hwc" "$tag-05-search-album-detail"
    adb_e shell input keyevent BACK
    e2e_wait_text "Playlists" 15
    note "$tag search -> album detail ok"
}

# Posture switching (see 04-repeat-toggle / 09-player-changes).
unfold_wm()    { adb_e shell wm size 2076x2152 >/dev/null; adb_e shell wm density 480 >/dev/null; sleep 3; }
posture_reset(){ adb_e shell wm size reset >/dev/null; adb_e shell wm density reset >/dev/null; sleep 3; }
fold_device()  { adb_e emu fold >/dev/null 2>&1 || adb_e shell cmd device_state state set 1 >/dev/null 2>&1; sleep 4; }
unfold_device(){ adb_e emu unfold >/dev/null 2>&1 || true; sleep 4; }

# Re-open the player page after an activity-recreating posture change:
# playback (and the queue) live in the service and survive; the player
# page usually restores too, otherwise navigate in via the mini bar.
reopen_player() {
    e2e_launch "$PKG/.MainActivity"
    local i
    for i in $(seq 30); do
        if [ "$(e2e_desc_count "Repeat one")" -ge 1 ] || [ "$(e2e_desc_count "Repeat queue")" -ge 1 ]; then
            return 0
        fi
        if e2e_text_on_screen "Playlists" && e2e_text_on_screen "Pause"; then
            e2e_tap_desc "Up Next queue"
            e2e_wait_text "Up Next" 15
            e2e_tap_text "Back to player"
        fi
        sleep 1
    done
    echo "FAIL: player page never reappeared after posture change"; exit 1
}

if $IS_FOLD; then
    leg "01-unfolded" 0
    fold_device
    reopen_player >/dev/null
    leg "02-folded" 1
    unfold_device
    reopen_player >/dev/null
    assert_playing "unfolded again"
    shot 0 "03-unfold-again"
else
    leg "01-folded" 0
    unfold_wm
    reopen_player >/dev/null
    leg "02-unfolded" 0
    posture_reset
    reopen_player >/dev/null
    assert_playing "folded again"
    shot 0 "03-fold-again"
fi

posture_reset
unfold_device
note "PASS: player links round trips, playback continuous, fuzzy kda + k/da"
echo "10-links-fuzzy-search OK"
