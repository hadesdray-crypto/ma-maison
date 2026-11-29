# Essai d'Entiti 1.0.0 : rôle chef avec un faux écran, rôle écran en plus avec un faux chef, bascule Rassembler / Séparer
PKG=fr.hadesdray.entiti
# sur les très vieux Android, la première installation peut se perdre pendant le démarrage : on vérifie et on recommence
for i in 1 2 3 4; do adb shell pm path $PKG | grep -q package && break; sleep 8; adb install -r essai-x86_64.apk > installation-$i.txt 2>&1 || true; done
adb shell pm path $PKG > installation-verifiee.txt
adb shell pm grant $PKG android.permission.RECORD_AUDIO || true
SZ=$(adb shell wm size | grep -o '[0-9]*x[0-9]*' | tail -1); W=${SZ%x*}; H=${SZ#*x}
if [ "$W" -lt "$H" ]; then T=$W; W=$H; H=$T; fi
prefs() {
cat > entiti-prefs.xml <<X
<?xml version='1.0' encoding='utf-8' standalone='yes' ?>
<map>
    <boolean name="mur_v12" value="true" />
    <boolean name="mur_v151" value="true" />
    <string name="passerelle_manuelle">10.0.2.2</string>
$1
</map>
X
adb push entiti-prefs.xml /data/local/tmp/entiti-prefs.xml
adb shell am force-stop $PKG
adb shell "run-as $PKG sh -c 'mkdir -p shared_prefs && cp /data/local/tmp/entiti-prefs.xml shared_prefs/entiti.xml'"
}
adb shell settings put secure immersive_mode_confirmations confirmed
adb shell settings put system accelerometer_rotation 0; adb shell settings put system user_rotation 0
# ===== 1) rôle CHEF =====
prefs '    <string name="mur_role">chef</string>'
adb logcat -c
adb shell am start -n $PKG/.MainActivity; sleep 10
adb exec-out screencap -p > m01-page-chef.png
python3 ../.github/essai-entiti/mur_essai.py chef > mur-chef-sortie.txt 2>&1 || true
adb logcat -d -s MaisonMur:I > mur-chef-logcat.txt 2>&1
adb logcat -d | grep -c "FATAL" > fatal-chef.txt || true
adb shell am start --activity-single-top -n $PKG/.MainActivity; sleep 3
adb exec-out screencap -p > m02-page-chef-apres.png
adb logcat -d -s EntitiFlux:I > flux-chef-seul.txt 2>&1
adb shell settings put system accelerometer_rotation 1
