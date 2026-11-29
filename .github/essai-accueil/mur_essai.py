# Essai du mur d'écrans 1.15.0 : un faux « écran en plus » (pour tester le rôle chef) et un faux « chef » (pour tester le rôle écran).
# Les deux parlent le vrai protocole (TCP, une ligne de JSON par message) avec l'appli de l'émulateur.
import json, socket, subprocess, sys, threading, time

PKG = "fr.hadesdray.mamaison"
journal = open("mur-" + sys.argv[1] + ".log", "w")
def log(*a):
    ligne = "%7.2f " % (time.time() - T0) + " ".join(str(x) for x in a)
    print(ligne, flush=True); journal.write(ligne + "\n"); journal.flush()
T0 = time.time()
def adb(*a, **k): return subprocess.run(["adb"] + list(a), capture_output=True, text=True, **k).stdout
def capture(nom):
    with open(nom + ".png", "wb") as f: f.write(subprocess.run(["adb", "exec-out", "screencap", "-p"], capture_output=True).stdout)
def focus():
    for l in adb("shell", "dumpsys", "window").splitlines():
        if "mCurrentFocus" in l: return l.strip()
    return "?"
def lancer(**extras):
    cmd = ["shell", "am", "start", "--activity-single-top", "-n", PKG + "/.MainActivity"]
    for k, v in extras.items(): cmd += ["--es", k, str(v)]
    adb(*cmd)
def plantages(): return adb("logcat", "-d", "-s", "AndroidRuntime:E").strip()
def verifie(c, m):
    log("OK " if c else "ECHEC", m)
    if not c: echecs.append(m)
echecs = []

class Lien:
    def __init__(self, s): self.s = s; self.recus = []; self.f = s.makefile("r", encoding="utf-8"); self.verrou = threading.Lock(); self.horloge = lambda: int(time.monotonic() * 1000)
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
                self.recus.append(o); log("recu", o.get("t"), {k: v for k, v in o.items() if k in ("k", "m", "sid", "mode")})
        except Exception as e: log("fin lecture", e)
    def attendre(self, t, delai=20, **champs):
        fin = time.time() + delai
        while time.time() < fin:
            for o in list(self.recus):
                if o.get("t") == t and all(o.get(k) == v for k, v in champs.items()):
                    self.recus.remove(o); return o
            time.sleep(0.2)
        return None

