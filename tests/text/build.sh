#!/bin/bash
# build.sh OUTPUT.apk: builds the test app, with the Android SDK in $ANDROID_HOME
set -euo pipefail
here=$(dirname "$(readlink -f "$0")") out=$(readlink -m "$1")
tools=$(ls -d "$ANDROID_HOME"/build-tools/* | sort -V | tail -1) android=$(ls "$ANDROID_HOME"/platforms/android-*/android.jar | sort -V | tail -1)
work=$(mktemp -d); trap 'rm -rf "$work"' EXIT; cd "$work"
javac -nowarn --release 11 -cp "$android" -d classes "$here/T.java"
"$tools/d8" --release --min-api 26 --lib "$android" --output . classes/org/example/texttest/*.class
"$tools/aapt2" link -I "$android" --manifest "$here/AndroidManifest.xml" -o test.apk
zip -q test.apk classes.dex
keytool -genkeypair -keystore key -storepass password -alias test -keyalg RSA -validity 9999 -dname CN=Test
"$tools/apksigner" sign --ks key --ks-pass pass:password --out "$out" test.apk
