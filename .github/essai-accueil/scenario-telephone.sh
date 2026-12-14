# Essai 1.16.0 (téléphone) : nouvel accueil dans les trois styles, pages ouvertes depuis l'accueil, choix du style
py() { python3 ../.github/essai-accueil/pilote.py "$@"; }
prefs() { . ../.github/essai-accueil/prefs.sh; }
adb shell settings put secure immersive_mode_confirmations confirmed
adb logcat -c
for T in nuit_prestige titane vivant; do
  set -- "$T" '    <string name="maj_adresse_essai">http://10.0.2.2:8790/fichier?chemin=/tmp/pc/videos/version-essai.json</string>'
  prefs "$@"
  adb shell am start -n fr.hadesdray.mamaison/.MainActivity >/dev/null; sleep 22
  py "tap:Plus tard" dormir:2 cap:a-$T-1 bas cap:a-$T-2 bas cap:a-$T-3 haut
done
# pages ouvertes depuis l'accueil (style Nuit prestige)
set -- nuit_prestige ""; prefs "$@"
adb shell am start -n fr.hadesdray.mamaison/.MainActivity >/dev/null; sleep 20
py "tapx:Domotique" dormir:3 cap:p-domotique retour dormir:2
py "tapx:Photos" dormir:3 cap:p-photos retour dormir:2
py "tapx:Tout" dormir:3 cap:p-tout retour dormir:2
py "tapx:Mises à jour" dormir:3 cap:p-majs retour dormir:2
py "tapx:Réglages" dormir:3 "tap:Changer le visuel" dormir:3 cap:p-apparence "tap:Armure" dormir:3 cap:p-apparence-titane retour dormir:2 cap:p-reglages-titane
py retour dormir:2 cap:p-accueil-titane
# accueil classique : le style « Nuit » d'origine reste choisissable
set -- nuit ""; prefs "$@"
adb shell am start -n fr.hadesdray.mamaison/.MainActivity >/dev/null; sleep 20
py cap:c-nuit-origine
# micro : l'essaim passe à l'écoute (pas de micro sur l'appareil virtuel, on vérifie surtout l'absence de plantage)
set -- nuit_prestige ""; prefs "$@"
adb shell am start -n fr.hadesdray.mamaison/.MainActivity >/dev/null; sleep 20
adb shell pm grant fr.hadesdray.mamaison android.permission.RECORD_AUDIO || true
py "tap:Parler à l'IA" dormir:3 cap:ia-ecoute dormir:4 cap:ia-apres
adb shell dumpsys gfxinfo fr.hadesdray.mamaison | head -30 > fluidite.txt
adb logcat -d | grep -c FATAL > fatal.txt || true
