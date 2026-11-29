"""Entiti PC : envoie l'écran de cet ordinateur sur le réseau de la maison, pour l'afficher dans Entiti.
Gratuit, sans compte, rien ne sort du réseau local. Fermer la fenêtre arrête le partage."""
import io, os, socket, sys, threading, time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

PORT_HTTP = 47914   # flux d'images (MJPEG)
PORT_UDP = 47915    # les tablettes demandent « Entiti PC ? » en diffusion
LARGEUR = int(os.environ.get("ENTITI_LARGEUR", "1280"))
QUALITE = int(os.environ.get("ENTITI_QUALITE", "55"))
IPS = float(os.environ.get("ENTITI_IMAGES", "15"))
NOM = os.environ.get("ENTITI_NOM") or socket.gethostname()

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
    def do_GET(self):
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
    print("Entiti PC partage l'écran de « %s » sur le réseau de la maison (port %d). Ferme cette fenêtre pour arrêter." % (NOM, PORT_HTTP), flush=True)
    ThreadingHTTPServer(("0.0.0.0", PORT_HTTP), Reponse).serve_forever()
