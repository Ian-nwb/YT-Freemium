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



ui(){ adb shell uiautomator dump /sdcard/u.xml >/dev/null; adb pull /sdcard/u.xml /tmp/u.xml >/dev/null; }
pos(){ python3 -c "
import re,sys;m=re.search(sys.argv[1]+r'[^>]*bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]',open('/tmp/u.xml').read());print((int(m[1])+int(m[3]))//2,(int(m[2])+int(m[4]))//2) if m else print('0 0')" "$1"; }
tap(){ ui; XY=$(pos "$1"); echo "tap $1 at $XY" >> $C; adb shell input tap $XY; sleep ${2:-2}; }
st(){ ui; echo "$1: mini=$(grep -c 'id/miniCard' /tmp/u.xml) button=$(pos id/fabDownload) card=$(pos id/miniCard)" >> $C; }
V='(()=>{const v=document.querySelector("video");return new URLSearchParams(location.search).get("v")+" "+document.title.slice(0,40)+" t="+(v?v.currentTime.toFixed(0):"-")+" ended="+(v&&v.ended)})()'
q(){ adb shell run-as $P cat shared_prefs/play_queue.xml 2>/dev/null | grep items | cut -c1-300 >> $C || true; adb shell cat /data/data/$P/shared_prefs/play_queue.xml | grep items | cut -c1-400 >> $C; }
say "hold related videos"; open; st start
adb shell input swipe 540 1700 540 1700 900; sleep 2; shot 01; tap 'text="Add to queue"' 1
adb shell input swipe 540 2000 540 1000 500; sleep 2; adb shell input swipe 540 1300 540 1300 900; sleep 2; tap 'text="Play next"' 2; q
adb shell input swipe 540 900 540 2100 200; sleep 2; adb shell input swipe 540 900 540 2100 200; sleep 2; js "$V"
say "comments open, pull the video"; adb shell input tap 540 1130; sleep 4; js "$Q"; (adb shell input swipe 540 350 540 1000 2000 &); sleep 1.5; shot 02; sleep 3; st "after pull"
say "queue plays at the end, in the mini player"; js "$END"; sleep 12; js "$V"; q; st mini; shot 03
say "open again"; XY=$(pos id/miniCard); adb shell input tap $XY; sleep 3; st opened; js "$Q"
say "move the button"; XY=$(pos id/fabDownload); adb shell input swipe $XY 200 1300 600; sleep 2; st moved; shot 04
adb shell input tap $(ui; pos id/fabDownload); sleep 3; shot 05; adb shell input swipe 540 1900 540 300 300; sleep 1; adb shell input swipe 540 1900 540 300 300; sleep 1; adb shell input swipe 540 1900 540 300 300; sleep 1; tap 'text="Queue' 3; shot 06; q
adb shell input keyevent BACK; sleep 1; adb shell input keyevent BACK; sleep 2; st "after back"
adb shell am force-stop $P; adb shell am start -W -n $P/.MainActivity >/dev/null; sleep 6; st "after restart"
say "move onto mini"; open; adb shell input tap 540 1130; sleep 3; adb shell input swipe 540 350 540 1500 200; sleep 3; ui; A=$(pos id/fabDownload); adb shell input swipe $A $(pos id/miniCard) 600; sleep 2; st "dropped on card"; shot 07
adb logcat -d | grep -c FATAL >> $C
python3 -m pip install -q pillow; python3 -c "
import glob
from PIL import Image
for f in glob.glob('out/*.png'):
    im=Image.open(f).convert('RGB'); im.resize((im.width*2//5,im.height*2//5)).save(f[:-3]+'jpg',quality=80)"
rm -f out/*.png; true
