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
js watch "document.querySelector('video').muted=true;document.querySelector('video').playbackRate=1.5;1"; sleep 3; st "user mute+rate kept"; js watch "document.querySelector('video').muted=false;1"
adb shell input swipe 540 250 540 900 250; sleep 3; st mini; shot 02-mini
adb shell input tap 675 2269; sleep 8; shot 03-subs-mini
adb shell input tap 880 2130; sleep 2; st "mini pause tap"; shot 04-mini-paused; adb shell input tap 880 2130; sleep 2; st "mini play tap"
adb shell input keyevent 3; sleep 4; shot 05-pip; st home-pip
adb shell am start -n $P/.MainActivity; sleep 4; shot 06-from-pip; st from-pip
adb shell input keyevent 26; sleep 20; st screen-off-20s
adb shell cmd media_session dispatch pause; sleep 3; st "lockscreen pause"; adb shell cmd media_session dispatch play; sleep 3; st "lockscreen play"
adb shell input keyevent 82; adb shell input keyevent 82; sleep 2; adb shell wm dismiss-keyguard; sleep 2; shot 07-unlocked
js watch "window.__ftApplyConfig('audio_only','auto',false,1,false,false,false,true,true,false,'flat',1,false);document.querySelector('#__ft_audio_overlay')?'audio overlay ok':'NO OVERLAY'" >> $C
js watch "window.__ftApplyConfig('normal','auto',false,1,false,false,false,true,true,false,'flat',1,true);const vv=document.querySelector('video');vv.dispatchEvent(new Event('ended'));vv.pause();setTimeout(()=>vv.play(),600);new Promise(r=>setTimeout(()=>r('end-of-track hold: paused='+vv.paused),2500))" >> $C
adb shell cmd notification expand-notifications >/dev/null; adb shell cmd statusbar expand-notifications; sleep 2; shot 08-notif; adb shell cmd statusbar collapse; sleep 1
js watch "window.__ftPlay();1"; sleep 2
js watch "const a=[...document.querySelectorAll('a[href^=\"/@\"]')][0]; a? (a.click(),'channel link '+a.getAttribute('href')):'no link'" >> $C; sleep 9; shot 09-channel-mini; st channel-mini
adb shell input keyevent 26; sleep 2; adb shell am force-stop com.android.chrome; adb shell cmd media_session dispatch stop; sleep 3; adb shell pidof $P >> $C
adb shell input keyevent 82; adb shell wm dismiss-keyguard; sleep 2; adb shell am start -n $P/.MainActivity; sleep 3; shot 10-after-stop
adb shell settings put global transition_animation_scale 1
adb shell input tap 1020 2130; sleep 2
adb shell cmd uimode night no; sleep 3; adb shell cmd uimode night yes; adb shell input tap 135 2269; sleep 8; shot 11-home
adb shell input tap 960 2080; sleep 2; shot 12-sheet
adb shell input keyevent 4; adb shell svc wifi disable; adb shell svc data disable; sleep 3; adb shell input swipe 540 600 540 1500 300; sleep 6; shot 13-offline
adb logcat -d | grep -iE "freetube|chromium|AndroidRuntime" > out/logcat.txt
python3 -m pip install -q pillow; python3 - <<'PY'
import glob
from PIL import Image
for f in glob.glob('out/*.png'):
    im=Image.open(f).convert('RGB'); im.resize((im.width*2//5,im.height*2//5)).save(f[:-3]+'jpg',quality=80)
PY
rm -f out/*.png
true
