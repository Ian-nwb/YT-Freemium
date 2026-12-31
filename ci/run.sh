#!/bin/bash
set -x; ADB=$(command -v adb); adb(){ timeout 120 $ADB "$@"; }
mkdir -p out; P=com.freetube.app; C=out/checks.txt
adb root; sleep 3; adb install -r -g "$(ls app/build/outputs/apk/debug/*universal*.apk)"
adb shell settings put global hide_error_dialogs 1; adb logcat -G 16M; adb logcat -c
say(){ adb shell log -t MARK "'$*'"; }
shot(){ adb exec-out screencap -p > out/$1.png; }
dl(){ adb shell am start-foreground-service -n $P/.DownloadService -a $P.ACTION_DOWNLOAD --es extra_url "'$1'" --es extra_title "'$4'" --es extra_format $2 --es extra_quality $3 $5 $6 $7 >/dev/null; }
W="https://m.youtube.com/watch?v="; R=dQw4w9WgXcQ
adb shell am start -W -n $P/.MainActivity >/dev/null; sleep 3
say "0 right after install, m4a"; dl $W$R m4a best Rick; sleep 45
adb shell am force-stop com.google.android.apps.nexuslauncher
for f in m4a mp3 mp4; do adb shell am force-stop $P; adb shell am start -W -n $P/.MainActivity >/dev/null; sleep 10; say "1 $f from nothing"; dl $W$R $f 720 Rick; sleep 14; done
say "2 other videos"; for v in 9bZkp7q19f0 kJQP7kiw5Fk; do dl $W$v m4a best $v; sleep 14; done
say "3 killed in the middle, 1080p"; dl $W$R mp4 best Rick; sleep 3; adb shell kill -9 $(adb shell pidof $P | tr -d '\r'); sleep 25; adb shell am start -W -n $P/.MainActivity >/dev/null; sleep 10
say "4 cancel"; dl $W$R mp4 best Rick; sleep 2; adb shell am startservice -n $P/.DownloadService -a $P.ACTION_CANCEL_DOWNLOAD >/dev/null; sleep 3; adb shell ls /data/data/$P/cache >> $C
E=/data/data/$P/no_backup/youtubedl-android; N=$(adb shell pm path $P | head -1 | sed 's/package://;s#/base.apk##' | tr -d '\r'); L=$(adb shell ls -d $N/lib/* | tr -d '\r')
cat > /tmp/b.sh <<X
export LD_LIBRARY_PATH=$E/packages/python/usr/lib:$E/packages/ffmpeg/usr/lib PYTHONHOME=$E/packages/python/usr SSL_CERT_FILE=$E/packages/python/usr/etc/tls/cert.pem HOME=/data/local/tmp
for i in 1 2; do rm -f /data/local/tmp/x.*; echo "engine m4a, as in 2.4.5"; time $L/libpython.so $E/yt-dlp/yt-dlp -q --no-warnings -N 8 --fixup never -f "bestaudio[ext=m4a]" -o "/data/local/tmp/x.%(ext)s" --js-runtimes quickjs:$L/libqjs.so --extractor-args "youtube:player_client=visionos;formats=dashy;skip=hls,dash;player_skip=webpage,initial_data" "$W$R"; done
X
adb push /tmp/b.sh /data/local/tmp/b.sh; adb shell sh /data/local/tmp/b.sh >> $C 2>&1
say "5 playlist"; dl "https://m.youtube.com/playlist?list=PL4lCao7KL_QFVb7Iudeipvc2BCavECqzc" m4a best List --ez extra_is_playlist true; sleep 20; adb shell am start -n $P/.DownloadsActivity >/dev/null; sleep 4; shot 01; sleep 50; shot 02; adb shell input keyevent BACK
adb shell am start -a android.intent.action.VIEW -d "https://youtu.be/$R" $P >/dev/null; sleep 14
adb shell uiautomator dump /sdcard/u.xml; adb pull /sdcard/u.xml /tmp/u.xml
XY=$(python3 -c "
import re;m=re.search(r'fabDownload[^>]*bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]',open('/tmp/u.xml').read());print((int(m[1])+int(m[3]))//2,(int(m[2])+int(m[4]))//2) if m else print('964 2200')")
say "6 sheet"; adb shell input tap $XY; sleep 5; shot 03
adb logcat -d | grep -E " MARK |EngineRunner|DownloadEngine|DirectDownload|DownloadService: |VideoLookup|FATAL|AndroidRuntime: " | grep -vE "	at |ActivityManager|D AndroidRuntime|I AndroidRuntime|contention" | cut -c1-250 >> $C
adb shell "ls -la '/sdcard/Music/YT Freemium' '/sdcard/Movies/YT Freemium'" >> $C
adb shell content query --uri content://media/external/audio/media --projection _display_name:title:artist:duration:mime_type | head -5 >> $C
adb pull "/sdcard/Music/YT Freemium" /tmp/m; adb pull "/sdcard/Movies/YT Freemium" /tmp/v
for f in /tmp/m/* /tmp/v/*; do echo "$f" >> $C; ffprobe -v error -show_entries format=duration:stream=codec_name,height -of csv=p=0 "$f" 2>&1 | tr '\n' ' ' >> $C; ffmpeg -v error -i "$f" -f null - 2>&1 | head -3 >> $C; echo >> $C; done
python3 -m pip install -q pillow; python3 -c "
import glob
from PIL import Image
for f in glob.glob('out/*.png'):
    im=Image.open(f).convert('RGB'); im.resize((im.width*2//5,im.height*2//5)).save(f[:-3]+'jpg',quality=80)"
rm -f out/*.png; true
