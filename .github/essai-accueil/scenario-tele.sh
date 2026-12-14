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
adb logcat -d | grep -c FATAL > fatal.txt || true
