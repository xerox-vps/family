#!/usr/bin/env python3
"""Serve Family Hubs Web Beta static assets on loopback via Cloudflare Tunnel."""
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import urlsplit
import json
import os

ROOT = Path(os.environ.get("FAMILY_HUBS_WEB_ROOT", "/opt/family-hubs-web"))
HOSTS = {"xeroxhub.site", "app.xeroxhub.site", "admin.xeroxhub.site"}
ASSETS = {"/": ("index.html","text/html; charset=utf-8"),"/index.html": ("index.html","text/html; charset=utf-8"),"/app.js": ("app.js","application/javascript; charset=utf-8"), "/admin.js": ("admin.js","application/javascript; charset=utf-8"), "/vendor/qrcode.min.js": ("vendor/qrcode.min.js","application/javascript; charset=utf-8"), "/.well-known/assetlinks.json": (".well-known/assetlinks.json","application/json; charset=utf-8")}
CSP = ("default-src 'self'; "
       "script-src 'self' https://www.gstatic.com https://apis.google.com https://www.googleapis.com; "
       "style-src 'self' 'unsafe-inline'; "
       "connect-src 'self' https://*.googleapis.com https://*.firebaseio.com "
       "https://*.firebaseapp.com https://*.google.com wss://*.googleapis.com; "
       "frame-src https://*.firebaseapp.com https://accounts.google.com; "
       "img-src 'self' data: https:; object-src 'none'; base-uri 'none'; "
       "frame-ancestors 'none'; form-action 'self'")

class Handler(BaseHTTPRequestHandler):
    server_version = "FamilyHubsWeb/0.2"
    sys_version = ""
    def log_message(self, format, *args):
        # Request URLs may contain secret invitation codes or OAuth query values.
        # Suppress Python's default request logging to keep those out of journald.
        return

    def do_GET(self): self.respond(head_only=False)
    def do_HEAD(self): self.respond(head_only=True)
    def do_POST(self): self.respond(head_only=False, method_not_allowed=True)
    def respond(self, head_only=False, method_not_allowed=False):
        host = self.headers.get("Host","").split(":")[0].strip().lower().rstrip(".")
        path = urlsplit(self.path).path
        status, body, content_type = 404, b"Not found\n", "text/plain; charset=utf-8"
        if method_not_allowed:
            status, body = 405, b"Method not allowed\n"
        elif host == "api.xeroxhub.site":
            content_type = "application/json; charset=utf-8"
            status = 200 if path in ("/health","/healthz") else 503
            body = json.dumps({"service":"family-hubs-api","status":"web_beta" if status == 200 else "not_deployed",
              "production_backend":False,"firebase_project":"familyhubst"}).encode()
        elif host in HOSTS:
            if path == "/healthz": status, body = 200, b"ok\n"
            elif path in ASSETS:
                file, content_type = ASSETS[path]
                if host == "admin.xeroxhub.site" and path in ("/", "/index.html"):
                    file = "admin.html"
                try:
                    body = (ROOT / file).read_bytes()
                    status = 200
                except OSError:
                    status, body = 503, b"Asset not available\n"
        self.send_response(status)
        self.send_header("Content-Type", content_type)
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Cache-Control", "no-store")
        self.send_header("X-Content-Type-Options", "nosniff")
        self.send_header("Referrer-Policy", "no-referrer")
        if host == "admin.xeroxhub.site":
            self.send_header("X-Robots-Tag", "noindex, nofollow")
        self.send_header("X-Frame-Options", "DENY")
        self.send_header("Permissions-Policy", "camera=(), microphone=(), geolocation=(self)")
        if content_type.startswith("text/html"):
            self.send_header("Content-Security-Policy", CSP)
        self.end_headers()
        if not head_only: self.wfile.write(body)

if __name__ == "__main__":
    ThreadingHTTPServer((os.environ.get("FAMILY_HUBS_BIND", "127.0.0.1"), int(os.environ.get("FAMILY_HUBS_PORT", "8788"))), Handler).serve_forever()
