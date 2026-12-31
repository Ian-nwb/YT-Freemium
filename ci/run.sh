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
adb root; sleep 4; adb shell settings put global hide_error_dialogs 1
mkdir -p /tmp/srv; for i in 1 2 3 4; do ffmpeg -loglevel error -y -f lavfi -i testsrc=size=640x360:rate=25 -f lavfi -i sine=frequency=$((200*i)) -t $((60+20*i)) -c:v libx264 -b:v 300k -minrate 300k -maxrate 300k -bufsize 600k -x264-params nal-hrd=cbr -pix_fmt yuv420p -c:a aac "/tmp/srv/Clip number $i.mp4"; done; ls -la /tmp/srv
python3 ci/slow.py >/tmp/srv.log 2>&1 &
adb shell am start -W -n $P/.MainActivity; sleep 25; adb shell am force-stop com.google.android.apps.nexuslauncher; adb shell input tap 300 1360; fwd; shot 00-home
dl(){ adb shell "am start-foreground-service -n $P/.DownloadService -a com.freetube.app.ACTION_DOWNLOAD --es extra_url 'http://10.0.2.2:8000/$1' --es extra_title '$2' --es extra_format $3 --es extra_quality 720" | tail -1; }
for i in 1 2 3; do dl "Clip%20number%20$i.mp4" "Clip number $i" mp4; done; dl "Clip%20number%204.mp4" "Clip number 4 (mp3)" mp3
adb shell am start -n $P/.DownloadsActivity; 
sleep 8; shot 01-dl; adb shell ps -A -o NAME,ARGS | grep -c "[l]ibpython\|[y]t-dlp" >> $C; sleep 12; shot 02-dl; adb shell ps -A -o ARGS | grep "10.0.2.2" | grep -o "Clip%20number%20." | sort | uniq -c >> $C
adb shell cmd statusbar expand-notifications; sleep 2; shot 03-notif; adb shell cmd statusbar collapse; sleep 1
adb shell uiautomator dump /sdcard/u.xml >/dev/null; adb pull /sdcard/u.xml /tmp/u.xml >/dev/null
XY=$(python3 -c "
import re;s=open('/tmp/u.xml').read();m=re.findall(r'content-desc=\"Cancel download\"[^>]*bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]\"',s);a,b,c,d=map(int,m[1]);print((a+c)//2,(b+d)//2)"); echo "cancel second at $XY" >> $C
adb shell input tap $XY; sleep 4; shot 04-cancelled; sleep 45; shot 05-later; dl "missing.mp4" "Missing file" mp4; sleep 40; shot 06-failed
adb shell ls -la /sdcard/Download/FreeTube >> $C
adb shell input keyevent 4; sleep 1
view "https://youtu.be/aqz-KE-bpKQ"; sleep 14; node ci/cdp.mjs 9222 watch ci/rules2.js > out/rules.txt
js watch "(()=>{const h=document.querySelector('.related-items-container');const d=document.createElement('div');d.id='fk';d.style.cssText='position:sticky;top:calc(48px + 56.25vw);height:48px;background:#0a0;color:#fff;z-index:3';d.textContent='All  Related  For you';h.prepend(d);return 1})()"
adb shell input swipe 540 1900 540 700 300; sleep 3; js watch "'chips top='+document.querySelector('#fk').getBoundingClientRect().top+' player='+document.querySelector('#player-container-id').getBoundingClientRect().bottom+' scroll='+scrollY" >> $C; shot 07-chips
adb shell input swipe 540 700 540 1900 200; adb shell input swipe 540 900 540 1900 200; sleep 3
adb shell input swipe 540 600 540 200 250; sleep 5; shot 08-swipe-up; js watch "'after swipe up fs='+!!document.fullscreenElement+' '+innerWidth+'x'+innerHeight" >> $C
adb shell input swipe 1200 300 1200 850 250; sleep 5; shot 09-swipe-down; js watch "'after swipe down fs='+!!document.fullscreenElement+' '+innerWidth+'x'+innerHeight" >> $C
js watch "scrollTo(0,0);1"; sleep 1; adb shell input swipe 540 800 540 1300 250; sleep 3; shot 10-title-pull
adb logcat -d | grep -iE "freetube|chromium|AndroidRuntime" > out/logcat.txt
python3 -m pip install -q pillow; python3 - <<'PY'
import glob
from PIL import Image
for f in glob.glob('out/*.png'):
    im=Image.open(f).convert('RGB'); im.resize((im.width*2//5,im.height*2//5)).save(f[:-3]+'jpg',quality=80)
PY
rm -f out/*.png
true
