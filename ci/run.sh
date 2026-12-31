#!/bin/bash
set -x; ADB=$(command -v adb); adb(){ timeout 60 $ADB "$@"; }
mkdir -p out; P=com.freetube.app
adb root; sleep 3; adb install -r -g "$(ls app/build/outputs/apk/debug/*universal*.apk)"; adb logcat -c
adb shell svc wifi disable; adb shell svc data disable
adb shell am start -W -n $P/.MainActivity >/dev/null; sleep 2; D=/data/data/$P/cache/check
adb shell mkdir -p $D; adb push ci/s.js $D/s.js; adb push ci/i.json $D/i.json; O=$(adb shell stat -c %u /data/data/$P/cache | tr -d '\r'); adb shell "chown -R $O:$O $D; restorecon -R $D"; adb shell am force-stop $P
adb shell am start -W -n $P/.MainActivity >/dev/null; sleep 25
adb logcat -d | grep -E "CHECK|PuzzleSolver|FATAL" | cut -c1-400 > out/checks.txt; true
