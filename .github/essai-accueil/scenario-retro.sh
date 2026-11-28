# Essai 1.12.0 : jeux rétro (liste par console, recherche, « Jouer ici » jusqu'à RetroArch) et test de connexion
py() { python3 ../.github/essai-accueil/pilote.py "$@"; }
cacher_clavier() { if adb shell dumpsys input_method | grep -q "mInputShown=true"; then adb shell input keyevent 4; sleep 1; fi; }
cat > retro-prefs.xml <<'X'
<?xml version='1.0' encoding='utf-8' standalone='yes' ?>
<map>
    <string name="passerelle_manuelle">10.0.2.2</string>
    <boolean name="retro_essai" value="true" />
</map>
X
adb push retro-prefs.xml /data/local/tmp/retro-prefs.xml
adb shell am force-stop fr.hadesdray.mamaison
adb shell "run-as fr.hadesdray.mamaison sh -c 'mkdir -p shared_prefs && cp /data/local/tmp/retro-prefs.xml shared_prefs/maison.xml'"
adb shell am start -n fr.hadesdray.mamaison/.MainActivity; sleep 15

# --- page Jeux, tuile Jeux rétro, recherche de la bibliothèque (partage simulé D_fixe/Retro) ---
py tapx:Jeux dormir:3 cap:r01-jeux
py "tap:Jeux rétro" dormir:5 cap:r02-recherche-en-cours
sortie=""
for i in 1 2 3 4 5 6 7 8 9 10 11 12 13 14 15 16 17 18 19 20 21 22 23 24; do
  sortie=$(py cap:r03-biblio)
  case "$sortie" in *" jeux — "*) break;; esac
  sleep 8
done
echo "$sortie"
py bas cap:r04-consoles
py haut
py "tap:Nintendo NES" dormir:3 cap:r05-nes
py retour dormir:2
py "tap:Super Nintendo" dormir:3 cap:r06-snes-jaquette
py retour dormir:2
py "tap:PlayStation Portable" dormir:3 cap:r07-psp-mieux-sur-le-pc
py retour dormir:2

# --- recherche, choix d'un jeu, Jouer ici : copie puis intention RetroArch ---
py haut "saisir:zelda" dormir:2; cacher_clavier; py cap:r08-recherche
py "tap:Zelda Libre" dormir:2 cap:r09-choix
py "tapx:Jouer ici" dormir:8 cap:r10-apres-jouer-ici
py "tap:Plus tard" dormir:2
adb shell "ls -la /sdcard/Android/data/fr.hadesdray.mamaison/cache/retro /sdcard/Download/MaMaisonRetro 2>&1" > copie.txt
adb logcat -d -s MaisonRetro:I > retro.txt 2>&1

# --- Jouer sur le PC : proposition de test, test de connexion, verdict ---
py "tap:Zelda Libre" dormir:2 "tapx:Jouer sur le PC" dormir:2 cap:r11-propose-test
py "tapx:Tester" dormir:30
for i in 1 2 3 4 5 6 7 8 9 10; do
  sortie=$(py cap:r12-verdict)
  case "$sortie" in *"Bon pour jouer"*|*"Jouable en qualité réduite"*|*"Trop faible"*) break;; esac
  sleep 6
done
echo "$sortie"
py bas cap:r13-reglages
py "tap:Continuer vers Moonlight" dormir:2 cap:r14-moonlight
py "tap:Plus tard" dormir:2
py retour dormir:2
py retour dormir:2
py "tap:Tester la connexion" dormir:3 cap:r15-page-test
py "tap:Historique des tests" dormir:3 cap:r16-historique
py "tap:Tri" dormir:2 cap:r17-historique-tri
adb logcat -d -s MaisonRetro:I MaisonConnexion:I > retro.txt 2>&1
adb logcat -d | grep -c "FATAL" > fatal.txt || true