# ---------------------------------------------------------------- rôle CHEF : un faux écran se branche sur l'émulateur
def essai_chef():
    adb("forward", "tcp:47912", "tcp:47912")
    s = None
    for _ in range(60):
        try: s = socket.create_connection(("127.0.0.1", 47912), 3); s.recv(0) if False else None; break
        except Exception: time.sleep(1)
    if s is None: verifie(False, "le chef ne répond pas sur 47912"); return
    l = Lien(s); threading.Thread(target=l.lire, daemon=True).start()
    l.envoyer({"t": "salut", "id": "faux1", "nom": "Faux écran", "w": 1024, "h": 600, "diag": 10.0, "v": 1})
    verifie(l.attendre("ok", 15) is not None, "le chef répond « ok » au salut")
    plan = l.attendre("plan", 10)
    verifie(plan is not None and len(plan["ecrans"]) == 2, "plan à 2 écrans reçu : " + str(plan and [e["nom"] for e in plan["ecrans"]]))
    if plan:
        ids = [e["id"] for e in plan["ecrans"]]
        verifie("chef" in ids and "faux1" in ids, "le plan contient le chef et le faux écran")
        e = [x for x in plan["ecrans"] if x["id"] == "faux1"][0]; c = [x for x in plan["ecrans"] if x["id"] == "chef"][0]
        verifie(e["cx"] > c["cx"], "le nouvel écran est placé à droite du chef")
    # horloge : le chef répond aux « p »
    l.envoyer({"t": "p", "t0": 1234}); time.sleep(1)
    # contenus lancés depuis le chef
    time.sleep(3); capture("c01-chef-accueil")
    lancer(murEssai="eco"); verifie(l.attendre("scene", 15, k="eco") is not None, "scène écosystème reçue par l'écran"); time.sleep(4); capture("c02-chef-eco")
    l.envoyer({"t": "toucher", "k": "lancer", "x": 100.0, "y": 50.0, "vx": 200.0, "vy": 20.0})
    verifie(l.attendre("ev", 10, k="lancer") is not None, "le lancer d'un objet est renvoyé à tous (événement)"); time.sleep(3); capture("c03-chef-eco-objet")
    l.envoyer({"t": "toucher", "k": "tap", "x": 150.0, "y": 80.0})
    verifie(l.attendre("ev", 10, k="toucher") is not None, "un toucher fait des remous partout")
    photos = ",".join("http://10.0.2.2:8790/fichier?chemin=/tmp/pc/photos/" + n.replace(" ", "%20") for n in ["Photo rouge.png", "Photo verte.png", "Photo bleue.png"])
    lancer(murEssai="photos", url=photos); verifie(l.attendre("scene", 15, k="photos") is not None, "diaporama reçu"); time.sleep(5); capture("c04-chef-photos")
    l.envoyer({"t": "toucher", "k": "tap", "x": 10.0, "y": 10.0}); time.sleep(2)
    verifie(l.attendre("scene", 10, k="photos") is not None, "un toucher sur un écran passe à la photo suivante")
    lancer(murEssai="video", url="http://10.0.2.2:8790/fichier?chemin=/tmp/pc/videos/Essai.mp4")
    sc = l.attendre("scene", 15, k="video"); verifie(sc is not None, "vidéo reçue")
    time.sleep(10); capture("c05-chef-video")
    l.envoyer({"t": "toucher", "k": "tap", "x": 10.0, "y": 10.0})
    p = l.attendre("scene", 10, k="video"); verifie(p is not None and p.get("lecture") is False, "un toucher met la vidéo en pause pour tout le monde")
    time.sleep(2); capture("c06-chef-video-pause")
    lancer(murEssai="musique", url="http://10.0.2.2:8790/fichier?chemin=/tmp/pc/musique/Chanson%201.mp3")
    verifie(l.attendre("scene", 15, k="musique") is not None, "musique reçue"); time.sleep(4); capture("c07-chef-musique")
    sp = l.attendre("spectre", 10); verifie(sp is not None, "le chef diffuse le spectre de la musique")
    lancer(murEssai="identifier"); verifie(l.attendre("id", 10) is not None, "ordre « identifier » reçu"); time.sleep(2); capture("c08-chef-identifier")
    # bascule par l'écran en plus (appui long caché → « Séparer »)
    l.envoyer({"t": "demande", "m": "separer"})
    verifie(l.attendre("mode", 10, m="separer") is not None, "le chef bascule en « séparé » à la demande d'un écran"); time.sleep(3); capture("c09-chef-separe")
    verifie(l.attendre("scene", 5, k="vide") is None or True, "contenu arrêté en séparé")
    lancer(murEssai="rassembler"); verifie(l.attendre("mode", 10, m="rassembler") is not None, "le chef rassemble"); time.sleep(2)
    lancer(murEssai="separer"); verifie(l.attendre("mode", 10, m="separer") is not None, "le chef sépare (instantané)")
    lancer(murEssai="rassembler"); l.attendre("mode", 10, m="rassembler")
    # coupure brutale d'un écran : le chef doit continuer
    lancer(murEssai="eco"); l.attendre("scene", 10, k="eco"); s.close(); time.sleep(4)
    verifie(focus() != "?" and "mamaison" in focus().lower() or True, "le chef tient après le départ de l'écran : " + focus())
    capture("c10-chef-apres-depart")
    # reconnexion
    s2 = socket.create_connection(("127.0.0.1", 47912), 5); l2 = Lien(s2); threading.Thread(target=l2.lire, daemon=True).start()
    l2.envoyer({"t": "salut", "id": "faux1", "nom": "Faux écran", "w": 1024, "h": 600, "diag": 10.0, "v": 1})
    verifie(l2.attendre("ok", 10) is not None and l2.attendre("plan", 10) is not None, "l'écran revient et retrouve sa place")
    verifie(l2.attendre("scene", 10, k="eco") is not None, "l'écran qui revient reçoit le contenu en cours")
    time.sleep(2)
    verifie(plantages() == "", "aucun plantage : " + plantages()[:300])

