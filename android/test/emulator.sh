#!/usr/bin/env bash
# Memasang APK debug di emulator dan menguji halaman, penerjemah di HP, dan mikrofon.
set -x
A=io.github.romeoarp.translator
adb install -r android/app/build/outputs/apk/debug/app-debug.apk
adb shell pm grant $A android.permission.RECORD_AUDIO
adb logcat -c
adb shell am start -W -n $A/.MainActivity
sleep 12
sudo apt-get install -y -qq libttspico-utils sox >/dev/null
i=0
while read -r line; do i=$((i+1)); pico2wave -l en-US -w /tmp/$(printf %02d $i).wav "$line"; done < android/test/lecture.txt
sox /tmp/[0-9][0-9].wav -r 16000 -c 1 -b 16 /tmp/dekat.wav pad 0.3 1.2
# Tiruan kursi belakang: pelan, bergema, dengan derau dan dengung ruangan.
buat() { # nama, suara dB, derau dB, dengung dB
  sox /tmp/dekat.wav /tmp/s.wav reverb 40 50 60 gain -n $2
  sox /tmp/s.wav /tmp/d.wav synth pinknoise gain -n $3
  sox -n -r 16000 -c 1 -b 16 /tmp/h.wav synth $(soxi -D /tmp/s.wav) sine 50 gain -n $4
  sox -m -v 1 /tmp/s.wav -v 1 /tmp/d.wav -v 1 /tmp/h.wav -r 16000 -c 1 -b 16 -e signed -t raw /tmp/$1.pcm
  adb push /tmp/$1.pcm /data/local/tmp/ && adb shell chmod 644 /data/local/tmp/$1.pcm
}
buat pelan -54 -72 -60
buat jauh -38 -52 -50
cp /tmp/jauh.pcm /tmp/test.pcm
sox -t raw -r 16000 -c 1 -b 16 -e signed /tmp/test.pcm -n stat 2>&1 | grep -iE 'maximum amp|RMS.*amp'
ls -l /tmp/test.pcm
adb push /tmp/test.pcm /data/local/tmp/ && adb shell chmod 644 /data/local/tmp/test.pcm
adb shell run-as $A cp /data/local/tmp/test.pcm files/test.pcm
adb exec-out screencap -p > out/1-buka.png
adb shell am force-stop $A; adb shell am start -W -n $A/.MainActivity; sleep 8
pip install -q websocket-client
timeout 1700 python3 -u android/test/page.py 2>&1 | tee out/page.log
adb exec-out screencap -p > out/3-akhir.png
adb logcat -d > /tmp/log.txt
grep -iE "TigaBahasa|AndroidRuntime|FATAL|Killing|Force stopping|am_kill|lowmemory|has died|mlkit|translat|DownloadManager|firebase|RecognitionService|SpeechRecog" /tmp/log.txt | cut -c1-400 | tail -600 > out/logcat.txt
adb logcat -b crash -d | cut -c1-300 | tail -40 > out/crash.txt
adb shell dumpsys package com.google.android.googlequicksearchbox | grep -m2 version >> out/logcat.txt
exit 0
