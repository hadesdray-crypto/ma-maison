"""Entiti PC : envoie l'écran de cet ordinateur sur le réseau de la maison, pour l'afficher dans Entiti.
Gratuit, sans compte, rien ne sort du réseau local. Fermer la fenêtre arrête le partage."""
import hmac, io, json, os, secrets, socket, sys, threading, time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

PORT_HTTP = 47914   # flux d'images (MJPEG)
PORT_UDP = 47915    # les tablettes demandent « Entiti PC ? » en diffusion
LARGEUR = int(os.environ.get("ENTITI_LARGEUR", "1280"))
QUALITE = int(os.environ.get("ENTITI_QUALITE", "55"))
IPS = float(os.environ.get("ENTITI_IMAGES", "15"))
NOM = os.environ.get("ENTITI_NOM") or socket.gethostname()

# ---------- commande à distance (souris et clavier), réservée au réseau de la maison et protégée par un code d'appairage ----------
DOSSIER_CODE = os.environ.get("ENTITI_DOSSIER") or os.path.join(os.environ.get("APPDATA") or os.path.expanduser("~"), "EntitiPC")
FICHIER_CODE = os.path.join(DOSSIER_CODE, "code-appairage.txt")
FAUX = bool(os.environ.get("ENTITI_FAUX"))
journal = []          # en essai (ENTITI_FAUX) : les dernières commandes reçues, lisibles sur /derniere
echecs = []           # heures des codes faux : 5 erreurs en 60 s bloquent 60 s

def code_appairage():
    """Code à 6 chiffres, créé une seule fois et mémorisé dans un fichier. Renvoie (code, vient_d_etre_cree)."""
    if os.environ.get("ENTITI_CODE"): return os.environ["ENTITI_CODE"], False
    try:
        c = open(FICHIER_CODE, encoding="utf-8").read().strip()
        if c: return c, False
    except OSError: pass
    c = "%06d" % secrets.randbelow(1000000)
    os.makedirs(DOSSIER_CODE, exist_ok=True)
    with open(FICHIER_CODE, "w", encoding="utf-8") as f: f.write(c)
    return c, True

CODE, CODE_NEUF = code_appairage()

def adresse_locale(ip):
    ip = (ip or "").replace("::ffff:", "")
    if ip in ("127.0.0.1", "::1") or ip.startswith("192.168.") or ip.startswith("10.") or ip.startswith("169.254."): return True
    if ip.startswith("172."):
        try: return 16 <= int(ip.split(".")[1]) <= 31
        except ValueError: return False
    return False

TOUCHES = {  # nom -> (code touche Windows, touche « étendue »)
    "entree": (0x0D, False), "retour": (0x08, False), "echap": (0x1B, False), "tab": (0x09, False), "espace": (0x20, False),
    "gauche": (0x25, True), "haut": (0x26, True), "droite": (0x27, True), "bas": (0x28, True),
    "suppr": (0x2E, True), "debut": (0x24, True), "fin": (0x23, True), "pageprec": (0x21, True), "pagesuiv": (0x22, True),
    "windows": (0x5B, True), "f5": (0x74, False), "f11": (0x7A, False), "ctrl": (0x11, False), "alt": (0x12, False), "maj": (0x10, False),
}

