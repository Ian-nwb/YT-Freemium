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
adb root; sleep 4
mkdir -p /tmp/srv; for i in 1 2; do ffmpeg -loglevel error -y -f lavfi -i testsrc=size=640x360:rate=25 -t 90 -c:v libx264 -b:v 300k -minrate 300k -maxrate 300k -bufsize 600k -x264-params nal-hrd=cbr -pix_fmt yuv420p "/tmp/srv/Clip$i.mp4"; done
python3 ci/slow.py >/tmp/srv.log 2>&1 &
adb shell am start -W -n $P/.MainActivity | grep Total >> $C; sleep 24; adb shell am force-stop com.google.android.apps.nexuslauncher; adb shell input tap 300 1360; fwd
view "https://youtu.be/aqz-KE-bpKQ"; sleep 9; shot 01-watch
adb shell input keyevent 4; sleep 2; adb shell input tap 405 2269; for i in 1 2 3 4 5 6; do adb exec-out screencap -p > out/1$i-shorts.png; sleep 0.7; done
adb shell input tap 135 2269; sleep 2
for i in 1 2; do adb shell "am start-foreground-service -n $P/.DownloadService -a com.freetube.app.ACTION_DOWNLOAD --es extra_url 'http://10.0.2.2:8000/Clip$i.mp4' --es extra_title 'Clip $i' --es extra_format mp4 --es extra_quality 720" >/dev/null; done
adb shell am start -n $P/.DownloadsActivity >/dev/null; sleep 22; shot 20-two
echo "before cancel: $(adb shell ps -A -o ARGS | grep '10.0.2.2' | grep -o 'Clip[12].mp4' | sort -u | tr '\n' ' ')" >> $C
adb shell input tap 997 390; sleep 4; shot 21-cancelled
echo "after cancel: $(adb shell ps -A -o ARGS | grep '10.0.2.2' | grep -o 'Clip[12].mp4' | sort -u | tr '\n' ' ')" >> $C
sleep 45; shot 22-done; echo "saved: $(adb shell ls /sdcard/Download/FreeTube | tr '\n' ' ') leftovers: $(adb shell ls /data/data/$P/cache | grep -c dl_)" >> $C
adb logcat -d | grep -iE "freetube|chromium|AndroidRuntime" > out/logcat.txt
python3 -m pip install -q pillow; python3 - <<'PY'
import glob
from PIL import Image
for f in glob.glob('out/*.png'):
    im=Image.open(f).convert('RGB'); im.resize((im.width*2//5,im.height*2//5)).save(f[:-3]+'jpg',quality=80)
PY
rm -f out/*.png
true
