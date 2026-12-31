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
RE(){ view "https://youtu.be/aqz-KE-bpKQ"; sleep 3; }
DBG(){ js watch "(()=>{const C='ytm-engagement-panel, bottom-sheet-container, panel-container, [role=\"dialog\"]';const at=y=>{const e=document.elementFromPoint(206,y);let p=[];for(let x=e;x&&p.length<9;x=x.parentElement)p.push(x.tagName.toLowerCase()+(x.id?'#'+x.id:'')+(x.getAttribute('role')?'['+x.getAttribute('role')+']':''));return y+': '+p.join('<')};return '$1 scroll='+scrollY+' rect='+__ftPlayerRect()+' covers='+[...document.querySelectorAll(C)].map(e=>{const b=e.getBoundingClientRect();return e.tagName+'.'+String(e.className).slice(0,30)+[b.left,b.top,b.width,b.height].map(Math.round)}).join(' ; ')+' '+at(252)+' '+at(275)})()" >> $C; }
DBG first; STATE start
adb shell input swipe 540 790 540 1290 300; sleep 3; STATE "title pull 790 (want V)"; RE
adb shell input swipe 540 850 540 1350 300; sleep 3; STATE "title pull 850 (want V)"; RE
adb shell input swipe 300 820 300 1320 500; sleep 3; STATE "slower title pull 820 (want V)"; RE
js watch "(()=>{const c=document.querySelector('yt-video-metadata-carousel-view-model');const b=c.getBoundingClientRect();return 'comments card '+[b.left,b.top,b.width,b.height].map(Math.round)})()" >> $C
adb shell input tap 540 1210; sleep 6; STATE "comments open"; shot 01-comments; adb shell input swipe 540 790 540 1500 350; sleep 3; STATE "comments slid (want G)"
adb shell input swipe 540 850 540 1350 300; sleep 3; STATE "title pull after comments (want V)"
adb shell input tap 1000 1945; sleep 2
adb shell am force-stop $P; adb shell "run-as $P sh -c 'mkdir -p shared_prefs; echo \"<map><string name=\\\"theme\\\">light</string></map>\" > shared_prefs/freetube_theme.xml'"
adb shell am start -W -n $P/.MainActivity >/dev/null; sleep 16; fwd; shot 02-light-home
view "https://youtu.be/aqz-KE-bpKQ"; sleep 8; adb shell input tap 960 2250; sleep 3
for i in 1 2 3; do adb shell input swipe 540 1900 540 900 400; sleep 1; done; adb shell uiautomator dump /sdcard/u.xml >/dev/null; adb pull /sdcard/u.xml /tmp/u.xml >/dev/null; shot 03-sheet-end
XY=$(python3 -c "
import re;s=open('/tmp/u.xml').read();m=re.search(r'text=\"Dark\"[^>]*bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]\"',s);a,b,c,d=map(int,m.groups());print((a+c)//2,(b+d)//2)"); echo "dark chip $XY" >> $C
adb shell input tap $XY; sleep 14; shot 04-switched-dark; fwd; node ci/cdp.mjs 9222 list >> $C; adb shell input keyevent 4; sleep 3; shot 05-dark-home
adb logcat -d | grep -iE "freetube|chromium|AndroidRuntime" > out/logcat.txt
python3 -m pip install -q pillow; python3 - <<'PY'
import glob
from PIL import Image
for f in glob.glob('out/*.png'):
    im=Image.open(f).convert('RGB'); im.resize((im.width*2//5,im.height*2//5)).save(f[:-3]+'jpg',quality=80)
PY
rm -f out/*.png
true
