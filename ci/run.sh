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
adb shell am start -W -n $P/.MainActivity
sleep 2; shot 00-early; sleep 15; fwd
C=out/checks.txt
st(){ js watch "(()=>{const v=document.querySelector('video');return '$1: paused='+v.paused+' t='+v.currentTime.toFixed(1)+' muted='+v.muted+' rate='+v.playbackRate+' pip='+document.documentElement.className})()" >> $C; adb shell dumpsys activity services $P | grep -E "isForeground|ServiceRecord" | tr '\n' ' ' >> $C; echo >> $C; }
node ci/cdp.mjs 9222 m.youtube ci/rules.js > out/rules.txt
view "https://www.youtube.com/results?search_query=lofi"; sleep 13
js results "(()=>{const h=document.createElement('div');h.className='rich-grid-sticky-header';const d=document.createElement('ytm-feed-filter-chip-bar-renderer');d.id='fk';d.style.cssText='height:48px;background:#0a0;display:block;color:#fff';d.textContent='TEST CHIP BAR';h.append(d);document.querySelector('.page-container').prepend(h);const r='chips top='+d.getBoundingClientRect().top;d.className='filter-chip-bar-out';const o=getComputedStyle(d).top;d.className='filter-chip-bar-in';return r+' out='+o})()" >> $C
adb shell input swipe 540 1700 540 700 300; sleep 3; shot 01-chips
view "https://youtu.be/aqz-KE-bpKQ"; sleep 14; node ci/cdp.mjs 9222 list >> $C
node ci/cdp.mjs 9222 watch ci/fake.js >> $C; sleep 2
js watch "window.__log=[];const v0=document.querySelector('video');['pause','play'].forEach(e=>v0.addEventListener(e,()=>__log.push(e)));addEventListener('resize',()=>__log.push('resize '+innerWidth+'x'+innerHeight));document.querySelector('.ytp-cued-thumbnail-overlay')?.remove();document.querySelector('.ytp-large-play-button')?.remove();1"
js watch "const u=document.createElement('div');u.className='ytp-unmute';document.querySelector('#movie_player').append(u);document.querySelector('video').muted=true;new Promise(r=>setTimeout(()=>{const x='unmute: muted='+document.querySelector('video').muted+' mode='+__ftMode+' n='+document.querySelectorAll('.ytp-unmute').length+' prompt='+getComputedStyle(u).display;u.remove();r(x)},2500))" >> $C
shot 02-watch
LOG(){ js watch "'$1: size='+innerWidth+'x'+innerHeight+' paused='+document.querySelector('video').paused+' fs='+!!document.fullscreenElement+' events='+JSON.stringify(__log.splice(0))" >> $C; }
LOG base
adb shell input keyevent 4; sleep 4; shot 03-mini; LOG mini
adb shell input swipe 800 1950 250 700 400; sleep 2; shot 04-mini-topleft
adb shell input tap 250 480; adb shell input tap 250 480; sleep 2; shot 05-mini-large
adb shell input tap 540 520; adb shell input tap 540 520; sleep 2
adb shell input swipe 300 480 -10 700 400; sleep 2; shot 06-mini-stash
adb shell input tap 30 650; sleep 2; shot 07-unstash
adb shell input keyevent 3; sleep 12; shot 08-pip-from-mini; LOG pip-from-mini
adb shell am start -n $P/.MainActivity; sleep 8; shot 09-back-mini; LOG back
adb shell input tap 300 540; sleep 3; shot 10-expanded; LOG expanded
adb shell input tap 960 2250; sleep 3; shot 11-sheet; adb shell input keyevent 4; sleep 1
adb shell input keyevent 3; sleep 12; shot 12-pip-from-watch; LOG pip-from-watch
adb shell am start -n $P/.MainActivity; sleep 8; LOG back2
adb shell settings put system accelerometer_rotation 0; adb shell settings put system user_rotation 1; sleep 8; shot 13-landscape; LOG landscape
adb shell input keyevent 3; sleep 12; shot 14-pip-from-fs; LOG pip-from-fs
adb shell am start -n $P/.MainActivity; sleep 8; shot 15-back-fs; LOG back-fs
adb shell settings put system user_rotation 0; sleep 6; shot 16-upright; LOG upright
adb shell input keyevent 4; sleep 3; adb shell settings put system user_rotation 1; sleep 5; shot 17-browse-sideways; LOG browse-sideways
adb shell settings put system user_rotation 0; sleep 3
adb shell input swipe 800 1950 800 2390 200; sleep 3; shot 18-thrown-closed; node ci/cdp.mjs 9222 list >> $C
adb logcat -d | grep -iE "freetube|chromium|AndroidRuntime" > out/logcat.txt
python3 -m pip install -q pillow; python3 - <<'PY'
import glob
from PIL import Image
for f in glob.glob('out/*.png'):
    im=Image.open(f).convert('RGB'); im.resize((im.width*2//5,im.height*2//5)).save(f[:-3]+'jpg',quality=80)
PY
rm -f out/*.png
true
