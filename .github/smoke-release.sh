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
# Something to list: a picture, an archive and a text file.
adb push screens/release/first.png /sdcard/Download/smoke.png
adb push smoke.apk /sdcard/Download/smoke.apk
adb shell 'echo hello > "/sdcard/Download/camera list.txt"'
alive() { adb shell pidof $pkg >/dev/null || { echo "release build closed on $1"; adb logcat -d -b crash | tail -60; exit 1; }; }
for r in home browse search large trash basket ops favorites space settings about licenses; do
  # -S starts the app fresh: a running one only comes to the front and ignores the route.
  if [ $r = home ]; then adb shell am start -S -W -n $pkg/.MainActivity; else adb shell am start -S -W -n $pkg/.MainActivity --es route $r; fi
  sleep 4
  adb exec-out screencap -p > screens/release/$r.png
  adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1
  home=no; adb shell cat /sdcard/ui.xml | grep -q "Your files, in order" && home=yes
  if [ $r = home ] && [ $home = no ] || [ $r != home ] && [ $home = yes ]; then echo "$r did not open"; exit 1; fi
  alive $r
done
adb shell am start -S -W -n $pkg/.MainActivity; sleep 5
tap "Images"; sleep 2; adb exec-out screencap -p > screens/release/category.png; alive category
tap "smoke.png"; sleep 2; adb exec-out screencap -p > screens/release/viewer.png; alive viewer
adb shell input keyevent BACK; sleep 3; adb exec-out screencap -p > screens/release/back.png
adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1; adb shell cat /sdcard/ui.xml | grep -q "smoke.png" || { echo "going back lost the search"; exit 1; }
# The player is the part shrinking could break: play a real clip in the build people get.
adb push app/src/androidTest/assets/clip.mp4 /sdcard/Download/clip.mp4
adb shell am start -S -W -n $pkg/.MainActivity; sleep 6
tap "Videos"; sleep 3; adb exec-out screencap -p > screens/release/videos.png
tap "clip.mp4"; adb exec-out screencap -p > screens/release/video.png; alive video
adb logcat -d | grep -E "ExoPlayerImplInternal: Playback error" && { echo "the clip did not play"; exit 1; }
# RAR and 7z libraries, the vault's encryption: also things that shrinking could break.
adb push storage/src/test/resources/archives/rar5-crc.rar /sdcard/Download/crc.rar
adb push storage/src/test/resources/archives/plain.7z /sdcard/Download/plain.7z
for f in crc.rar plain.7z; do
  adb shell am start -S -W -n $pkg/.MainActivity --es route search; sleep 5
  adb shell input text "${f%%.*}"; sleep 4
  tap "$f"; adb exec-out screencap -p > screens/release/archive-${f##*.}.png; alive $f
  adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1; adb shell cat /sdcard/ui.xml | grep -qE "stest1.txt|big.bin" || { echo "$f did not open"; exit 1; }
done
adb shell am start -S -W -n $pkg/.MainActivity --es route vault; sleep 5
adb shell input swipe 160 500 160 100 300; sleep 1
tap "New password"; adb shell input text "smoketest1"; adb shell input keyevent BACK; sleep 1
adb shell input swipe 160 500 160 100 300; sleep 1
tap "Password again"; adb shell input text "smoketest1"; adb shell input keyevent BACK; sleep 1
adb shell input swipe 160 500 160 100 300; sleep 1
tap "Create vault"; sleep 12; alive vault
adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1; adb shell cat /sdcard/ui.xml | grep -q "Your recovery key" || { echo "the vault was not created"; adb shell cat /sdcard/ui.xml | grep -o 'text="[^"]*"' | sort -u; exit 1; }
# A finger on the emulator's sensor. Enrolling goes through Android's own screens, so it is skipped when they differ.
finger() { for i in $(seq ${1:-1}); do adb emu finger touch 1 >/dev/null; sleep 0.4; adb emu finger remove >/dev/null 2>&1 || true; sleep 0.8; done; }
says() { adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1; adb shell cat /sdcard/ui.xml | grep -q "$1"; }
adb shell locksettings set-pin 1234 || true
adb shell am start -a android.settings.FINGERPRINT_ENROLL; sleep 4
adb shell input text 1234; adb shell input keyevent ENTER; sleep 4
adb exec-out screencap -p > screens/release/fp-1.png
for i in 1 2 3 4 5 6; do tap "I AGREE" || tap "I agree" || tap "More" || tap "Next" || tap "Start" || tap "MORE" || true; done
adb exec-out screencap -p > screens/release/fp-2.png
finger 12; sleep 2; adb exec-out screencap -p > screens/release/fp-3.png; tap "Done" || true
enrolled=$(adb shell dumpsys fingerprint | grep -o '"count":[0-9]*' | head -1); echo "fingers: $enrolled"
if [ "$enrolled" != '"count":0' ] && [ -n "$enrolled" ]; then
  adb shell am start -S -W -n $pkg/.MainActivity --es route vault; sleep 5
  tap "Password"; adb shell input text "smoketest1"; adb shell input keyevent ENTER; sleep 8
  says "The vault is empty" || { echo "the password did not open the vault"; exit 1; }
  b=$(adb shell cat /sdcard/ui.xml | grep -o 'content-desc="More"[^>]*bounds="[^"]*"' | grep -o 'bounds=.*' | grep -o '[0-9]*' | tr '\n' ' '); set -- $b
  adb shell input tap $((($1 + $3) / 2)) $((($2 + $4) / 2)); sleep 2
  tap "Turn on fingerprint"; sleep 1; finger 1; sleep 3
  adb shell am start -S -W -n $pkg/.MainActivity --es route vault; sleep 5
  says "The vault is empty" && { echo "the vault opened by itself"; exit 1; }
  adb exec-out screencap -p > screens/release/fp-4.png
  finger 1; sleep 4
  says "The vault is empty" || { echo "the fingerprint did not open the vault"; adb shell cat /sdcard/ui.xml | grep -o 'text="[^"]*"' | sort -u; exit 1; }
  echo "fingerprint opened the vault"
fi
adb shell locksettings clear --old 1234 || true
if adb logcat -d -b crash | grep -q $pkg; then adb logcat -d -b crash | tail -60; exit 1; fi
echo "release smoke test passed"
