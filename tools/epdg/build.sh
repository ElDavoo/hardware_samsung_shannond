#!/usr/bin/env bash
# usage: build.sh  - compiles the test program for app_process; SDK=path of the Android SDK
set -e; cd "$(dirname "$(realpath "$0")")"; S=${SDK:-$HOME/Android/Sdk}; J=$(ls -d "$S"/platforms/*/android.jar | tail -1); D=$(ls "$S"/build-tools/*/lib/d8.jar | tail -1)
rm -rf out; mkdir -p out/c; javac -nowarn -source 17 -target 17 -cp "$J" -d out/c Epdg.java; java -cp "$D" com.android.tools.r8.D8 --min-api 35 --lib "$J" --output out out/c/*.class; (cd out; jar cf epdg.jar classes.dex); ls -l out/epdg.jar
