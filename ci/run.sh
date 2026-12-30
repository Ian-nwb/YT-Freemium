#!/bin/bash
set -x
mkdir -p out
adb install -r -g "$(ls app/build/outputs/apk/debug/*universal*.apk)"
P=com.freetube.app
fwd(){ PID=$(adb shell pidof $P | tr -d '\r'); adb forward tcp:9222 localabstract:webview_devtools_remote_$PID; }
shot(){ adb exec-out screencap -p > out/$1.png; }
js(){ node ci/cdp.mjs 9222 "$1" -e "$2"; }
view(){ adb shell am start -a android.intent.action.VIEW -d "'$1'" $P; }
adb logcat -c
adb shell am start -W -n $P/.MainActivity
sleep 3; shot 00-early; sleep 20; fwd; shot 01-home
js m.youtube.com "document.querySelector('#__ft_browse_style')?'css ok':'NO CSS'" | tee out/checks.txt
adb shell input tap 1015 190; sleep 3; adb shell input text lofi; sleep 4; shot 02-search
adb shell input keyevent 66; sleep 14; shot 03-results
node ci/cdp.mjs 9222 results ci/dump.js > out/results.txt
adb shell input tap 540 700; sleep 18; shot 04-watch; node ci/cdp.mjs 9222 watch ci/dump.js > out/watch.txt
js watch "'rect '+window.__ftPlayerRect()+' inj '+window.__freetubeInjected" | tee -a out/checks.txt
adb shell input swipe 540 350 540 1100 250; sleep 3; shot 05-mini
adb shell input tap 700 2130; sleep 3; shot 06-expanded
adb shell input keyevent 4; sleep 3; shot 07-back-mini
adb shell input tap 1020 2130; sleep 3; shot 08-closed
view "https://www.youtube.com/@Blender"; sleep 14; shot 09-channel; node ci/cdp.mjs 9222 lender ci/dump.js > out/channel.txt
adb shell input swipe 540 1700 540 600 300; sleep 3; shot 10-channel-scrolled
adb shell input tap 405 2269; sleep 18; shot 11-shorts; node ci/cdp.mjs 9222 shorts ci/dump.js > out/shorts.txt
adb shell input tap 945 2269; sleep 12; shot 12-you; node ci/cdp.mjs 9222 m.youtube ci/dump.js > out/you.txt
adb shell input tap 675 2269; sleep 12; shot 13-subs; node ci/cdp.mjs 9222 list > out/subs-list.txt
view "https://youtu.be/aqz-KE-bpKQ?t=30"; sleep 15
adb shell input tap 960 2250; sleep 3; shot 14-sheet; adb shell input swipe 540 1800 540 700 300; sleep 2; shot 15-sheet2; adb shell input keyevent 4; sleep 1
adb shell cmd uimode night no; sleep 4; shot 16-after-uimode; adb shell cmd uimode night yes
view "https://evilyoutube.com/x"; sleep 3; shot 17-evil
adb shell input keyevent 3; sleep 3; adb shell am start -n $P/.MainActivity; sleep 3; shot 18-resumed
adb logcat -d | grep -iE "freetube|chromium|AndroidRuntime" > out/logcat.txt
python3 -m pip install -q pillow; python3 - <<'PY'
import glob
from PIL import Image
for f in glob.glob('out/*.png'):
    im=Image.open(f).convert('RGB'); im.resize((im.width*2//5,im.height*2//5)).save(f[:-3]+'jpg',quality=80)
PY
rm -f out/*.png
true
