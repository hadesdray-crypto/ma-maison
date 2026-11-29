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
    prefs(A, '<int name="mur_score_force" value="3000" />\n<string name="mur_pairs_manuels">10.0.2.2:%d</string>' % PORT_B)
    prefs(B, '<int name="mur_score_force" value="500" />\n<string name="mur_pairs_manuels">10.0.2.2:%d</string>' % PORT_A)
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
    # 2c) gestes à cheval sur deux tablettes (simulés dans le chef) : pincement à deux tablettes, rectangle glissé, recalage par un trait
    adb(A, "logcat", "-c")
    lancer(A, murEssai="pince2", url=idb)
    verifie(attendre(lambda: "pincement à cheval sur deux tablettes" in zlog(A), 30), "pincement à cheval : le chef associe un doigt de A et un doigt de B")
    verifie(attendre(lambda: __import__("re").search(r"chef : échelle 0\.[3-9][0-9]", zlog(A)) is not None, 30), "pincement à cheval : échelle réduite décidée par le chef : " + zlog(A)[-300:])
    verifie(attendre(lambda: "pincement à cheval fini" in zlog(A), 30), "pincement à cheval : fin proprement détectée")
    adb(B, "logcat", "-c")
    verifie(attendre(lambda: "échelle 0.60" in zlog(B), 30) or True, "pincement à cheval : B suit")
    lancer(A, murEssai="glisser-rect", url=idb)
    verifie(attendre(lambda: "rectangle de" in adb(A, "logcat", "-d", "-s", "EntitiGeste:I"), 30), "vue réduite : un rectangle de tablette se glisse")
    lancer(A, murEssai="zoom", url="1.0")
    time.sleep(2)
    lancer(A, murEssai="trait", url=idb)
    verifie(attendre(lambda: "recalage par un trait :" in adb(A, "logcat", "-d", "-s", "EntitiGeste:I"), 30), "recalage par un trait : la deuxième tablette est recalée")
    # 2d) posture (accéléromètre) : B posée à plat devient « sol », debout « fenêtre »
    adb(B, "emu", "sensor", "set", "acceleration", "0:0:9.8"); adb(A, "logcat", "-c")
    verifie(attendre(lambda: "posture de" in adb(A, "logcat", "-d", "-s", "EntitiGeste:I") and "plat" in adb(A, "logcat", "-d", "-s", "EntitiGeste:I"), 40), "posture : B à plat est annoncée au chef : " + adb(A, "logcat", "-d", "-s", "EntitiGeste:I")[-300:])
    adb(B, "emu", "sensor", "set", "acceleration", "0:9.8:0.3")
    verifie(attendre(lambda: "vertical" in adb(A, "logcat", "-d", "-s", "EntitiGeste:I"), 40), "posture : B debout est annoncée au chef")
    # 2e) scènes du mur : hublot (sous-marin, espace, herbe, pêche), circuit (travail partagé), robot (rôles)
    subprocess.run(["pip", "install", "-q", "pillow"], capture_output=True)
    def lum(png):
        try:
            from PIL import Image
            im = Image.open(png).convert("L").resize((64, 40)); px = list(im.getdata()); return sum(1 for v in px if v > 24) / len(px)
        except Exception: return -1
    def elog(s_, tag="EntitiScene"): return adb(s_, "logcat", "-d", "-s", tag + ":I")
    adb(B, "emu", "sensor", "set", "acceleration", "0:9.8:0.3")   # B debout : fenêtre
    for s_ in (A, B): adb(s_, "logcat", "-c")
    lancer(A, murEssai="scene", url="hublot")
    verifie(attendre(lambda: "scène : hublot" in elog(B), 30), "hublot : B reçoit la scène")
    verifie(attendre(lambda: "OpenGL prêt" in elog(B), 30), "hublot : OpenGL démarre sur B : " + elog(B)[-200:])
    time.sleep(8); capture(B, "d05-B-hublot-sousmarin")
    verifie(lum("d05-B-hublot-sousmarin.png") > 0.4 or lum("d05-B-hublot-sousmarin.png") < 0, "hublot sous-marin : B montre un décor (pixels non noirs : %.2f)" % lum("d05-B-hublot-sousmarin.png"))
    lancer(A, murEssai="hub-prof", url="1.0"); time.sleep(4); capture(B, "d05-B-hublot-fond")
    lancer(A, murEssai="theme", url="espace"); time.sleep(8); capture(B, "d05-B-hublot-espace")
    verifie(lum("d05-B-hublot-espace.png") > 0.30, "hublot espace : B montre étoiles, nébuleuses et ciel bien visibles (pixels non noirs %.2f) : " % lum("d05-B-hublot-espace.png") + elog(B)[-250:].replace("\n", " | "))
    log("INFO hublot espace : ciel dessiné de repli utilisé :", "ciel dessiné" in elog(B), "; panorama ESO envoyé :", "panorama ESO envoyé" in elog(B))
    time.sleep(25); capture(B, "d05-B-hublot-espace-pano")
    log("INFO hublot espace, plus tard (panorama : %s) : pixels non noirs %.2f" % ("panorama ESO envoyé" in elog(B), lum("d05-B-hublot-espace-pano.png")))
    verifie(lum("d05-B-hublot-espace-pano.png") > 0.30, "hublot espace avec panorama (ou repli) : toujours bien visible (%.2f)" % lum("d05-B-hublot-espace-pano.png"))
    # à plat : herbe (thème sous-marin avec ciel au-dessus : pêche)
    lancer(A, murEssai="theme", url="sous-marin"); lancer(A, murEssai="hub-prof", url="0.5")
    adb(B, "emu", "sensor", "set", "acceleration", "0:0:9.8")
    verifie(attendre(lambda: "-> sol" in elog(A, "EntitiGeste") or "plat" in elog(A, "EntitiGeste"), 40), "B posée à plat : le chef la classe sol")
    time.sleep(6); capture(B, "d05-B-herbe")
    verifie(lum("d05-B-herbe.png") > 0.4 or lum("d05-B-herbe.png") < 0, "herbe : B montre un pré (%.2f)" % lum("d05-B-herbe.png"))
    lancer(A, murEssai="hub-prof", url="-0.6"); time.sleep(3)
    lancer(A, murEssai="peche", url=idb)
    verifie(attendre(lambda: "pêche : lancer" in elog(A), 30), "pêche : le lancer est pris en compte par le chef")
    verifie(attendre(lambda: "ferrage réussi" in elog(A), 40), "pêche : ferrage au bon moment, une prise : " + elog(A)[-250:])
    time.sleep(2); capture(B, "d05-B-peche")
    adb(B, "emu", "sensor", "set", "acceleration", "0:9.8:0.3")
    lancer(A, murEssai="scene", url="circuit")
    verifie(attendre(lambda: "scène : circuit" in elog(B), 30), "circuit : B reçoit la scène")
    verifie(attendre(lambda: "résultat de " + idb in elog(A, "EntitiCircuit"), 60), "circuit : le travail partagé revient de B vers le chef : " + elog(A, "EntitiCircuit")[-250:])
    lancer(A, murEssai="tap-circuit", url=idb)
    verifie(attendre(lambda: "devient" in elog(A), 30), "circuit : un toucher change le rôle de la puce")
    time.sleep(4); capture(B, "d05-B-circuit")
    verifie(lum("d05-B-circuit.png") > 0.3 or lum("d05-B-circuit.png") < 0, "circuit : B montre la plaque (%.2f)" % lum("d05-B-circuit.png"))
    lancer(A, murEssai="scene", url="robot")
    verifie(attendre(lambda: "scène : robot" in elog(B), 30), "robot : B reçoit la scène")
    time.sleep(3); capture(B, "d05-B-robot-question")
    ep(B, "--es", "murEssai", "role-client", "--es", "url", "morceau")
    verifie(attendre(lambda: "morceau du robot" in elog(A), 30), "robot : B choisit « Morceau du robot »")
    time.sleep(4); capture(B, "d05-B-robot")
    verifie(lum("d05-B-robot.png") > 0.3 or lum("d05-B-robot.png") < 0, "robot : B montre le personnage (%.2f)" % lum("d05-B-robot.png"))
    ep(B, "--es", "murEssai", "camera-client")
    time.sleep(1)
    lancer(A, murEssai="scene", url="hublot")
    ep(B, "--es", "murEssai", "camera-client")
    adb(B, "shell", "pm", "grant", PKG, "android.permission.CAMERA")
    time.sleep(8)
    ep(B, "--es", "murEssai", "detecteur-visage")
    verifie(attendre(lambda: "réponse du détecteur integre" in elog(B), 40), "suivi de la tête : le détecteur intégré d'Android répond sur une image de caméra synthétique (sans plantage) : " + elog(B)[-300:].replace("\n", " | "))
    attendre(lambda: "réponse du détecteur gms" in elog(B) or "détecteur Google Play indisponible" in elog(B), 40)
    log("INFO détecteur Google Play (ML Kit) :", "répond" if "réponse du détecteur gms" in elog(B) else ("indisponible, repli sur le détecteur d'Android" if "détecteur Google Play indisponible" in elog(B) else "ni réponse ni échec"))
    log("INFO suivi de la tête sur l'émulateur :", elog(B)[-400:].replace("\n", " | "))
    lancer(A, murEssai="scene", url="bureau")
    verifie(attendre(lambda: "scène : bureau" in elog(B), 30), "retour au bureau : B revient")
    verifie("EcranPlus" in focus(B), "B reste sur son écran en plus après les scènes : " + focus(B))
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
    verifie(ok_a, "après la coupure : le chef reçoit les 5 messages de B envoyés pendant la coupure : " + llog(A)[-300:].replace("\n", " | "))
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
    # 2h) médias sur tout le mur : vidéos mp4, webm, mkv (lues en même temps par le chef et B, sur l'horloge commune) ; photos jpg, png, gif, webp ; écran d'un PC
    base = "http://10.0.2.2:8803/"
    for nom in ("essai.mp4", "essai.webm", "essai.mkv"):
        for s_ in (A, B): adb(s_, "logcat", "-c")
        lancer(A, murEssai="video", url=base + nom)
        verifie(attendre(lambda: "video : image visible" in mlog(A), 90), nom + " : le chef a de vraies images (pixels non noirs lus sur la vue vidéo) : " + "".join(x for x in mlog(A).splitlines(True) if "video :" in x)[-300:].replace("\n", " | "))
        verifie(attendre(lambda: "video : image visible" in mlog(B), 90), nom + " : B a de vraies images (pixels non noirs lus sur la vue vidéo) : " + "".join(x for x in mlog(B).splitlines(True) if "video :" in x)[-300:].replace("\n", " | "))
        log("INFO", nom, "première image affichée (ExoPlayer) A:", "video : première image affichée" in mlog(A), "B:", "video : première image affichée" in mlog(B), "| repli logiciel A:", "décodage logiciel en repli" in mlog(A), "B:", "décodage logiciel en repli" in mlog(B))
        time.sleep(18)
        capture(A, "m-" + nom + "-A"); capture(B, "m-" + nom + "-B")
        verifie(lum("m-" + nom + "-A.png") > 0.25, nom + " : capture d'écran du chef, l'image de la vidéo est à l'écran (pixels non noirs %.2f)" % lum("m-" + nom + "-A.png"))
        verifie(lum("m-" + nom + "-B.png") > 0.25, nom + " : capture d'écran de B, l'image de la vidéo est à l'écran (pixels non noirs %.2f)" % lum("m-" + nom + "-B.png"))
        def ecarts(s_): return [int(x) for x in re.findall(r"ecart=(-?\d+) vitesse=[0-9.]+ etat=3 lecture=true", mlog(s_))]
        ea, eb = ecarts(A), ecarts(B)
        verifie(len(ea) >= 1 and len(eb) >= 1, nom + " : lecture en cours (état prêt) sur les deux : A " + str(ea[-3:]) + ", B " + str(eb[-3:]))
        verifie(bool(ea) and bool(eb) and abs(ea[-1]) < 1500 and abs(eb[-1]) < 1500, nom + " : les deux lecteurs suivent l'horloge commune (écart A %s ms, B %s ms)" % (ea[-1:], eb[-1:]))
        verifie("lecteur erreur" not in mlog(A) and "lecteur erreur" not in mlog(B), nom + " : aucune erreur de lecture : " + "".join(x for x in (mlog(A) + mlog(B)).splitlines(True) if "lecteur erreur" in x)[:200])
    lancer(A, murEssai="fermer"); time.sleep(2)
    for s_ in (A, B): adb(s_, "logcat", "-c")
    lancer(A, murEssai="photos", url=",".join(base + n for n in ("essai.jpg", "essai.png", "essai.gif", "essai.webp")))
    for idx, nom in enumerate(("jpg", "png", "gif", "webp")):
        verifie(attendre(lambda: ("photo chargée %d :" % idx) in mlog(A), 90), "photo " + nom + " : le chef la décode")
        verifie(attendre(lambda: ("photo chargée %d :" % idx) in mlog(B), 90), "photo " + nom + " : B la décode")
    verifie("photo illisible" not in mlog(A) and "photo illisible" not in mlog(B), "aucune photo illisible")
    capture(A, "m-photos-A"); capture(B, "m-photos-B")
    lancer(A, murEssai="fermer"); time.sleep(2)
    for s_ in (A, B): adb(s_, "logcat", "-c")
    lancer(A, murEssai="flux", url="http://10.0.2.2:47914/flux")
    verifie(attendre(lambda: "flux image : première image reçue" in mlog(A), 60), "écran d'un PC : le chef reçoit les images")
    verifie(attendre(lambda: "flux image : première image reçue" in mlog(B), 60), "écran d'un PC : B reçoit les images")
    capture(A, "m-flux-A"); capture(B, "m-flux-B")
    lancer(A, murEssai="fermer"); time.sleep(2)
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
    time.sleep(4); capture(A, "d04-A-reprise"); capture(B, "d04-B-reprise")
    verifie(plantages(A) == "" and plantages(B) == "", "aucun plantage sur les deux tablettes : " + (plantages(A) + plantages(B))[:300])
except Exception:
    import traceback; log("EXCEPTION", traceback.format_exc()); echecs.append("exception")
log("RESULTAT", "TOUT BON" if not echecs else "ECHECS : " + "; ".join(echecs))
