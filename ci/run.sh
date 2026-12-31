#!/bin/bash
set -x
mkdir -p out
adb install -r -g "$(ls app/build/outputs/apk/debug/*universal*.apk)"
P=com.freetube.app
fwd(){ PID=$(adb shell pidof $P | tr -d '\r'); adb forward tcp:9222 localabstract:webview_devtools_remote_$PID; }
shot(){ adb exec-out screencap -p > out/$1.png; }
js(){ node ci/cdp.mjs 9222 "$1" -e "$2"; }
view(){ adb shell am start -a android.intent.action.VIEW -d "'$1'" $P; }
adb shell settings put global hide_error_dialogs 1; adb shell settings put secure immersive_mode_confirmations confirmed
adb logcat -c
C=out/checks.txt
adb shell appops set $P MANAGE_EXTERNAL_STORAGE allow
adb shell mkdir -p /sdcard/Download/FreeTube
for i in 1 2 3; do ffmpeg -loglevel error -y -f lavfi -i testsrc=size=640x360:rate=15 -f lavfi -i sine=frequency=$((300*i)) -t 60 -c:v libx264 -pix_fmt yuv420p -c:a aac "/tmp/Video $i.mp4"; ffmpeg -loglevel error -y -f lavfi -i sine=frequency=$((200*i)) -t 40 "/tmp/Song $i.mp3"; adb push "/tmp/Video $i.mp4" /sdcard/Download/FreeTube/; adb push "/tmp/Song $i.mp3" /sdcard/Download/FreeTube/; done
adb shell content call --method scan_volume --uri content://media --arg external_primary >/dev/null; sleep 4
ms(){ adb shell dumpsys media_session | grep -A25 "offline" | grep -E "state=PlaybackState|description=" | head -2 | cut -c1-150 | sed "s/^/$1: /" >> $C; }
adb shell am start -W -n $P/.MainActivity; sleep 18; adb shell am force-stop com.google.android.apps.nexuslauncher; adb shell input tap 300 1360; fwd
view "https://www.youtube.com/results?search_query=lofi"; sleep 13
adb shell input swipe 540 1200 540 1200 900; sleep 3; shot 01-longpress; adb shell input keyevent 4; sleep 1
adb shell input tap 900 190; sleep 5; shot 02-downloads
adb shell input tap 600 380; sleep 6; shot 03-tap-first; ms first
adb shell input keyevent 3; sleep 4; ms background; adb shell cmd media_session dispatch next; sleep 3; ms next
adb shell cmd statusbar expand-notifications; sleep 3; shot 04-notif; adb shell cmd statusbar collapse
adb shell am start -n $P/.DownloadsActivity 2>&1 | head -2; adb shell am start -n $P/.MainActivity; sleep 4; shot 05-return
adb shell uiautomator dump /sdcard/u.xml >/dev/null; adb pull /sdcard/u.xml out/ui.xml >/dev/null
adb shell cmd media_session dispatch pause; sleep 2; ms paused
adb shell input keyevent 4; sleep 2
view "https://youtu.be/aqz-KE-bpKQ"; sleep 3
js watch "window.__seg=[];const o=window.__ftSetSegments;window.__ftSetSegments=(a,b)=>{__seg.push([a,b]);o(a,b)};1"; sleep 11
js watch "'segments from the app: '+JSON.stringify(__seg)" >> $C
node ci/cdp.mjs 9222 watch ci/seek.js >> $C; shot 06-skip
adb shell svc wifi disable; sleep 6; js watch "'mobile default: '+__ftMode+' '+__ftQuality" >> $C; adb shell svc wifi enable; sleep 6
D=$(adb shell date +%Y-%m-%d | tr -d '\r')
adb shell am force-stop $P
adb shell "run-as $P sh -c 'mkdir -p shared_prefs; echo \"<map><int name=\\\"minutes\\\" value=\\\"15\\\"/><int name=\\\"used\\\" value=\\\"900\\\"/><string name=\\\"day\\\">$D</string></map>\" > shared_prefs/freetube_shorts.xml; echo \"<map><string name=\\\"mobile_data_profile\\\">audio_only</string></map>\" > shared_prefs/freetube_prefs.xml'"
adb shell am start -W -n $P/.MainActivity; sleep 14; fwd; adb shell input tap 405 2269; sleep 4; shot 07-shorts-limit
adb shell input tap 330 1350; sleep 1; adb shell input keyevent 4; sleep 1
view "https://youtu.be/aqz-KE-bpKQ"; sleep 12; js watch "'wifi: '+__ftMode" >> $C; adb shell svc wifi disable; sleep 6; js watch "'mobile audio profile: '+__ftMode+' overlay='+!!document.querySelector('#__ft_audio_overlay')" >> $C; shot 08-mobile; adb shell svc wifi enable
adb shell input tap 960 2250; sleep 3; adb shell input swipe 540 1800 540 600 300; sleep 2; shot 09-sheet
adb logcat -d | grep -iE "freetube|chromium|AndroidRuntime" > out/logcat.txt
python3 -m pip install -q pillow; python3 - <<'PY'
import glob
from PIL import Image
for f in glob.glob('out/*.png'):
    im=Image.open(f).convert('RGB'); im.resize((im.width*2//5,im.height*2//5)).save(f[:-3]+'jpg',quality=80)
PY
rm -f out/*.png
true
