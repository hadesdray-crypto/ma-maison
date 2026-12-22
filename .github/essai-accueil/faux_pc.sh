#!/bin/sh
# Faux PC de la maison pour l'essai : dossiers de films, photos et musiques factices.
set -e
P=/tmp/pc
mkdir -p "$P/films/Saison 1" "$P/films/Dessins animés" "$P/videos" "$P/photos" "$P/musique"
i=1; while [ $i -le 600 ]; do n=$(printf "%03d" $i); : > "$P/films/Film $n.mp4"; i=$((i+1)); done
truncate -s 700M "$P/films/Film 001.mp4"; truncate -s 1400M "$P/films/Film 002.mp4"
for n in 1 2 3 4 5 6 7 8; do : > "$P/films/Saison 1/Episode $n.mkv"; done
if [ -s "$1/essai.mp4" ]; then cp "$1/essai.mp4" "$P/videos/Essai.mp4"; else cp .github/essai-accueil/essai.mp4 "$P/videos/Essai.mp4" 2>/dev/null || : > "$P/videos/Essai.mp4"; fi
# Vidéos d'essai du lecteur (langues, sous-titres) fabriquées par le flux
for f in "$1"/Essai*; do [ -f "$f" ] && cp "$f" "$P/videos/"; done
python3 - <<'PY'
import struct, zlib
def png(nom, c):
    l, h = 320, 200
    ligne = b"\x00" + bytes(c) * l
    d = zlib.compress(ligne * h)
    def bloc(t, x): return struct.pack(">I", len(x)) + t + x + struct.pack(">I", zlib.crc32(t + x) & 0xffffffff)
    open(nom, "wb").write(b"\x89PNG\r\n\x1a\n" + bloc(b"IHDR", struct.pack(">IIBBBBB", l, h, 8, 2, 0, 0, 0)) + bloc(b"IDAT", d) + bloc(b"IEND", b""))
png("/tmp/pc/photos/Photo rouge.png", (200, 40, 40)); png("/tmp/pc/photos/Photo verte.png", (40, 180, 80)); png("/tmp/pc/photos/Photo bleue.png", (40, 80, 200))
PY
for n in 1 2 3 4 5; do : > "$P/musique/Chanson $n.mp3"; done
# Essai 1.17.1 : rangement par catégorie, photos par date, musique IA / artistes
mkdir -p "$P/films/Docu nature" "$P/photos/2023" "$P/photos/2024-03" "$P/musique/Musiques faites par l'IA" "$P/musique/Artistes"
for n in 1 2 3; do : > "$P/films/Dessins animés/Dessin $n.mp4"; : > "$P/films/Docu nature/Docu $n.mp4"; done
cp "$P/photos/Photo rouge.png" "$P/photos/2023/Photo A.png"; cp "$P/photos/Photo verte.png" "$P/photos/2024-03/Photo B.png"
for n in 1 2; do : > "$P/musique/Musiques faites par l'IA/Titre IA $n.mp3"; : > "$P/musique/Artistes/Titre artiste $n.mp3"; done
# Essai 1.18.0 : dossier « Mes chansons » rangé sur le PC, et un .zip de chansons
son() { mkdir -p "$(dirname "$2")"; ffmpeg -nostdin -loglevel error -y -f lavfi -i "sine=frequency=$1:duration=25" -c:a libmp3lame -b:a 96k "$2" || true; }
son 300 "$P/musique/0 - Mes chansons/01 - Rap/01 - Titre un.mp3"; son 400 "$P/musique/0 - Mes chansons/01 - Rap/02 - Titre deux.mp3"
son 500 "$P/musique/0 - Mes chansons/02 - Père Noël robot/01 - Électro-swing (essai).mp3"
for g in "01 - Prends-toi une claque - acoustique et reggae" "02 - Prends-toi une claque - mélanges et essais" "05 - La bourse à Rothschild (Je suis chill)" "14 - Musiques sans paroles"; do son 350 "$P/musique/0 - Mes chansons/$g/01 - Rap et rock en alternance (essai raté).mp3"; done
son 600 "/tmp/zip/Mes chansons/03 - Léonie/01 - La préhistoire.mp3"; son 700 "/tmp/zip/Mes chansons/03 - Léonie/02 - Au cirque.mp3"
(cd /tmp/zip && zip -0 -q -r "$1/chansons-essai.zip" "Mes chansons")
cat > "$2/reglages.json" <<J
{"disques_connus":[{"lettre":"Z:","nom":"EMTEC · 1 To"}],
 "videos":[{"nom":"Films essai","chemin":"$P/films"},{"nom":"Vidéos essai","chemin":"$P/videos"},{"nom":"Films du disque externe","chemin":"Z:\\films"}],
 "photos":[{"nom":"Images essai","chemin":"$P/photos"}],
 "musique":[{"nom":"Musique essai","chemin":"$P/musique"}]}
J
# Essai 1.13.0 : fausse liste des versions (une version 9.9.9 « disponible ») servie par la passerelle de l'essai
cat > "$P/videos/version-essai.json" <<J
{"code":99,"nom":"9.9.9","changements":["Essai : une nouvelle version est proposée toute seule."],"apk":"","apk_arm64-v8a":"","apk_armeabi-v7a":""}
J
