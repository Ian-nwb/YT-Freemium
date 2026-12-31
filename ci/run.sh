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
adb shell settings put global hide_error_dialogs 1
adb shell am start -W -n $P/.MainActivity | grep Total >> $C; sleep 22; adb shell am force-stop com.google.android.apps.nexuslauncher; adb shell input tap 300 1360; fwd
adb shell svc power stayon false; adb shell settings put system screen_off_timeout 15000
W(){ echo "$1: $(adb shell dumpsys power | grep -m1 mWakefulness=)" >> $C; }
view "https://youtu.be/aqz-KE-bpKQ"; sleep 10; adb shell input tap 540 1500 ; sleep 1; view "https://youtu.be/aqz-KE-bpKQ"; sleep 3
node ci/cdp.mjs 9222 watch ci/fake.js >> $C
sleep 50; W "playing, 50s with a 15s timeout"; js watch "'paused='+document.querySelector('video').paused" >> $C
adb shell input keyevent 4; sleep 45; W "mini player, 45s"
js watch "window.__ftPause();1"; sleep 45; W "paused, 45s"
adb shell input keyevent 224; adb shell wm dismiss-keyguard; sleep 2; js watch "window.__ftPlay();1"; sleep 3; adb shell input keyevent 26; sleep 30; W "power button pressed"; js watch "'still playing with screen off: '+!document.querySelector('video').paused" >> $C
adb logcat -d | grep -iE "freetube|chromium|AndroidRuntime" > out/logcat.txt
python3 -m pip install -q pillow; python3 - <<'PY'
import glob
from PIL import Image
for f in glob.glob('out/*.png'):
    im=Image.open(f).convert('RGB'); im.resize((im.width*2//5,im.height*2//5)).save(f[:-3]+'jpg',quality=80)
PY
rm -f out/*.png
true
