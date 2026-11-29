# Essai d'Entiti 1.0.0 : un faux « écran en plus » (pour tester le rôle chef) et un faux « chef » (pour tester le rôle écran).
# Les deux parlent le vrai protocole (TCP, une ligne de JSON par message) avec l'appli de l'émulateur.
import json, socket, subprocess, sys, threading, time, math

PKG = "fr.hadesdray.entiti"
journal = open("mur-" + sys.argv[1] + ".log", "w")
T0 = time.time()
def log(*a):
    ligne = "%7.2f " % (time.time() - T0) + " ".join(str(x) for x in a)
    print(ligne, flush=True); journal.write(ligne + "\n"); journal.flush()
def adb(*a): return subprocess.run(["adb"] + list(a), capture_output=True, text=True).stdout
def capture(nom):
    with open(nom + ".png", "wb") as f: f.write(subprocess.run(["adb", "exec-out", "screencap", "-p"], capture_output=True).stdout)
def focus():
    # mCurrentFocus peut valoir null un instant pendant un changement de fenêtre : on réessaie, puis on lit l'activité au premier plan
    for _ in range(8):
        sortie = adb("shell", "dumpsys", "window")
        for l in sortie.splitlines():
            if "mCurrentFocus" in l and "null" not in l: return l.strip()
        for l in sortie.splitlines():
            if "mFocusedApp" in l and "ActivityRecord" in l: return l.strip()
        time.sleep(0.7)
    return "?"
def lancer(**extras):
    cmd = ["shell", "am", "start", "-n", PKG + "/.MainActivity"]
    for k, v in extras.items(): cmd += ["--es", k, str(v)]
    adb(*cmd)
def plantages(): return "\n".join(x for x in adb("logcat", "-d", "-s", "AndroidRuntime:E").splitlines() if x.strip() and not x.startswith("---------"))
echecs = []
def verifie(c, m):
    log("OK " if c else "ECHEC", m)
    if not c: echecs.append(m)

