# Essai 1.13.0 sur télé : Toutes les vidéos et le lecteur s'atteignent à la télécommande
py() { python3 ../.github/essai-accueil/pilote.py "$@"; }
neuf() { adb shell am force-stop fr.hadesdray.mamaison; adb shell am start -n fr.hadesdray.mamaison/.MainActivity >/dev/null; sleep 10; }
cat > v113-prefs.xml <<'X'
<?xml version='1.0' encoding='utf-8' standalone='yes' ?>
<map>
    <string name="passerelle_manuelle">10.0.2.2</string>
    <boolean name="youpub_tv_propose" value="true" />
    <string name="maj_adresse_essai">http://10.0.2.2:8790/fichier?chemin=/tmp/pc/videos/version-essai.json</string>
</map>
X
adb push v113-prefs.xml /data/local/tmp/v113-prefs.xml
adb shell am force-stop fr.hadesdray.mamaison
adb shell "run-as fr.hadesdray.mamaison sh -c 'mkdir -p shared_prefs && cp /data/local/tmp/v113-prefs.xml shared_prefs/maison.xml'"
adb logcat -c
adb shell am start -n fr.hadesdray.mamaison/.MainActivity >/dev/null; sleep 14
py cap:t01-proposition
adb shell input keyevent 4; sleep 2; py cap:t02-accueil
py "aller:Toutes les vidéos" touche:23 dormir:25 cap:t03-toutes
for i in 1 2 3 4 5 6 7 8 9 10 11 12; do f=$(py focus); echo "$f"; case "$f" in *"Essai japonais"*) break;; esac; adb shell input keyevent 20; sleep 1; done
py touche:23 dormir:14 cap:t04-lecture
adb shell input keyevent 82; sleep 2; py cap:t05-menu focus
adb shell input keyevent 4; sleep 2; py retour dormir:2 cap:t06-retour
adb logcat -d -s MaisonLecteur:I > lecteur.txt 2>&1
adb logcat -d | grep -c "FATAL" > fatal.txt || true
