#!/bin/bash
set -x; ADB=$(command -v adb); adb(){ timeout 120 $ADB "$@"; }
mkdir -p out; P=com.freetube.app; C=out/checks.txt
adb root; sleep 3; adb install -r -g "$(ls app/build/outputs/apk/debug/*universal*.apk)"
adb shell settings put global hide_error_dialogs 1; adb logcat -c
say(){ adb shell log -t MARK "'$*'"; }
real(){ adb shell am start-foreground-service -n $P/.DownloadService -a $P.ACTION_DOWNLOAD --es extra_url "'https://m.youtube.com/watch?v=dQw4w9WgXcQ'" --es extra_title Real --es extra_format $1 --es extra_quality 720 >/dev/null; }
fab(){ adb shell input tap $XY; }
adb shell am start -W -n $P/.MainActivity >/dev/null; sleep 4; adb shell am force-stop com.google.android.apps.nexuslauncher
say "A fresh install, video opened"; adb shell am start -a android.intent.action.VIEW -d "https://youtu.be/dQw4w9WgXcQ" $P >/dev/null; sleep 14
adb shell uiautomator dump /sdcard/u.xml; adb pull /sdcard/u.xml /tmp/u.xml
XY=$(python3 -c "
import re;m=re.search(r'fabDownload[^>]*bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]',open('/tmp/u.xml').read());print((int(m[1])+int(m[3]))//2,(int(m[2])+int(m[4]))//2) if m else print('540 1200')")
say "sheet tapped at $XY"; fab; sleep 3; say "mp3 asked"; real mp3; sleep 25; adb exec-out screencap -p > out/01.png
adb shell input keyevent BACK; adb shell "rm -rf /data/data/$P/cache/lookup"
say "B same again, everything warm"; fab; sleep 3; say "mp3 asked"; real mp3; sleep 25; adb shell input keyevent BACK
adb shell "rm -rf /data/data/$P/cache/lookup"; adb shell am force-stop $P; sleep 1
say "C app just started, long-press style without lookup"; adb shell am start -W -n $P/.MainActivity >/dev/null; real mp4; sleep 40
say "D cancel"; real mp3; sleep 2; adb shell am startservice -n $P/.DownloadService -a $P.ACTION_CANCEL_DOWNLOAD >/dev/null; sleep 4
adb shell "ps -A -o PID,RSS,ARGS | grep -E 'libpython|libffmpeg' | grep -v grep | cut -c1-90" >> $C
adb logcat -d | grep -E " MARK |EngineRunner|DownloadEngine|FreeTubeApp|DownloadService: |VideoLookup|FATAL" | grep -vE "	at |ActivityManager" | cut -c1-230 >> $C
adb shell "ls -la '/sdcard/Music/YT Freemium' '/sdcard/Movies/YT Freemium'" >> $C
python3 -m pip install -q pillow; python3 -c "
import glob
from PIL import Image
for f in glob.glob('out/*.png'):
    im=Image.open(f).convert('RGB'); im.resize((im.width*2//5,im.height*2//5)).save(f[:-3]+'jpg',quality=80)"
rm -f out/*.png; true
