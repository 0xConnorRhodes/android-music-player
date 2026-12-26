#!/usr/bin/env bash
# Search overlay section folding: every section heading folds/unfolds its
# section on tap. A folded section leaves only its heading (chevron
# flipped to the folded side), so the next section's heading is reachable
# without scrolling a long section out of the way. Fold state survives
# query edits and even clearing the query, for the overlay's lifetime.
#
# Fixture: 16 "Foldtone N" tracks in album "Tone Collection" plus Gamma
# Tone, so the Songs section alone overflows the screen and the Albums
# and Artists headings start BELOW the fold. The "Foldtone" title prefix
# keeps the on-screen song-row count unambiguous. Artist "Tonewright"
# (title and album do not match the query) gives the Artists section a
# row for the same query.
#
# All header taps target the chevron's content-desc ("Fold Songs" /
# "Unfold Songs"): the heading text itself ("Albums", "Artists") also
# exists as library tabs behind the overlay, and the chevron desc only
# ever exists on the overlay's own header rows. A guard asserts the dump
# does not include content behind the overlay, so the text absence
# asserts below mean "not on screen", not "behind the overlay".
. "$(dirname "${BASH_SOURCE[0]}")/../lib.sh"
. "$(dirname "${BASH_SOURCE[0]}")/server_lib.sh"

PKG="com.connor.music_player"

adb_e shell wm size reset >/dev/null 2>&1 || true
adb_e shell wm density reset >/dev/null 2>&1 || true
# The app requests POST_NOTIFICATIONS itself on every launch where it
# is not granted (MainActivity.onCreate), and a grant racing a busy
# freshly-booted package manager can silently fail - so retry until
# dumpsys confirms it, or fail loudly instead of letting the system
# dialog block every later assert.
notif_granted=""
for i in 1 2 3 4 5; do
  adb_e shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true
  if adb_e shell dumpsys package "$PKG" 2>/dev/null | grep -q "POST_NOTIFICATIONS: granted=true"; then
    notif_granted=1
    break
  fi
  sleep 2
done
if [ -z "$notif_granted" ]; then
  echo "FAIL: could not grant POST_NOTIFICATIONS"
  adb_e shell dumpsys package "$PKG" 2>/dev/null | grep -m3 "POST_NOTIFICATIONS" > "$E2E_OUT/notif-grant-fail.txt" || true
  exit 1
fi

i=0
for name in Alpha Bravo Charlie Delta Echo Foxtrot Golf Hotel India \
            Juliett Kilo Lima Mike November Oscar Papa; do
  i=$((i + 1))
  music_seed_track "E2E Artist/Tone Collection/$(printf '%02d' "$i") - Foldtone $name.mp3" \
    "Foldtone $name" "E2E Artist" "Tone Collection" "$i" $((440 + 10 * i))
done
music_seed_track "Other Artist/Second Album/01 - Gamma Tone.mp3" \
  "Gamma Tone" "Other Artist" "Second Album" 1 660
music_seed_track "Tonewright/Night Drive/01 - Overnight Drive.mp3" \
  "Overnight Drive" "Tonewright" "Night Drive" 1 770
music_fixture_write_manifest
music_server_start
music_device_reverse
music_app_configure_server "$PKG"
trap music_server_stop EXIT

e2e_launch "$PKG/.MainActivity"
e2e_wait_text "Playlists" 30
e2e_tap_text "Tracks"
e2e_wait_text "Foldtone Alpha" 30

song_rows_on_screen() {
  e2e_dump | grep -o 'text="Foldtone' | wc -l
}

# Pull down on the Tracks tab to open the search overlay, then query.
# The gesture needs the list settled at its top; a swipe during the
# first composition can be eaten as a scroll, so retry the pull.
pulled=""
for i in 1 2 3; do
  adb_e shell input swipe 540 700 540 1900 1600 >/dev/null
  sleep 1
  if e2e_text_on_screen "Search songs, albums, artists"; then pulled=1; break; fi
  sleep 2
done
if [ -z "$pulled" ]; then
  echo "FAIL: pull-down never opened the search overlay"; exit 1
fi
adb_e shell input text "tone" >/dev/null
e2e_wait_text "Foldtone Alpha" 20

