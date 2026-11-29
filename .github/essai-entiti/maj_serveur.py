# Faux serveur de mises à jour pour l'essai réel : liste des versions + apk, avec reprise (Range) et coupure volontaire de la première réponse.
import http.server, os, sys, threading
PORT = int(sys.argv[1]); DOSSIER = sys.argv[2]; COUPE = os.environ.get("COUPE") == "1"
journal = open("maj-serveur.log", "a", buffering=1)
etat = {"coupe": False}
class H(http.server.BaseHTTPRequestHandler):
    def log_message(self, *a): pass
    def do_GET(self):
        nom = self.path.split("?")[0].lstrip("/")
        f = os.path.join(DOSSIER, nom)
        if not os.path.isfile(f):
            self.send_response(404); self.end_headers(); return
        d = open(f, "rb").read()
        rng = self.headers.get("Range")
        journal.write("GET %s Range=%s\n" % (nom, rng))
        debut = 0
        if rng and rng.startswith("bytes="):
            debut = int(rng[6:].split("-")[0] or 0)
        if debut >= len(d) > 0 and rng:
            self.send_response(416); self.end_headers(); return
        self.send_response(206 if rng else 200)
        if rng: self.send_header("Content-Range", "bytes %d-%d/%d" % (debut, len(d) - 1, len(d)))
        self.send_header("Content-Length", str(len(d) - debut))
        self.send_header("Content-Type", "application/octet-stream" if nom.endswith(".apk") else "application/json")
        self.end_headers()
        corps = d[debut:]
        if COUPE and nom.endswith(".apk") and not rng and not etat["coupe"]:
            etat["coupe"] = True
            journal.write("coupure volontaire apres 1500000 octets\n")
            self.wfile.write(corps[:1500000]); self.wfile.flush(); self.close_connection = True
            try: self.connection.shutdown(2)
            except Exception: pass
            return
        self.wfile.write(corps)
http.server.ThreadingHTTPServer(("0.0.0.0", PORT), H).serve_forever()
