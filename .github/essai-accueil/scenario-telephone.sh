# Essai 1.16.1 (téléphone) : IA par la passerelle, écran du PC avec souris et clavier, réveil et arrêt, voix, pages intérieures à images
py() { python3 ../.github/essai-accueil/pilote.py "$@"; }
prefs() { . ../.github/essai-accueil/prefs.sh; }
adb logcat -c
set -- nuit_prestige '    <string name="pc_code|10.0.2.2">123456</string>'; prefs "$@"
adb shell am start -n fr.hadesdray.mamaison/.MainActivity >/dev/null; sleep 22
py cap:b-accueil
curl -s http://127.0.0.1:8790/ping > ping.txt
# --- IA : question écrite (le micro n'existe pas sur l'appareil virtuel), réponse de l'IA locale du PC ---
adb shell input tap 540 450; sleep 1
py cap:b-ia-dialogue "saisir:Quelle est la capitale de la France" "tap:Envoyer" dormir:6 cap:b-ia-reponse
# --- Éteindre : confirmation, puis la passerelle de l'essai simule l'arrêt ---
py "tapx:Éteindre" dormir:2 cap:b-eteindre-confirmation "tap:Annuler" dormir:1
# --- Écran du PC : image reçue, clic, clic droit, clavier ---
py "tapx:Écran" dormir:8 cap:b-ecran-pc
adb shell input tap 540 1000; sleep 2
adb shell input swipe 400 900 400 900 900; sleep 2
py cap:b-ecran-code
curl -s http://127.0.0.1:47914/derniere > commandes-pc.txt
py retour dormir:2
# --- Ordinateurs, voix, pages intérieures ---
py "tapx:Tout" dormir:3 "tapx:Ordinateurs" dormir:6 cap:b-ordinateurs retour dormir:2 retour dormir:2
py "tapx:Réglages" dormir:3 "tap:Choisir la voix" dormir:5 cap:b-voix retour dormir:2 cap:b-reglages
py retour dormir:2
set -- titane ""; prefs "$@"
adb shell am start -n fr.hadesdray.mamaison/.MainActivity >/dev/null; sleep 20
py cap:b-titane "tapx:Tout" dormir:3 cap:b-titane-tout retour dormir:2
set -- vivant ""; prefs "$@"
adb shell am start -n fr.hadesdray.mamaison/.MainActivity >/dev/null; sleep 20
py cap:b-vivant bas cap:b-vivant-bas
adb shell dumpsys gfxinfo fr.hadesdray.mamaison | head -30 > fluidite.txt
adb logcat -d | grep -c FATAL > fatal.txt || true
