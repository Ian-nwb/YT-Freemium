#!/bin/bash
set -x; ADB=$(command -v adb); adb(){ timeout 120 $ADB "$@"; }
mkdir -p out /tmp/srv; P=com.freetube.app; C=out/checks.txt; cp ci/a.m4a /tmp/srv/
adb root; sleep 3
adb install -r -g "$(ls app/build/outputs/apk/debug/*universal*.apk)"
adb shell settings put global hide_error_dialogs 1; adb logcat -c
nohup python3 ci/cap.py >/tmp/srv.log 2>&1 </dev/null & SRV=$!
say(){ echo "$(adb shell date +%T | tr -d '\r') $*" >> $C; }
shot(){ adb exec-out screencap -p > out/$1.png; }
dl(){ adb shell am start-foreground-service -n $P/.DownloadService -a $P.ACTION_DOWNLOAD --es extra_url "'https://m.youtube.com/watch?v=aqz-KE-bpKQ'" --es extra_title "'Fake song'" --es extra_format mp3 --es extra_quality 720 >/dev/null; }
st(){ say "$1: pid=$(adb shell pidof $P | tr -d '\r') service=$(adb shell dumpsys activity services $P | grep -c 'ServiceRecord.*DownloadService') python=$(adb shell 'ps -A | grep -c libpython' | tr -d '\r') files=$(adb shell "ls '/sdcard/Music/YT Freemium' 2>/dev/null" | tr '\n' ';')"; adb shell dumpsys notification --noredact | grep -A60 "pkg=$P" | grep -E "android.title=|android.text=" | head -4 | cut -c1-140 >> $C; }
adb shell am start -W -n $P/.MainActivity >/dev/null; sleep 50
plant(){ D=/data/data/$P/cache/lookup; adb shell mkdir -p $D; adb push ci/i.json $D/aqz-KE-bpKQ.json; O=$(adb shell stat -c %u /data/data/$P/cache | tr -d '\r'); adb shell "chown -R $O:$O $D; touch $D/*; restorecon -R $D"; }
plant
say "== 4 cancel"; dl; sleep 4; adb shell am startservice -n $P/.DownloadService -a $P.ACTION_CANCEL_DOWNLOAD >/dev/null; sleep 3; st "cancelled"; adb shell cat /data/data/$P/shared_prefs/download_queue.xml >> $C; adb shell ls /data/data/$P/cache >> $C
say "== 5 options sheet"; adb shell am start -a android.intent.action.VIEW -d "https://youtu.be/dQw4w9WgXcQ" $P; sleep 12; adb shell uiautomator dump /sdcard/u.xml; adb pull /sdcard/u.xml /tmp/u.xml
XY=$(python3 -c "
import re;m=re.search(r'fabDownload[^>]*bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]',open('/tmp/u.xml').read());print((int(m[1])+int(m[3]))//2,(int(m[2])+int(m[4]))//2) if m else print('540 1200')"); adb shell input tap $XY; sleep 12; shot 03

real(){ adb shell am start-foreground-service -n $P/.DownloadService -a $P.ACTION_DOWNLOAD --es extra_url "'https://m.youtube.com/watch?v=dQw4w9WgXcQ'" --es extra_title "'Real'" --es extra_format $1 --es extra_quality 720 >/dev/null; sleep $2; }
say "== 6 real, looked up before"; real mp3 25; real mp4 30
adb shell "rm -rf /data/data/$P/cache/lookup"; say "== 7 real, not looked up"; adb shell am force-stop $P; adb shell am start -W -n $P/.MainActivity >/dev/null; sleep 5; real mp3 30
st end
E=/data/data/$P/no_backup/youtubedl-android; N=$(adb shell pm path $P | head -1 | sed 's/package://;s#/base.apk##' | tr -d '\r'); L=$(adb shell ls -d $N/lib/* | tr -d '\r')
cat > /tmp/b.sh <<X
export LD_LIBRARY_PATH=$E/packages/python/usr/lib:$E/packages/ffmpeg/usr/lib PYTHONHOME=$E/packages/python/usr SSL_CERT_FILE=$E/packages/python/usr/etc/tls/cert.pem HOME=/data/local/tmp
run(){ $L/libpython.so $E/yt-dlp/yt-dlp -v --simulate --no-cache-dir --js-runtimes quickjs:$L/libqjs.so "\$@" "https://m.youtube.com/watch?v=dQw4w9WgXcQ" 2>&1 | while IFS= read -r l; do echo "\$(date +%s.%N | cut -c8-14) \$l"; done; echo "\$(date +%s.%N | cut -c8-14) END"; }
echo FASTRUN; date +%s.%N | cut -c8-14; run --extractor-args "youtube:player_client=visionos;formats=dashy;skip=hls,dash,translated_subs"
echo NOPAGE; date +%s.%N | cut -c8-14; run --extractor-args "youtube:player_client=visionos;formats=dashy;skip=hls,dash,translated_subs;player_skip=webpage,initial_data"
echo FULLRUN; date +%s.%N | cut -c8-14; run
X
adb push /tmp/b.sh /data/local/tmp/b.sh; adb shell sh /data/local/tmp/b.sh 2>&1 | cut -c1-200 > out/verbose.txt
adb logcat -d | grep -E "DownloadService: (MP3|MP4|Not allowed|FAST|FULL|Could)|VideoLookup|AndroidRuntime|ForegroundServiceDid" | cut -c1-330 >> $C
adb logcat -d | grep -c FATAL >> $C
python3 -m pip install -q pillow; python3 -c "
import glob
from PIL import Image
for f in glob.glob('out/*.png'):
    im=Image.open(f).convert('RGB'); im.resize((im.width*2//5,im.height*2//5)).save(f[:-3]+'jpg',quality=80)"
rm -f out/*.png; kill $SRV; true
