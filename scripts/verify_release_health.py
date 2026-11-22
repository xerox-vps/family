#!/usr/bin/env python3
"""Read-only VPS / public HTTPS health checks for Family Hubs 1.0.0-rc1.

Never fetch user data. No credentials, family IDs, locations, frames, tokens,
or invite codes are logged. Failure exits nonzero for systemd/journald alerts.
"""
from __future__ import annotations

import hashlib
import json
import re
import shutil
import subprocess
import sys
import urllib.error
import urllib.request
from pathlib import Path

APK = Path("/opt/family-hubs-web/downloads/FamilyHub-1.0.0-rc2.apk")
EXPECTED_SHA256 = "e16d7c18a40f847ccd9bbc7bbb91f8e13c727bd3e59a229b12d4dc075b923669"
RELEASE_FINGERPRINT = "AB:5A:9A:2C:0E:44:10:3C:91:1B:66:7E:B3:69:7A:42:67:23:06:29:D4:B8:4B:FA:05:3A:3C:CC:6A:0B:D7:78"
BASE = "https://app.xeroxhub.site"
HEADERS = {"User-Agent": "FamilyHubHealth/1.0", "Cache-Control": "no-cache"}
checks = 0
failures = []


def test(label, fn):
    global checks
    checks += 1
    try:
        fn()
        print("PASS", label, flush=True)
    except Exception as exc:
        failures.append(label)
        print("FAIL", label, type(exc).__name__, str(exc)[:160], flush=True)


def require(ok, message):
    if not ok:
        raise AssertionError(message)


def http(url, method="GET", extra=None, read_body=False):
    request = urllib.request.Request(url, method=method, headers={**HEADERS, **(extra or {})})
    try:
        with urllib.request.urlopen(request, timeout=12) as resp:
            payload = resp.read(20000 if read_body else 0)
            return resp.status, dict(resp.headers.items()), payload
    except urllib.error.HTTPError as exc:
        # Authentication and disabled APIs are expected to reject requests.
        return exc.code, dict(exc.headers.items()), b""


def local_apk():
    require(APK.is_file() and not APK.is_symlink(), "APK missing or symlink")
    digest = hashlib.sha256()
    with APK.open("rb") as source:
        for part in iter(lambda: source.read(1024 * 1024), b""):
            digest.update(part)
    require(digest.hexdigest() == EXPECTED_SHA256, "signed APK hash mismatch")


def signature():
    require(shutil.which("apksigner") is not None, "apksigner not installed")
    result = subprocess.run(
        ["apksigner", "verify", "--verbose", "--print-certs", str(APK)],
        capture_output=True, text=True, timeout=60, check=True,
    ).stdout
    require("Verified using v2 scheme (APK Signature Scheme v2): true" in result,
            "v2 signature not verified")
    require("Verified using v3 scheme (APK Signature Scheme v3): true" in result,
            "v3 signature not verified")
    fingerprint = re.search(r"^Signer #1 certificate SHA-256 digest: (\S+)", result, re.M)
    require(bool(fingerprint) and fingerprint.group(1).lower() == RELEASE_FINGERPRINT.replace(":", "").lower(),
            "unexpected signer certificate")


def site(url):
    status, headers, _ = http(url, method="HEAD")
    require(status == 200, "HTTPS status " + str(status))


def assetlinks():
    status, _, data = http(BASE + "/.well-known/assetlinks.json", read_body=True)
    require(status == 200, "App Links unavailable")
    statements = json.loads(data)
    matches = [s for s in statements if s.get("target", {}).get("package_name") == "com.familyhubs.app"]
    require(bool(matches), "package missing from App Links")
    require(RELEASE_FINGERPRINT in matches[0]["target"].get("sha256_cert_fingerprints", []),
            "release fingerprint missing from App Links")


def apk_headers():
    status, headers, _ = http(BASE + "/downloads/FamilyHub-1.0.0-rc2.apk", "HEAD")
    normal = {k.lower(): v for k, v in headers.items()}
    require(status == 200, "APK HTTP " + str(status))
    require(normal.get("content-type", "").startswith("application/vnd.android.package-archive"),
            "wrong APK MIME")
    require(int(normal.get("content-length", "0")) == APK.stat().st_size,
            "public APK length differs")
    require("attachment" in normal.get("content-disposition", ""),
            "download disposition missing")


def resumable():
    status, headers, payload = http(BASE + "/downloads/FamilyHub-1.0.0-rc2.apk", extra={"Range": "bytes=0-1023"}, read_body=True)
    h = {k.lower(): v for k, v in headers.items()}
    require(status == 206 and len(payload) == 1024, "range response unexpected")
    require(h.get("content-range", "").startswith("bytes 0-1023/"), "range header missing")
    with APK.open("rb") as source:
        require(payload == source.read(1024), "range bytes differ from signed APK")


def unauthorized_screen():
    endpoint = BASE + "/api/screen/family123/member123"
    for method in ("GET", "HEAD", "POST", "DELETE"):
        status, _, _ = http(endpoint, method=method)
        require(status == 401, method + ": anonymous screen access not rejected")


def web_security_headers():
    status, headers, _ = http(BASE, method="HEAD")
    h = {k.lower(): v for k, v in headers.items()}
    require(status == 200, "app unavailable")
    require("object-src 'none'" in h.get("content-security-policy", ""),
            "strict Content Security Policy missing")
    require(h.get("x-frame-options") == "DENY", "frameguard missing")
    require(h.get("x-content-type-options") == "nosniff", "nosniff missing")
    require(h.get("referrer-policy") == "no-referrer", "referrer restriction missing")
    require(h.get("cache-control") == "no-store", "private app web caching enabled")


def redirect_to_https(host):
    class NeverRedirect(urllib.request.HTTPRedirectHandler):
        def redirect_request(self, request, fp, code, msg, headers, url):
            return None
    opener = urllib.request.build_opener(NeverRedirect())
    req = urllib.request.Request("http://" + host + "/", method="HEAD", headers=HEADERS)
    try:
        with opener.open(req, timeout=12) as response:
            status, location = response.status, response.headers.get("Location", "")
    except urllib.error.HTTPError as exc:
        status, location = exc.code, exc.headers.get("Location", "")
    require(status in (301, 308), host + " is not permanently redirected to HTTPS")
    require(location == "https://" + host + "/", host + " has wrong HTTPS target")


def not_production_api():
    status, _, _ = http("https://api.xeroxhub.site/families")
    require(status == 503, "incomplete API unexpectedly exposed")


def main():
    test("local-signed-apk-hash", local_apk)
    test("apk-v2-v3-certificate", signature)
    test("root-https", lambda: site("https://xeroxhub.site"))
    test("app-https", lambda: site(BASE))
    test("admin-https", lambda: site("https://admin.xeroxhub.site"))
    test("api-health", lambda: site("https://api.xeroxhub.site/healthz"))
    test("firebase-app-links", assetlinks)
    test("public-apk-headers", apk_headers)
    test("public-apk-range-bytes", resumable)
    test("screen-auth-all-methods", unauthorized_screen)
    test("app-security-headers", web_security_headers)
    for host in ("xeroxhub.site", "app.xeroxhub.site", "admin.xeroxhub.site", "api.xeroxhub.site"):
        test("https-redirect-" + host, lambda host=host: redirect_to_https(host))
    test("unfinished-api-disabled", not_production_api)
    print(f"RELEASE HEALTH: {checks-len(failures)}/{checks} passed; {len(failures)} failed", flush=True)
    return 1 if failures else 0


if __name__ == "__main__":
    sys.exit(main())
