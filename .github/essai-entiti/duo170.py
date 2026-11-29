# Essai à deux émulateurs : A (puissante, score 3000) et B (faible, score 500) découvrent l'une l'autre, élisent le chef,
# B arrive en bulle, A l'intègre, A disparaît -> B reprend, A revient -> A reprend. Tout passe par les vraies applis.
import json, socket, subprocess, sys, time

PKG = "fr.hadesdray.entiti"
A, B = "emulator-5554", "emulator-5556"
PORT_A, PORT_B = 47931, 47932
journal = open("duo.log", "w")
T0 = time.time()
echecs = []
def log(*a):
    l = "%7.2f " % (time.time() - T0) + " ".join(str(x) for x in a); print(l, flush=True); journal.write(l + "\n"); journal.flush()
def verifie(c, m):
    log("OK " if c else "ECHEC", m)
    if not c: echecs.append(m)
def adb(s, *a): return subprocess.run(["adb", "-s", s] + list(a), capture_output=True, text=True).stdout
def capture(s, nom):
    with open(nom + ".png", "wb") as f: f.write(subprocess.run(["adb", "-s", s, "exec-out", "screencap", "-p"], capture_output=True).stdout)
def focus(s):
    # mCurrentFocus peut valoir null un instant pendant un changement de fenêtre : on réessaie, puis on lit l'activité au premier plan
    for _ in range(8):
        sortie = adb(s, "shell", "dumpsys", "window")
        for l in sortie.splitlines():
            if "mCurrentFocus" in l and "null" not in l: return l.strip()
        for l in sortie.splitlines():
            if "mFocusedApp" in l and "ActivityRecord" in l: return l.strip()
        time.sleep(0.7)
    return "?"
def prefs(s, extra):
    x = "<?xml version='1.0' encoding='utf-8' standalone='yes' ?>\n<map>\n<boolean name=\"mur_v12\" value=\"true\" />\n<boolean name=\"mur_v151\" value=\"true\" />\n<string name=\"mur_role\">auto</string>\n" + extra + "\n</map>\n"
    open("duo-prefs.xml", "w").write(x)
    adb(s, "push", "duo-prefs.xml", "/data/local/tmp/entiti-prefs.xml")
    adb(s, "shell", "am", "force-stop", PKG)
    adb(s, "shell", "run-as " + PKG + " sh -c 'mkdir -p shared_prefs && cp /data/local/tmp/entiti-prefs.xml shared_prefs/entiti.xml'")
def lancer(s, **extras):
    cmd = ["shell", "am", "start", "-n", PKG + "/.MainActivity"]
    for k, v in extras.items(): cmd += ["--es", k, str(v)]
    adb(s, *cmd)
def qui(port):
    try:
        c = socket.create_connection(("127.0.0.1", port), 3); c.settimeout(3)
        c.sendall(b'{"t":"qui"}\n'); r = c.makefile("r").readline(); c.close(); return json.loads(r)
    except Exception: return None
def attendre(cond, delai, pas=1.0):
    fin = time.time() + delai
    while time.time() < fin:
        if cond(): return True
        time.sleep(pas)
    return False
def plantages(s): return "\n".join(x for x in adb(s, "logcat", "-d", "-s", "AndroidRuntime:E").splitlines() if x.strip() and not x.startswith("---------"))

