#!/usr/bin/env python3
"""Serve Family Hubs Web Beta static assets on loopback via Cloudflare Tunnel."""
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import urlsplit
from screen_relay import PATH_PATTERN, ScreenRelay
import json
import os
import re

ROOT = Path(os.environ.get("FAMILY_HUBS_WEB_ROOT", "/opt/family-hubs-web"))
SCREEN_RELAY = ScreenRelay(ROOT)
HOSTS = {"xeroxhub.site", "app.xeroxhub.site", "admin.xeroxhub.site"}
ASSETS = {"/": ("index.html","text/html; charset=utf-8"),"/index.html": ("index.html","text/html; charset=utf-8"),"/app.js": ("app.js","application/javascript; charset=utf-8"), "/admin.js": ("admin.js","application/javascript; charset=utf-8"), "/vendor/qrcode.min.js": ("vendor/qrcode.min.js","application/javascript; charset=utf-8"), "/.well-known/assetlinks.json": (".well-known/assetlinks.json","application/json; charset=utf-8")}
CSP = ("default-src 'self'; "
       "script-src 'self' https://www.gstatic.com https://apis.google.com https://www.googleapis.com; "
       "style-src 'self' 'unsafe-inline'; "
       "connect-src 'self' https://*.googleapis.com https://*.firebaseio.com "
       "https://*.firebaseapp.com https://*.google.com wss://*.googleapis.com; "
       "frame-src https://*.firebaseapp.com https://accounts.google.com https://www.openstreetmap.org; "
       "img-src 'self' data: blob: https:; object-src 'none'; base-uri 'none'; "
       "frame-ancestors 'none'; form-action 'self'")

APK_FILE = "FamilyHub-0.5.1-beta.apk"
STAGED_RELEASE_APK_FILES = {"FamilyHub-1.0.0-rc1.apk", "FamilyHub-1.0.0-rc2.apk"}
LEGACY_APK_FILES = {"FamilyHub-0.5.0-beta.apk", "FamilyHub-0.4.3-beta.apk", "FamilyHub-0.4.2-beta.apk", "FamilyHub-0.4.1-beta.apk", "FamilyHub-0.4.0-beta.apk", "FamilyHub-0.3.2-beta.apk", "FamilyHub-0.3.1-beta.apk"}
APK_PATH = "/downloads/" + APK_FILE
APK_MIME = "application/vnd.android.package-archive"

class Handler(BaseHTTPRequestHandler):
    server_version = "FamilyHubsWeb/0.2"
    sys_version = ""
    def log_message(self, format, *args):
        # Request URLs may contain secret invitation codes or OAuth query values.
        # Suppress Python's default request logging to keep those out of journald.
        return

    def serve_apk(self, filename=APK_FILE, head_only=False):
        """Stream the APK and honor HTTP byte ranges for resumable downloads."""
        file_path = ROOT / "downloads" / filename
        if file_path.is_symlink():
            return self.send_apk_error(503, "APK unavailable")
        try:
            stream = file_path.open("rb")
            size = os.fstat(stream.fileno()).st_size
            if size < 1024 * 1024:
                stream.close()
                return self.send_apk_error(503, "APK unavailable")
        except OSError:
            return self.send_apk_error(503, "APK unavailable")
        with stream:
            start, end = 0, size - 1
            raw_range = self.headers.get("Range", "")
            if raw_range:
                match = re.fullmatch(r"bytes=(\d*)-(\d*)", raw_range)
                if not match or (not match.group(1) and not match.group(2)):
                    return self.send_apk_error(416, "Invalid Range", size=size)
                first, last = match.group(1), match.group(2)
                if not first:
                    suffix = int(last)
                    if suffix <= 0:
                        return self.send_apk_error(416, "Invalid Range", size=size)
                    start = max(0, size - suffix)
                else:
                    start = int(first)
                    if last:
                        end = min(size - 1, int(last))
                if start >= size or start > end:
                    return self.send_apk_error(416, "Invalid Range", size=size)
            count = end - start + 1
            self.send_response(206 if raw_range else 200)
            self.send_header("Content-Type", APK_MIME)
            self.send_header("Content-Length", str(count))
            self.send_header("Content-Disposition", 'attachment; filename="' + filename + '"')
            self.send_header("Accept-Ranges", "bytes")
            if raw_range:
                self.send_header("Content-Range", f"bytes {start}-{end}/{size}")
            self.send_header("Cache-Control", "no-store")
            self.send_header("X-Content-Type-Options", "nosniff")
            self.send_header("Referrer-Policy", "no-referrer")
            self.send_header("X-Frame-Options", "DENY")
            self.end_headers()
            if not head_only:
                stream.seek(start)
                remaining = count
                while remaining:
                    chunk = stream.read(min(65536, remaining))
                    if not chunk:
                        break
                    self.wfile.write(chunk)
                    remaining -= len(chunk)

    def send_apk_error(self, status, message, size=None):
        body = (message + "\n").encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "text/plain; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Cache-Control", "no-store")
        self.send_header("X-Content-Type-Options", "nosniff")
        self.send_header("Referrer-Policy", "no-referrer")
        self.send_header("X-Frame-Options", "DENY")
        if size is not None:
            self.send_header("Content-Range", f"bytes */{size}")
        self.end_headers()
        if self.command != "HEAD":
            self.wfile.write(body)

    def do_GET(self): self.respond(head_only=False)
    def do_HEAD(self): self.respond(head_only=True)
    def do_POST(self): self.respond(head_only=False, method_not_allowed=True)
    def do_DELETE(self): self.respond(head_only=False, method_not_allowed=True)
    def respond(self, head_only=False, method_not_allowed=False):
        host = self.headers.get("Host","").split(":")[0].strip().lower().rstrip(".")
        path = urlsplit(self.path).path
        # Only the app origin exposes the opt-in, authenticated screen relay.
        # All other routes keep the existing strict static-server behavior.
        relay_route = PATH_PATTERN.fullmatch(path)
        if host == "app.xeroxhub.site" and relay_route:
            return SCREEN_RELAY.handle(
                self, relay_route.group(1), relay_route.group(2), self.command
            )
        known_apks = {APK_PATH} | {"/downloads/" + old for old in LEGACY_APK_FILES | STAGED_RELEASE_APK_FILES}
        if not method_not_allowed and host in {"xeroxhub.site", "app.xeroxhub.site"} and path in known_apks:
            return self.serve_apk(filename=path.rsplit("/", 1)[-1], head_only=head_only)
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
