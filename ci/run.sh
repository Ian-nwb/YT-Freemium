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

D='(()=>{const out=[];const e=[...document.querySelectorAll("ytm-engagement-panel, bottom-sheet-container, panel-container, [role=dialog]")].filter(x=>x.offsetHeight>80);for(const p of e){const b=p.getBoundingClientRect();out.push("PANEL "+p.tagName+"."+p.className+" "+[b.left,b.top,b.width,b.height].map(Math.round)+" pos="+getComputedStyle(p).position+" parent="+p.parentElement.tagName+"."+p.parentElement.className);const walk=(n,d)=>{if(d>9)return;const r=n.getBoundingClientRect();const c=getComputedStyle(n);out.push(" ".repeat(d)+n.tagName+"."+String(n.className).slice(0,60)+" "+[r.top,r.height].map(Math.round)+(n.scrollHeight>n.clientHeight+5&&/auto|scroll/.test(c.overflowY)?" SCROLL "+n.scrollTop:"")+(n.tagName=="BUTTON"?" aria="+n.getAttribute("aria-label"):"")+(c.touchAction!="auto"?" ta="+c.touchAction:""));if(out.length<70)[...n.children].filter(k=>k.offsetHeight>0).slice(0,4).forEach(k=>walk(k,d+1))};walk(p,1)}return location.href+" hist="+history.length+" st="+JSON.stringify(history.state||{}).slice(0,150)+"\n"+out.join("\n")})()'
Q='(()=>{return location.hash+" panels="+[...document.querySelectorAll("ytm-engagement-panel, bottom-sheet-container, panel-container, [role=dialog]")].filter(x=>x.offsetHeight>80).map(x=>x.tagName+"@"+Math.round(x.getBoundingClientRect().top)+"h"+Math.round(x.getBoundingClientRect().height)).join(",")+" scrollY="+scrollY})()'

sw(){ adb shell input swipe 540 $1 540 $2 ${3:-350}; sleep 2; }
C1='(()=>{const c=document.querySelector(".engagement-panel-comments-section .engagement-panel-content-wrapper");return "scrollTop="+(c&&c.scrollTop)})()'
say "comments: short pull stays"; open; adb shell input tap 540 1130; sleep 5; sw 1300 1420 600; js "$Q"
say "scroll inside, then pull scrolls back"; sw 1900 1100; js "$C1"; js "$Q"; sw 1200 1600; js "$C1"; js "$Q"
say "at the top, pull from a comment"; sw 1000 2100 200; sw 1000 2100 200; adb shell input swipe 540 1300 540 2000 900 & sleep 0.75; shot 01; sleep 2; js "$Q"; shot 02
say "comments open again and pull once"; adb shell input tap 540 1130; sleep 4; js "$Q"; sw 1300 2000; js "$Q"
say "description: pull"; adb shell input tap 400 790; sleep 4; js "$Q"; sw 1300 2000; js "$Q"; shot 03
say "description: back closes only it"; adb shell input tap 400 790; sleep 4; js "$Q"; adb shell input keyevent BACK; sleep 2; js "$Q"; shot 04
say "YouTube's countdown broken"; js "$END"; sleep 9; js '(()=>{const b=document.querySelector("[aria-label=\"Cancel autoplay for this video\"]");if(!b)return "no countdown";(b.tagName=="BUTTON"?b:b.querySelector("button")||b).click();return "countdown removed without a touch"})()'; for i in 1 2 3 4 5; do sleep 4; js "$S"; done
say "autoplay switched off stays"; open; js '(()=>{const b=document.querySelector(".ytwAutonavToggleButtonHost");b.click();return "toggle "+(b.getAttribute("aria-pressed")||b.getAttribute("aria-checked"))+" "+b.getAttribute("aria-label")})()'; js "$END"; sleep 24; js "$S"
adb logcat -d | grep -c FATAL >> $C
python3 -m pip install -q pillow; python3 -c "
import glob
from PIL import Image
for f in glob.glob('out/*.png'):
    im=Image.open(f).convert('RGB'); im.resize((im.width*2//5,im.height*2//5)).save(f[:-3]+'jpg',quality=80)"
rm -f out/*.png; true