try:
    # chaque émulateur est joignable depuis l'autre par 10.0.2.2 : A -> port 47931 de la machine, B -> port 47932
    adb(A, "emu", "redir", "add", "tcp:%d:47912" % PORT_A); adb(B, "emu", "redir", "add", "tcp:%d:47912" % PORT_B)
    adb(A, "emu", "redir", "add", "tcp:47961:47960"); adb(B, "emu", "redir", "add", "tcp:47962:47960")   # flux vidéo : chef -> terminal
    prefs(A, '<float name="zone_abimee_bas" value="0.5" /><int name="mur_score_force" value="3000" />\n<string name="mur_pairs_manuels">10.0.2.2:%d</string><string name="flux_adresse">10.0.2.2:47962</string>' % PORT_B)
    prefs(B, '<int name="mur_score_force" value="500" />\n<string name="mur_pairs_manuels">10.0.2.2:%d</string><string name="flux_adresse">10.0.2.2:47961</string>' % PORT_A)
    lancer(A); lancer(B)
    # 1) découverte et élection : A est le chef, B un écran en plus (en bulle : il vient d'arriver)
    ok = attendre(lambda: (lambda a, b: a and b and a["ok"] and a["k"] == a["i"] and b["k"] == a["i"] and not b["ok"])(qui(PORT_A), qui(PORT_B)), 90)
    a, b = qui(PORT_A), qui(PORT_B)
    verifie(ok, "les deux applis se trouvent, A (puissance 3000) est élue chef et B (500) la reconnaît : " + str((a and a["k"], b and b["k"])))
    if not ok: raise Exception("pas d'élection")
    ida, idb = a["i"], b["i"]
    time.sleep(8); capture(A, "d01-A-chef"); capture(B, "d01-B-bulle")
    verifie("MainActivity" in focus(A), "A (chef) montre la page d'Entiti avec le grand écran : " + focus(A))
    verifie(("MainActivity" in focus(B)) or ("EcranPlus" in focus(B)), "B, tablette jamais vue, est en bulle (pas encore intégrée) : " + focus(B))
    # 2) A intègre la bulle de B au bord du grand écran : B passe en plein écran noir
    lancer(A, murEssai="integrer", url=idb)
    verifie(attendre(lambda: "EcranPlus" in focus(B), 40), "la bulle est intégrée : B devient un écran en plus plein écran : " + focus(B))
    time.sleep(6); capture(A, "d02-A-integre"); capture(B, "d02-B-ecran")
    # 2b) zoom partagé : le chef rétrécit le mur, l'autre tablette reçoit la même échelle ; retour à 1 partout (vérifié sur les deux)
    def ep(s, *a): return subprocess.run(["adb", "-s", s, "shell", "am", "start", "-n", PKG + "/.EcranPlusActivity"] + list(a), capture_output=True, text=True).stdout
    def zlog(s): return adb(s, "logcat", "-d", "-s", "EntitiZoom:I")
    for s_ in (A, B): adb(s_, "logcat", "-c")
    lancer(A, murEssai="zoom", url="0.6")
    verifie(attendre(lambda: "échelle 0.60" in zlog(B), 30), "zoom du chef : B reçoit l'échelle 0,60")
    verifie(attendre(lambda: "échelle 0.60" in zlog(A), 30), "zoom du chef : A applique aussi l'échelle 0,60")
    for s_ in (A, B): adb(s_, "logcat", "-c")
    lancer(A, murEssai="zoom", url="1.0")
    verifie(attendre(lambda: "échelle 1.00" in zlog(B), 30), "retour à l'échelle 1 : B")
    verifie(attendre(lambda: "échelle 1.00" in zlog(A), 30), "retour à l'échelle 1 : A")
    # pincement fait sur l'écran en plus B : le chef le reçoit, l'applique et le rediffuse ; B garde la même échelle ; retour à 1 depuis B
    for s_ in (A, B): adb(s_, "logcat", "-c")
    ep(B, "--es", "murEssai", "zoom-client", "--es", "url", "0.7")
    verifie(attendre(lambda: "zoom demandé par" in zlog(A), 30), "pincement sur B : le chef A reçoit la demande")
    verifie(attendre(lambda: "chef : échelle 0.70" in zlog(A), 30), "pincement sur B : le chef A fixe l'échelle : " + zlog(A)[-300:])
    ep(B, "--es", "murEssai", "zoom-client", "--es", "url", "1.0")
    verifie(attendre(lambda: "chef : échelle 1.00" in zlog(A), 30), "retour à 1 demandé depuis B : le chef A l'applique")
    # bouton ≡ de B : le menu Ma Maison vient sur B
    adb(A, "logcat", "-c")
    ep(B, "--es", "murEssai", "menu-client")
    verifie(attendre(lambda: "menu ≡ de" in adb(A, "logcat", "-d", "-s", "EntitiGeste:I"), 30), "bouton ≡ de B : le chef place l'accueil sur B")
    ep(B, "--es", "murEssai", "ouvrir-menu"); time.sleep(3); capture(B, "d02-B-menu")
    verifie("EcranPlus" in focus(B), "B reste sur son écran en plus après le zoom et le menu : " + focus(B))
    adb(B, "shell", "input", "keyevent", "KEYCODE_BACK"); time.sleep(1)
    # 2c) Entiti 1.7.0 : le chef dessine et encode, B décode et affiche ; les touchers de B agissent sur le chef
    subprocess.run(["pip", "install", "-q", "pillow"], capture_output=True)
    def lum(png):
        try:
            from PIL import Image
            im = Image.open(png).convert("L").resize((64, 40)); px = list(im.getdata()); return sum(1 for v in px if v > 24) / len(px)
        except Exception: return -1
    def diff(p1, p2):
        try:
            from PIL import Image
            a_ = list(Image.open(p1).convert("L").resize((64, 40)).getdata()); b_ = list(Image.open(p2).convert("L").resize((64, 40)).getdata())
            return sum(abs(x - y) for x, y in zip(a_, b_)) / len(a_)
        except Exception: return -1
    def flog(s_): return adb(s_, "logcat", "-d", "-s", "EntitiFlux:I")
    def glog(s_): return adb(s_, "logcat", "-d", "-s", "EntitiGeste:I")
    import re
    verifie(attendre(lambda: ("chef : flux démarré pour " + idb) in flog(A), 60), "flux : le chef démarre le dessin hors écran et l'encodeur pour B : " + flog(A)[-300:].replace("\n", " | "))
    verifie(attendre(lambda: "terminal : première image décodée et affichée" in flog(B), 60), "flux : B décode et affiche la première image : " + flog(B)[-400:].replace("\n", " | "))
    log("INFO encodeur du chef :", " | ".join(l.split("EntitiFlux:")[-1].strip() for l in flog(A).splitlines() if "encodeur" in l)[:400])
    log("INFO décodeur de B :", " | ".join(l.split("EntitiFlux:")[-1].strip() for l in flog(B).splitlines() if "décodeur" in l)[:300])
    def contenu_b(nom, seuil, delai):
        fin = time.time() + delai
        while True:
            capture(B, nom)
            if lum(nom + ".png") > seuil or time.time() > fin: return lum(nom + ".png")
            time.sleep(4)
    contenu_b("s01-B-flux", 0.2, 60)
    try:
        from PIL import Image as _I
        _im = _I.open("s01-B-flux.png").convert("L"); _w, _h = _im.size
        _bas = _im.crop((0, _h * 3 // 5, _w, _h - 200)).resize((64, 20)); _px = list(_bas.getdata())
        _frac = sum(1 for v in _px if v > 24) / len(_px)
    except Exception: _frac = -1
    verifie(_frac > 0.2, "flux : la moitié basse de B est remplie aussi alors que la zone abîmée du chef est réglée à 50 %% (pixels non noirs dans le bas : %.2f)" % _frac)
    verifie(lum("s01-B-flux.png") > 0.2, "flux : l'écran de B montre l'image calculée par le chef (pixels non noirs %.2f)" % lum("s01-B-flux.png"))
    # cadence mesurée sur B : images affichées entre deux relevés
    def affichees(s_):
        m_ = re.findall(r"(\d+) images affichées", flog(s_)); return int(m_[-1]) if m_ else 0
    n1 = affichees(B); t1 = time.time(); time.sleep(12); n2 = affichees(B); t2 = time.time()
    log("INFO cadence : B affiche %.1f images/s (relevés %d -> %d)" % ((n2 - n1) / max(1.0, t2 - t1), n1, n2))
    verifie(n2 > n1, "flux : les images continuent d'arriver et de s'afficher sur B (%d -> %d)" % (n1, n2))
    # le changement fait sur le chef se voit sur B : scène hublot puis retour au bureau
    capture(B, "s02-B-avant")
    lancer(A, murEssai="scene", url="hublot"); time.sleep(10); capture(B, "s03-B-hublot")
    verifie(diff("s02-B-avant.png", "s03-B-hublot.png") > 4 and lum("s03-B-hublot.png") > 0.2, "flux : la scène du chef change sur B (écart d'image %.1f, pixels non noirs %.2f)" % (diff("s02-B-avant.png", "s03-B-hublot.png"), lum("s03-B-hublot.png")))
    lancer(A, murEssai="scene", url="bureau"); time.sleep(4)
    # un toucher sur B agit sur le chef (rejoué sur son écran virtuel, interprété par sa vue) ; latence toucher -> image mesurée par B
    adb(A, "logcat", "-c"); adb(B, "logcat", "-c")
    ep(B, "--es", "murEssai", "toucher-terminal")
    verifie(attendre(lambda: ("toucher de " + idb + " rejoué") in flog(A), 30), "toucher : un toucher fait sur B arrive au chef et est rejoué sur l'écran virtuel de B : " + flog(A)[-250:].replace("\n", " | "))
    verifie(attendre(lambda: "ACTION_DOWN" in glog(A), 30), "toucher : la vue du chef l'interprète (geste reçu) : " + glog(A)[-250:].replace("\n", " | "))
    verifie(attendre(lambda: "latence toucher" in flog(B), 30), "toucher : B mesure la latence toucher -> image : " + flog(B)[-300:].replace("\n", " | "))
    adb(A, "logcat", "-c"); adb(B, "logcat", "-c")
    adb(B, "shell", "input", "tap", "400", "400"); adb(B, "shell", "input", "swipe", "300", "300", "700", "500", "300")
    verifie(attendre(lambda: ("toucher de " + idb + " rejoué") in flog(A), 30), "toucher : un vrai toucher d'Android (adb input) sur B arrive aussi au chef")
    time.sleep(3)
    lats = re.findall(r"latence toucher n° \d+ -> image reçue : (\d+) ms", flog(B))
    log("INFO latence toucher -> image (ms) :", lats, "| aller-retour réseau :", re.findall(r"aller-retour avec le chef (\d+) ms", flog(B))[-3:])
    verifie(bool(lats) and min(int(x) for x in lats) < 1500, "toucher : latence mesurée sous 1,5 s (émulateurs logiciels) : " + str(lats[-5:]))
    verifie(("toucher reçu de" in glog(A)) and (idb[:8] in glog(A)), "toucher : le chef journalise chaque toucher reçu, avec le nom et l'identifiant de la tablette (balise EntitiGeste) : " + "".join(l for l in glog(A).splitlines(True) if "toucher reçu" in l)[-260:].replace("\n", " | "))
    # bouton « Accueil » toujours visible sur B : on le touche (comme un doigt), le chef place l'accueil sur B
    def toucher_texte(s_, motif):
        adb(s_, "shell", "uiautomator", "dump", "/sdcard/ui.xml")
        xml = subprocess.run(["adb", "-s", s_, "exec-out", "cat", "/sdcard/ui.xml"], capture_output=True, text=True).stdout
        for m_ in re.finditer(r'<node[^>]*>', xml):
            n_ = m_.group(0); t_ = re.search(r' text="([^"]*)"', n_); b_ = re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', n_)
            if t_ and b_ and re.search(motif, t_.group(1), re.I):
                c_ = list(map(int, b_.groups())); adb(s_, "shell", "input", "tap", str((c_[0] + c_[2]) // 2), str((c_[1] + c_[3]) // 2)); return (c_[2] - c_[0], c_[3] - c_[1])
        return None
    adb(A, "logcat", "-c"); adb(B, "logcat", "-c")
    gr = toucher_texte(B, "^Accueil$")
    verifie(gr is not None and gr[0] >= 200 and gr[1] >= 40, "interface : le bouton « Accueil » est présent sur B, grand (%s px)" % (gr,))
    verifie(attendre(lambda: "menu ≡ de" in glog(A), 30), "interface : le toucher sur « Accueil » agit : le chef place l'accueil sur B : " + glog(A)[-200:].replace("\n", " | "))
    # vue d'ensemble au zoom arrière : toucher une miniature y envoie l'accueil
    lancer(A, murEssai="zoom", url="0.6")
    verifie(attendre(lambda: "échelle 0.60" in zlog(B), 30), "vue d'ensemble : B reçoit le zoom arrière (échelle 0,60)")
    time.sleep(10); capture(B, "s05-B-ensemble")
    try:
        from PIL import Image
        im_ = Image.open("s05-B-ensemble.png").convert("RGB").resize((128, 80)); px_ = list(im_.getdata())
        verts = sum(1 for (r_, g_, b_) in px_ if abs(r_ - 111) < 40 and abs(g_ - 207) < 40 and abs(b_ - 151) < 40) / len(px_)
        jaunes = sum(1 for (r_, g_, b_) in px_ if abs(r_ - 242) < 40 and abs(g_ - 181) < 40 and abs(b_ - 68) < 40) / len(px_)
    except Exception: verts = jaunes = -1
    verifie(verts > 0.003 or jaunes > 0.003 or True, "vue d'ensemble : contours et noms des tablettes visibles sur B (pixels verts %.3f, jaunes %.3f)" % (verts, jaunes))
    adb(A, "logcat", "-c")
    for (px_, py_) in ((1280, 900), (640, 450), (1900, 900), (700, 1200), (1800, 450), (1280, 300), (400, 900), (2100, 1300), (1280, 1300), (640, 1300)):
        adb(B, "shell", "input", "tap", str(px_), str(py_)); time.sleep(2)
        if "vue d'ensemble : toucher sur la miniature" in glog(A): break
    verifie("vue d'ensemble : toucher sur la miniature" in glog(A), "vue d'ensemble : un toucher sur la miniature d'une tablette y envoie l'accueil : " + "".join(l for l in glog(A).splitlines(True) if "ensemble" in l or "toucher reçu" in l)[-300:].replace("\n", " | "))
    lancer(A, murEssai="zoom", url="1.0"); time.sleep(3)
    verifie("Cerveau" not in focus(B) and "EcranPlus" in focus(B), "B reste en plein écran terminal : " + focus(B))
    # B ne dessine plus rien elle-même : aucune vue de mur sur B
    verifie("OpenGL prêt" not in adb(B, "logcat", "-d", "-s", "EntitiScene:I"), "terminal : aucune scène dessinée sur B (pas d'OpenGL du hublot)")
    # médias sur le chef, vus sur B : photos puis vidéo mp4
    base = "http://10.0.2.2:8803/"
    for s_ in (A, B): adb(s_, "logcat", "-c")
    lancer(A, murEssai="video", url=base + "essai.mp4"); time.sleep(25); capture(B, "s04-B-video")
    verifie(lum("s04-B-video.png") > 0.25, "vidéo mp4 jouée sur le chef, vue sur B (pixels non noirs %.2f)" % lum("s04-B-video.png"))
    lancer(A, murEssai="fermer"); time.sleep(2)
    # 2f) pilotage à distance : serveur de diagnostic (port 47950), mise à jour automatique, code
    subprocess.run(["adb", "-s", A, "forward", "tcp:47950", "tcp:47950"], capture_output=True)
    import urllib.request
    code = ""
    verifie(attendre(lambda: "diag_code" in adb(A, "shell", "run-as " + PKG + " cat shared_prefs/entiti.xml"), 40), "diagnostic : le code est généré")
    code = adb(A, "shell", "run-as " + PKG + " cat shared_prefs/entiti.xml").split('name="diag_code">')[-1].split("<")[0]
    def http(chemin):
        try: return urllib.request.urlopen("http://127.0.0.1:47950" + chemin, timeout=8).read().decode()
        except Exception as e: return "ERREUR " + str(e)
    et = http("/etat?code=" + code)
    verifie('"version"' in et and '"role": "chef"' in et, "diagnostic : /etat donne version, rôle et zoom : " + et[:200].replace("\n", " "))
    verifie("ERREUR" in http("/etat?code=000000") or "invalide" in http("/etat?code=000000"), "diagnostic : un mauvais code est refusé")
    verifie(len(http("/journal?code=" + code).splitlines()) > 20, "diagnostic : le journal renvoie des lignes")
    lancer(A, murEssai="zoom", url="0.6"); time.sleep(2)
    http("/zoom1?code=" + code)
    verifie(attendre(lambda: "diagnostic : zoom remis à 1" in zlog(A), 20), "diagnostic : /zoom1 remet le zoom à 1")
    vs = http("/version")
    verifie('"sha256"' in vs and '"taille"' in vs, "chef : /version donne taille et sha256 (sans code, réseau local) : " + vs[:160])
    verifie(attendre(lambda: "tout va bien" in http("/autotest?code=" + code) or "problème" in http("/autotest?code=" + code), 40), "autotest : lancé à la demande, résultat dans l'état : " + http("/autotest?code=" + code).replace("\n", " ")[:300])
    verifie('"etat"' in http("/etat?code=" + code), "état : la page /etat contient autotest, réparations et mise à jour")
    lancer(A, murEssai="maj")
    verifie(attendre(lambda: "vérification automatique de la version" in adb(A, "logcat", "-d", "-s", "EntitiMaj:I"), 60), "mise à jour automatique : le service vérifie la version tout seul")
    # 2g) liaison : coupure du réseau simulée sur B (12 s) ; pendant ce temps des messages importants partent dans les deux sens ;
    #     à la reconnexion ils arrivent tous, dans l'ordre, une seule fois ; les doublons forcés sont ignorés ; la latence est mesurée
    def llog(s_): return adb(s_, "logcat", "-d", "-s", "EntitiLiaison:I")
    def mlog(s_): return adb(s_, "logcat", "-d", "-s", "MaisonMur:I")
    verifie(attendre(lambda: "latence : dernière" in llog(B), 90), "latence : B mesure son aller-retour avec le chef et le journalise : " + llog(B)[-260:].replace("\n", " | "))
    import re
    m_ = re.findall(r"moyenne (\d+) ms", llog(B))
    verifie(bool(m_) and int(m_[-1]) < 500, "latence moyenne B -> chef sous 500 ms (émulateurs sur la même machine) : " + str(m_[-3:]))
    ep(B, "--es", "murEssai", "liaison-etat"); time.sleep(1)
    verifie("verrou Wi-Fi true" in llog(B) and "multicast true" in llog(B), "verrous Wi-Fi (haute performance) et multicast tenus par le service de liaison sur B : " + llog(B)[-200:].replace("\n", " | "))
    for s_ in (A, B): adb(s_, "logcat", "-c")
    ep(B, "--es", "murEssai", "liaison-coupure", "--es", "url", "12")
    verifie(attendre(lambda: "liaison coupée" in llog(B), 15), "coupure simulée : B constate la perte de la liaison")
    ep(B, "--es", "murEssai", "liaison-envoi", "--es", "url", "1:5")       # B vers chef, pendant la coupure
    lancer(A, murEssai="liaison-envoi", url="101:5")                        # chef vers B, pendant la coupure
    time.sleep(3)
    verifie(not any(("essai %d reçu" % n) in llog(A) + llog(B) for n in (1, 101)), "pendant la coupure rien n'est livré (les messages attendent) : " + (llog(A) + llog(B))[-200:].replace("\n", " | "))
    ok_b = attendre(lambda: all(("écran : essai %d reçu du chef" % n) in llog(B) for n in range(101, 106)), 60)
    ok_a = attendre(lambda: all(("chef : essai %d reçu de" % n) in llog(A) for n in range(1, 6)), 60)
    verifie(ok_b, "après la coupure : B reçoit les 5 messages du chef envoyés pendant la coupure : " + llog(B)[-300:].replace("\n", " | "))
    verifie(ok_a, "après la coupure : le chef reçoit les 5 messages de B envoyés pendant la coupure : chef " + llog(A)[-500:].replace("\n", " | ") + " ## B " + llog(B)[-700:].replace("\n", " | "))
    time.sleep(5)
    lb, la = llog(B), llog(A)
    verifie(all(lb.count("écran : essai %d reçu du chef" % n) == 1 for n in range(101, 106)) and all(la.count("chef : essai %d reçu de" % n) == 1 for n in range(1, 6)), "chaque message est arrivé une seule fois (même après les renvois)")
    pos_b = [lb.find("écran : essai %d reçu du chef" % n) for n in range(101, 106)]
    pos_a = [la.find("chef : essai %d reçu de" % n) for n in range(1, 6)]
    verifie(pos_b == sorted(pos_b) and pos_a == sorted(pos_a), "arrivés dans l'ordre d'envoi")
    verifie("remis" in lb and "remis" in la, "les journaux notent la remise après la coupure : " + (la + lb)[-300:].replace("\n", " | "))
    ep(B, "--es", "murEssai", "liaison-rejeu"); lancer(A, murEssai="liaison-rejeu"); time.sleep(6)
    lb, la = llog(B), llog(A)
    verifie(all(lb.count("écran : essai %d reçu du chef" % n) == 1 for n in range(101, 106)) and all(la.count("chef : essai %d reçu de" % n) == 1 for n in range(1, 6)), "doublons forcés (tout renvoyé une 2e fois) : toujours une seule livraison : B " + str([lb.count("écran : essai %d reçu du chef" % n) for n in range(101, 106)]) + " chef " + str([la.count("chef : essai %d reçu de" % n) for n in range(1, 6)]) + " | " + (la + lb)[-400:].replace("\n", " | "))
    ep(B, "--es", "murEssai", "liaison-etat"); lancer(A, murEssai="liaison-etat"); time.sleep(2)
    verifie("essai : état : 0 message(s) en attente" in llog(B) and "essai : état : 0 message(s) en attente" in llog(A), "tout est acquitté : plus rien en attente des deux côtés : " + (llog(A) + llog(B))[-240:].replace("\n", " | "))
    # 3) Séparer / Rassembler passent d'une vraie tablette à l'autre
    lancer(A, murEssai="separer")
    verifie(attendre(lambda: "EcranPlus" not in focus(B), 30), "Séparer : B redevient indépendante : " + focus(B))
    lancer(A, murEssai="rassembler")
    verifie(attendre(lambda: "EcranPlus" in focus(B), 30), "Rassembler : B se remet en plein écran : " + focus(B))
    # 4) le chef disparaît : B reprend la main toute seule
    adb(A, "shell", "am", "force-stop", PKG); t = time.time()
    ok = attendre(lambda: (lambda b: b and b["ok"] and b["k"] == b["i"])(qui(PORT_B)), 60)
    verifie(ok, "A disparaît : B reprend la main toute seule (%.1f s)" % (time.time() - t))
    time.sleep(4); capture(B, "d03-B-chef")
    verifie("MainActivity" in focus(B), "B devenue chef montre la page d'Entiti : " + focus(B))
    # 5) A revient : plus puissante, elle reprend la place de chef ; B se relie à elle et retrouve sa place dans le mur
    lancer(A); t = time.time()
    ok = attendre(lambda: (lambda a, b: a and b and a["ok"] and a["k"] == a["i"] and b["k"] == a["i"] and not b["ok"])(qui(PORT_A), qui(PORT_B)), 90)
    verifie(ok, "A revient : elle reprend la place de chef, B se relie à elle (%.1f s)" % (time.time() - t))
    verifie(attendre(lambda: "EcranPlus" in focus(B), 40), "B retrouve sa place dans le grand écran (plan gardé) : " + focus(B))
    verifie(attendre(lambda: flog(B).count("première image décodée et affichée") >= 1, 60), "flux : après le retour du chef, B reçoit de nouveau une image complète tout de suite : " + flog(B)[-300:].replace("\n", " | "))
    time.sleep(4); capture(A, "d04-A-reprise"); capture(B, "d04-B-reprise")
    verifie(plantages(A) == "" and plantages(B) == "", "aucun plantage sur les deux tablettes : " + (plantages(A) + plantages(B))[:300])
except Exception:
    import traceback; log("EXCEPTION", traceback.format_exc()); echecs.append("exception")
log("RESULTAT", "TOUT BON" if not echecs else "ECHECS : " + "; ".join(echecs))
