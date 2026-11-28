# Essai 1.14.0 sur télé : l'accueil reste normal, pas de robot, Ma Maison pas proposée comme accueil
py() { python3 ../.github/essai-accueil/pilote.py "$@"; }
cat > v114-prefs.xml <<'X'
<?xml version='1.0' encoding='utf-8' standalone='yes' ?>
<map>
    <string name="passerelle_manuelle">10.0.2.2</string>
    <boolean name="youpub_tv_propose" value="true" />
</map>
X
adb push v114-prefs.xml /data/local/tmp/v114-prefs.xml
adb shell am force-stop fr.hadesdray.mamaison
adb shell "run-as fr.hadesdray.mamaison sh -c 'mkdir -p shared_prefs && cp /data/local/tmp/v114-prefs.xml shared_prefs/maison.xml'"
adb logcat -c
adb shell am start -n fr.hadesdray.mamaison/.MainActivity >/dev/null; sleep 14
py cap:t01-accueil
adb shell "dumpsys package fr.hadesdray.mamaison | grep -c AiguillageAccueil" > alias.txt
adb shell "cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME" > accueils.txt 2>&1
py "aller:Réglages" touche:23 dormir:3 cap:t02-reglages
py "aller:Régler la tablette de salon" touche:23 dormir:3 cap:t03-salon
py retour dormir:2 retour dormir:2
adb logcat -d | grep -c "FATAL" > fatal.txt || true