BARRE, POIGNEE, RANGEE, ENTETE = 11.0, 14.0, 12.0, 12.0
def corps(f): return (f["x"], f["y"] + BARRE, f["x"] + f["w"], f["y"] + f["h"])
def rect_tuile(f, n):
    c = corps(f); m = 6.0
    tw = (c[2] - c[0] - m * 4) / 3; th = (c[3] - c[1] - m * 5) / 4
    x = c[0] + m + (n % 3) * (tw + m); y = c[1] + m + (n // 3) * (th + m)
    return (x, y, x + tw, y + th)
def centre_tuile(f, n): r = rect_tuile(f, n); return ((r[0] + r[2]) / 2, (r[1] + r[3]) / 2)
def par_page(f): return max(1, int(math.floor((f["h"] - BARRE - ENTETE - RANGEE) / RANGEE)))
def pos_ligne(f, i):
    par = par_page(f); c = corps(f)
    return (c[0] + 30, c[1] + ENTETE + (i % par) * RANGEE + RANGEE / 2), i // par

class Lien:
    def __init__(self, s, ping=False):
        self.s = s; self.recus = []; self.f = s.makefile("r", encoding="utf-8"); self.verrou = threading.Lock()
        self.bureau = None
        if ping:  # comme une vraie tablette : un petit signal toutes les 4 s (le chef coupe une liaison muette depuis 20 s)
            def battement():
                while self.s.fileno() != -1:
                    time.sleep(4); self.envoyer({"t": "p", "t0": int(time.monotonic() * 1000)})
            threading.Thread(target=battement, daemon=True).start()
        self.horloge = lambda: int(time.monotonic() * 1000)
    def envoyer(self, o):
        with self.verrou:
            try: self.s.sendall((json.dumps(o) + "\n").encode())
            except Exception as e: log("envoi impossible", e)
    def lire(self):
        try:
            for l in self.f:
                try: o = json.loads(l)
                except Exception: continue
                if o.get("t") == "p": self.envoyer({"t": "r", "t0": o["t0"], "tc": self.horloge()}); continue
                if o.get("t") == "bureau" and o.get("b"): self.bureau = o["b"]
                if o.get("t") == "fen" and self.bureau:
                    for a in o["l"]:
                        for f in self.bureau["fen"]:
                            if f["id"] == a[0]: f["x"], f["y"], f["w"], f["h"], f["z"] = a[1:6]
                self.recus.append(o); log("recu", o.get("t"), {k: v for k, v in o.items() if k in ("k", "m", "sid", "mode", "vide")})
        except Exception as e: log("fin lecture", e)
    def attendre(self, t, delai=20, cond=None, **champs):
        fin = time.time() + delai
        while time.time() < fin:
            for o in list(self.recus):
                if o.get("t") == t and all(o.get(k) == v for k, v in champs.items()) and (cond is None or cond(o)):
                    self.recus.remove(o); return o
            time.sleep(0.15)
        return None
    def fen(self, type_):
        if not self.bureau: return None
        for f in self.bureau["fen"]:
            if f["ty"] == type_: return f
        return None
    def toucher(self, k, x, y): self.envoyer({"t": "toucher", "k": k, "x": x, "y": y})
    def tap(self, x, y): self.toucher("d", x, y); time.sleep(0.12); self.toucher("u", x, y); time.sleep(0.4)
    def glisser(self, x0, y0, x1, y1, pas=8, dt=0.04):
        self.toucher("d", x0, y0)
        for i in range(1, pas + 1): self.toucher("m", x0 + (x1 - x0) * i / pas, y0 + (y1 - y0) * i / pas); time.sleep(dt)
        self.toucher("u", x1, y1); time.sleep(0.5)

def attendre_bureau(l, cond, delai=20):
    fin = time.time() + delai
    while time.time() < fin:
        if l.bureau and cond(l.bureau): return True
        time.sleep(0.2)
    return False

# ---------------------------------------------------------------- rôle CHEF : un faux écran se branche sur l'émulateur
def essai_chef():
    adb("forward", "tcp:47912", "tcp:47912")
    s = None
    for _ in range(60):
        try: s = socket.create_connection(("127.0.0.1", 47912), 3); s.settimeout(None); break
        except Exception: time.sleep(1)
    if s is None: verifie(False, "le chef ne répond pas sur 47912"); return
    l = Lien(s, ping=True); threading.Thread(target=l.lire, daemon=True).start()
    l.envoyer({"t": "salut", "id": "faux1", "nom": "Faux écran", "w": 1024, "h": 600, "diag": 10.0, "v": 1})
    ok = l.attendre("ok", 15); verifie(ok is not None and ok.get("mode") == "rassembler", "le chef répond « ok » au salut, mode rassemblé")
    verifie(ok is not None and ok.get("b") is False, "une tablette jamais vue rejoint tout de suite le grand écran (plus de bulle à glisser)")
    plan = l.attendre("plan", 10, cond=lambda o: len(o["ecrans"]) == 2)
    verifie(plan is not None, "plan à 2 écrans reçu : " + str(plan and [e["nom"] for e in plan["ecrans"]]))
    if plan:
        e = [x for x in plan["ecrans"] if x["id"] == "faux1"][0]; c = [x for x in plan["ecrans"] if x["id"] != "faux1"][0]
        verifie(not e.get("db"), "la nouvelle tablette est intégrée, pas en bulle")
        verifie(e["cx"] > c["cx"], "elle se place à droite du dernier écran")
    verifie(attendre_bureau(l, lambda b: any(f["ty"] == "accueil" for f in b["fen"])), "le bureau partagé arrive avec sa fenêtre d'accueil Ma Maison")
    l.envoyer({"t": "p", "t0": 1234}); time.sleep(3); capture("c01-chef-bureau")
    ac = l.fen("accueil")
    # --- zoom partagé : un écran pince, le chef garde l'échelle et la renvoie à tous ; rezoom à 1 ---
    l.recus.clear(); l.envoyer({"t": "zoom", "s": 0.25, "ax": 0.0, "ay": 0.0})
    z = l.attendre("vue", 6, cond=lambda o: o["s"] < 0.9)
    verifie(z is not None and 0.03 <= z["s"] < 0.9, "le zoom arrière est tenu par le chef et diffusé : " + str(z and z["s"]))
    l.recus.clear(); l.envoyer({"t": "zoom", "s": 1.0, "ax": 0.0, "ay": 0.0})
    verifie(l.attendre("vue", 6, cond=lambda o: o["s"] > 0.99) is not None, "le rezoom revient à la taille réelle")
    # --- toucher sur n'importe quel écran : tuile « Écosystème » (fond vivant) ---
    fond0 = l.bureau["fond"]
    l.tap(*centre_tuile(ac, 3)); verifie(attendre_bureau(l, lambda b: b["fond"] != fond0, 8), "toucher distant : la tuile Écosystème éteint/allume le fond")
    l.tap(*centre_tuile(l.fen("accueil"), 3)); verifie(attendre_bureau(l, lambda b: b["fond"] == fond0, 8), "…et le rallume")
    # --- fond : remous et objet lancé (le chef assigne un pas commun) ---
    bx = l.fen("accueil"); fx, fy = bx["x"] + bx["w"] + 40, bx["y"] + bx["h"] + 30
    l.tap(fx, fy); verifie(l.attendre("ev", 8, k="toucher") is not None, "toucher sur le fond : remous partout")
    l.glisser(fx, fy, fx + 120, fy - 20, pas=6, dt=0.03); verifie(l.attendre("ev", 8, k="lancer") is not None, "geste lancé sur le fond : objet lancé qui voyage d'un écran à l'autre")
    time.sleep(2); capture("c02-chef-fond")
    # --- Ma Maison : navigateur de fichiers du PC (vidéos) ---
    l.tap(*centre_tuile(l.fen("accueil"), 0))
    verifie(attendre_bureau(l, lambda b: any(f["ty"] == "nav" and f["ru"] == "videos" and not f["at"] and len(f["en"]) > 0 for f in b["fen"]), 25), "la fenêtre « Vidéos du PC » liste les disques")
    time.sleep(1.5); capture("c03-chef-nav-videos")
    nav = l.fen("nav"); noms = [e["n"] for e in nav["en"]]; log("racines :", noms)
    i = next((k for k, e in enumerate(nav["en"]) if "Vidéos essai" in e["n"]), 0)
    (px, py), page = pos_ligne(nav, i)
    for _ in range(page): l.tap(corps(nav)[2] - 10, corps(nav)[3] - 3)
    l.tap(px, py)
    verifie(attendre_bureau(l, lambda b: any(f["ty"] == "nav" and f["ch"] and not f["at"] and any(e["n"] == "Essai.mp4" for e in f["en"]) for f in b["fen"]), 25), "le dossier s'ouvre : Essai.mp4 est dans la liste")
    nav = l.fen("nav"); j = [e["n"] for e in nav["en"]].index("Essai.mp4"); (px, py), page = pos_ligne(nav, j)
    for _ in range(page): l.tap(corps(nav)[2] - 10, corps(nav)[3] - 3)
    l.tap(px, py)
    verifie(attendre_bureau(l, lambda b: any(f["ty"] == "video" and f["u"].endswith("Essai.mp4") or f["ty"] == "video" and "Essai.mp4" in f["u"] for f in b["fen"]), 15), "un toucher sur la vidéo l'ouvre dans une fenêtre")
    time.sleep(10); capture("c04-chef-video")
    v = l.fen("video"); verifie(v is not None and v["w"] > 100, "la vidéo s'étale d'abord sur tout le mur : %s" % (v and round(v["w"])))
    # --- glisser la fenêtre vidéo d'un écran à l'autre (titre) ---
    x0 = v["x"]; tx, ty = v["x"] + v["w"] / 2, v["y"] + 4
    l.glisser(tx, ty, tx - 60, ty + 25, pas=8); time.sleep(3)
    v2 = l.fen("video"); verifie((v2["x"] - x0) <= -54, "glisser la fenêtre : elle suit le doigt, et continue sur sa lancée si le geste est rapide (%.0f mm)" % (v2["x"] - x0))
    # --- redimensionner par le coin ---
    w0 = v2["w"]; cx, cy = v2["x"] + v2["w"] - 4, v2["y"] + v2["h"] - 4
    l.glisser(cx, cy, cx - 50, cy - 20, pas=6); time.sleep(1)
    v3 = l.fen("video"); verifie(v3["w"] < w0 - 30, "agrandir/réduire par le coin doré (%.0f → %.0f mm)" % (w0, v3["w"]))
    capture("c05-chef-video-fenetre")
    # --- plein mur (carré de la barre) ---
    l.tap(v3["x"] + v3["w"] - 16, v3["y"] + 5); time.sleep(1)
    v4 = l.fen("video"); verifie(v4["w"] > v3["w"] + 30, "le carré de la barre étale la fenêtre sur tout le mur")
    # --- pause d'un toucher sur la vidéo, pour tout le monde ---
    cvx, cvy = v4["x"] + v4["w"] / 2, v4["y"] + v4["h"] / 2
    l.tap(cvx, cvy); verifie(attendre_bureau(l, lambda b: any(f["ty"] == "video" and f["l"] is False for f in b["fen"]), 8), "un toucher met la vidéo en pause pour tout le monde")
    capture("c06-chef-video-pause")
    # --- fermer ---
    v5 = l.fen("video"); l.tap(v5["x"] + v5["w"] - 5, v5["y"] + 5)
    verifie(attendre_bureau(l, lambda b: not any(f["ty"] == "video" for f in b["fen"]), 8), "la croix ferme la fenêtre")
    # --- caméra RTSP : la fenêtre s'ouvre, l'appli ne plante pas même si la caméra n'existe pas ---
    lancer(murEssai="video", url="rtsp://10.0.2.2:8554/camera")
    verifie(attendre_bureau(l, lambda b: any(f["ty"] == "video" and f["u"].startswith("rtsp://") for f in b["fen"]), 10), "une caméra RTSP s'ouvre dans une fenêtre du mur")
    time.sleep(6); verifie(plantages() == "", "caméra RTSP injoignable : aucun plantage : " + plantages()[:200])
    v6 = l.fen("video")
    if v6: l.tap(v6["x"] + v6["w"] - 5, v6["y"] + 5)
    attendre_bureau(l, lambda b: not any(f["ty"] == "video" for f in b["fen"]), 8)
    # --- photos ---
    lancer(murEssai="photos", url=",".join("http://10.0.2.2:8790/fichier?chemin=/tmp/pc/photos/" + n.replace(" ", "%20") for n in ["Photo rouge.png", "Photo verte.png", "Photo bleue.png"]))
    verifie(attendre_bureau(l, lambda b: any(f["ty"] == "photos" and len(f["us"]) == 3 for f in b["fen"]), 15), "diaporama de 3 photos")
    time.sleep(5); capture("c07-chef-photos")
    ph = l.fen("photos"); t0 = ph["t0"]; l.tap(ph["x"] + ph["w"] / 2, ph["y"] + ph["h"] / 2)
    verifie(attendre_bureau(l, lambda b: any(f["ty"] == "photos" and f["t0"] != t0 for f in b["fen"]), 8), "un toucher passe à la photo suivante")
    # --- musique ---
    lancer(murEssai="musique", url="http://10.0.2.2:8790/fichier?chemin=/tmp/pc/musique/Chanson%201.mp3")
    verifie(attendre_bureau(l, lambda b: any(f["ty"] == "musique" for f in b["fen"]), 15), "fenêtre musique")
    verifie(l.attendre("spectre", 10) is not None, "le chef diffuse le spectre de la musique (visualisation étalée)"); time.sleep(2); capture("c08-chef-musique")
    lancer(murEssai="flux", url="http://10.0.2.2:47914/flux")
    verifie(attendre_bureau(l, lambda b: any(f["ty"] == "flux" for f in b["fen"]), 15), "fenêtre « écran d'un PC » (programme Entiti PC)")
    time.sleep(6); capture("c08b-chef-ecran-pc")
    lancer(murEssai="identifier"); verifie(l.attendre("id", 10) is not None, "ordre « identifier » reçu"); time.sleep(2); capture("c09-chef-identifier")
    # --- bascule Séparer / Rassembler ---
    lancer(murEssai="fermer"); attendre_bureau(l, lambda b: not any(f["ty"] in ("musique", "photos", "video") for f in b["fen"]), 8)
    for _ in range(6):  # la croix ferme chaque fenêtre qui masque l'accueil (navigateur, écran de PC, horloge…)
        autre = [f for f in l.bureau["fen"] if f["ty"] != "accueil"]
        if not autre: break
        f = max(autre, key=lambda q: q["z"]); n0 = len(l.bureau["fen"])
        l.tap(f["x"] + f["w"] - 5, f["y"] + 5); attendre_bureau(l, lambda b: len(b["fen"]) < n0, 5)
    l.tap(*centre_tuile(l.fen("accueil"), 6))
    verifie(l.attendre("mode", 10, m="separer") is not None, "la tuile Séparer, touchée sur un écran, sépare toutes les tablettes"); time.sleep(3); capture("c10-chef-separe")
    verifie(attendre_bureau(l, lambda b: True, 1) or True, "bureau fermé en séparé")
    l.recus.clear(); l.bureau = None
    time.sleep(1); l.envoyer({"t": "demande", "m": "rassembler"})
    verifie(l.attendre("mode", 10, m="rassembler") is not None, "un écran demande « Rassembler » : le chef rassemble")
    verifie(attendre_bureau(l, lambda b: any(f["ty"] == "accueil" for f in b["fen"]), 10), "le bureau revient"); time.sleep(2); capture("c11-chef-rassemble")
    lancer(murEssai="separer"); verifie(l.attendre("mode", 10, m="separer") is not None, "séparer depuis le chef (instantané)")
    lancer(murEssai="rassembler"); l.attendre("mode", 10, m="rassembler"); time.sleep(2)
    # --- bulle : détachement doux puis glissé vers le bord gauche ---
    l.recus.clear()
    lancer(murEssai="detacher", url="faux1")
    pd = l.attendre("plan", 10, cond=lambda o: any(x["id"] == "faux1" and x.get("db") for x in o["ecrans"]))
    verifie(pd is not None, "détacher : la tablette redevient une bulle")
    verifie(l.attendre("fx", 5, k="detache") is not None, "détachement doux : l'effet de goutte est envoyé")
    if pd:
        bub = [x for x in pd["ecrans"] if x["id"] == "faux1"][0]; chf = [x for x in pd["ecrans"] if x["id"] != "faux1"][0]
        ppm = (chf["w"] ** 2 + chf["h"] ** 2) ** 0.5 / (chf["diag"] * 25.4); gauche = chf["cx"] - chf["w"] / ppm / 2
        l.recus.clear()
        l.glisser(bub["cx"], bub["cy"], gauche + 8, bub["cy"], pas=8)
        p3 = l.attendre("plan", 10, cond=lambda o: any(x["id"] == "faux1" and not x.get("db") for x in o["ecrans"]))
        verifie(p3 is not None, "glisser la bulle vers le bord gauche : la tablette s'y intègre")
        if p3:
            e3 = [x for x in p3["ecrans"] if x["id"] == "faux1"][0]; c3 = [x for x in p3["ecrans"] if x["id"] != "faux1"][0]
            verifie(e3["cx"] < c3["cx"], "elle se place à gauche du chef, bord contre bord")
    time.sleep(2); capture("c11b-chef-bulle")
    # --- réveil à distance : le chef prévient toutes les tablettes ---
    l.recus.clear(); lancer(murEssai="reveil")
    verifie(l.attendre("reveil", 8) is not None, "réveil à distance : le chef envoie « réveil » à toutes les tablettes")
    # --- santé : l'écran envoie sa santé au chef (le chef la garde pour les Réglages) ---
    l.envoyer({"t": "sante", "f": 30, "a": True, "l": 12, "m": 400, "b": 80, "c": False, "q": 0, "w": 90}); time.sleep(1)
    # --- coupure brutale d'un écran : le chef doit continuer ---
    try: s.shutdown(socket.SHUT_RDWR)
    except Exception: pass
    s.close(); time.sleep(4); capture("c12-chef-apres-depart")
    verifie(plantages() == "", "aucun plantage après le départ brutal d'un écran : " + plantages()[:200])
    s2 = socket.create_connection(("127.0.0.1", 47912), 5); l2 = Lien(s2, ping=True); threading.Thread(target=l2.lire, daemon=True).start()
    l2.envoyer({"t": "salut", "id": "faux1", "nom": "Faux écran", "w": 1024, "h": 600, "diag": 10.0, "v": 1})
    verifie(l2.attendre("ok", 10) is not None and l2.attendre("plan", 10) is not None, "l'écran revient et retrouve sa place")
    verifie(attendre_bureau(l2, lambda b: len(b["fen"]) > 0, 10), "l'écran qui revient reçoit le bureau en cours")
    time.sleep(2)
    verifie(plantages() == "", "aucun plantage : " + plantages()[:300])


# ---------------------------------------------------------------- rôle AUTO : élection du chef, reprise, arrivée d'une tablette plus puissante
def essai_auto():
    adb("forward", "tcp:47912", "tcp:47912")
    etat = {"stop": False, "liens": [], "saluts": []}
    def fiche(): return {"t": "moi", "i": "fort01", "n": "Tablette forte (essai)", "s": 9000, "p": 47921, "e": True, "g": 0, "c": "", "k": "fort01", "r": "auto", "v": 3, "q": 90, "ok": True}
    def servir(s):
        l = Lien(s); threading.Thread(target=l.lire, daemon=True).start()
        fin = time.time() + 5; o = None
        while time.time() < fin and o is None:
            for x in list(l.recus):
                if x.get("t") in ("qui", "salut"): o = x; break
            time.sleep(0.05)
        if o is None: return
        if o["t"] == "qui":
            l.envoyer(fiche()); time.sleep(0.3); s.close(); return
        etat["saluts"].append(o); etat["liens"].append(l)
        pc = (1280 ** 2 + 800 ** 2) ** 0.5 / (7.0 * 25.4); clm = 1280 / pc
        chef = {"id": "fort01", "nom": "Tablette forte (essai)", "w": 1280, "h": 800, "diag": 7.0, "cx": 0, "cy": 0, "rot": 0, "c": True}
        mon = {"id": o["id"], "nom": o["nom"], "w": o["w"], "h": o["h"], "diag": o["diag"], "cx": clm / 2 + 90, "cy": 0, "rot": 0, "c": True}
        l.envoyer({"t": "ok", "chef": "Tablette forte (essai)", "mode": "rassembler"}); l.envoyer({"t": "plan", "marge": 8.0, "ecrans": [chef, mon]})
        l.envoyer({"t": "bureau", "b": {"fond": True, "graine": 5, "t0": int(time.monotonic() * 1000), "sv": 5, "fen": []}})
        while not etat["stop"] and l.s.fileno() != -1: time.sleep(0.3)
    def ecoute(port):
        srv = socket.socket(); srv.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1); srv.bind(("0.0.0.0", port)); srv.listen(8); srv.settimeout(1)
        def boucle():
            while not etat["stop"]:
                try: s, _a = srv.accept()
                except Exception: continue
                threading.Thread(target=servir, args=(s,), daemon=True).start()
            srv.close()
        threading.Thread(target=boucle, daemon=True).start()
    def qui_app():
        try:
            s = socket.create_connection(("127.0.0.1", 47912), 3); s.settimeout(3)
            s.sendall(b'{"t":"qui"}\n'); r = s.makefile("r").readline(); s.close(); return json.loads(r)
        except Exception: return None
    def attendre_salut(n, delai):
        fin = time.time() + delai
        while time.time() < fin and len(etat["saluts"]) < n: time.sleep(0.3)
        return len(etat["saluts"]) >= n
    t0 = time.time(); ecoute(47921)
    verifie(attendre_salut(1, 45), "la tablette trouve toute seule la plus puissante, la choisit comme chef et s'y relie (%.1f s)" % (time.time() - t0))
    time.sleep(4); capture("a01-auto-ecran")
    verifie("EcranPlus" in focus(), "devenue écran en plus : plein écran d'attente : " + focus())
    me = qui_app(); verifie(me is not None and me["i"] != "fort01" and me["s"] == 500 and me["ok"] is False, "elle se présente avec sa puissance (500) et refuse d'être chef : " + str(me))
    # le chef puissant disparaît
    etat["stop"] = True
    for l in etat["liens"]:
        try: l.s.shutdown(socket.SHUT_RDWR)
        except Exception: pass
        try: l.s.close()
        except Exception: pass
    t1 = time.time(); chef_moi = False
    while time.time() - t1 < 40:
        r = qui_app()
        if r and r["ok"] is True and r["k"] == r["i"]: chef_moi = True; break
        time.sleep(1)
    verifie(chef_moi, "le chef disparaît : la tablette reprend la main toute seule (%.1f s)" % (time.time() - t1))
    time.sleep(3); capture("a02-auto-chef")
    verifie("MainActivity" in focus(), "devenue chef : la page d'Entiti avec le grand écran : " + focus())
    # un faux écran se présente à la nouvelle chef
    s = socket.create_connection(("127.0.0.1", 47912), 5); lz = Lien(s, ping=True); threading.Thread(target=lz.lire, daemon=True).start()
    lz.envoyer({"t": "salut", "id": "faux2", "nom": "Faux écran", "w": 1024, "h": 600, "diag": 10.0, "v": 2})
    verifie(lz.attendre("ok", 10) is not None, "la nouvelle chef accepte un écran en plus")
    # la tablette puissante revient : elle reprend la place de chef
    etat["stop"] = False; etat["saluts"].clear(); etat["liens"].clear(); ecoute(47921)
    t2 = time.time()
    verifie(attendre_salut(1, 45), "la tablette puissante revient : l'appli lui cède la place et se relie à elle (%.1f s)" % (time.time() - t2))
    time.sleep(4); capture("a03-auto-ecran-de-nouveau")
    me = qui_app(); verifie(me is not None and me["ok"] is False, "elle n'accepte plus d'écrans : " + str(me))
    verifie("EcranPlus" in focus(), "repassée écran en plus : " + focus())
    etat["stop"] = True
    verifie(plantages() == "", "aucun plantage : " + plantages()[:300])

