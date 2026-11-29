# Essai 1.15.0 : mur d'écrans (rôle chef avec un faux écran, rôle écran en plus avec un faux chef, bascule Rassembler / Séparer)
py() { python3 ../.github/essai-accueil/pilote.py "$@"; }
SZ=$(adb shell wm size | grep -o '[0-9]*x[0-9]*' | tail -1); W=${SZ%x*}; H=${SZ#*x}
if [ "$W" -lt "$H" ]; then T=$W; W=$H; H=$T; fi
prefs() {  # $1 = lignes supplémentaires
cat > v115-prefs.xml <<X
<?xml version='1.0' encoding='utf-8' standalone='yes' ?>
<map>
    <string name="passerelle_manuelle">10.0.2.2</string>
    <boolean name="youpub_tv_propose" value="true" />
$1
</map>
X
adb push v115-prefs.xml /data/local/tmp/v115-prefs.xml
adb shell am force-stop fr.hadesdray.mamaison
adb shell "run-as fr.hadesdray.mamaison sh -c 'mkdir -p shared_prefs && cp /data/local/tmp/v115-prefs.xml shared_prefs/maison.xml'"
}
adb shell settings put secure immersive_mode_confirmations confirmed
adb shell settings put system accelerometer_rotation 0; adb shell settings put system user_rotation 0
# ========== 1) rôle CHEF : un faux écran en plus se branche ==========
prefs '    <string name="mur_role">chef</string>
    <boolean name="salon" value="true" />'
adb logcat -c
adb shell am start -n fr.hadesdray.mamaison/.MainActivity; sleep 12
py "tap:Plus tard" dormir:2 cap:m01-accueil-chef
py "tap:Mur" dormir:3 cap:m02-page-mur bas cap:m03-page-mur-bas
python3 ../.github/essai-accueil/mur_essai.py chef > mur-chef-sortie.txt 2>&1 || true
adb logcat -d -s MaisonMur:I > mur-chef-logcat.txt 2>&1
adb logcat -d | grep -c "FATAL" > fatal115-chef.txt || true
# page Mur d'écrans avec l'écran branché ... (le faux écran est parti : on rouvre la page)
adb shell am start --activity-single-top -n fr.hadesdray.mamaison/.MainActivity --ez retourAccueil true; sleep 3
py "tap:Mur" dormir:3 cap:m04-page-mur-apres
# ========== 2) rôle ÉCRAN EN PLUS : un faux chef commande ==========
prefs '    <string name="mur_role">ecran</string>
    <string name="mur_chef_adresse">10.0.2.2:47920</string>'
adb logcat -c
python3 ../.github/essai-accueil/mur_essai.py ecran > mur-ecran-sortie.txt 2>&1 &
PEC=$!
sleep 2
adb shell am start -n fr.hadesdray.mamaison/.MainActivity
wait $PEC || true
adb logcat -d -s MaisonMur:I > mur-ecran-logcat.txt 2>&1
adb logcat -d | grep -c "FATAL" > fatal115-ecran.txt || true
# redémarrage de l'appli en rôle écran : elle doit directement reprendre le plein écran noir
prefs '    <string name="mur_role">ecran</string>
    <string name="mur_chef_adresse">10.0.2.2:47920</string>'
adb shell am start -n fr.hadesdray.mamaison/.MainActivity; sleep 8
adb shell dumpsys window | grep mCurrentFocus > mur-ecran-redemarrage.txt
# appui long caché (5 s) dans le coin en bas à droite : le menu « Séparer / Quitter ce mode » s'ouvre
adb shell input swipe $((W-40)) $((H-40)) $((W-40)) $((H-40)) 5600; sleep 2
py cap:m05-appui-long
adb shell "run-as fr.hadesdray.mamaison grep mur_ shared_prefs/maison.xml" > mur-prefs-final.txt 2>&1
adb shell settings put system accelerometer_rotation 1