class Souris:
    """Souris et clavier de Windows par SendInput (ctypes, rien à installer)."""
    def __init__(self):
        self.ok = False
        if FAUX or os.name != "nt": return
        import ctypes
        from ctypes import wintypes
        self.ct = ctypes
        try: ctypes.windll.user32.SetProcessDPIAware()
        except Exception: pass
        class MOUSEINPUT(ctypes.Structure):
            _fields_ = [("dx", wintypes.LONG), ("dy", wintypes.LONG), ("mouseData", wintypes.DWORD), ("dwFlags", wintypes.DWORD), ("time", wintypes.DWORD), ("dwExtraInfo", ctypes.c_size_t)]
        class KEYBDINPUT(ctypes.Structure):
            _fields_ = [("wVk", wintypes.WORD), ("wScan", wintypes.WORD), ("dwFlags", wintypes.DWORD), ("time", wintypes.DWORD), ("dwExtraInfo", ctypes.c_size_t)]
        class HARDWAREINPUT(ctypes.Structure):
            _fields_ = [("uMsg", wintypes.DWORD), ("wParamL", wintypes.WORD), ("wParamH", wintypes.WORD)]
        class UNION(ctypes.Union):
            _fields_ = [("mi", MOUSEINPUT), ("ki", KEYBDINPUT), ("hi", HARDWAREINPUT)]
        class INPUT(ctypes.Structure):
            _fields_ = [("type", wintypes.DWORD), ("u", UNION)]
        self.MI, self.KI, self.INPUT = MOUSEINPUT, KEYBDINPUT, INPUT
        self.ok = True

    def _envoyer(self, entree):
        self.ct.windll.user32.SendInput(1, self.ct.byref(entree), self.ct.sizeof(self.INPUT))

    def _souris(self, drapeaux, x=0, y=0, donnees=0):
        e = self.INPUT(); e.type = 0
        e.u.mi = self.MI(x, y, donnees & 0xFFFFFFFF, drapeaux, 0, 0)
        self._envoyer(e)

    def _clavier(self, vk=0, scan=0, drapeaux=0):
        e = self.INPUT(); e.type = 1
        e.u.ki = self.KI(vk, scan, drapeaux, 0, 0)
        self._envoyer(e)

    def deplacer(self, fx, fy):
        self._souris(0x0001 | 0x8000, int(max(0.0, min(1.0, fx)) * 65535), int(max(0.0, min(1.0, fy)) * 65535))

    def clic(self, bouton="gauche", double=False):
        bas, haut = (0x0002, 0x0004) if bouton == "gauche" else (0x0008, 0x0010)
        for _ in range(2 if double else 1):
            self._souris(bas); self._souris(haut); time.sleep(0.03)

    def molette(self, pas):
        self._souris(0x0800, 0, 0, int(pas) * 120)

    def touche(self, nom):
        vk, etendue = TOUCHES[nom]
        f = 1 if etendue else 0
        self._clavier(vk, 0, f); self._clavier(vk, 0, f | 2)

    def texte(self, t):
        for ch in t[:500]:
            if ch == "\n": self.touche("entree"); continue
            b = ch.encode("utf-16-le")
            for i in range(0, len(b), 2):
                u = b[i] | (b[i + 1] << 8)
                self._clavier(0, u, 0x0004); self._clavier(0, u, 0x0004 | 0x0002)

souris = Souris()

def appliquer(c):
    """Exécute une commande. Renvoie un texte d'erreur, ou None si tout va bien."""
    a = c.get("action")
    if FAUX: journal.append(c); del journal[:-30]
    if not FAUX and not souris.ok: return "La commande à distance ne marche que sous Windows"
    def pos():
        return float(c.get("x", 0)), float(c.get("y", 0))
    if a == "deplacer":
        if not FAUX: souris.deplacer(*pos())
    elif a in ("clic", "double", "droit"):
        if not FAUX:
            souris.deplacer(*pos()); souris.clic("droit" if a == "droit" else "gauche", a == "double")
    elif a == "molette":
        if not FAUX: souris.molette(int(c.get("pas", 0)))
    elif a == "texte":
        if not FAUX: souris.texte(str(c.get("texte", "")))
    elif a == "touche":
        if str(c.get("touche")) not in TOUCHES: return "Touche inconnue"
        if not FAUX: souris.touche(c["touche"])
    else:
        return "Commande inconnue"
    return None

