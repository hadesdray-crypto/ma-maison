# Essai 1.17.1 (téléphone) : état des vidéos, vérification chaque jour, catégories et âges, photos et musique rangées
py() { python3 ../.github/essai-accueil/pilote.py "$@"; }
prefs() { . ../.github/essai-accueil/prefs.sh; }
adb logcat -c
XML="    <boolean name=\"veille_rapide\" value=\"true\" />
    <string name=\"wifi_maison_prefixe\">10.0.2</string>
    <string name=\"wifi_maison_nom\">AndroidWifi</string>"
set -- nuit_prestige "$XML"; prefs "$@"
adb shell am start -n fr.hadesdray.mamaison/.MainActivity >/dev/null; sleep 22
py cap:v-accueil
# --- Catégories et âges dans les dossiers ---
py "tapx:Vidéos" dormir:14 cap:v-videos "tap:Films essai" dormir:6 cap:v-films
py "long:▸  Saison 1" dormir:2 cap:v-appui-long "tap:Catégorie" dormir:2 cap:v-categories "tapx:Action" dormir:2 cap:v-films-2
py "long:▸  Dessins animés" dormir:2 "tap:Âge conseillé" dormir:2 "tap:Moins de 12" dormir:2 cap:v-dessins-age
py "tap:▸  Dessins animés" dormir:5 cap:v-dessins
py retour dormir:2 retour dormir:2
# --- Toutes les vidéos : filtres ---
py "tap:Toutes les vidéos de tous" dormir:35 cap:v-toutes "tapx:Animation" dormir:2 cap:v-filtre-animation
py "tapx:Toutes catégories" dormir:1 "tapx:-12" dormir:2 cap:v-filtre-12
py "long:Dessin 1.mp4" dormir:2 cap:v-appui-long-toutes "tap:Annuler" dormir:1
py retour dormir:2
# --- État des vidéos : contrôle ---
py "tap:État des vidéos" dormir:3 cap:v-etat-vide "tap:Vérifier maintenant" dormir:40 cap:v-etat bas cap:v-etat-bas
adb shell "run-as fr.hadesdray.mamaison cat shared_prefs/maison.xml" > maison-apres.xml
grep -o 'name="verif_[a-z_]*"' maison-apres.xml > verif-prefs.txt || true
# --- Contrôle automatique : une vidéo devient illisible, la vérification de chaque jour la signale ---
adb shell am force-stop fr.hadesdray.mamaison
chmod 000 "/tmp/pc/films/Film 599.mp4"
sed 's/name="verif_derniere" value="[0-9]*"/name="verif_derniere" value="1000"/' maison-apres.xml > maison-vieux.xml
adb push maison-vieux.xml /data/local/tmp/v116-prefs.xml >/dev/null
adb shell "run-as fr.hadesdray.mamaison sh -c 'cp /data/local/tmp/v116-prefs.xml shared_prefs/maison.xml'"
adb shell am start -n fr.hadesdray.mamaison/.MainActivity >/dev/null; sleep 75
adb shell dumpsys notification --noredact | grep -i "ouvre plus\|ouvrent plus\|Film 599" | head -6 > notif-verif.txt
py "tapx:Vidéos" dormir:10 "tap:État des vidéos" dormir:4 cap:v-etat-2 bas cap:v-etat-2-bas
py retour dormir:2 retour dormir:2
# --- Photos et musique rangées par dossier ---
py "tapx:Photos" dormir:10 "tap:Images essai" dormir:5 cap:v-photos
py retour dormir:2 retour dormir:2 "tapx:Musique" dormir:10 "tap:Musique essai" dormir:5 cap:v-musique
adb shell dumpsys gfxinfo fr.hadesdray.mamaison | head -30 > fluidite.txt
adb logcat -d | grep -c FATAL > fatal.txt || true
