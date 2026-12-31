#!/bin/bash
set -x; ADB=$(command -v adb); adb(){ timeout 120 $ADB "$@"; }
mkdir -p out; P=com.freetube.app; C=out/checks.txt
adb root; sleep 3
adb install -r -g "$(ls app/build/outputs/apk/debug/*universal*.apk)"
adb shell settings put global hide_error_dialogs 1; adb logcat -c
shot(){ adb exec-out screencap -p > out/$1.png; }
dl(){ adb shell am start-foreground-service -n $P/.DownloadService -a $P.ACTION_DOWNLOAD --es extra_url "'$1'" --es extra_title "'$2'" --es extra_format $3 --es extra_quality 720; }
mkdir -p /tmp/srv; ffmpeg -loglevel error -y -f lavfi -i "aevalsrc=0.4*sin(2*PI*(200+100*sin(t))*t)+.2*sin(2*PI*330*t)|0.4*sin(2*PI*330*t)+.1*sin(2*PI*3000*t):d=600:s=44100" -c:a aac -b:a 128k "/tmp/srv/Song.m4a"
ffmpeg -loglevel error -y -f lavfi -i testsrc=size=640x360:rate=25 -f lavfi -i "sine=frequency=440" -t 60 -c:v libx264 -pix_fmt yuv420p -b:v 300k -c:a aac "/tmp/srv/Clip.mp4"
sed -i 's/60000/20000000/' ci/slow.py; nohup python3 ci/slow.py >/tmp/srv.log 2>&1 </dev/null & SRV=$!
adb shell am start -W -n $P/.MainActivity | grep Total >> $C; sleep 45
echo "cores $(adb shell nproc)" >> $C
E=/data/data/$P/no_backup/youtubedl-android
adb shell "ls $E $E/yt-dlp $E/yt-dlp/yt-dlp; find $E/yt-dlp -name '*.pyc' | wc -l" >> $C
dl http://10.0.2.2:8000/Song.m4a Song mp3; sleep 40
dl http://10.0.2.2:8000/Clip.mp4 Clip mp4; sleep 15
adb logcat -d | grep -E "DownloadEngine|DownloadService|FreeTubeApp|AndroidRuntime" | cut -c1-400 >> $C
N=$(adb shell pm path $P | head -1 | sed 's/package://;s#/base.apk##' | tr -d '\r'); L=$(adb shell ls -d $N/lib/* | tr -d '\r')
adb push /tmp/srv/Song.m4a /data/local/tmp/s.m4a; adb push /home/runner/work/*/*/app/src/main/res/raw/ytdlp /data/local/tmp/z
cat > /tmp/b.sh <<X
export LD_LIBRARY_PATH=$E/packages/python/usr/lib:$E/packages/ffmpeg/usr/lib PYTHONHOME=$E/packages/python/usr TMPDIR=/data/local/tmp
echo old serial convert; time $L/libffmpeg.so -y -loglevel error -i /data/local/tmp/s.m4a -vn -c:a libmp3lame -b:a 192k /data/local/tmp/o.mp3
for i in 1 2; do echo zip start; time $L/libpython.so /data/local/tmp/z --version; echo folder start; time $L/libpython.so $E/yt-dlp/yt-dlp --version; done
X
adb push /tmp/b.sh /data/local/tmp/b.sh; adb shell sh /data/local/tmp/b.sh >> $C 2>&1
adb shell ls -la "'/sdcard/Music/YT Freemium'" >> $C
adb pull "/sdcard/Music/YT Freemium/Song [Song].mp3" /tmp/n.mp3; adb pull /data/local/tmp/o.mp3 /tmp/o.mp3
ffprobe -v error -show_entries format=duration,bit_rate:format_tags /tmp/n.mp3 >> $C 2>&1
python3 - >> $C <<'PY'
import subprocess,array
def pcm(f):
    a=array.array('h');a.frombytes(subprocess.check_output(['ffmpeg','-loglevel','error','-i',f,'-f','s16le','-ac','1','-']));return a
n,o=pcm('/tmp/n.mp3'),pcm('/tmp/o.mp3')
best=min(((sum(abs(n[i+k]-o[i]) for i in range(400000,420000)),k) for k in range(0,2600)))[1]
print('offset',best,'len',len(n),len(o))
w=44100;d=[max(abs(n[i+best]-o[i]) for i in range(s,min(s+w,len(o)-3000,len(n)-best-3000),1)) for s in range(0,min(len(o),len(n)-best)-w-3000,w)]
print('largest difference in any second',max(d),'median',sorted(d)[len(d)//2],'peak',max(o))
PY
dl http://10.0.2.2:8000/Song.m4a "Cancel me" mp3; sleep 4; adb shell am startservice -n $P/.DownloadService -a $P.ACTION_CANCEL; sleep 3; echo "after cancel: $(adb shell 'ps -A | grep -cE "libffmpeg|libpython"') $(adb shell ls /data/data/$P/cache | grep -c dl_)" >> $C
adb shell am force-stop com.google.android.apps.nexuslauncher; adb shell cmd statusbar expand-notifications; sleep 3; shot 04-shade
adb logcat -d | grep -c "FATAL" >> $C; cp /tmp/srv.log out/
python3 -m pip install -q pillow; python3 -c "
import glob
from PIL import Image
for f in glob.glob('out/*.png'):
    im=Image.open(f).convert('RGB'); im.resize((im.width*2//5,im.height*2//5)).save(f[:-3]+'jpg',quality=80)"
rm -f out/*.png; kill $SRV; true
