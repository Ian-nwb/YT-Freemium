#!/bin/bash
set -x; ADB=$(command -v adb); adb(){ timeout 150 $ADB "$@"; }
mkdir -p out; P=com.freetube.app; C=out/checks.txt
adb root; sleep 3; adb install -r -g "$(ls app/build/outputs/apk/debug/*universal*.apk)"; adb logcat -c
adb shell am start -W -n $P/.MainActivity >/dev/null; sleep 45
E=/data/data/$P/no_backup/youtubedl-android; N=$(adb shell pm path $P | head -1 | sed 's/package://;s#/base.apk##' | tr -d '\r'); L=$(adb shell ls -d $N/lib/* | tr -d '\r')
cat > /tmp/b.sh <<X
export LD_LIBRARY_PATH=$E/packages/python/usr/lib:$E/packages/ffmpeg/usr/lib PYTHONHOME=$E/packages/python/usr SSL_CERT_FILE=$E/packages/python/usr/etc/tls/cert.pem HOME=/data/local/tmp
$L/libpython.so /data/local/tmp/probe.py $E/yt-dlp/yt-dlp
X
adb push ci/probe.py /data/local/tmp/probe.py; adb push /tmp/b.sh /data/local/tmp/b.sh; adb shell sh /data/local/tmp/b.sh > out/probe.txt 2>&1
true