# Dump-scope guard: no playlist matches "tone", so the Playlists section
# is absent and the string "Playlists" can only come from the library
# tabs behind the overlay. If it is in the dump, the dump spans windows
# and every text-absence assert below would be meaningless.
if e2e_text_on_screen "Playlists"; then
  echo "FAIL: dump includes content behind the search overlay (Playlists tab leaked in)"
  e2e_dump > "$E2E_OUT/dump-leak.xml"
  exit 1
fi
e2e_screenshot 01-long-songs-unfolded

# Baseline: Songs is long, its header is tappable (chevron down, "Fold
# Songs"), and the Albums heading sits below the fold with no chevron
# of its own on screen.
e2e_assert_text "Fold Songs"
if e2e_text_on_screen "Unfold Songs"; then
  echo "FAIL: Songs chevron starts on the unfolded side"; exit 1
fi
if e2e_text_on_screen "Fold Albums"; then
  echo "FAIL: Albums heading expected below the fold at baseline"; exit 1
fi
baseline_rows=$(song_rows_on_screen)
if [ "$baseline_rows" -lt 5 ]; then
  echo "FAIL: fixture too short, only $baseline_rows song rows composed"; exit 1
fi

# Fold Songs: its rows leave the screen, and the Albums heading becomes
# reachable without any scrolling.
e2e_tap_desc "Fold Songs"
e2e_wait_gone "Foldtone Alpha" 10
e2e_assert_text "Unfold Songs"
e2e_wait_text "Fold Albums" 10
if [ "$(song_rows_on_screen)" -ne 0 ]; then
  echo "FAIL: song rows still on screen after folding Songs"; exit 1
fi
e2e_screenshot 02-songs-folded

# Fold Albums the same way: only its heading remains, Artists is now
# reachable. Fold Artists too, then unfold it again.
e2e_tap_desc "Fold Albums"
e2e_wait_gone "16 tracks" 10
e2e_wait_text "Fold Artists" 10
e2e_screenshot 03-albums-folded

e2e_tap_desc "Fold Artists"
e2e_wait_gone "Tonewright" 10
e2e_screenshot 04-artists-folded

e2e_tap_desc "Unfold Artists"
e2e_wait_text "Tonewright" 10

# Fold state survives a query edit. Backspace once ("ton") and assert
# Songs and Albums are still folded, then retype the same letter.
adb_e shell input keyevent DEL >/dev/null
sleep 1
e2e_assert_text "Unfold Songs"
e2e_assert_text "Unfold Albums"
if e2e_text_on_screen "Foldtone Alpha"; then
  echo "FAIL: Songs unfolded itself across a query edit"; exit 1
fi
adb_e shell input text "e" >/dev/null
sleep 1
e2e_wait_text "Unfold Albums" 20
e2e_assert_text "Unfold Songs"
e2e_assert_text "Unfold Albums"

# Unfold Songs: the rows come back, unchanged, at the same scroll
# position; Albums stays folded (section state is independent).
e2e_tap_desc "Unfold Songs"
e2e_wait_text "Foldtone Alpha" 10
sleep 1
rows=$(song_rows_on_screen)
if [ "$rows" -ne "$baseline_rows" ]; then
  echo "FAIL: song rows after unfold ($rows) differ from baseline ($baseline_rows)"
  exit 1
fi
if e2e_text_on_screen "16 tracks"; then
  echo "FAIL: Albums section came back after only Songs was unfolded"; exit 1
fi
e2e_screenshot 05-songs-unfolded-albums-folded

# Re-fold Songs: the heading toggles again after unfolding, and it
# keeps the next block's assertions on-screen.
e2e_tap_desc "Fold Songs"
e2e_wait_gone "Foldtone Alpha" 10

# Fold state even survives clearing the query (sections unmount) and
# searching again.
e2e_tap_desc "Clear search"
e2e_wait_text "Start typing to search" 10
adb_e shell input text "tone" >/dev/null
e2e_wait_text "Unfold Albums" 20
e2e_assert_text "Unfold Songs"
if e2e_text_on_screen "Foldtone Alpha"; then
  echo "FAIL: Songs lost its fold state across a cleared query"; exit 1
fi
e2e_screenshot 06-fold-state-survives-clear

# Unfold Albums: its row returns.
e2e_tap_desc "Unfold Albums"
e2e_wait_text "16 tracks" 10
e2e_screenshot 07-albums-unfolded

echo "PASS: search sections fold and unfold from their headings"
