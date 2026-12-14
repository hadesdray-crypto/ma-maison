# Écrit les réglages de l'essai : $1 = style (nuit_prestige, titane, vivant, nuit), le reste en variables d'environnement
cat > v116-prefs.xml <<X
<?xml version='1.0' encoding='utf-8' standalone='yes' ?>
<map>
    <string name="passerelle_manuelle">10.0.2.2</string>
    <string name="theme">$1</string>
    <string name="meteo_lat">48.85</string>
    <string name="meteo_lon">2.35</string>
    <string name="meteo_ville">Paris</string>
    <boolean name="acces_demandes" value="true" />
    <boolean name="youpub_tv_propose" value="true" />
$2
</map>
X
adb push v116-prefs.xml /data/local/tmp/v116-prefs.xml >/dev/null
adb shell am force-stop fr.hadesdray.mamaison
adb shell "run-as fr.hadesdray.mamaison sh -c 'mkdir -p shared_prefs && cp /data/local/tmp/v116-prefs.xml shared_prefs/maison.xml'"