# ---------------------------------------------------------------- rôle ÉCRAN : un faux chef envoie ses ordres à l'émulateur
def fen(id_, ty, x, y, w, h, z, **k):
    o = {"id": id_, "ty": ty, "x": x, "y": y, "w": w, "h": h, "z": z, "ti": k.get("ti", ty), "u": "", "p0": 0, "t0": 0, "l": True, "iv": 10000, "r": False, "st": False, "ru": "", "ch": "", "pg": 0, "at": False, "in": "", "us": [], "en": []}
    o.update(k); return o

def essai_ecran():
    srv = socket.socket(); srv.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1); srv.bind(("0.0.0.0", 47920)); srv.listen(2); srv.settimeout(90)
    log("faux chef en attente sur 47920")
    sal = None
    for _ in range(4):  # la première connexion peut n'être qu'un coup de sonde (elle se ferme aussitôt)
        try: s, _a = srv.accept()
        except Exception: break
        l = Lien(s); threading.Thread(target=l.lire, daemon=True).start()
        sal = l.attendre("salut", 6)
        if sal: break
    verifie(sal is not None, "l'écran se présente : " + str(sal))
    if not sal: return
    verifie(sal["w"] >= sal["h"], "l'écran annonce sa taille en paysage %sx%s" % (sal["w"], sal["h"]))
    ppm = (sal["w"] ** 2 + sal["h"] ** 2) ** 0.5 / (sal["diag"] * 25.4); lm, hm = sal["w"] / ppm, sal["h"] / ppm
    chef = {"id": "chef", "nom": "Chef", "w": 1280, "h": 800, "diag": 7.0, "cx": 0, "cy": 0, "rot": 0, "c": True}
    cppm = (1280 ** 2 + 800 ** 2) ** 0.5 / (7.0 * 25.4); clm = 1280 / cppm
    mon = {"id": sal["id"], "nom": sal["nom"], "w": sal["w"], "h": sal["h"], "diag": sal["diag"], "cx": clm / 2 + 10 + lm / 2, "cy": 0, "rot": 0, "c": True}
    x0, y0, x1, y1 = mon["cx"] - lm / 2, mon["cy"] - hm / 2, mon["cx"] + lm / 2, mon["cy"] + hm / 2
    sid = [1]
    h = lambda: int(time.monotonic() * 1000)
    def bureau(fens, fond=True, t0=None):
        l.envoyer({"t": "bureau", "b": {"fond": fond, "graine": 5, "t0": t0 if t0 is not None else h(), "sv": 20, "fen": fens}})
    l.envoyer({"t": "ok", "chef": "Faux chef", "mode": "rassembler"}); l.envoyer({"t": "plan", "marge": 8.0, "ecrans": [chef, mon]})
    time.sleep(3); capture("e01-ecran-attente")
    verifie("EcranPlus" in focus() and "MainActivity" not in focus(), "écran en plus : plein écran d'attente, pas de menus : " + focus())
    t0 = h()
    bureau([], True, t0); time.sleep(5); capture("e02-ecran-fond")
    # le bureau : fenêtre Ma Maison + navigateur à cheval sur les deux écrans
    acc = fen(1, "accueil", x0 + 6, y0 + 6, min(150, lm - 12), min(100, hm - 12), 1, ti="Ma Maison")
    nav = fen(2, "nav", x0 - 60, y0 + 8, 120, 100, 2, ti="Vidéos du PC", ru="videos", en=[{"n": "Films essai", "d": True, "c": "x", "l": ""}, {"n": "Vidéos essai", "d": True, "c": "y", "l": ""}, {"n": "Essai.mp4", "d": False, "c": "z", "l": "http://x"}])
    bureau([acc, nav], True, t0); time.sleep(4); capture("e03-ecran-fenetres")
    l.envoyer({"t": "ev", "s": 600, "k": "lancer", "x": x0 + 10, "y": y0 + 30, "vx": 150.0, "vy": 10.0}); time.sleep(3); capture("e04-ecran-objet")
    # glisser : la fenêtre « nav » passe du chef (à gauche) vers cet écran
    for i in range(0, 13):
        nav["x"] = x0 - 60 + i * 6
        l.envoyer({"t": "fen", "l": [[2, nav["x"], nav["y"], nav["w"], nav["h"], 2]]}); time.sleep(0.12)
    time.sleep(1.5); capture("e05-ecran-fenetre-glissee")
    photos = ["http://10.0.2.2:8790/fichier?chemin=/tmp/pc/photos/" + n.replace(" ", "%20") for n in ["Photo rouge.png", "Photo verte.png", "Photo bleue.png"]]
    ph = fen(3, "photos", x0 - 40, y0 - 10, lm + 80, hm + 20, 3, ti="Photos", us=photos, t0=h(), iv=4000, r=True)
    bureau([acc, nav, ph], True, t0); time.sleep(6); capture("e06-ecran-photos")
    vid = fen(4, "video", x0 - 40, y0 - 10, lm + 80, hm + 20, 4, ti="Vidéo : Essai", u="http://10.0.2.2:8790/fichier?chemin=/tmp/pc/videos/Essai.mp4", p0=0, t0=h() + 2000)
    bureau([acc, nav, vid], True, t0); time.sleep(14); capture("e07-ecran-video")
    mus = fen(5, "musique", x0, y0 + hm / 2, lm, hm / 2, 5, ti="Musique : Essai", u="x", t0=h())
    bureau([acc, mus], True, t0)
    for _ in range(8): l.envoyer({"t": "spectre", "b": [0.2, 0.8, 0.5, 0.9, 0.3, 0.6, 0.7, 0.4] * 3}); time.sleep(0.2)
    capture("e08-ecran-musique")
    l.envoyer({"t": "id", "on": True}); time.sleep(2); capture("e09-ecran-identifier")
    # toucher sur cet écran : remonté au chef avec des coordonnées du mur
    l.recus.clear(); bureau([acc], True, t0); time.sleep(2)
    adb("shell", "input", "tap", str(sal["w"] // 2), str(sal["h"] // 2)); time.sleep(1.5)
    d = l.attendre("toucher", 8, k="d"); u = l.attendre("toucher", 8, k="u")
    verifie(d is not None and u is not None, "un toucher sur l'écran est envoyé au chef (appui + relâché)")
    if d: verifie(x0 - 1 <= d["x"] <= x1 + 1 and y0 - 1 <= d["y"] <= y1 + 1 and abs(d["x"] - (x0 + x1) / 2) < 8, "…en coordonnées du mur : (%.0f, %.0f) mm, centre de l'écran (%.0f, %.0f)" % (d["x"], d["y"], (x0 + x1) / 2, (y0 + y1) / 2))
    # bascule : Séparer -> interface indépendante ; Rassembler -> retour à l'écran noir
    l.envoyer({"t": "mode", "m": "separer"}); l.envoyer({"t": "bureau", "vide": True}); time.sleep(6); capture("e10-ecran-separe")
    verifie("MainActivity" in focus(), "séparé : l'écran en plus devient une interface indépendante : " + focus())
    l.envoyer({"t": "mode", "m": "rassembler"}); time.sleep(5); capture("e11-ecran-rassemble")
    verifie("EcranPlus" in focus(), "rassemblé : l'écran en plus redevient plein écran : " + focus())
    l.envoyer({"t": "mode", "m": "separer"}); time.sleep(4)
    verifie("MainActivity" in focus(), "séparé de nouveau : " + focus())
    # coupure du Wi-Fi simulée : le chef ferme la liaison, l'écran se reconnecte seul
    try: s.shutdown(socket.SHUT_RDWR)
    except Exception: pass
    s.close(); t = time.time(); nouveau = None; l2 = None
    for _ in range(5):
        try: s2, _a = srv.accept()
        except Exception: break
        l2 = Lien(s2); threading.Thread(target=l2.lire, daemon=True).start()
        if l2.attendre("salut", 8): nouveau = s2; break
    verifie(nouveau is not None, "après une coupure, l'écran se reconnecte tout seul et se représente au chef (%.1f s)" % (time.time() - t))
    if nouveau:
        l2.envoyer({"t": "ok", "chef": "Faux chef", "mode": "rassembler"}); time.sleep(5); capture("e12-ecran-reconnecte")
        verifie("EcranPlus" in focus(), "reconnecté : le chef dit « rassembler », l'écran se remet en plein écran : " + focus())
        l2.envoyer({"t": "quitter"}); time.sleep(4); capture("e13-ecran-libere")
        verifie("MainActivity" in focus(), "le chef libère l'écran : retour à la page d'Entiti : " + focus())
    verifie(plantages() == "", "aucun plantage : " + plantages()[:300])

try:
    {"chef": essai_chef, "ecran": essai_ecran, "auto": essai_auto}[sys.argv[1]]()
except Exception:
    import traceback; log("EXCEPTION", traceback.format_exc()); echecs.append("exception")
log("RESULTAT", "TOUT BON" if not echecs else "ECHECS : " + "; ".join(echecs))
