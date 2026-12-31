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
sleep 6; node ci/cdp.mjs 9222 list >> $C
TT(){ js "$1" "'$2: v='+new URLSearchParams(location.search).get('v')+' nav='+performance.timeOrigin.toFixed(0)+' closed='+window.__ftClosed+' h2='+((document.querySelector('ytm-slim-video-metadata-section-renderer h2')||{}).innerText||'').slice(0,40)" >> $C; }
TT feed/you "warm page"
view "https://www.youtube.com/results?search_query=lofi"; sleep 13
adb shell input tap 540 700; for i in 1 2 3 4 5; do adb exec-out screencap -p > out/0$i-open.png; done; TT watch "first video"
sleep 4; TT watch "first video settled"
adb shell input keyevent 4; sleep 2; adb shell input tap 540 1300; sleep 4; TT watch "second video"; shot 06-second
adb shell input keyevent 4; sleep 2; adb shell input tap 1000 1945; sleep 2; shot 07-closed; TT watch "after close"
adb shell input tap 540 1300; sleep 3; TT watch "reopened same"; shot 08-reopened
adb shell input keyevent 4; sleep 2; adb shell input tap 405 2269; sleep 8; shot 09-shorts; adb shell input tap 135 2269; sleep 9; node ci/cdp.mjs 9222 list >> $C
view "https://youtu.be/aqz-KE-bpKQ"; sleep 12; TT watch "after shorts"
node ci/cdp.mjs 9222 watch ci/fake.js >/dev/null; sleep 1
adb shell input swipe 540 600 540 200 250; sleep 5; js watch "'swipe up fs='+!!document.fullscreenElement" >> $C
adb shell input swipe 1200 300 1200 900 250; sleep 5; js watch "'swipe down fs='+!!document.fullscreenElement+' scroll='+scrollY+' body='+document.body.className+' rect='+__ftPlayerRect()+' cls='+document.querySelector('#movie_player').className.slice(0,200)" >> $C
adb shell input swipe 540 850 540 1450 300; sleep 3; shot 10-title-pull
view "https://www.youtube.com/@MrBeast/posts"; sleep 12; node ci/cdp.mjs 9222 MrBeast ci/posts.js >> $C; node ci/cdp.mjs 9222 MrBeast -e "(()=>{const vis=()=>[...document.querySelectorAll('ytm-backstage-post-renderer')].filter(e=>e.offsetHeight>0).length;const o=location.pathname;__ftBrowseConfig(false,true,true);const own=vis();history.replaceState({},'','/feed/x');__ftBrowseConfig(false,true,true);const feed=vis();history.replaceState({},'',o);return 'hide posts: own tab visible='+own+' elsewhere visible='+feed})()" >> $C; shot 11-posts
adb logcat -d | grep -iE "freetube|chromium|AndroidRuntime" > out/logcat.txt
python3 -m pip install -q pillow; python3 - <<'PY'
import glob
from PIL import Image
for f in glob.glob('out/*.png'):
    im=Image.open(f).convert('RGB'); im.resize((im.width*2//5,im.height*2//5)).save(f[:-3]+'jpg',quality=80)
PY
rm -f out/*.png
true