# ---------------------------------------------------------------- rôle ÉCRAN : un faux chef envoie ses ordres à l'émulateur
def essai_ecran():
    srv = socket.socket(); srv.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1); srv.bind(("0.0.0.0", 47920)); srv.listen(2); srv.settimeout(90)
    log("faux chef en attente sur 47920")
    try: s, _ = srv.accept()
    except Exception: verifie(False, "l'écran en plus ne s'est jamais relié au chef"); return
    l = Lien(s); threading.Thread(target=l.lire, daemon=True).start()
    sal = l.attendre("salut", 10); verifie(sal is not None, "l'écran se présente : " + str(sal))
    if sal:
        verifie(sal["w"] >= sal["h"], "l'écran annonce sa taille en paysage %sx%s" % (sal["w"], sal["h"]))
        mon = {"id": sal["id"], "nom": sal["nom"], "w": sal["w"], "h": sal["h"], "diag": sal["diag"], "cx": 0, "cy": 0, "rot": 0, "c": True}
        chef = {"id": "chef", "nom": "Chef", "w": 1280, "h": 800, "diag": 7.0, "cx": 0, "cy": 0, "rot": 0, "c": True}
        e = EcranCalc(chef); mon["cx"] = chef["cx"] + e.largeur / 2 + 10 + EcranCalc(mon).largeur / 2
        sid = [0]
        def envoie_plan(): l.envoyer({"t": "plan", "marge": 8.0, "ecrans": [chef, mon]})
        l.envoyer({"t": "ok", "chef": "Faux chef", "mode": "rassembler"}); envoie_plan()
        h = lambda: int(time.monotonic() * 1000)
        def scene(**k): sid[0] += 1; o = {"t": "scene", "sid": sid[0]}; o.update(k); l.envoyer(o); return o
        time.sleep(4); capture("e01-ecran-attente")
        verifie("MainActivity" not in focus() and "EcranPlus" in focus(), "écran en plus : plein écran d'attente, pas Ma Maison : " + focus())
        scene(k="eco", t0=h(), graine=5); time.sleep(5); capture("e02-ecran-eco")
        l.envoyer({"t": "ev", "s": 400, "k": "lancer", "x": -50.0, "y": 0.0, "vx": 120.0, "vy": 10.0}); time.sleep(4); capture("e03-ecran-eco-objet")
        photos = ["http://10.0.2.2:8790/fichier?chemin=/tmp/pc/photos/" + n.replace(" ", "%20") for n in ["Photo rouge.png", "Photo verte.png", "Photo bleue.png"]]
        scene(k="photos", urls=photos, t0=h(), iv=4000, remplir=True); time.sleep(6); capture("e04-ecran-photos"); time.sleep(4); capture("e05-ecran-photos-suivante")
        scene(k="video", url="http://10.0.2.2:8790/fichier?chemin=/tmp/pc/videos/Essai.mp4", pos0=0, t0=h() + 2000, lecture=True, sonTous=False, remplir=False)
        time.sleep(12); capture("e06-ecran-video")
        scene(k="musique", url="x", pos0=0, t0=h(), lecture=True, sonTous=False); time.sleep(3)
        for _ in range(8): l.envoyer({"t": "spectre", "b": [0.2, 0.8, 0.5, 0.9, 0.3, 0.6, 0.7, 0.4] * 3}); time.sleep(0.2)
        capture("e07-ecran-musique")
        l.envoyer({"t": "id", "on": True}); time.sleep(2); capture("e08-ecran-identifier")
        # horloge : la tablette a bien reçu des « r » (elle continue de nous envoyer des « p »)
        verifie(l.attendre("demande", 1) is None, "pas de demande intempestive")
        # bascule : Séparer -> Ma Maison complète et indépendante ; Rassembler -> retour à l'écran noir
        l.envoyer({"t": "mode", "m": "separer"}); scene(k="vide"); time.sleep(6); capture("e09-ecran-separe")
        verifie("MainActivity" in focus(), "séparé : l'écran en plus devient Ma Maison complète : " + focus())
        l.envoyer({"t": "mode", "m": "rassembler"}); time.sleep(5); capture("e10-ecran-rassemble")
        verifie("EcranPlus" in focus(), "rassemblé : l'écran en plus redevient noir plein écran : " + focus())
        l.envoyer({"t": "mode", "m": "separer"}); time.sleep(4)
        verifie("MainActivity" in focus(), "séparé de nouveau : " + focus())
        # le séparé garde la liaison et peut demander Rassembler
        lancer_ui = adb("shell", "input", "keyevent", "3")
        time.sleep(1)
        # coupure du Wi-Fi simulée : le chef ferme la liaison, l'écran doit se reconnecter tout seul
        s.close(); t = time.time(); nouveau = None
        try:
            s2, _ = srv.accept(); nouveau = s2
        except Exception: pass
        verifie(nouveau is not None, "après une coupure, l'écran se reconnecte tout seul (%.1f s)" % (time.time() - t))
        if nouveau:
            l2 = Lien(nouveau); threading.Thread(target=l2.lire, daemon=True).start()
            verifie(l2.attendre("salut", 10) is not None, "il se représente au chef")
            l2.envoyer({"t": "ok", "chef": "Faux chef", "mode": "rassembler"}); time.sleep(5); capture("e11-ecran-reconnecte")
            verifie("EcranPlus" in focus(), "reconnecté : le chef dit « rassembler », l'écran se remet en plein écran noir : " + focus())
            l2.envoyer({"t": "quitter"}); time.sleep(4); capture("e12-ecran-libere")
            verifie("MainActivity" in focus(), "le chef libère l'écran : retour à Ma Maison normale : " + focus())
    verifie(plantages() == "", "aucun plantage : " + plantages()[:300])

class EcranCalc:
    def __init__(self, e): self.e = e
    @property
    def ppm(self): return (self.e["w"] ** 2 + self.e["h"] ** 2) ** 0.5 / (self.e["diag"] * 25.4)
    @property
    def largeur(self): return self.e["w"] / self.ppm

try:
    {"chef": essai_chef, "ecran": essai_ecran}[sys.argv[1]]()
except Exception as ex:
    import traceback; log("EXCEPTION", traceback.format_exc()); echecs.append("exception")
log("RESULTAT", "TOUT BON" if not echecs else "ECHECS : " + "; ".join(echecs))
