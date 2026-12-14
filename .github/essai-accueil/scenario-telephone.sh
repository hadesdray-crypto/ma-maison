# Essai 1.17.0 (téléphone) : veille (automatismes, alertes), pièces, automatismes, alertes, cadres, visuels finis
py() { python3 ../.github/essai-accueil/pilote.py "$@"; }
prefs() { . ../.github/essai-accueil/prefs.sh; }
adb logcat -c
AUTOS='[{"id":"a1","actif":true,"decl":{"t":"app_off","ref":"light.lampe_salon","nom":"Lampe salon"},"act":{"t":"allumer","ref":"switch.prise_bureau","nom":"Prise bureau"}},{"id":"a2","actif":true,"decl":{"t":"part"},"act":{"t":"notifier"}},{"id":"a3","actif":true,"decl":{"t":"arrive"},"act":{"t":"ambiance","ref":"scene.soiree","nom":"Soirée cinéma"}}]'
AUTOS=$(printf '%s' "$AUTOS" | sed 's/"/\&quot;/g')
XML="    <string name=\"moteur_adresse\">http://10.0.2.2:8123</string>
    <string name=\"moteur_jeton\">essai</string>
    <boolean name=\"veille_rapide\" value=\"true\" />
    <string name=\"wifi_maison_prefixe\">10.0.2</string>
    <string name=\"wifi_maison_nom\">AndroidWifi</string>
    <boolean name=\"alerte|app:light.lampe_cuisine\" value=\"true\" />
    <string name=\"piece|switch.prise_bureau\">bureau</string>
    <string name=\"automatismes\">$AUTOS</string>"
set -- nuit_prestige "$XML"; prefs "$@"
adb shell am start -n fr.hadesdray.mamaison/.MainActivity >/dev/null; sleep 22
py cap:d-accueil
adb shell dumpsys activity services fr.hadesdray.mamaison | grep -i "Surveillance" | head -3 > service.txt
# --- La veille réagit : la lampe du salon s'éteint -> l'automatisme allume la prise du bureau ---
curl -s "http://127.0.0.1:8123/_etat?id=light.lampe_salon&etat=off" >/dev/null; sleep 10
curl -s http://127.0.0.1:8123/_journal > journal-ha.txt
# --- Alerte : la lampe de la cuisine devient injoignable puis revient ---
curl -s "http://127.0.0.1:8123/_etat?id=light.lampe_cuisine&etat=unavailable" >/dev/null; sleep 9
adb shell dumpsys notification --noredact | grep -i "cuisine" | head -5 > alerte-coupee.txt
curl -s "http://127.0.0.1:8123/_etat?id=light.lampe_cuisine&etat=on" >/dev/null; sleep 9
adb shell dumpsys notification --noredact | grep -i "cuisine" | head -8 > alerte-retour.txt
# --- Je pars / j'arrive : le Wi-Fi du téléphone se coupe puis revient ---
adb shell svc wifi disable; sleep 14
adb shell dumpsys notification --noredact | grep -i "pars de la maison" | head -3 > je-pars.txt
adb shell svc wifi enable; sleep 14
curl -s http://127.0.0.1:8123/_journal > journal-ha-2.txt
# --- Pages ---
py "tapx:Domotique" dormir:3 cap:d-domotique
py "tapx:Pièces" dormir:4 cap:d-pieces "tapx:Bureau" dormir:4 cap:d-piece-bureau
py "long:Prise bureau" dormir:2 cap:d-appui-long "tap:Fermer" dormir:1 retour dormir:2
py "tapx:Salon" dormir:4 cap:d-piece-salon retour dormir:2 retour dormir:2
py "tapx:Automatismes" dormir:3 cap:d-automatismes "tap:Nouvel" dormir:2 cap:d-assistant "tap:Je pars" dormir:2 cap:d-alors "tap:M'envoyer" dormir:3 cap:d-enregistre
py retour dormir:2 "tapx:Alertes" dormir:5 cap:d-alertes retour dormir:2
py "tapx:Lumières" dormir:5 cap:d-lumieres retour dormir:2 "tapx:Cadres" dormir:5 cap:d-cadres retour dormir:2 retour dormir:2
py "tapx:Réglages" dormir:3 cap:d-reglages bas cap:d-reglages-bas
# --- Lecteur : icônes du style ---
set -- nuit_prestige "$XML"; prefs "$@"
adb shell am start -n fr.hadesdray.mamaison/.MainActivity >/dev/null; sleep 20
py "tapx:Vidéos" dormir:14 "tap:Vidéos essai" dormir:5 "tap:Essai japonais" dormir:14
adb shell input tap 540 1000; sleep 2
py cap:d-lecteur
adb shell input tap 540 1000; sleep 1; py cap:d-lecteur-2
py retour dormir:2 retour dormir:2
set -- titane "$XML"; prefs "$@"
adb shell am start -n fr.hadesdray.mamaison/.MainActivity >/dev/null; sleep 20
py "tapx:Domotique" dormir:3 "tapx:Pièces" dormir:4 cap:d-titane-pieces "tapx:Automatismes" dormir:1
set -- vivant "$XML"; prefs "$@"
adb shell am start -n fr.hadesdray.mamaison/.MainActivity >/dev/null; sleep 20
py "tapx:Domotique" dormir:3 "tapx:Automatismes" dormir:3 cap:d-vivant-auto
adb shell dumpsys gfxinfo fr.hadesdray.mamaison | head -30 > fluidite.txt
adb logcat -d | grep -c FATAL > fatal.txt || true
