#!/bin/bash
set -x; ADB=$(command -v adb); adb(){ timeout 60 $ADB "$@"; }
mkdir -p out; P=com.freetube.app; C=out/checks.txt
adb root; sleep 3; adb install -r -g "$(ls app/build/outputs/apk/debug/*universal*.apk)"
adb shell settings put global hide_error_dialogs 1; adb logcat -c
shot(){ adb exec-out screencap -p > out/$1.png; }
js(){ timeout 25 node ci/cdp.mjs 9222 "/watch" -e "$1" >> $C; }
S='(()=>{const v=document.querySelector("video"),p=document.getElementById("movie_player");const a=[...document.querySelectorAll(".ytp-autonav-toggle-button,[class*=autonav],[class*=autoplay],[aria-label*=utoplay]")].map(e=>e.tagName+"."+String(e.className).slice(0,50)+"|"+(e.getAttribute("aria-label")||"")+"|"+(e.getAttribute("aria-checked")||e.getAttribute("aria-pressed")||"")+"|"+(e.offsetHeight>0)).slice(0,10);return new URLSearchParams(location.search).get("v")+" t="+(v?v.currentTime.toFixed(1)+"/"+v.duration:"-")+" paused="+(v&&v.paused)+" ended="+(v&&v.ended)+" state="+(p&&p.getPlayerState&&p.getPlayerState())+" userPaused="+__ftUserPaused+" ad="+!!document.querySelector(".ad-showing")+" err="+((document.querySelector(".ytp-error,.player-error-overlay")||{}).innerText||"").slice(0,80)+" related="+document.querySelectorAll("a[href*=\"/watch?v=\"]").length+" auto="+JSON.stringify(a)})()'
say(){ echo "== $*" >> $C; }
END='(()=>{const v=document.querySelector("video");v.currentTime=v.duration-6;return "to the end"})()'
adb shell am start -W -n $P/.MainActivity >/dev/null; sleep 25; adb shell am force-stop com.google.android.apps.nexuslauncher
open(){ adb shell am start -a android.intent.action.VIEW -d "https://youtu.be/dQw4w9WgXcQ" $P >/dev/null; sleep 14; adb forward tcp:9222 localabstract:webview_devtools_remote_$(adb shell pidof $P | tr -d '\r'); }
say "1 player open"; open; shot 01; js "$S"; js "$END"; for i in 1 2 3 4 5 6 7; do sleep 4; js "$S"; [ $i = 3 ] && shot 02; done; shot 03
say "2 mini player"; open; js "$S"; adb shell input swipe 540 250 540 1300 400; sleep 3; shot 04; js "$END"; for i in 1 2 3 4 5 6 7; do sleep 4; js "$S"; done; shot 05
say "3 screen off"; open; js "$S"; js "$END"; adb shell input keyevent SLEEP; for i in 1 2 3 4 5 6 7; do sleep 4; js "$S"; done; adb shell input keyevent WAKEUP; adb shell wm dismiss-keyguard; sleep 2; shot 06
adb logcat -d | grep -c FATAL >> $C
python3 -m pip install -q pillow; python3 -c "
import glob
from PIL import Image
for f in glob.glob('out/*.png'):
    im=Image.open(f).convert('RGB'); im.resize((im.width*2//5,im.height*2//5)).save(f[:-3]+'jpg',quality=80)"
rm -f out/*.png; true
