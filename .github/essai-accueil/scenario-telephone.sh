# Essai 1.18.0 (téléphone), 2e passage : noms longs, enchaînement écran éteint, boutons des écouteurs
py() { python3 ../.github/essai-accueil/pilote.py "$@"; }
prefs() { . ../.github/essai-accueil/prefs.sh; }
etat() { echo "== $1"; adb shell dumpsys media_session | grep -E "state=PlaybackState|description=" | head -2; }
adb logcat -c
adb shell settings put global hide_error_dialogs 1
adb shell am broadcast -a android.intent.action.CLOSE_SYSTEM_DIALOGS >/dev/null 2>&1 || true
py "tap1:Wait" dormir:20
adb shell pm grant fr.hadesdray.mamaison android.permission.POST_NOTIFICATIONS || true
set -- nuit_prestige ""; prefs "$@"
adb shell am start -n fr.hadesdray.mamaison/.MainActivity >/dev/null; sleep 25
py "tapx:Musique" dormir:15 cap:m-noms bas cap:m-noms-bas haut "tapx:Rap" dormir:3 "tapx:Titre un" dormir:1
etat "chanson 1"
adb shell input keyevent 223; sleep 26; etat "écran éteint : doit être passé à Titre deux"
adb shell cmd media_session dispatch previous; sleep 2; etat "bouton précédent"
adb shell cmd media_session dispatch pause; sleep 2; etat "bouton pause"
adb shell cmd media_session dispatch play; sleep 2; etat "bouton lecture"
adb shell cmd media_session dispatch next; sleep 2; etat "bouton suivant"
sleep 30; etat "fin de la liste"
adb shell cmd media_session dispatch play; sleep 2; etat "relance après la fin"
adb logcat -d | grep -c "FATAL" > fatal.txt || true
