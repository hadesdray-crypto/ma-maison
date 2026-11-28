# Pilote l'appli sur l'appareil virtuel : touche un texte, appui long, télécommande, captures.
import subprocess, sys, re, time
def adb(*a): return subprocess.run(["adb"] + list(a), capture_output=True, text=True).stdout
m = re.search(r"(\d+)x(\d+)", adb("shell", "wm", "size")); L, H = int(m.group(1)), int(m.group(2))
rot = adb("shell", "dumpsys", "input")
if "SurfaceOrientation: 1" in rot or "SurfaceOrientation: 3" in rot: L, H = H, L
def ecran():
    adb("shell", "uiautomator", "dump", "/sdcard/ui.xml")
    return adb("shell", "cat", "/sdcard/ui.xml")
def glisser(bas=True):
    a, b = (int(H * 0.72), int(H * 0.38)) if bas else (int(H * 0.38), int(H * 0.72))
    adb("shell", "input", "swipe", str(L // 2), str(a), str(L // 2), str(b), "400"); time.sleep(1)
def trouver(texte, exact, defile=6):
    for _ in range(defile + 1):
        x = ecran()
        for m in re.finditer(r'text="([^"]*)"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', x):
            if (m.group(1).lower() == texte.lower()) if exact else m.group(1).lower().startswith(texte.lower()):
                x1, y1, x2, y2 = map(int, m.groups()[1:])
                return (x1 + x2) // 2, (y1 + y2) // 2
        glisser()
    print("INTROUVABLE :", texte); return None
def toucher(texte, exact=False, long=False):
    p = trouver(texte, exact)
    if not p: return False
    if long: adb("shell", "input", "swipe", str(p[0]), str(p[1]), str(p[0]), str(p[1]), "900")
    else: adb("shell", "input", "tap", str(p[0]), str(p[1]))
    time.sleep(2); return True
def capture(nom):
    adb("shell", "screencap", "-p", "/sdcard/c.png"); adb("pull", "/sdcard/c.png", nom + ".png")
def textes():
    return re.findall(r'text="([^"]+)"', ecran())
def focus():
    x = ecran()
    m = re.search(r'<node[^>]*focused="true"[^>]*>', x)
    if not m: return ""
    t = re.search(r'text="([^"]*)"', m.group(0))
    if t and t.group(1): return t.group(1)
    s = re.search(r'<node[^>]*selected="true"[^>]*>', x[m.end():])
    zone = x[m.end() + (s.end() if s else 0) - (len(s.group(0)) if s else 0):]
    t = re.search(r'text="([^"]+)"', zone)
    return t.group(1) if t else ""
def touche(code): adb("shell", "input", "keyevent", str(code)); time.sleep(0.7)
def aller(texte):
    # Télécommande : parcourt chaque rangée vers la droite, puis descend ; repart du haut une fois si besoin
    for tour in range(2):
        precedent_bas = None
        for _ in range(16):
            f = focus()
            if f.startswith(texte): return True
            vu = f
            for _ in range(8):
                touche(22); f = focus()
                if f.startswith(texte): return True
                if f == vu: break
                vu = f
            touche(20); f = focus()
            if f.startswith(texte): return True
            if f == precedent_bas: break
            precedent_bas = f
        for _ in range(25): touche(19)
    print("INATTEIGNABLE à la télécommande :", texte); return False
def saisir(texte):
    # Touche le premier champ de saisie, puis tape le texte (les espaces s'écrivent %s)
    for m in re.finditer(r'class="android.widget.EditText"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', ecran()):
        x1, y1, x2, y2 = map(int, m.groups())
        adb("shell", "input", "tap", str((x1 + x2) // 2), str((y1 + y2) // 2)); time.sleep(1)
        adb("shell", "input", "text", texte.replace(" ", "%s")); time.sleep(2)
        return True
    print("CHAMP INTROUVABLE"); return False
for e in sys.argv[1:]:
    if e.startswith("saisir:"): print("saisir", e[7:], saisir(e[7:]))
    elif e == "effacer":
        for m in re.finditer(r'class="android.widget.EditText"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', ecran()):
            x1, y1, x2, y2 = map(int, m.groups())
            adb("shell", "input", "tap", str((x1 + x2) // 2), str((y1 + y2) // 2)); time.sleep(1)
            adb("shell", "input", "keyevent", "123")
            for _ in range(40): adb("shell", "input", "keyevent", "67")
            break
    elif e.startswith("tapx:"): print("toucher exact", e[5:], toucher(e[5:], exact=True))
    elif e.startswith("tap:"): print("toucher", e[4:], toucher(e[4:]))
    elif e.startswith("tap1:"):
        p = trouver(e[5:], False, 0)
        if p: adb("shell", "input", "tap", str(p[0]), str(p[1])); time.sleep(2)
        print("toucher", e[5:], bool(p))
    elif e.startswith("long:"): print("appui long", e[5:], toucher(e[5:], exact=True, long=True))
    elif e.startswith("cap:"): capture(e[4:]); print("capture", e[4:], textes())
    elif e.startswith("dormir:"): time.sleep(int(e[7:]))
    elif e.startswith("touche:"):
        code, _, n = e[7:].partition("x")
        for _ in range(int(n or 1)): adb("shell", "input", "keyevent", code); time.sleep(0.6)
        time.sleep(1)
    elif e == "appuilong": adb("shell", "input", "keyevent", "--longpress", "23"); time.sleep(2)
    elif e == "retour": adb("shell", "input", "keyevent", "4"); time.sleep(2)
    elif e == "bas": glisser()
    elif e == "haut":
        for _ in range(6): glisser(False)
    elif e == "focus": print("élément choisi :", focus())
    elif e.startswith("aller:"): print("télécommande vers", e[6:], aller(e[6:]))
