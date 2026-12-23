#!/usr/bin/env bash
# Runs the on-device tests and reports failures and screenshots as annotations.
mkdir -p test-output
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb logcat -c
adb shell am instrument -w com.ziquetic.zpixel.test/androidx.test.runner.AndroidJUnitRunner | tee test-output/instrument.txt
adb logcat -d > test-output/logcat.txt
adb pull /sdcard/Android/data/com.ziquetic.zpixel/files/shots test-output/ || true

# The minified APK that people install must also start and stay running.
adb uninstall com.ziquetic.zpixel
adb install -r app/build/outputs/apk/release/app-release.apk
adb logcat -c
adb shell am start -W -n com.ziquetic.zpixel/.MainActivity
sleep 8
adb exec-out screencap -p > test-output/release.png
release_ok=1
if ! adb shell pidof com.ziquetic.zpixel > /dev/null || adb logcat -d | grep -q "FATAL EXCEPTION"; then
  release_ok=0
  adb logcat -d > test-output/logcat-release.txt
fi

note() { sed 's/%/%25/g' | awk '{printf "%s%%0A", $0}'; }
echo "::notice::$(tail -c 6000 test-output/instrument.txt | note)"
if ! grep -qE "^OK \(" test-output/instrument.txt; then
  echo "::error::$(grep -E "AndroidRuntime|ZPixel|FATAL|Exception" test-output/logcat.txt | tail -60 | cut -c1-240 | note)"
  exit 1
fi
if [ "$release_ok" != 1 ]; then
  echo "::error::Release APK crashed: $(grep -E -A25 "FATAL EXCEPTION" test-output/logcat-release.txt | head -60 | cut -c1-240 | note)"
  exit 1
fi
