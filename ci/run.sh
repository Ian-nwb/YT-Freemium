#!/bin/bash
set -x; ADB=$(command -v adb); adb(){ timeout 60 $ADB "$@"; }
mkdir -p out; P=com.freetube.app; C=out/checks.txt; A=com.freetube.app
adb root; sleep 3
adb install -r -g "$(ls app/build/outputs/apk/debug/*universal*.apk)"
adb shell settings put global hide_error_dialogs 1
adb logcat -c
fwd(){ PID=$(adb shell pidof $P | tr -d '\r'); adb forward tcp:9222 localabstract:webview_devtools_remote_$PID; }
shot(){ adb exec-out screencap -p > out/$1.png; }
dl(){ adb shell am start-foreground-service -n $P/.DownloadService -a $P.ACTION_DOWNLOAD --es extra_url "'$1'" --es extra_title "'$2'" --es extra_format $3 --es extra_quality 720; }
notes(){ echo "-- notifications $1" >> $C; adb shell dumpsys notification --noredact | sed -n '/Notification List/,/mArchive\|Snoozed\|Archive/p' | grep -E "NotificationRecord.*$P|android.title=|android.text=|android.bigText=" | cut -c1-260 >> $C; }
mkdir -p /tmp/srv; ffmpeg -loglevel error -y -f lavfi -i testsrc=size=640x360:rate=25 -f lavfi -i "sine=frequency=440" -t 60 -c:v libx264 -pix_fmt yuv420p -b:v 300k -c:a aac -movflags +faststart "/tmp/srv/Test Clip.mp4"; sed -i 's/60000/2000000/' ci/slow.py; nohup python3 ci/slow.py >/tmp/srv.log 2>&1 </dev/null & SRV=$!; sleep 1
adb shell am start -W -n $P/.MainActivity | grep Total >> $C; sleep 15; adb shell am force-stop com.google.android.apps.nexuslauncher; adb shell am start -n $P/.MainActivity; sleep 2; fwd
timeout 60 node ci/cdp.mjs 9222 youtube ci/eq.js >> $C
sleep 15; adb logcat -d | grep -E "DownloadEngine|FreeTubeApp" >> $C
adb shell cat /data/data/$P/shared_prefs/youtubedl-android.xml >> $C; adb shell ls -la /data/data/$P/no_backup/youtubedl-android/yt-dlp >> $C
dl "http://10.0.2.2:8000/Test%20Clip.mp4" "Test Clip" mp4; sleep 2
dl "http://10.0.2.2:8000/Test%20Clip.mp4" "Test Clip" mp3
sleep 45; notes saved
echo "-- files" >> $C; adb shell "ls -la '/sdcard/Music/YT Freemium' '/sdcard/Movies/YT Freemium' /sdcard/Download" >> $C 2>&1
for k in audio video; do echo "-- $k collection" >> $C; adb shell content query --uri content://media/external/$k/media --projection _id:_display_name:relative_path:is_pending:duration:mime_type >> $C; done
adb shell am start -n $P/.DownloadsActivity; sleep 4; shot 01-downloads
adb shell input tap 540 370; sleep 6; shot 02-open; echo "-- playing saved file" >> $C; adb shell dumpsys media_session | grep -E "state=PlaybackState|description=" | head -4 | cut -c1-140 >> $C; adb shell input keyevent BACK
dl "http://10.0.2.2:8000/missing.mp4" "Missing video" mp4
S=$(date +%s); dl "https://www.youtube.com/watch?v=aqz-KE-bpKQ" "Big Buck Bunny" mp3; sleep 75; notes failed
adb shell am start -n $P/.DownloadsActivity; sleep 3; shot 03-failed; adb shell cmd statusbar expand-notifications; sleep 3; shot 04-shade; adb shell cmd statusbar collapse; sleep 1
adb shell am start -a com.android.documentsui.LAUNCHER -n com.google.android.documentsui/com.android.documentsui.files.FilesActivity || adb shell monkey -p com.google.android.documentsui 1; sleep 5; shot 05-files
adb logcat -d | grep -iE "freetube|DownloadService|DownloadEngine|AndroidRuntime" > out/logcat.txt
grep -c FATAL out/logcat.txt >> $C
python3 -m pip install -q pillow; python3 - <<'PY'
import glob
from PIL import Image
for f in glob.glob('out/*.png'):
    im=Image.open(f).convert('RGB'); im.resize((im.width*2//5,im.height*2//5)).save(f[:-3]+'jpg',quality=80)
PY
rm -f out/*.png
kill $SRV; true
