#!/bin/bash
# Installs the shrunk release build (what people really get) and opens its screens: tests above only cover debug builds.
set -e
./gradlew --no-daemon :app:assembleFullRelease
apk=$(ls app/build/outputs/apk/full/release/*.apk | head -1)
tools=$(ls -d "$ANDROID_HOME"/build-tools/* | tail -1)
rm -f smoke.p12
keytool -genkeypair -keystore smoke.p12 -storetype PKCS12 -storepass smoke-only -alias s -keyalg RSA -keysize 2048 -validity 2 -dname CN=smoke
"$tools/zipalign" -f 4 "$apk" smoke.apk
"$tools/apksigner" sign --ks smoke.p12 --ks-pass pass:smoke-only smoke.apk
pkg=net.iegy.mofile
adb uninstall $pkg || true
adb install smoke.apk
adb shell appops set --uid $pkg MANAGE_EXTERNAL_STORAGE allow
adb logcat -b crash -c || true
mkdir -p screens/release
tap() { # tap the item whose text is $1
  adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1
  b=$(adb shell cat /sdcard/ui.xml | grep -o "text=\"$1\"[^>]*bounds=\"[^\"]*\"" | head -1 | grep -o 'bounds=.*' | grep -o '[0-9]*' | tr '\n' ' ')
  set -- $b; [ -n "$4" ] || return 1
  adb shell input tap $((($1 + $3) / 2)) $((($2 + $4) / 2)); sleep 3
}
adb shell am start -W -n $pkg/.MainActivity; sleep 6
adb exec-out screencap -p > screens/release/first.png
adb shell input swipe 160 500 160 80 300; sleep 2
tap "Later" || { adb shell cat /sdcard/ui.xml | grep -o 'text="[^"]*"' | sort -u; exit 1; }
for r in browse search space large trash basket ops favorites settings about; do
  adb shell am start -W -n $pkg/.MainActivity --es route $r; sleep 3
  adb exec-out screencap -p > screens/release/$r.png
  adb shell pidof $pkg >/dev/null || { echo "release build closed on $r"; adb logcat -d -b crash | tail -60; exit 1; }
done
if adb logcat -d -b crash | grep -q $pkg; then adb logcat -d -b crash | tail -60; exit 1; fi
echo "release smoke test passed"
