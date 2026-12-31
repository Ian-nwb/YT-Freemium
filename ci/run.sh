#!/bin/bash
set -x; ADB=$(command -v adb); adb(){ timeout 120 $ADB "$@"; }
mkdir -p out; P=com.freetube.app; C=out/checks.txt
adb root; sleep 3; adb install -r -g "$(ls app/build/outputs/apk/debug/*universal*.apk)"
adb shell settings put global hide_error_dialogs 1; adb logcat -G 16M; adb logcat -c
say(){ adb shell log -t MARK "'$*'"; }
shot(){ adb exec-out screencap -p > out/$1.png; }
R=dQw4w9WgXcQ
dl(){ adb shell am start-foreground-service -n $P/.DownloadService -a $P.ACTION_DOWNLOAD --es extra_url "https://m.youtube.com/watch?v=$R" --es extra_title Rick --es extra_format $1 --es extra_quality $2 >/dev/null; }
fresh(){ adb shell am force-stop $P; adb shell am start -W -n $P/.MainActivity >/dev/null; sleep 8; }
adb shell am start -W -n $P/.MainActivity >/dev/null; sleep 1; adb shell touch /data/data/$P/cache/refuse; adb shell chmod 666 /data/data/$P/cache/refuse
say "0 refused, right after install, mp3"; dl mp3 best; adb shell am start -n $P/.DownloadsActivity >/dev/null; sleep 4; shot 01; sleep 45
adb shell am force-stop com.google.android.apps.nexuslauncher
fresh; say "1 refused, tools ready, puzzle known, m4a"; dl m4a best; adb shell am start -n $P/.DownloadsActivity >/dev/null; sleep 2; shot 02; sleep 22
fresh; say "2 again, mp4"; dl mp4 720; sleep 25
adb shell rm -rf /data/data/$P/cache/engine; fresh; say "3 refused, puzzle not known, m4a"; dl m4a best; sleep 28
adb shell rm /data/data/$P/cache/refuse; fresh; say "4 not refused, m4a"; dl m4a best; sleep 10
say "5 not refused, cancel"; dl mp4 best; sleep 1; adb shell am startservice -n $P/.DownloadService -a $P.ACTION_CANCEL_DOWNLOAD >/dev/null; sleep 3
adb logcat -d | grep -E " MARK |EngineRunner|PuzzleSolver|DownloadEngine|DirectDownload|DownloadService: |VideoLookup|FATAL|AndroidRuntime: " | grep -vE "	at |ActivityManager|D AndroidRuntime|I AndroidRuntime|contention" | cut -c1-260 >> $C
adb shell "ls -la '/sdcard/Music/YT Freemium' '/sdcard/Movies/YT Freemium'" >> $C
adb pull "/sdcard/Music/YT Freemium" /tmp/m; adb pull "/sdcard/Movies/YT Freemium" /tmp/v
for f in /tmp/m/* /tmp/v/*; do ffprobe -v error -show_entries format=duration:stream=codec_name,height:format_tags=artist -of csv=p=0 "$f" 2>&1 | tr '\n' ' ' >> $C; ffmpeg -v error -i "$f" -f null - 2>&1 | head -3 >> $C; echo >> $C; done
python3 -m pip install -q pillow; python3 -c "
import glob
from PIL import Image
for f in glob.glob('out/*.png'):
    im=Image.open(f).convert('RGB'); im.resize((im.width*2//5,im.height*2//5)).save(f[:-3]+'jpg',quality=80)"
rm -f out/*.png; true
