# Essai 1.18.0 (téléphone) : Mes chansons — récupération depuis le PC, fichier .zip, lecture, écran éteint, commandes
py() { python3 ../.github/essai-accueil/pilote.py "$@"; }
prefs() { . ../.github/essai-accueil/prefs.sh; }
etat() { echo "== $1"; adb shell dumpsys media_session | grep -E "MesChansons|state=PlaybackState|description=" | head -4; adb shell dumpsys activity services fr.hadesdray.mamaison/.MusiqueService | grep -E "isForeground|foregroundServiceType" ; }
adb logcat -c
adb shell pm grant fr.hadesdray.mamaison android.permission.POST_NOTIFICATIONS || true
adb push chansons-essai.zip "/sdcard/Download/chansons-essai.zip" >/dev/null
# 1. Sans PC : page vide, puis fichier .zip
pkill -f passerelle.js || true
set -- nuit_prestige ""; prefs "$@"
adb shell am start -n fr.hadesdray.mamaison/.MainActivity >/dev/null; sleep 25
py cap:m-accueil "tapx:Musique" dormir:4 cap:m-vide
py "tap:Ajouter des chansons" dormir:6 cap:m-choix "tap:chansons-essai.zip" dormir:8 cap:m-apres-zip
# 2. Lecture
py "tapx:Léonie" dormir:3 "tapx:La préhistoire" dormir:4 cap:m-lecture
etat "lecture"
py "tapx:Suivante" dormir:2 cap:m-suivante "tapx:Pause" dormir:2 cap:m-pause
etat "pause"
py "tapx:Lecture" dormir:1
# 3. Appli en arrière-plan puis écran éteint : la musique continue et passe à la suivante
adb shell input keyevent 3; sleep 3; etat "arrière-plan"
adb shell cmd statusbar expand-notifications; sleep 3; adb shell screencap -p /sdcard/n.png; adb pull /sdcard/n.png m-notification.png >/dev/null; adb shell cmd statusbar collapse
adb shell input keyevent 223; sleep 5; etat "écran éteint"
adb shell input keyevent 88; sleep 3; etat "écran éteint, bouton précédent des écouteurs"
sleep 28; etat "écran éteint, après la fin de la chanson"
adb shell input keyevent 224; adb shell wm dismiss-keyguard; sleep 2
# 4. Avec le PC : les chansons rangées arrivent toutes seules, sans doublon
(cd .. && PASSERELLE_FAUX=1 nohup node passerelle/passerelle.js > sortie/faux-pc2.log 2>&1 &)
sleep 4
adb shell am force-stop fr.hadesdray.mamaison
adb shell am start -n fr.hadesdray.mamaison/.MainActivity >/dev/null; sleep 25
py "tapx:Musique" dormir:12 cap:m-apres-pc "tap:Récupérer mes chansons" dormir:25 cap:m-deja-tout
adb shell "find /sdcard/Android/data/fr.hadesdray.mamaison/files/chansons -type f" > chansons-sur-appareil.txt 2>&1
py haut "tapx:Écouter au hasard" dormir:3 cap:m-hasard "tapx:Arrêter" dormir:2 cap:m-arret
etat "arrêt"
py "tap:Musiques des PC" dormir:12 cap:m-pc
# 5. Autres styles
for st in titane vivant; do
  set -- $st ""; prefs "$@"
  adb shell am start -n fr.hadesdray.mamaison/.MainActivity >/dev/null; sleep 25
  py cap:m-accueil-$st "tapx:Musique" dormir:5 cap:m-musique-$st
done
adb logcat -d | grep -c "FATAL" > fatal.txt || true
