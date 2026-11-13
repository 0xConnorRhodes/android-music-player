#!/usr/bin/env bash
# v2 app icon: Connor picked mockup D - a solid black eighth note with
# two sound arcs on white, as the adaptive icon (vector foreground
# over a white background drawable, monochrome variant pointing at
# the same foreground). This scenario only proves it renders in the
# launcher: app drawer screenshots in both postures for the visual
# pass. No app interaction.
. "$(dirname "${BASH_SOURCE[0]}")/../lib.sh"

PKG="com.connor.music_player"

adb_e shell wm size reset >/dev/null 2>&1 || true
adb_e shell wm density reset >/dev/null 2>&1 || true

# 04-push-command ends with the device asleep (it drives the cold
# path from KEYCODE_SLEEP); wake it and drop the keyguard, or the
# drawer swipe lands on the lock screen.
adb_e shell input keyevent KEYCODE_WAKEUP >/dev/null 2>&1 || true
adb_e shell wm dismiss-keyguard >/dev/null 2>&1 || true
sleep 1
adb_e shell input keyevent HOME >/dev/null
sleep 1
# App drawer (Launcher3: swipe up on the home screen). One retry:
# the first swipe can land while the launcher is still settling.
adb_e shell input swipe 540 1800 540 700 300 >/dev/null
e2e_text_on_screen "Music Player" || adb_e shell input swipe 540 1800 540 700 300 >/dev/null
e2e_wait_text "Music Player" 20
e2e_screenshot 01-launcher-icon-folded

adb_e shell wm size 2076x2152 >/dev/null
adb_e shell wm density 480 >/dev/null
sleep 2
e2e_wait_text "Music Player" 20
e2e_screenshot 02-launcher-icon-unfolded

adb_e shell wm size reset >/dev/null 2>&1 || true
adb_e shell wm density reset >/dev/null 2>&1 || true
sleep 1
echo "05-icon OK"
