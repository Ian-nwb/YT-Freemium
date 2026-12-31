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
ffmpeg -loglevel error -y -f lavfi -i testsrc=size=320x180:rate=5 -f lavfi -i sine=frequency=400 -t 120 -c:v libx264 -g 5 -pix_fmt yuv420p -b:v 20k -c:a aac -b:a 16k -movflags +faststart /tmp/t.mp4
python3 -c "import base64;s=open('ci/seek.js').read().replace('@@B64@@',base64.b64encode(open('/tmp/t.mp4','rb').read()).decode());open('ci/seek2.js','w').write(s)"
len(){ adb shell dumpsys media_session | grep -A40 "FreeTubeSession" | grep -iE "duration" | head -2 >> $C; }
dur(){ adb shell dumpsys media_session | grep -A30 "FreeTubeSession" | grep -E "state=PlaybackState|description=" | head -2 | cut -c1-110 | sed "s/^/$1: /" >> $C; }
C=out/checks.txt
adb shell settings put global hide_error_dialogs 1
adb shell am start -W -n $P/.MainActivity | grep Total >> $C; sleep 22; adb shell am force-stop com.google.android.apps.nexuslauncher; adb shell input tap 300 1360; fwd
view "https://youtu.be/aqz-KE-bpKQ"; sleep 14
B(){ js watch "'$1: panel='+[...document.querySelectorAll('ytm-engagement-panel')].filter(e=>e.offsetHeight>50).length+' fs='+!!document.fullscreenElement" >> $C; adb shell dumpsys activity $P | grep -oE "ImageButton\{[^}]*btnMiniClose\}|FrameLayout\{[^}]*miniCard\}" | tail -1 | cut -c1-70 >> $C; }
drag(){ # x y0 y1 steps hold
 adb shell input motionevent DOWN $1 $2; for i in $(seq 1 $4); do adb shell input motionevent MOVE $1 $(( $2 + ($3-$2)*i/$4 )); done; }
node ci/cdp.mjs 9222 watch ci/fake.js >> $C; js watch "document.querySelector('.ytp-cued-thumbnail-overlay')?.remove();1"; sleep 2
STATE(){ V=$(adb shell dumpsys activity $P | grep "miniCard" | head -1 | grep -oE "\{[a-f0-9]+ [A-Z.]+"); echo "$1: card=$V $(js watch "'panel='+[...document.querySelectorAll('ytm-engagement-panel')].filter(e=>e.offsetHeight>50).length+' fs='+!!document.fullscreenElement+' v='+new URLSearchParams(location.search).get('v')")" >> $C; }
STATE start
adb shell input swipe 540 850 540 1450 300; sleep 3; shot 01-title-pull; STATE "title pull (want card V)"
adb shell input tap 750 1990; sleep 3; shot 02-expanded; STATE "expanded (want card G)"
adb shell input swipe 540 400 540 1300 300; sleep 3; shot 03-video-pull; STATE "video pull (want V)"
adb shell input tap 750 1990; sleep 3
adb shell input tap 500 1085; sleep 6; shot 04-comments; STATE "comments open"
adb shell input swipe 540 790 540 1500 350; sleep 3; shot 05-slid; STATE "comments slid (want G)"
adb shell input tap 500 1085; sleep 1; adb shell input swipe 540 790 540 1500 250; sleep 3; shot 06-slid-fast; STATE "comments slid soon after opening (want G)"
adb shell input swipe 540 850 540 1450 300; sleep 3; STATE "title pull after comments (want V)"
adb shell input tap 750 1990; sleep 3; adb shell input swipe 540 400 540 520 250; sleep 2; STATE "tiny pull (want G)"; shot 07-tiny
adb shell input keyevent 4; sleep 3; shot 08-back; STATE "back button (want V)"
adb shell input swipe 800 1950 250 700 400; sleep 2; shot 09-corner; adb shell input tap 350 540; sleep 3; shot 10-expand-corner; STATE "expanded from corner (want G)"
adb logcat -d | grep -iE "freetube|chromium|AndroidRuntime" > out/logcat.txt
python3 -m pip install -q pillow; python3 - <<'PY'
import glob
from PIL import Image
for f in glob.glob('out/*.png'):
    im=Image.open(f).convert('RGB'); im.resize((im.width*2//5,im.height*2//5)).save(f[:-3]+'jpg',quality=80)
PY
rm -f out/*.png
true
