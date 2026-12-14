"""Faux Ollama pour l'essai : répond comme l'IA locale du PC (modèle « faux-llm »)."""
import json
from http.server import BaseHTTPRequestHandler, HTTPServer

class H(BaseHTTPRequestHandler):
    def log_message(self, *a): pass
    def _j(self, o):
        c = json.dumps(o).encode(); self.send_response(200); self.send_header("Content-Type", "application/json"); self.send_header("Content-Length", str(len(c))); self.end_headers(); self.wfile.write(c)
    def do_GET(self):
        if self.path.startswith("/api/tags"): return self._j({"models": [{"name": "faux-llm:latest"}]})
        self.send_response(404); self.send_header("Content-Length", "0"); self.end_headers()
    def do_POST(self):
        n = int(self.headers.get("Content-Length") or 0)
        d = json.loads(self.rfile.read(n) or b"{}")
        q = d["messages"][-1]["content"]
        self._j({"model": d.get("model"), "message": {"role": "assistant", "content": "Réponse de l'IA du PC fixe à la question : " + q}})

HTTPServer(("127.0.0.1", 11434), H).serve_forever()
