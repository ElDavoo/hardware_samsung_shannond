#!/usr/bin/env bash
# usage: run.sh GATEWAY|auto SECONDS  - runs the test program on the tablet; hides numbers and addresses
cd "$(dirname "$(realpath "$0")")"
adb push out/epdg.jar gateways.txt /data/local/tmp/ >/dev/null; adb shell "logcat -b all -c; cd /; chmod 644 /data/local/tmp/epdg.jar /data/local/tmp/gateways.txt; su -g 1000 -G 3003 1000 -c 'CLASSPATH=/data/local/tmp/epdg.jar /system/bin/app_process / Epdg $* /data/local/tmp/gateways.txt'" 2>&1 | if [ -n "$RAW" ]; then cat; else sed -E 's/[0-9]{9,}/<number>/g; s/([0-9a-f]{1,4}:){3,}[0-9a-f:]*/<addr>/g'; fi
adb shell 'logcat -d' | grep -E "E AndroidRuntime" | head -4 | cut -c30-260 | sed -E 's/[0-9]{9,}/<number>/g'
