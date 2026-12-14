"""Faux moteur de la maison pour l'essai (Home Assistant simulé) : quelques appareils, journal des ordres reçus.
   /_etat?id=...&etat=... change l'état d'un appareil ; /_journal montre les ordres reçus."""
import json
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import urlparse, parse_qs

APP = {
    "light.lampe_salon": ["on", "Lampe salon"],
    "light.lampe_cuisine": ["on", "Lampe cuisine"],
    "switch.prise_bureau": ["off", "Prise bureau"],
    "switch.veilleuse_chambre": ["on", "Veilleuse chambre"],
    "scene.soiree": ["scening", "Soirée cinéma"],
}
JOURNAL = []

class H(BaseHTTPRequestHandler):
    def log_message(self, *a): pass
    def _r(self, code, corps, type_="application/json"):
        c = corps if isinstance(corps, bytes) else corps.encode()
        self.send_response(code); self.send_header("Content-Type", type_); self.send_header("Content-Length", str(len(c))); self.end_headers(); self.wfile.write(c)
    def do_GET(self):
        u = urlparse(self.path)
        if u.path == "/api/states":
            return self._r(200, json.dumps([{"entity_id": k, "state": v[0], "attributes": {"friendly_name": v[1]}} for k, v in APP.items()]))
        if u.path == "/api/":
            return self._r(200, "{}")
        if u.path == "/_etat":
            q = parse_qs(u.query); APP[q["id"][0]][0] = q["etat"][0]
            return self._r(200, "ok")
        if u.path == "/_journal":
            return self._r(200, "\n".join(JOURNAL) + "\n", "text/plain; charset=utf-8")
        self._r(404, "{}")
    def do_POST(self):
        n = int(self.headers.get("Content-Length") or 0)
        d = json.loads(self.rfile.read(n) or b"{}")
        parts = urlparse(self.path).path.split("/")
        if len(parts) >= 5 and parts[1] == "api" and parts[2] == "services":
            dom, srv, ent = parts[3], parts[4], d.get("entity_id", "")
            JOURNAL.append("ORDRE %s.%s %s" % (dom, srv, ent))
            if ent in APP:
                if srv in ("turn_on", "open_cover", "unlock"): APP[ent][0] = "on"
                elif srv in ("turn_off", "close_cover", "lock"): APP[ent][0] = "off"
                elif srv == "toggle": APP[ent][0] = "off" if APP[ent][0] == "on" else "on"
        self._r(200, "[]")

ThreadingHTTPServer(("0.0.0.0", 8123), H).serve_forever()
