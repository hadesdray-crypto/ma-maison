# Essai RÉEL de mise à jour sur l'émulateur : version précédente (code 8) installée, version d'essai (code 10) publiée sur un faux serveur
# (adresse d'essai de la liste des versions), détection, téléchargement avec coupure et reprise, somme sha256, bouton plein écran, installation.
AV=${1:-161}   # version de départ : 161 = 1.6.1 (code 10), 162 = 1.6.2 (code 11) ; arrivée : 1.7.0 (code 12)
case $AV in 161) CAV=10;; *) CAV=11;; esac
S="-$AV"
PKG=fr.hadesdray.entiti
R=maj-resultat$S.txt
: > $R
note() { echo "$1" | tee -a $R; }
vc() { adb shell dumpsys package $PKG | grep -m1 versionCode | sed 's/ *versionCode=\([0-9]*\).*/\1/' | tr -d '\r'; }
adb uninstall $PKG > /dev/null 2>&1 || true
adb install -r essai-precedent-$AV-x86_64.apk > maj-install-n1$S.txt 2>&1
note "installee avant : code $(vc)"
for P in RECORD_AUDIO POST_NOTIFICATIONS; do adb shell pm grant $PKG android.permission.$P || true; done
adb shell appops set $PKG REQUEST_INSTALL_PACKAGES allow || true
# Android 6 : réglage global « sources inconnues » (sur une vraie tablette, c'est l'utilisateur qui l'autorise une fois)
adb shell settings put secure install_non_market_apps 1 || true
mkdir -p srv; cp essai-x86_64.apk srv/entiti-essai.apk
TAILLE=$(stat -c %s srv/entiti-essai.apk); SHA=$(sha256sum srv/entiti-essai.apk | cut -d' ' -f1)
# la liste propose un fichier par architecture : l'appareil virtuel (x86_64) doit prendre « apk_x86_64 » ; les autres entrées sont des leurres
# (introuvables : s'ils étaient choisis, le téléchargement échouerait) -- preuve que l'appli choisit le bon fichier
json() { cat > srv/entiti-version.json <<X
{"code": 12, "nom": "1.7.0", "apk": "http://10.0.2.2:8801/leurre-commun.apk", "taille": 111, "sha256": "1111111111111111111111111111111111111111111111111111111111111111",
 "apk_arm64-v8a": "http://10.0.2.2:8801/leurre-arm64.apk", "taille_arm64-v8a": 222, "sha256_arm64-v8a": "2222222222222222222222222222222222222222222222222222222222222222",
 "apk_armeabi-v7a": "http://10.0.2.2:8801/leurre-arm32.apk", "taille_armeabi-v7a": 333, "sha256_armeabi-v7a": "3333333333333333333333333333333333333333333333333333333333333333",
 "apk_x86_64": "http://10.0.2.2:8801/entiti-essai.apk", "taille_x86_64": $TAILLE, "sha256_x86_64": "$1", "changements": ["essai"]}
X
}
prefs() {
cat > entiti-prefs.xml <<X
<?xml version='1.0' encoding='utf-8' standalone='yes' ?>
<map>
    <boolean name="mur_v12" value="true" />
    <boolean name="mur_v151" value="true" />
    <boolean name="mur_aucun" value="true" />
    <string name="mur_role"></string>
    <string name="maj_adresse_essai">http://10.0.2.2:8801/entiti-version.json</string>
</map>
X
adb push entiti-prefs.xml /data/local/tmp/entiti-prefs.xml > /dev/null
adb shell am force-stop $PKG
adb shell "run-as $PKG sh -c 'mkdir -p shared_prefs && cp /data/local/tmp/entiti-prefs.xml shared_prefs/entiti.xml && rm -rf cache/maj'"
}
attend_log() { # $1 motif, $2 secondes
  for i in $(seq 1 $2); do adb logcat -d -s EntitiMaj:I | grep -q "$1" && return 0; sleep 1; done; return 1
}
ui_tap() { # touche le premier élément dont le texte correspond ($1)
  adb shell uiautomator dump /sdcard/ui.xml > /dev/null 2>&1; adb pull /sdcard/ui.xml ui.xml > /dev/null 2>&1
  XY=$(python3 -I - "$1" <<'P'
import re, sys
x = open('ui.xml', encoding='utf-8').read()
for m in re.finditer(r'<node[^>]*>', x):
    n = m.group(0); t = re.search(r' text="([^"]*)"', n); b = re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', n)
    if t and b and re.search(sys.argv[1], t.group(1), re.I):
        a = list(map(int, b.groups())); print((a[0] + a[2]) // 2, (a[1] + a[3]) // 2); break
P
)
  [ -n "$XY" ] && adb shell input tap $XY && return 0
  return 1
}
# ---- serveur ----
nohup python3 ../.github/essai-entiti/maj_serveur.py 8801 srv > maj-serveur-sortie$S.txt 2>&1 &
sleep 2
# ---- 1) liste avec une MAUVAISE somme : le fichier doit être refusé ----
json 0000000000000000000000000000000000000000000000000000000000000000
prefs; adb logcat -c
adb shell am start -n $PKG/.MainActivity --es murEssai maj; sleep 3
if attend_log "nouvelle version 1.7.0" 40; then note "OK detection : nouvelle version reperee (code 12 > $CAV)"; else note "ECHEC detection"; fi
if attend_log "choix du fichier : apk_x86_64" 5; then note "OK choix de l'architecture : l'appli a pris le fichier apk_x86_64 (et non arm64, arm32 ou commun) : $(adb logcat -d -s EntitiMaj:I | grep -m1 'choix du fichier' | sed 's/.*choix/choix/')"; else note "ECHEC choix de l'architecture : $(adb logcat -d -s EntitiMaj:I | grep -m1 'choix du fichier')"; fi
if attend_log "somme sha256 incorrecte" 90; then note "OK somme incorrecte refusee"; else note "ECHEC la mauvaise somme n'a pas ete refusee"; fi
adb logcat -d -s EntitiMaj:I > maj-log-1$S.txt
adb shell "run-as $PKG ls cache/maj" > maj-fichiers-1$S.txt 2>&1
# ---- 2) bonne somme, première réponse coupée : reprise attendue ----
pkill -f maj_serveur.py; sleep 1
json $SHA
COUPE=1 nohup python3 ../.github/essai-entiti/maj_serveur.py 8801 srv > maj-serveur-sortie2$S.txt 2>&1 &
sleep 2
prefs; adb logcat -c
adb shell am start -n $PKG/.MainActivity --es murEssai maj; sleep 3
if attend_log "essai 1 échoué" 90; then note "OK coupure du telechargement constatee"; else note "ECHEC pas de coupure constatee"; fi
if attend_log "reprise à" 90; then note "OK reprise du telechargement (Range)"; else note "ECHEC pas de reprise"; fi
if attend_log "somme vérifiée" 90; then note "OK taille et sha256 verifies"; else note "ECHEC somme non verifiee"; fi
if attend_log "installation proposée" 30; then note "OK installation proposee"; else note "ECHEC installation non proposee"; fi
adb logcat -d -s EntitiMaj:I > maj-log-2$S.txt
sleep 3
adb shell dumpsys window | grep mCurrentFocus > maj-focus$S.txt
if grep -q InstallerActivity maj-focus$S.txt; then note "OK bouton plein ecran affiche (InstallerActivity au premier plan)"; else note "A VERIFIER bouton plein ecran : $(cat maj-focus$S.txt)"; fi
adb exec-out screencap -p > maj-bouton$S.png
# ---- 3) installation : bouton puis fenêtre d'Android ; sinon adb install ----
ui_tap "Installer la mise" && note "bouton touche" || note "bouton introuvable"
sleep 6
adb exec-out screencap -p > maj-fenetre-android$S.png
for i in 1 2 3 4 5 6; do ui_tap '^(Install|Installer|Update|Mettre à jour|Mise à jour)$' && { note "fenetre d'Android : bouton Installer touche"; break; }; sleep 3; done
for i in $(seq 1 40); do [ "$(vc)" = "12" ] && break; sleep 3; done
if [ "$(vc)" = "12" ]; then note "OK installation par l'interface : code $(vc)"; MODE=interface
else
  note "installation par l'interface non aboutie (code $(vc)) : repli adb install"
  adb exec-out "run-as $PKG cat cache/maj/entiti-12.apk" > maj-recupere$S.apk 2>/dev/null || true
  ls -l maj-recupere$S.apk >> $R 2>&1
  adb install -r maj-recupere$S.apk > maj-install-adb$S.txt 2>&1 || true
  note "adb install : $(cat maj-install-adb$S.txt | tr '\n' ' ')"
  if [ "$(vc)" = "12" ]; then note "OK installation par adb : code $(vc)"; else note "ECHEC installation : code $(vc)"; fi
fi
adb shell dumpsys package $PKG | grep -m2 "versionName\|versionCode" >> $R
pkill -f maj_serveur.py || true
cp maj-serveur.log maj-serveur-journal$S.txt 2>/dev/null || true
rm -f srv/*.apk maj-recupere$S.apk
