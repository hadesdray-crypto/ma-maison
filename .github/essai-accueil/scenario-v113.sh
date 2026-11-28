# Essai 1.13.0 : lecteur complet, Toutes les vidéos, noms des supports, mises à jour proposées
py() { python3 ../.github/essai-accueil/pilote.py "$@"; }
dpt() { adb shell input tap $(( $1 * DENS / 160 )) $(( $2 * DENS / 160 )); sleep 1; }
cacher_clavier() { if adb shell dumpsys input_method | grep -q "mInputShown=true"; then adb shell input keyevent 4; sleep 1; fi; }
SZ=$(adb shell wm size | grep -o '[0-9]*x[0-9]*' | tail -1); W=${SZ%x*}; H=${SZ#*x}
DENS=$(adb shell wm density | grep -o '[0-9]*' | tail -1)
cat > v113-prefs.xml <<'X'
<?xml version='1.0' encoding='utf-8' standalone='yes' ?>
<map>
    <string name="passerelle_manuelle">10.0.2.2</string>
    <string name="maj_adresse_essai">http://10.0.2.2:8790/fichier?chemin=/tmp/pc/videos/version-essai.json</string>
</map>
X
adb push v113-prefs.xml /data/local/tmp/v113-prefs.xml
adb shell am force-stop fr.hadesdray.mamaison
adb shell "run-as fr.hadesdray.mamaison sh -c 'mkdir -p shared_prefs && cp /data/local/tmp/v113-prefs.xml shared_prefs/maison.xml && rm -f shared_prefs/reprises.xml'"
adb logcat -c
adb shell am start -n fr.hadesdray.mamaison/.MainActivity; sleep 15

# --- 1. mise à jour proposée toute seule, bandeau sur l'accueil ---
py cap:m01-proposition
py "tap:Plus tard" dormir:2 cap:m02-accueil-bandeau
py "tap:Mise à jour 9.9.9" dormir:2 cap:m03-proposition-2
py "tap:Plus tard" dormir:2
adb shell dumpsys jobscheduler | grep -c "fr.hadesdray.mamaison/.MajJob" > job.txt || true

# --- 2. Réglages : page Mises à jour, puis Noms des supports ---
py "tapx:Réglages" dormir:3 "tapx:Mises à jour" dormir:3 cap:m04-page-maj
py retour dormir:2 "tapx:Noms des supports" dormir:8 cap:m05-noms
py "tap:Ce PC" dormir:2 "saisir:PC du salon"; cacher_clavier; py "tapx:Valider" dormir:2 cap:m06-renomme
py retour dormir:2 retour dormir:2

# --- 3. Toutes les vidéos : recherche, tri, support, liste des supports ---
py "tapx:Toutes les vidéos" dormir:20 cap:m07-toutes
py "saisir:japonais"; cacher_clavier; py cap:m08-recherche
py "tap:Tri" dormir:2 cap:m09-tri
py "tap:Support" dormir:2 cap:m10-support
py "tap:Voir les supports" dormir:2 cap:m11-supports "tap:Fermer" dormir:1

# --- 4. Lecteur (ExoPlayer) : commandes, glissements, réglages, minuterie, verrouillage ---
# boutons du haut touchés par leur place (en dp) : -30 s (42,104) -10 s (108,104) +10 s (174,104) +30 s (240,104) Minuterie (55,154) Verrouiller (151,154)
py "tap:Essai japonais" dormir:14
adb shell input tap $((W/2)) $((H/2)); sleep 1
py cap:p01-commandes
dpt 240 104; dpt 240 104; dpt 108 104
py cap:p02-sauts
adb shell input swipe $((W/4)) $((H/2+120)) $((W/4)) $((H/2-120)) 500; sleep 1
adb shell input swipe $((W*3/4)) $((H/2+120)) $((W*3/4)) $((H/2-120)) 500; sleep 1
adb shell input keyevent 82; sleep 2; py cap:p03-reglages
py "tap:Épisode suivant" dormir:1 cap:p04-suite-non "tap:Épisode suivant" dormir:1 cap:p05-suite-oui
py "tap:Minuterie de mise en veille" dormir:2 cap:p06-minuterie "tap:Dans 15 minutes" dormir:2
adb shell input keyevent 82; sleep 2; py cap:p07-minuterie-reglee
py "tap:Minuterie de mise en veille" dormir:2 "tapx:Aucune" dormir:2
adb shell input tap $((W/2)) $((H/2)); sleep 1
dpt 151 154; py cap:p08-verrouille
adb shell input tap $((W/2)) $((H/2)); sleep 1; py cap:p09-toucher-verrouille
adb shell input swipe $((W/2)) $((H - 146*DENS/160)) $((W/2)) $((H - 146*DENS/160)) 1500; sleep 2; py cap:p10-deverrouille
adb shell input tap $((W/2)) $((H/2)); sleep 1
dpt 240 104; dpt 240 104
# --- 5. reprise : on quitte, on rouvre la même vidéo ---
py retour dormir:3 cap:p11-liste
py "tap:Essai japonais" dormir:5 cap:p12-reprise
py retour dormir:2

# --- 6. Lecteur de secours (VLC, vieux format) : mêmes commandes ---
py effacer "saisir:vlc"; cacher_clavier
py "tap:Essai vlc" dormir:18 cap:v01-vlc
dpt 174 104; dpt 55 154; py cap:v02-vlc-minuterie "tap:Aucune" dormir:1
py retour dormir:1 retour dormir:2

adb logcat -d -s MaisonLecteur:I > lecteur.txt 2>&1
adb logcat -d | grep -c "FATAL" > fatal.txt || true