def capturer():
    """Une image JPEG de l'écran entier (Windows, macOS, Linux avec Pillow)."""
    from PIL import ImageGrab, Image
    if os.environ.get("ENTITI_FAUX"):
        im = Image.new("RGB", (1920, 1080), (int(time.time() * 40) % 255, 90, 160))
    else:
        im = ImageGrab.grab(all_screens=False)
    if im.width > LARGEUR:
        im = im.resize((LARGEUR, max(1, im.height * LARGEUR // im.width)))
    b = io.BytesIO(); im.convert("RGB").save(b, "JPEG", quality=QUALITE); return b.getvalue()

derniere = {"jpg": b"", "n": 0}
verrou = threading.Condition()
spectateurs = [0]

def boucle_capture():
    while True:
        if spectateurs[0] <= 0:      # personne ne regarde : on ne capture rien (le PC reste léger)
            time.sleep(0.3); continue
        t = time.time()
        try: jpg = capturer()
        except Exception as e: print("capture impossible :", e); time.sleep(2); continue
        with verrou: derniere["jpg"] = jpg; derniere["n"] += 1; verrou.notify_all()
        time.sleep(max(0.0, 1.0 / IPS - (time.time() - t)))

class Reponse(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"
    def log_message(self, *a): pass
    def _json(self, code, obj):
        c = json.dumps(obj).encode("utf-8"); self.send_response(code); self.send_header("Content-Type", "application/json; charset=utf-8"); self.send_header("Content-Length", str(len(c))); self.end_headers(); self.wfile.write(c)
    def do_POST(self):
        if not self.path.startswith("/commande"):
            self.send_response(404); self.send_header("Content-Length", "0"); self.end_headers(); return
        n = min(int(self.headers.get("Content-Length") or 0), 65536)
        corps = self.rfile.read(n)
        if not adresse_locale(self.client_address[0]): return self._json(403, {"erreur": "Réseau de la maison uniquement"})
        maintenant = time.time()
        echecs[:] = [t for t in echecs if maintenant - t < 60]
        if len(echecs) >= 5: return self._json(429, {"erreur": "Trop d'essais : attends une minute"})
        try: c = json.loads(corps.decode("utf-8"))
        except Exception: return self._json(400, {"erreur": "Commande illisible"})
        if not hmac.compare_digest(str(c.get("code", "")), CODE):
            echecs.append(maintenant); return self._json(401, {"erreur": "Code d'appairage faux"})
        err = appliquer(c)
        if err: return self._json(400, {"erreur": err})
        self._json(200, {"ok": True})
    def do_GET(self):
        if self.path.startswith("/etat"):
            return self._json(200, {"nom": NOM, "commande": True, "version": 2})
        if FAUX and self.path.startswith("/derniere"):
            return self._json(200, {"commandes": journal})
        if self.path.startswith("/ping"):
            c = ("entiti-pc|" + NOM).encode(); self.send_response(200); self.send_header("Content-Length", str(len(c))); self.end_headers(); self.wfile.write(c); return
        if self.path.startswith("/image"):
            spectateurs[0] += 1
            try:
                with verrou: verrou.wait(3)
                jpg = derniere["jpg"]; self.send_response(200); self.send_header("Content-Type", "image/jpeg"); self.send_header("Content-Length", str(len(jpg))); self.end_headers(); self.wfile.write(jpg)
            finally: spectateurs[0] -= 1
            return
        if self.path.startswith("/flux"):
            self.send_response(200); self.send_header("Content-Type", "multipart/x-mixed-replace; boundary=img"); self.end_headers()
            spectateurs[0] += 1; vu = -1
            try:
                while True:
                    with verrou:
                        while derniere["n"] == vu: verrou.wait(2)
                        vu = derniere["n"]; jpg = derniere["jpg"]
                    self.wfile.write(b"--img\r\nContent-Type: image/jpeg\r\nContent-Length: " + str(len(jpg)).encode() + b"\r\n\r\n" + jpg + b"\r\n"); self.wfile.flush()
            except Exception: pass
            finally: spectateurs[0] -= 1
            return
        self.send_response(404); self.send_header("Content-Length", "0"); self.end_headers()

def repondre_aux_tablettes():
    u = socket.socket(socket.AF_INET, socket.SOCK_DGRAM); u.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1); u.bind(("", PORT_UDP))
    while True:
        d, a = u.recvfrom(256)
        if d.startswith(b"ENTITI-PC?"): u.sendto(("ENTITI-PC!|%d|%s" % (PORT_HTTP, NOM)).encode(), a)

if __name__ == "__main__":
    threading.Thread(target=boucle_capture, daemon=True).start()
    threading.Thread(target=repondre_aux_tablettes, daemon=True).start()
    if CODE_NEUF:
        print("=" * 60); print("CODE D'APPAIRAGE (à taper une seule fois dans Ma Maison) :  %s" % CODE); print("=" * 60)
    else:
        print("Code d'appairage déjà créé : il est dans le fichier %s" % FICHIER_CODE)
    print("Entiti PC partage l'écran de « %s » sur le réseau de la maison (port %d). Ferme cette fenêtre pour arrêter." % (NOM, PORT_HTTP), flush=True)
    ThreadingHTTPServer(("0.0.0.0", PORT_HTTP), Reponse).serve_forever()
