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
# ===== 2) rôle ÉCRAN EN PLUS =====
prefs '    <string name="mur_role">ecran</string>
    <string name="mur_chef_adresse">10.0.2.2:47920</string>'
adb logcat -c
python3 ../.github/essai-entiti/mur_essai.py ecran > mur-ecran-sortie.txt 2>&1 &
PEC=$!
sleep 2
adb shell am start -n $PKG/.MainActivity
wait $PEC || true
adb logcat -d -s MaisonMur:I > mur-ecran-logcat.txt 2>&1
adb logcat -d | grep -c "FATAL" > fatal-ecran.txt || true
# redémarrage en rôle écran : reprise directe du plein écran noir
prefs '    <string name="mur_role">ecran</string>
    <string name="mur_chef_adresse">10.0.2.2:47920</string>'
adb shell am start -n $PKG/.MainActivity; sleep 8
adb shell dumpsys window | grep mCurrentFocus > mur-ecran-redemarrage.txt
adb shell input swipe $((W-40)) $((H-40)) $((W-40)) $((H-40)) 5600; sleep 2
adb exec-out screencap -p > m05-appui-long.png
adb shell "run-as $PKG grep mur_ shared_prefs/entiti.xml" > mur-prefs-final.txt 2>&1
# ===== 3) rôle AUTO : une tablette plus puissante apparaît, disparaît, revient (adresse saisie une seule fois pour l'essai) =====
prefs '    <string name="mur_role">auto</string>
    <int name="mur_score_force" value="500" />
    <string name="mur_pairs_manuels">10.0.2.2:47921</string>'
adb logcat -c
python3 ../.github/essai-entiti/mur_essai.py auto > mur-auto-sortie.txt 2>&1 &
PAU=$!
sleep 1
adb shell am start -n $PKG/.MainActivity
wait $PAU || true
adb logcat -d -s MaisonMur:I > mur-auto-logcat.txt 2>&1
adb logcat -d | grep -c "FATAL" > fatal-auto.txt || true
adb shell settings put system accelerometer_rotation 1
