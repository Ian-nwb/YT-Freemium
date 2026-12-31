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
dur(){ adb shell dumpsys media_session | grep -A30 "FreeTubeSession" | grep -E "state=PlaybackState|description=" | head -2 | cut -c1-110 | sed "s/^/$1: /" >> $C; }
adb shell am start -W -n $P/.MainActivity; sleep 18; adb shell am force-stop com.google.android.apps.nexuslauncher; adb shell input tap 300 1360; fwd
view "https://www.youtube.com/results?search_query=lofi"; sleep 14
node ci/cdp.mjs 9222 results ci/shorts.js >> $C
adb shell input tap 960 2080; sleep 2; adb shell input swipe 540 1900 540 900 300; sleep 2
adb shell uiautomator dump /sdcard/u.xml >/dev/null; adb pull /sdcard/u.xml /tmp/u.xml >/dev/null
XY=$(python3 -c "
import re;s=open('/tmp/u.xml').read();m=re.search(r'text=\"Hide Shorts\"[^>]*bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]\"',s);a,b,c,d=map(int,m.groups());print((a+c)//2,(b+d)//2)"); echo "tap $XY" >> $C
adb shell input tap $XY; sleep 2; adb shell input keyevent 4; sleep 2; shot 01-hidden
node ci/cdp.mjs 9222 results ci/shorts.js >> $C
view "https://www.youtube.com/@LofiGirl"; sleep 12; js LofiGirl "$(cat ci/shorts.js)" >> $C
view "https://youtu.be/aqz-KE-bpKQ"; sleep 14; node ci/cdp.mjs 9222 watch ci/shorts.js >> $C; shot 02-watch
js watch "document.querySelector('#movie_player').classList.add('ad-showing');1"; (node ci/cdp.mjs 9222 watch ci/seek2.js > /tmp/x &) ; sleep 2; dur "during ad"; js watch "document.querySelector('#movie_player').classList.remove('ad-showing');1"; sleep 14; cat /tmp/x >> $C; dur "after ad"
adb shell cmd statusbar expand-notifications; sleep 3; shot 03-notif; adb shell cmd statusbar collapse; sleep 1; shot 04-after
adb logcat -d | grep -iE "freetube|chromium|AndroidRuntime" > out/logcat.txt
python3 -m pip install -q pillow; python3 - <<'PY'
import glob
from PIL import Image
for f in glob.glob('out/*.png'):
    im=Image.open(f).convert('RGB'); im.resize((im.width*2//5,im.height*2//5)).save(f[:-3]+'jpg',quality=80)
PY
rm -f out/*.png
true
