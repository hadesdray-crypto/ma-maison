# Essai à DEUX émulateurs reliés (redirection de ports sur la même machine) : de vraies applis Entiti, un vrai chef et un vrai écran.
set -x
PKG=fr.hadesdray.entiti
A=emulator-5554
B=emulator-5556
SDK=${ANDROID_SDK_ROOT:-$ANDROID_HOME}
API=$(adb -s $A shell getprop ro.build.version.sdk | tr -d '\r')
echo "api $API" > duo-env.txt
# second émulateur : même image système que le premier
yes | "$SDK/cmdline-tools/latest/bin/sdkmanager" --licenses > /dev/null 2>&1 || true
echo no | "$SDK/cmdline-tools/latest/bin/avdmanager" create avd -n second -k "system-images;android-$API;google_apis;x86_64" -d pixel_c --force > avd-second.txt 2>&1 || true
nohup "$SDK/emulator/emulator" -avd second -port 5556 -no-snapshot -no-window -noaudio -no-boot-anim -gpu swiftshader_indirect -memory 1536 > second-emulateur.txt 2>&1 &
adb -s $B wait-for-device
for i in $(seq 1 90); do [ "$(adb -s $B shell getprop sys.boot_completed | tr -d '\r')" = "1" ] && break; sleep 3; done
adb devices > duo-devices.txt
for S in $A $B; do
  adb -s $S install -r essai-x86_64.apk > installation-$S.txt 2>&1 || true
  for P in RECORD_AUDIO ACCESS_FINE_LOCATION ACCESS_COARSE_LOCATION BLUETOOTH_SCAN BLUETOOTH_ADVERTISE BLUETOOTH_CONNECT POST_NOTIFICATIONS; do adb -s $S shell pm grant $PKG android.permission.$P || true; done
  adb -s $S shell settings put secure immersive_mode_confirmations confirmed
done
python3 ../.github/essai-entiti/duo170.py > duo-sortie.txt 2>&1 || true
for S in $A $B; do adb -s $S logcat -d -s MaisonMur:I > logcat-$S.txt 2>&1 || true; adb -s $S logcat -d -s AndroidRuntime:E > plantages-$S.txt 2>&1 || true; done
