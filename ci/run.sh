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
E=/data/data/$P/no_backup/youtubedl-android; N=$(adb shell pm path $P | head -1 | sed 's/package://;s#/base.apk##' | tr -d '\r'); L=$(adb shell ls -d $N/lib/* | tr -d '\r')
cat > /tmp/b.sh <<X
export LD_LIBRARY_PATH=$E/packages/python/usr/lib:$E/packages/ffmpeg/usr/lib PYTHONHOME=$E/packages/python/usr SSL_CERT_FILE=$E/packages/python/usr/etc/tls/cert.pem HOME=/data/local/tmp
for u in "https://m.youtube.com/playlist?list=PL4lCao7KL_QFVb7Iudeipvc2BCavECqzc" "https://www.youtube.com/playlist?list=PLzH6n4zXuckpfMu_4Ff8E7Z1behQks5ba" "https://m.youtube.com/playlist?list=PLrAXtmErZgOeiKm4sgNOknGvNjby9efdf" "https://m.youtube.com/watch?v=dQw4w9WgXcQ&list=RDdQw4w9WgXcQ"; do echo "== \$u"; $L/libpython.so $E/yt-dlp/yt-dlp --flat-playlist --yes-playlist --dump-single-json --js-runtimes quickjs:$L/libqjs.so --playlist-end 4 "\$u" 2>&1 | cut -c1-700; done
X
adb push /tmp/b.sh /data/local/tmp/b.sh; adb shell sh /data/local/tmp/b.sh >> $C 2>&1
say "5 playlist"; dl "https://m.youtube.com/watch?v=dQw4w9WgXcQ&list=RDdQw4w9WgXcQ" m4a best List --ez extra_is_playlist true; sleep 20; adb shell am start -n $P/.DownloadsActivity >/dev/null; sleep 4; shot 01; sleep 50; shot 02; adb shell input keyevent BACK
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
