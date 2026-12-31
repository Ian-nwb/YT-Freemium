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
LOG(){ js watch "'$1: size='+innerWidth+'x'+innerHeight+' paused='+document.querySelector('video').paused+' fs='+!!document.fullscreenElement+' events='+JSON.stringify(__log.splice(0))" >> $C; }
adb shell am force-stop com.google.android.apps.nexuslauncher; sleep 1; adb shell input tap 300 1360; sleep 2
D(){ js watch "(()=>{const v=document.querySelector('video'),b=v.getBoundingClientRect(),q=getComputedStyle(v);const e=document.elementsFromPoint(innerWidth/2,80).slice(0,4).map(x=>x.tagName+'#'+x.id+'.'+String(x.className).slice(0,40));return '$1 vid '+[b.left,b.top,b.width,b.height].map(Math.round)+' op='+q.opacity+' vis='+q.visibility+' z='+q.zIndex+' parent='+(v.parentElement.id||v.parentElement.className||v.parentElement.tagName)+' src='+(v.srcObject?'stream':v.src.slice(0,30))+' n='+document.querySelectorAll('video').length+' top='+e.join(' | ')})()" >> $C; }
shot 02-watch; D before
adb shell input keyevent 4; sleep 4; shot 03-mini; LOG mini
adb shell input swipe 800 1950 250 700 400; sleep 2; shot 04-topleft
adb shell input tap 300 480; sleep 0.05; adb shell input tap 300 480; sleep 3; shot 05-doubletap; LOG doubletap
adb shell dumpsys window | grep -m1 mCurrentFocus >> $C
adb shell input keyevent 4; sleep 2; adb shell am start -n $P/.MainActivity; sleep 2; shot 06-state
adb shell input swipe 400 480 5 700 400; sleep 2; shot 07-stash
adb shell input tap 40 700; sleep 2; shot 08-unstash
adb shell input tap 300 1000; sleep 3; shot 09
adb shell am start -a android.intent.action.VIEW -d "'https://youtu.be/aqz-KE-bpKQ'" $P; sleep 5; shot 10-expanded; D expanded
adb shell settings put system accelerometer_rotation 0; adb shell settings put system user_rotation 1; sleep 8; shot 11-landscape; D landscape
adb shell settings put system user_rotation 0; sleep 8; shot 12-upright; D upright; LOG upright
adb logcat -d | grep -iE "freetube|chromium|AndroidRuntime" > out/logcat.txt
python3 -m pip install -q pillow; python3 - <<'PY'
import glob
from PIL import Image
for f in glob.glob('out/*.png'):
    im=Image.open(f).convert('RGB'); im.resize((im.width*2//5,im.height*2//5)).save(f[:-3]+'jpg',quality=80)
PY
rm -f out/*.png
true
