"""Ephemeral, consent-first family screen frame relay.

Only a member using their own Firebase account can upload frames for that UID.
Only the actual family owner can view them. Frames are stored in RAM for <=5s,
never in logs, Firestore, or files. Authentication is checked with Firebase
Identity Toolkit; family role is checked with Firestore Security Rules.
"""
from __future__ import annotations

from dataclasses import dataclass
from pathlib import Path
from threading import Lock
from urllib import error, parse, request
import hashlib
import json
import re
import time

FRAME_TTL = 5.0
MAX_JPEG = 160_000
MAX_SESSIONS = 40
MIN_FRAME_INTERVAL = 1.0
PATH_PATTERN = re.compile(r"/api/screen/([A-Za-z0-9_-]{8,128})/([A-Za-z0-9_-]{8,128})")


@dataclass(frozen=True)
class Frame:
    jpeg: bytes
    sent_at: float


class RelayError(Exception):
    def __init__(self, code: int):
        super().__init__(str(code))
        self.code = code


class ScreenRelay:
    def __init__(self, root: Path, project_id: str = "familyhubst"):
        self.root = Path(root)
        self.project_id = project_id
        self.lock = Lock()
        self.frames: dict[tuple[str, str], Frame] = {}
        self.identity_cache: dict[str, tuple[float, str]] = {}
        self.role_cache: dict[tuple[str, str, str], tuple[float, bool]] = {}
        self._api_key: str | None = None

    @property
    def api_key(self) -> str:
        if self._api_key is None:
            # This is a public Firebase web client API key, not an Admin key.
            js = (self.root / "app.js").read_text(encoding="utf-8")
            match = re.search(r'apiKey:\s*"([^"]+)"', js)
            if not match:
                raise RelayError(503)
            self._api_key = match.group(1)
        return self._api_key

    @staticmethod
    def reply(handler, status: int, body: bytes = b"", mime: str = "text/plain"):
        handler.send_response(status)
        handler.send_header("Content-Type", mime)
        handler.send_header("Content-Length", str(len(body)))
        handler.send_header("Cache-Control", "no-store, max-age=0")
        handler.send_header("Pragma", "no-cache")
        handler.send_header("X-Content-Type-Options", "nosniff")
        handler.send_header("Referrer-Policy", "no-referrer")
        handler.end_headers()
        if handler.command != "HEAD" and body:
            handler.wfile.write(body)

    @staticmethod
    def token(handler) -> str:
        value = handler.headers.get("Authorization", "")
        if not value.startswith("Bearer "):
            raise RelayError(401)
        token = value[7:].strip()
        if not token or len(token) > 6000 or any(c.isspace() for c in token):
            raise RelayError(401)
        return token

    @staticmethod
    def _read_json(url: str, token: str | None = None, body: dict | None = None) -> dict:
        headers = {"Accept": "application/json"}
        if token is not None:
            headers["Authorization"] = "Bearer " + token
        if body is not None:
            headers["Content-Type"] = "application/json"
        payload = json.dumps(body).encode() if body is not None else None
        req = request.Request(url, data=payload, headers=headers,
                              method="POST" if body is not None else "GET")
        try:
            with request.urlopen(req, timeout=6) as response:
                return json.loads(response.read(24_000))
        except error.HTTPError as ex:
            if ex.code in (400, 401):
                raise RelayError(401)
            if ex.code in (403, 404):
                raise RelayError(403)
            raise RelayError(503)
        except (error.URLError, TimeoutError, ValueError, OSError):
            raise RelayError(503)

    def authenticated_uid(self, token: str) -> str:
        key = hashlib.sha256(token.encode()).hexdigest()
        now = time.monotonic()
        with self.lock:
            cached = self.identity_cache.get(key)
            if cached and cached[0] > now:
                return cached[1]
        url = "https://identitytoolkit.googleapis.com/v1/accounts:lookup?key=" + parse.quote(self.api_key)
        data = self._read_json(url, body={"idToken": token})
        users = data.get("users") or []
        uid = users[0].get("localId") if users and isinstance(users[0], dict) else None
        if not isinstance(uid, str) or not re.fullmatch(r"[A-Za-z0-9_-]{8,128}", uid):
            raise RelayError(401)
        with self.lock:
            if len(self.identity_cache) > 500:
                self.identity_cache.clear()
            self.identity_cache[key] = (now + 30, uid)
        return uid

    def firestore_doc(self, path: str, token: str) -> dict:
        url = ("https://firestore.googleapis.com/v1/projects/" + self.project_id +
               "/databases/(default)/documents/" + path)
        return self._read_json(url, token=token)

    def allowed(self, token: str, uid: str, family: str, member: str, mode: str) -> bool:
        if mode == "publisher" and uid != member:
            return False
        fingerprint = hashlib.sha256(token.encode()).hexdigest()
        cache_key = (fingerprint, family, member + ":" + mode)
        now = time.monotonic()
        with self.lock:
            cached = self.role_cache.get(cache_key)
            if cached and cached[0] > now:
                return cached[1]
        try:
            if mode == "publisher":
                data = self.firestore_doc(
                    "families/" + parse.quote(family, safe="") +
                    "/members/" + parse.quote(uid, safe=""), token)
                ok = data.get("fields", {}).get("uid", {}).get("stringValue") == uid
            else:
                data = self.firestore_doc("families/" + parse.quote(family, safe=""), token)
                ok = data.get("fields", {}).get("ownerUid", {}).get("stringValue") == uid
        except RelayError as exc:
            if exc.code == 503:
                raise
            return False
        with self.lock:
            if len(self.role_cache) > 1000:
                self.role_cache.clear()
            self.role_cache[cache_key] = (now + 15, ok)
        return ok

    def handle(self, handler, family: str, member: str, method: str) -> None:
        try:
            token = self.token(handler)
            uid = self.authenticated_uid(token)
            if method in ("GET", "HEAD"):
                if not self.allowed(token, uid, family, member, "viewer"):
                    raise RelayError(403)
                with self.lock:
                    frame = self.frames.get((family, member))
                if frame is None or time.monotonic() - frame.sent_at > FRAME_TTL:
                    return self.reply(handler, 204)
                return self.reply(handler, 200, frame.jpeg, "image/jpeg")

            if method == "POST":
                if not self.allowed(token, uid, family, member, "publisher"):
                    raise RelayError(403)
                if handler.headers.get("Content-Type", "").split(";")[0].lower() != "image/jpeg":
                    raise RelayError(415)
                try:
                    size = int(handler.headers.get("Content-Length", "0"))
                except ValueError:
                    raise RelayError(400)
                if not (100 <= size <= MAX_JPEG):
                    raise RelayError(413)
                data = handler.rfile.read(size)
                if len(data) != size or not data.startswith(b"\xff\xd8") or not data.endswith(b"\xff\xd9"):
                    raise RelayError(400)
                now = time.monotonic()
                with self.lock:
                    old = self.frames.get((family, member))
                    if old is not None and now - old.sent_at < MIN_FRAME_INTERVAL:
                        raise RelayError(429)
                    # Expire old snapshots before enforcing the small RAM budget.
                    for k, v in list(self.frames.items()):
                        if now - v.sent_at > FRAME_TTL:
                            del self.frames[k]
                    if (family, member) not in self.frames and len(self.frames) >= MAX_SESSIONS:
                        raise RelayError(429)
                    self.frames[(family, member)] = Frame(data, now)
                return self.reply(handler, 204)

            if method == "DELETE":
                if not self.allowed(token, uid, family, member, "publisher"):
                    raise RelayError(403)
                with self.lock:
                    self.frames.pop((family, member), None)
                return self.reply(handler, 204)

            raise RelayError(405)
        except RelayError as exc:
            self.reply(handler, exc.code)
        except Exception:
            # Never send stack traces, URLs, tokens, or image data to the client.
            self.reply(handler, 503)
