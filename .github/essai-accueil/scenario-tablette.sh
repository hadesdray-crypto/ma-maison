# Essai 1.16.0 : un seul passage rapide sur l'accueil (pas de plantage, rien de coupé)
py() { python3 ../.github/essai-accueil/pilote.py "$@"; }
prefs() { . ../.github/essai-accueil/prefs.sh; }
adb logcat -c
set -- nuit_prestige ""; prefs "$@"
adb shell am start -n fr.hadesdray.mamaison/.MainActivity >/dev/null; sleep 22
py cap:r-accueil bas cap:r-accueil-bas
set -- vivant ""; prefs "$@"
adb shell am start -n fr.hadesdray.mamaison/.MainActivity >/dev/null; sleep 20
py cap:r-vivant
set -- nuit_prestige '    <string name="moteur_adresse">http://10.0.2.2:8123</string>
    <string name="moteur_jeton">essai</string>'; prefs "$@"
adb shell am start -n fr.hadesdray.mamaison/.MainActivity >/dev/null; sleep 20
py "tapx:Domotique" dormir:3 "tapx:Pièces" dormir:4 cap:r-pieces retour dormir:2 "tapx:Automatismes" dormir:3 cap:r-auto "tap:Nouvel" dormir:2 cap:r-assistant
adb logcat -d | grep -c FATAL > fatal.txt || true
