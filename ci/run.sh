#!/bin/bash
set -x
mkdir -p out
adb install -r -g "$(ls app/build/outputs/apk/debug/*universal*.apk)"
P=com.freetube.app
fwd(){ PID=$(adb shell pidof $P | tr -d '\r'); adb forward tcp:9222 localabstract:webview_devtools_remote_$PID; }
shot(){ adb exec-out screencap -p > out/$1.png; }
js(){ node ci/cdp.mjs 9222 "$1" -e "$2"; }
view(){ adb shell am start -a android.intent.action.VIEW -d "'$1'" $P; }
adb logcat -c
adb shell am start -W -n $P/.MainActivity
sleep 2; shot 00-early; sleep 15; fwd
C=out/checks.txt
st(){ js watch "(()=>{const v=document.querySelector('video');return '$1: paused='+v.paused+' t='+v.currentTime.toFixed(1)+' muted='+v.muted+' rate='+v.playbackRate+' pip='+document.documentElement.className})()" >> $C; adb shell dumpsys activity services $P | grep -E "isForeground|ServiceRecord" | tr '\n' ' ' >> $C; echo >> $C; }
view "https://youtu.be/aqz-KE-bpKQ"; sleep 14
node ci/cdp.mjs 9222 watch ci/fake.js >> $C; sleep 4; st expanded; shot 01-watch
geo(){ adb shell dumpsys activity $P | grep -E "BackgroundWebView|browseArea|bottomNav|rootContainer|topBar|mResumed|mIsInPictureInPictureMode" | head -12 >> $C; echo "== $1" >> $C; }
adb shell input keyevent 3; sleep 3; shot 02-pip-exp-3s; sleep 8; shot 03-pip-exp-11s; js watch "(()=>{const b=document.querySelector('video').getBoundingClientRect();return 'pip video '+[b.left,b.top,b.width,b.height].join(',')+' of '+innerWidth+'x'+innerHeight})()" >> $C; st pip-exp
adb shell am start -n $P/.MainActivity; sleep 3; shot 04-back-3s; sleep 8; shot 05-back-11s; true;
adb shell input swipe 540 250 540 900 250; sleep 3
adb shell input keyevent 3; sleep 3; shot 06-pip-mini-3s; sleep 8; shot 07-pip-mini-11s; true;
adb shell am start -n $P/.MainActivity; sleep 3; shot 08-back-3s; sleep 8; shot 09-back-11s; true;
adb logcat -d | grep -iE "freetube|chromium|AndroidRuntime" > out/logcat.txt
python3 -m pip install -q pillow; python3 - <<'PY'
import glob
from PIL import Image
for f in glob.glob('out/*.png'):
    im=Image.open(f).convert('RGB'); im.resize((im.width*2//5,im.height*2//5)).save(f[:-3]+'jpg',quality=80)
PY
rm -f out/*.png
true
