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
    x = "<?xml version='1.0' encoding='utf-8' standalone='yes' ?>\n<map>\n<boolean name=\"mur_v12\" value=\"true\" />\n<string name=\"mur_role\">auto</string>\n" + extra + "\n</map>\n"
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
    # 2b) zoom partagé : le chef rétrécit le mur, l'autre tablette reçoit la même échelle ; retour à 1 partout
    lancer(A, murEssai="zoom", url="0.3")
    verifie(attendre(lambda: "échelle 0.3" in adb(B, "logcat", "-d", "-s", "EntitiZoom:I"), 30), "zoom : B reçoit l'échelle 0,3 décidée par le chef")
    lancer(A, murEssai="zoom", url="1.0")
    verifie(attendre(lambda: "échelle 1.0" in adb(B, "logcat", "-d", "-s", "EntitiZoom:I"), 30), "zoom : retour à l'échelle 1 sur B")
    verifie("EcranPlus" in focus(B), "B reste sur son écran en plus après le zoom : " + focus(B))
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
