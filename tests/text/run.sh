#!/bin/bash
# run.sh TEST.apk PICTURE.png: shows many kinds of text with the installed engine and prints lines and times.
# Needs a display (xvfb-run) and a session bus.
set -uo pipefail
apk=$(readlink -f "$1") log=$(mktemp) id=io.github.Jimbambuli.ApkStarter
flatpak run --user --branch=teacake --filesystem="$(dirname "$apk")":ro --env=GSK_RENDERER=cairo --env=ANDROID_APP_DATA_DIR=/tmp/text-test \
  --command=sh "$id" -c 'mkdir -p /tmp/text-test; exec android-translation-layer "$1" -w 1000 -h 760' - "$apk" > "$log" 2>&1 &
for _ in $(seq 90); do grep -aq "TEXTTEST.*: done" "$log" && break; sleep 1; done
import -window root "$2"
for p in $(pgrep -f "^android-translation-layer /"); do
  awk '/^Pss:/{printf "memory: %.0f MB\n", $2/1024}' "/proc/$p/smaps_rollup"
  awk '{printf "processor time: %.2f s\n", ($14+$15)/100}' "/proc/$p/stat"
done
flatpak kill "$id"
grep -a TEXTTEST "$log" | sed 's/.*TEXTTEST([ 0-9]*): //'
grep -aq "TEXTTEST.*: done" "$log" || { tail -40 "$log"; exit 1; }
