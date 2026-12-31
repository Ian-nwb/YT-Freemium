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
adb shell am start -W -n $P/.MainActivity >> $C; sleep 22; adb shell am force-stop com.google.android.apps.nexuslauncher; adb shell input tap 300 1360; fwd
view "https://www.youtube.com/results?search_query=lofi"; sleep 13
(for i in 0 1 2 3 4 5 6; do adb exec-out screencap -p > out/1$i-open.png; done) & sleep 0.6; adb shell input tap 540 700; wait %1 2>/dev/null; sleep 8
js watch "(()=>{const n=performance.getEntriesByType('navigation')[0];return 'page load: response '+Math.round(n.responseEnd)+' dcl '+Math.round(n.domContentLoadedEventEnd)+' load '+Math.round(n.loadEventEnd)})()" >> $C
node ci/cdp.mjs 9222 watch ci/spa.js >> $C; js watch "'survived without reload: '+(window.__mark===1)+' '+location.href" >> $C
view "https://youtu.be/aqz-KE-bpKQ"; sleep 14
js watch "(()=>{const h=document.querySelector('.related-items-container');const d=document.createElement('ytm-related-chip-cloud-renderer');const e=document.createElement('ytm-engagement-panel');document.body.append(e);h.prepend(d);const r='chip rest top='+getComputedStyle(d).top+' (video '+innerWidth*9/16+' + 48) panel top='+getComputedStyle(e).top+' '+getComputedStyle(e).position;e.remove();d.remove();return r})()" >> $C
node ci/cdp.mjs 9222 watch ci/fake.js >> $C; sleep 1
adb shell input swipe 540 600 540 200 250; sleep 5; shot 20-swipe-up; js watch "'after swipe up fs='+!!document.fullscreenElement+' '+innerWidth+'x'+innerHeight" >> $C
adb shell input swipe 1200 300 1200 900 250; sleep 5; shot 21-swipe-down; js watch "'after swipe down fs='+!!document.fullscreenElement+' '+innerWidth+'x'+innerHeight" >> $C
adb shell input swipe 540 850 540 1350 250; sleep 3; shot 22-title-pull
adb logcat -d | grep -iE "freetube|chromium|AndroidRuntime" > out/logcat.txt
python3 -m pip install -q pillow; python3 - <<'PY'
import glob
from PIL import Image
for f in glob.glob('out/*.png'):
    im=Image.open(f).convert('RGB'); im.resize((im.width*2//5,im.height*2//5)).save(f[:-3]+'jpg',quality=80)
PY
rm -f out/*.png
true
