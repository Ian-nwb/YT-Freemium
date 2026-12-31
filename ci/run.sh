#!/bin/bash
set -x; ADB=$(command -v adb); adb(){ timeout 120 $ADB "$@"; }
mkdir -p out; P=com.freetube.app; C=out/checks.txt
adb root; sleep 3; adb install -r -g "$(ls app/build/outputs/apk/debug/*universal*.apk)"
adb shell settings put global hide_error_dialogs 1; adb logcat -c
shot(){ adb exec-out screencap -p > out/$1.png; }
js(){ timeout 30 node ci/cdp.mjs 9222 "/watch" -e "$1"; }
adb shell am start -W -n $P/.MainActivity >/dev/null; sleep 30; adb shell am force-stop com.google.android.apps.nexuslauncher
adb shell am start -a android.intent.action.VIEW -d "https://youtu.be/dQw4w9WgXcQ" $P; sleep 14
PID=$(adb shell pidof $P | tr -d '\r'); adb forward tcp:9222 localabstract:webview_devtools_remote_$PID
timeout 30 node ci/cdp.mjs 9222 /watch ci/hook.js >> $C; shot 01
sleep 12
for h in comments dialog x; do js "location.hash='$h';LOG.push('-- address changed to #$h');1"; sleep 9; done
js "history.back();1"; sleep 5
js "LOG.push('-- what the old version did: range(auto,highres)');ORIG('auto','highres');1"; sleep 9
js "LOG.push('-- again');location.hash='y';ORIG('auto','highres');1"; sleep 9
js "LOG.push('-- limit to 360p');window.__ftConfigTest=1;ORIG('medium','medium');1"; sleep 9
js "LOG.push('-- lift with auto,auto');ORIG('auto','auto');1"; sleep 15
js "LOG.join('\n')" >> $C; shot 02
adb logcat -d | grep -c FATAL >> $C
python3 -m pip install -q pillow; python3 -c "
import glob
from PIL import Image
for f in glob.glob('out/*.png'):
    im=Image.open(f).convert('RGB'); im.resize((im.width*2//5,im.height*2//5)).save(f[:-3]+'jpg',quality=80)"
rm -f out/*.png; true
