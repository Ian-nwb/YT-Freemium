#!/bin/bash
set -x; ADB=$(command -v adb); adb(){ timeout 60 $ADB "$@"; }
mkdir -p out; P=com.freetube.app; C=out/checks.txt
adb root; sleep 3; adb shell settings put secure immersive_mode_confirmations confirmed; adb install -r -g "$(ls app/build/outputs/apk/debug/*universal*.apk)"
adb shell settings put global hide_error_dialogs 1; adb logcat -c
shot(){ adb exec-out screencap -p > out/$1.png; }
js(){ timeout 25 node ci/cdp.mjs 9222 "/watch" -e "$1" >> $C; }
S='(()=>{const v=document.querySelector("video"),p=document.getElementById("movie_player");const a=[...document.querySelectorAll(".ytp-autonav-toggle-button,[class*=autonav],[class*=autoplay],[aria-label*=utoplay]")].map(e=>e.tagName+"."+String(e.className).slice(0,50)+"|"+(e.getAttribute("aria-label")||"")+"|"+(e.getAttribute("aria-checked")||e.getAttribute("aria-pressed")||"")+"|"+(e.offsetHeight>0)).slice(0,10);return new URLSearchParams(location.search).get("v")+" t="+(v?v.currentTime.toFixed(1)+"/"+v.duration:"-")+" paused="+(v&&v.paused)+" ended="+(v&&v.ended)+" state="+(p&&p.getPlayerState&&p.getPlayerState())+" userPaused="+__ftUserPaused+" ad="+!!document.querySelector(".ad-showing")+" err="+((document.querySelector(".ytp-error,.player-error-overlay")||{}).innerText||"").slice(0,80)+" related="+document.querySelectorAll("a[href*=\"/watch?v=\"]").length+" auto="+JSON.stringify(a)})()'
say(){ echo "== $*" >> $C; }
END='(()=>{const v=document.querySelector("video");v.currentTime=v.duration-6;return "to the end"})()'
adb shell am start -W -n $P/.MainActivity >/dev/null; sleep 25; adb shell am force-stop com.google.android.apps.nexuslauncher
open(){ adb shell am start -a android.intent.action.VIEW -d "https://youtu.be/dQw4w9WgXcQ" $P >/dev/null; sleep 14; adb forward tcp:9222 localabstract:webview_devtools_remote_$(adb shell pidof $P | tr -d '\r'); }

K='(()=>{const b=[...document.querySelectorAll("#player-control-container button,.ytp-chrome-bottom button")].filter(e=>e.offsetWidth);const seen={};const out=[];for(const e of b){let chain=[];for(let n=e;n&&n.nodeType===1&&n.id!=="player-container-id";n=n.parentElement){const c=getComputedStyle(n);chain.push(n.tagName+"#"+n.id+"."+String(n.className).slice(0,70)+" o="+c.opacity+(c.visibility!="visible"?" vis="+c.visibility:"")+(c.pointerEvents!="auto"?" pe="+c.pointerEvents:""))}const k=chain.slice(-4).join(" < ");if(!seen[k]){seen[k]=1;const r=e.getBoundingClientRect();out.push((e.getAttribute("aria-label")||"?")+" top="+Math.round(r.top)+"\n   "+chain.join("\n   "))}}return out.slice(0,6).join("\n")})()'
I='(()=>{return "info="+JSON.stringify(window.__ftOverlayInfo&&__ftOverlayInfo())+" fs="+!!document.fullscreenElement+" buttons="+[...document.querySelectorAll("#player-control-container button,.ytp-chrome-bottom button")].filter(e=>e.offsetWidth).length+" paused="+document.querySelector("video").paused})()'
ui(){ adb shell uiautomator dump /sdcard/u.xml >/dev/null; adb pull /sdcard/u.xml /tmp/u.xml >/dev/null; }
st(){ ui; echo "$1: mini=$(grep -c 'id/miniCard' /tmp/u.xml) title=$(grep -c 'id/tvFullscreenTitle' /tmp/u.xml)" >> $C; }
rot(){ adb shell settings put system accelerometer_rotation 0; adb shell settings put system user_rotation $1; sleep 6; }
say "fullscreen"; open; rot 1; sleep 5; say "hidden dom"; js "$K"; js "$I"; st "idle"; shot 01; adb shell input tap 1200 450; sleep 1; say "shown dom"; js "$K"; js "$I"; st "tapped"; shot 02; sleep 7; say "hidden again dom"; js "$K"; js "$I"; st "idle again"; shot 04
say "short drag"; adb shell input swipe 1200 400 1200 520 600; sleep 3; js "$I"; shot 05
say "slow long drag, screenshot in the middle"; (adb shell input swipe 1200 300 1200 850 2500 &); sleep 1.7; shot 06; sleep 5; st "after drag"; shot 07; js "$I"
say "fresh start, fast flick"; rot 0; adb shell am force-stop $P; open; rot 1; sleep 4; adb shell input swipe 1200 300 1200 800 150; sleep 4; st "after flick"; shot 09
say "swipe gestures on"; rot 0; adb shell am force-stop $P
adb shell "sed -i 's#</map>#<boolean name=\"swipe_gestures_opt_in\" value=\"true\" /></map>#' /data/data/$P/shared_prefs/freetube_prefs.xml; grep -c swipe_gestures /data/data/$P/shared_prefs/freetube_prefs.xml" >> $C
open; rot 1; sleep 4; adb shell input swipe 400 300 400 800 500; sleep 3; js "$I"; st "left side swipe"; shot 10; adb shell input swipe 2000 300 2000 800 500; sleep 3; js "$I"; st "right side swipe"; adb shell input swipe 1200 300 1200 850 600; sleep 4; st "middle swipe"; shot 11
adb logcat -d | grep -c FATAL >> $C
python3 -m pip install -q pillow; python3 -c "
import glob
from PIL import Image
for f in glob.glob('out/*.png'):
    im=Image.open(f).convert('RGB'); im.resize((im.width*2//5,im.height*2//5)).save(f[:-3]+'jpg',quality=80)"
rm -f out/*.png; true
