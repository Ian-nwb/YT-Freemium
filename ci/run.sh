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
full(){ for i in 1 2 3; do rot 0; rot 1; sleep 3; R=$(timeout 25 node ci/cdp.mjs 9222 "/watch" -e "!!document.fullscreenElement"); echo "try $i fullscreen=$R" >> $C; [ "$R" = true ] && return; done; }
fresh(){ rot 0; adb shell am force-stop $P; sleep 2; open; full; shot before_$1; }
full(){ for i in 1 2 3; do rot 0; rot 1; sleep 3; R=$(timeout 25 node ci/cdp.mjs 9222 "/watch" -e "String(!!document.fullscreenElement)"); [ "$R" = true ] && break; adb shell input tap 1200 450; sleep 1; done; echo "fullscreen=$R" >> $C; }
again(){ rot 0; XY=$(st x >/dev/null; python3 -c "
import re;m=re.search(r'id/miniCard[^>]*bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]',open('/tmp/u.xml').read());print((int(m[1])+int(m[3]))//2,(int(m[2])+int(m[4]))//2) if m else print('0 0')"); adb shell am force-stop $P; sleep 2; open; full; }
for n in 1 2 3; do again; shot before_$n; adb shell input swipe 1200 300 1200 800 150; sleep 5; st "fast flick $n"; shot flick$n; done
say "swipe gestures on"; rot 0; adb shell am force-stop $P
echo '<?xml version="1.0" encoding="utf-8" standalone="yes" ?><map><boolean name="swipe_gestures_opt_in" value="true" /></map>' > /tmp/pref.xml; adb push /tmp/pref.xml /data/local/tmp/pref.xml; adb shell chmod 644 /data/local/tmp/pref.xml
adb shell "run-as $P sh -c 'mkdir -p shared_prefs; cp /data/local/tmp/pref.xml shared_prefs/freetube_prefs.xml'; run-as $P cat shared_prefs/freetube_prefs.xml" >> $C 2>&1
open; full; adb shell input swipe 400 300 400 800 500; sleep 3; st "left side"; shot left; adb shell input swipe 2000 300 2000 800 500; sleep 3; st "right side"; shot right; adb shell input swipe 1200 300 1200 850 600; sleep 4; st "middle"; shot middle
adb logcat -d | grep -c FATAL >> $C
python3 -m pip install -q pillow; python3 -c "
import glob
from PIL import Image
for f in glob.glob('out/*.png'):
    im=Image.open(f).convert('RGB'); im.resize((im.width*2//5,im.height*2//5)).save(f[:-3]+'jpg',quality=80)"
rm -f out/*.png; true
