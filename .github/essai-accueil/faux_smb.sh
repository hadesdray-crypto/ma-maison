#!/bin/sh
# Essai 1.12.0 : faux PC fixe avec partages Windows simulés (samba) et jeux rétro factices.
# D_fixe/Retro/roms/<console>/ (organisation RetroBat) et C_fixe/Emulation/ROMs/gb ; fichiers factices (aucun jeu réel).
set -e
D=/tmp/pcd; C=/tmp/pcc
for c in nes snes megadrive gba gb psx psp n64; do mkdir -p "$D/Retro/roms/$c"; done
mkdir -p "$D/Retro/roms/snes/images" "$C/Emulation/ROMs/gb" "$C/Documents" "$D/Musique"
rom() { head -c "$2" /dev/urandom > "$1"; }
rom "$D/Retro/roms/nes/Super Mario Test (Europe) [!].nes" 6291456
rom "$D/Retro/roms/nes/Zelda Libre (USA).nes" 786432
rom "$D/Retro/roms/nes/Tetris Clone, The (World).nes" 262144
rom "$D/Retro/roms/snes/Space Demo (Europe) (Rev 1).sfc" 1048576
rom "$D/Retro/roms/snes/Kart Libre (France).smc" 2097152
rom "$D/Retro/roms/megadrive/Sonic Libre (Europe).md" 1048576
rom "$D/Retro/roms/gba/Advance Test (France).gba" 4194304
rom "$D/Retro/roms/gb/Gameboy Hello (World).gb" 65536
rom "$D/Retro/roms/psx/Station Demo (France) (Disc 1).bin" 3145728
printf 'FILE "Station Demo (France) (Disc 1).bin" BINARY\n  TRACK 01 MODE2/2352\n    INDEX 01 00:00:00\n' > "$D/Retro/roms/psx/Station Demo (France) (Disc 1).cue"
rom "$D/Retro/roms/psp/Portable Test (Europe).iso" 2097152
rom "$D/Retro/roms/n64/Sixty Four (USA).z64" 1048576
rom "$C/Emulation/ROMs/gb/Pocket Libre (Europe).gb" 65536
: > "$D/Retro/roms/nes/Leave.txt"
python3 - <<'PY'
import struct, zlib
def png(nom, c):
    l, h = 160, 220
    d = zlib.compress((b"\x00" + bytes(c) * l) * h)
    def bloc(t, x): return struct.pack(">I", len(x)) + t + x + struct.pack(">I", zlib.crc32(t + x) & 0xffffffff)
    open(nom, "wb").write(b"\x89PNG\r\n\x1a\n" + bloc(b"IHDR", struct.pack(">IIBBBBB", l, h, 8, 2, 0, 0, 0)) + bloc(b"IDAT", d) + bloc(b"IEND", b""))
png("/tmp/pcd/Retro/roms/snes/images/space.png", (30, 60, 200))
open("/tmp/pcd/Retro/roms/snes/gamelist.xml", "w", encoding="utf-8").write("""<?xml version="1.0"?>
<gameList>
  <game><path>./Space Demo (Europe) (Rev 1).sfc</path><name>Space Demo Deluxe</name><image>./images/space.png</image><desc>Un petit jeu de vaisseaux pour l'essai.</desc></game>
</gameList>
""")
PY
echo "Fichier Documents" > "$C/Documents/note.txt"
chmod -R a+rX "$D" "$C"
sudo DEBIAN_FRONTEND=noninteractive apt-get -qq install -y samba smbclient >/dev/null
sudo tee /etc/samba/smb.conf >/dev/null <<CONF
[global]
   workgroup = WORKGROUP
   server role = standalone server
   map to guest = Bad User
   server min protocol = SMB2
   disable netbios = yes
   smb ports = 445
   log file = /tmp/samba-%m.log
[D_fixe]
   path = $D
   guest ok = yes
   read only = yes
[C_fixe]
   path = $C
   guest ok = yes
   read only = yes
CONF
sudo testparm -s >/dev/null 2>&1 || true
sudo systemctl restart smbd || sudo smbd -D
sleep 3
smbclient -L //127.0.0.1 -N -m SMB3 2>&1 | head -12 || true
smbclient //127.0.0.1/D_fixe -N -m SMB3 -c 'cd Retro/roms; ls' 2>&1 | head -12 || true
