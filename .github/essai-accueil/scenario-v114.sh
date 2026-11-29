# Essai 1.14.0 : tablette de salon (activation, plein écran, veille, nuit, Applis, robot, bascule accueil Android)
py() { python3 ../.github/essai-accueil/pilote.py "$@"; }
SZ=$(adb shell wm size | grep -o '[0-9]*x[0-9]*' | tail -1); W=${SZ%x*}; H=${SZ#*x}
if [ "$W" -lt "$H" ]; then T=$W; W=$H; H=$T; fi   # le mode salon bloque le paysage
DENS=$(adb shell wm density | grep -o '[0-9]*' | tail -1)
focus() { adb shell dumpsys window | grep -E "mCurrentFocus" | head -1; }
prefs() {  # $1 = lignes supplémentaires
cat > v114-prefs.xml <<X
<?xml version='1.0' encoding='utf-8' standalone='yes' ?>
<map>
    <string name="passerelle_manuelle">10.0.2.2</string>
    <string name="maj_adresse_essai">http://10.0.2.2:8790/fichier?chemin=/tmp/pc/videos/version-essai.json</string>
    <boolean name="youpub_tv_propose" value="true" />
    <int name="maj_verifiee_x" value="0" />
$1
</map>
X
adb push v114-prefs.xml /data/local/tmp/v114-prefs.xml
adb shell am force-stop fr.hadesdray.mamaison
adb shell "run-as fr.hadesdray.mamaison sh -c 'mkdir -p shared_prefs && cp /data/local/tmp/v114-prefs.xml shared_prefs/maison.xml'"
}
# la version « 9.9.9 » proposée au départ est écartée par un « Plus tard »
adb shell settings put secure immersive_mode_confirmations confirmed
adb shell settings put system accelerometer_rotation 0; adb shell settings put system user_rotation 0
prefs '    <int name="salon_veille_s" value="25" />
    <int name="salon_heure_essai" value="12" />'
adb logcat -c
adb shell am start -n fr.hadesdray.mamaison/.MainActivity; sleep 15
py "tap:Plus tard" dormir:2 cap:s01-accueil-normal
# --- activation ---
py "tapx:Réglages" dormir:3 "tapx:Régler la tablette de salon" dormir:3 cap:s02-salon-desactive
py "tap:Tablette de salon : désactivée" dormir:3 cap:s03-salon-active
adb shell dumpsys package fr.hadesdray.mamaison | grep -c "AiguillageAccueil" > alias.txt
adb shell "dumpsys package fr.hadesdray.mamaison | grep -i -B1 -A3 'disabledComponents\|enabledComponents'" > alias-etat.txt
adb shell "cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME" > accueils.txt 2>&1
py retour dormir:2 retour dormir:3 cap:s04-accueil-salon
# --- rotation : le sens reste bloqué en paysage ---
adb shell settings put system user_rotation 1; sleep 3; py cap:s05-rotation-1
adb shell settings put system user_rotation 0; sleep 3; py cap:s06-rotation-0
adb shell dumpsys window | grep -E "mCurrentFocus|mRotation|mUserRotation" | head -5 > rotation.txt
# --- tous les menus principaux en mode salon ---
py "tapx:Vidéos" dormir:4 cap:s07-videos retour dormir:2
py "tapx:Jeux" dormir:3 cap:s08-jeux retour dormir:2
py "tapx:Réseau" dormir:6 cap:s09-reseau retour dormir:2
py "tapx:Applis" dormir:6 cap:s10-applis retour dormir:2
py "tapx:Toutes les vidéos" dormir:12 cap:s11-toutes retour dormir:2
# --- veille demandée à la main, puis fermée d'un toucher ---
adb shell am start --activity-single-top -n fr.hadesdray.mamaison/.MainActivity --es ouvrir salon; sleep 3
py "tapx:Voir la veille maintenant" dormir:4 cap:s12-veille
adb shell input tap $((W/2)) $((H/2)); sleep 2; py cap:s13-apres-toucher
# --- veille automatique après 25 secondes sans toucher ---
sleep 45; py cap:s14-veille-auto
adb shell input tap $((W/2)) $((H/2)); sleep 2
# --- robot : un toucher = accueil d'Android ; Accueil renvoie vers Android ; l'icône Ma Maison efface le mode ---
adb shell am start --activity-single-top -n fr.hadesdray.mamaison/.MainActivity --ez retourAccueil true; sleep 4; py cap:s14b-accueil
RX=$(( W - 60*DENS/160 )); RY=$(( H - 70*DENS/160 ))
adb shell input tap $RX $RY; sleep 4; echo "robot $RX $RY ($W x $H)" > robot.txt; py cap:s15-robot; focus > focus-robot.txt
adb shell am start -a android.intent.action.MAIN -c android.intent.category.HOME -n fr.hadesdray.mamaison/.AiguillageAccueil; sleep 3; focus > focus-accueil-android.txt
adb shell "run-as fr.hadesdray.mamaison grep -c mode_android shared_prefs/maison.xml" > mode-android-1.txt
adb shell monkey -p fr.hadesdray.mamaison -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1; sleep 4; focus > focus-icone.txt; py cap:s16-retour-icone
adb shell "run-as fr.hadesdray.mamaison grep -c 'name=\"mode_android\" value=\"true\"' shared_prefs/maison.xml" > mode-android-2.txt
adb shell am start -a android.intent.action.MAIN -c android.intent.category.HOME -n fr.hadesdray.mamaison/.AiguillageAccueil; sleep 3; focus > focus-accueil-ma-maison.txt
# --- nuit : écran noir ---
prefs '    <boolean name="salon" value="true" />
    <int name="salon_veille_s" value="20" />
    <int name="salon_heure_essai" value="3" />'
adb shell am start -n fr.hadesdray.mamaison/.MainActivity; sleep 12; py "tap:Plus tard"
sleep 40; py cap:s17-nuit-noir
adb shell input tap $((W/2)) $((H/2)); sleep 2; py cap:s18-nuit-toucher
# --- désactivation ---
prefs '    <boolean name="salon" value="true" />
    <int name="salon_heure_essai" value="12" />'
adb shell am start -n fr.hadesdray.mamaison/.MainActivity; sleep 10; py "tap:Plus tard"
py "tapx:Réglages" dormir:3 "tapx:Régler la tablette de salon" dormir:3 "tap:Tablette de salon : activée" dormir:3 cap:s19-desactive
adb shell settings put system accelerometer_rotation 1
adb logcat -d -s MaisonLecteur:I > lecteur114.txt 2>&1
adb logcat -d -s MaisonSalon:I > salon.txt 2>&1
adb logcat -d | grep -c "FATAL" > fatal114.txt || true
