#!/bin/bash
set -x
mkdir -p out
APK=$(ls app/build/outputs/apk/debug/*universal*.apk)
adb install -r -g "$APK"
fwd(){ PID=$(adb shell pidof com.freetube.app | tr -d '\r'); adb forward tcp:9222 localabstract:webview_devtools_remote_$PID; }
shot(){ adb exec-out screencap -p > out/$1.png; }
adb logcat -c
adb shell am start -n com.freetube.app/.MainActivity
sleep 25; fwd; shot 01-home; node ci/cdp.mjs 9222 list > out/list.txt
node ci/cdp.mjs 9222 youtube ci/dump.js > out/home.txt
adb shell am start -a android.intent.action.VIEW -d "https://www.youtube.com/watch?v=aqz-KE-bpKQ" com.freetube.app
sleep 25; shot 02-watch; node ci/cdp.mjs 9222 watch ci/dump.js > out/watch.txt
adb shell input swipe 500 500 500 1300 200; sleep 12; shot 03-mini
adb shell am start -a android.intent.action.VIEW -d "https://m.youtube.com/shorts" com.freetube.app
sleep 18; shot 04-shorts; node ci/cdp.mjs 9222 shorts ci/dump.js > out/shorts.txt
adb shell am start -a android.intent.action.VIEW -d "https://m.youtube.com/results?search_query=lofi" com.freetube.app
sleep 15; shot 05-search; node ci/cdp.mjs 9222 results ci/dump.js > out/search.txt
adb shell am start -a android.intent.action.VIEW -d "https://m.youtube.com/feed/library" com.freetube.app
sleep 12; shot 06-you; node ci/cdp.mjs 9222 youtube ci/dump.js > out/you.txt
adb logcat -d > out/logcat.txt
true
