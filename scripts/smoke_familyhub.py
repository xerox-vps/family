#!/usr/bin/env python3
"""Production-origin and self-hosted smoke tests for Family Hub static web service.

No test users, secrets, Firestore writes, or external dependencies are required.
Run in CI: python3 scripts/smoke_familyhub.py --selfhost
Run on VPS: python3 scripts/smoke_familyhub.py --origin
"""
import argparse
import http.client
import hashlib
import importlib.util
import sys
import json
import os
from pathlib import Path
import threading
from http.server import ThreadingHTTPServer

REPO = Path(__file__).resolve().parents[1]
CASES = [
    ("homepage", "xeroxhub.site", "/", 200, "text/html", "index.html"),
    ("family-app", "app.xeroxhub.site", "/", 200, "text/html", "index.html"),
    ("invite-route", "app.xeroxhub.site", "/?invite=0123456789abcdef0123456789abcdef", 200, "text/html", "index.html"),
    ("app-javascript", "app.xeroxhub.site", "/app.js", 200, "application/javascript", "app.js"),
    ("qr-library", "app.xeroxhub.site", "/vendor/qrcode.min.js", 200, "application/javascript", "vendor/qrcode.min.js"),
    ("admin-login", "admin.xeroxhub.site", "/", 200, "text/html", "admin.html"),
    ("admin-javascript", "admin.xeroxhub.site", "/admin.js", 200, "application/javascript", "admin.js"),
    ("android-app-links", "app.xeroxhub.site", "/.well-known/assetlinks.json", 200, "application/json", ".well-known/assetlinks.json"),
    ("web-health", "app.xeroxhub.site", "/healthz", 200, "text/plain", None),
    ("api-health", "api.xeroxhub.site", "/healthz", 200, "application/json", None),
    ("api-not-deployed", "api.xeroxhub.site", "/families", 503, "application/json", None),
    ("invalid-route", "app.xeroxhub.site", "/not-a-route", 404, "text/plain", None),
    ("invalid-host", "unknown.example.test", "/", 404, "text/plain", None),
    ("path-traversal", "app.xeroxhub.site", "/../../etc/passwd", 404, "text/plain", None),
]

def request(host: str, port: int, hostname: str, path: str, method: str = "GET", extra_headers=None):
    client = http.client.HTTPConnection(host, port, timeout=8)
    try:
        client.request(method, path, headers={"Host": hostname, "User-Agent": "FamilyHub-DeploymentSmoke/1", **(extra_headers or {})})
        response = client.getresponse()
        status = response.status
        headers = {k.lower(): v for k, v in response.getheaders()}
        body = response.read()
        return status, headers, body
    finally:
        client.close()

def run_checks(host: str, port: int, root: Path) -> int:
    passed = 0
    failures = []
    for name, hostname, path, expected_status, expected_type, asset in CASES:
        try:
            status, headers, body = request(host, port, hostname, path)
            assert status == expected_status, f"HTTP {status}, expected {expected_status}"
            assert headers.get("content-type", "").startswith(expected_type), "wrong Content-Type"
            assert headers.get("x-content-type-options") == "nosniff", "missing nosniff"
            assert headers.get("x-frame-options") == "DENY", "missing frame policy"
            assert headers.get("cache-control") == "no-store", "caching not disabled"
            assert headers.get("referrer-policy") == "no-referrer", "missing referrer policy"
            if asset:
                expected_body = (root / asset).read_bytes()
                assert body == expected_body, f"{asset} differs from deployed file"
            if expected_type == "text/html" and expected_status == 200:
                assert "content-security-policy" in headers, "missing CSP"
                assert "object-src 'none'" in headers["content-security-policy"], "unsafe CSP"
            if name == "android-app-links":
                links = json.loads(body)
                assert len(links) == 1
                assert links[0]["target"]["package_name"] == "com.familyhubs.app"
                assert "97:49:34:29:ED:85:27:C6:53:74:3F:AE:FF:4A:50:62:2F:60:EF:7E:1B:42:71:B4:2C:82:2E:8B:AB:94:32:57" in links[0]["target"]["sha256_cert_fingerprints"]
                assert "AB:5A:9A:2C:0E:44:10:3C:91:1B:66:7E:B3:69:7A:42:67:23:06:29:D4:B8:4B:FA:05:3A:3C:CC:6A:0B:D7:78" in links[0]["target"]["sha256_cert_fingerprints"]
            if name == "admin-login":
                assert headers.get("x-robots-tag") == "noindex, nofollow", "admin page must not be indexed"
            if name == "api-health":
                data = json.loads(body)
                assert data["firebase_project"] == "familyhubst"
                assert data["production_backend"] is False, "unverified backend unexpectedly reported active"
            print(f"PASS {name}: HTTP {status}")
            passed += 1
        except Exception as exc:
            print(f"FAIL {name}: {type(exc).__name__}: {exc}")
            failures.append(name)
    try:
        status, headers, body = request(host, port, "app.xeroxhub.site", "/", "HEAD")
        assert status == 200 and not body and int(headers["content-length"]) > 0
        print("PASS head-no-body: HTTP 200")
        passed += 1
    except Exception as exc:
        print(f"FAIL head-no-body: {exc}")
        failures.append("head-no-body")
    try:
        status, headers, _ = request(host, port, "app.xeroxhub.site", "/", "POST")
        assert status == 405
        print("PASS reject-static-post: HTTP 405")
        passed += 1
    except Exception as exc:
        print(f"FAIL reject-static-post: {exc}")
        failures.append("reject-static-post")
    # Production APK should stream correctly; CI self-host intentionally lacks the binary.
    apk = root / "downloads" / "FamilyHub-0.5.1-beta.apk"
    download = "/downloads/FamilyHub-0.5.1-beta.apk"
    try:
        status, headers, body = request(host, port, "app.xeroxhub.site", download)
        if apk.exists():
            assert status == 200, f"APK HTTP {status}"
            assert headers["content-type"] == "application/vnd.android.package-archive"
            assert headers.get("accept-ranges") == "bytes"
            assert "attachment" in headers.get("content-disposition", "")
            assert int(headers["content-length"]) == apk.stat().st_size
            assert hashlib.sha256(body).digest() == hashlib.sha256(apk.read_bytes()).digest(), "APK bytes changed"
        else:
            assert status == 503, f"Missing APK unexpectedly returned HTTP {status}"
        print(f"PASS android-apk-download: HTTP {status}")
        passed += 1
    except Exception as exc:
        print(f"FAIL android-apk-download: {exc}")
        failures.append("android-apk-download")
    if apk.exists():
        try:
            status, headers, body = request(host, port, "app.xeroxhub.site", download,
                                            extra_headers={"Range": "bytes=0-1023"})
            assert status == 206
            assert body == apk.read_bytes()[:1024]
            assert headers.get("content-range", "").startswith("bytes 0-1023/")
            print("PASS apk-resume-range: HTTP 206")
            passed += 1
        except Exception as exc:
            print(f"FAIL apk-resume-range: {exc}")
            failures.append("apk-resume-range")
        try:
            status, headers, _ = request(host, port, "app.xeroxhub.site", download,
                                          extra_headers={"Range": "bytes=999999999999-"})
            assert status == 416
            print("PASS apk-invalid-range: HTTP 416")
            passed += 1
        except Exception as exc:
            print(f"FAIL apk-invalid-range: {exc}")
            failures.append("apk-invalid-range")
    # Signed candidates are explicitly allowlisted. CI does not need APKs,
    # but a published VPS artifact must match the exact file on disk.
    for release in ("rc1", "rc2"):
        name = "FamilyHub-1.0.0-" + release + ".apk"
        candidate = root / "downloads" / name
        label = "signed-release-" + release
        try:
            status, headers, body = request(
                host, port, "app.xeroxhub.site", "/downloads/" + name
            )
            if candidate.exists():
                assert status == 200, f"{name} HTTP {status}"
                assert headers.get("content-type") == "application/vnd.android.package-archive"
                assert headers.get("cache-control") == "no-store"
                assert int(headers.get("content-length", 0)) == candidate.stat().st_size
                assert hashlib.sha256(body).digest() == hashlib.sha256(candidate.read_bytes()).digest()
            else:
                assert status == 503, f"unstaged {name} unexpectedly returned HTTP {status}"
            print(f"PASS {label}: HTTP {status}")
            passed += 1
        except Exception as exc:
            print(f"FAIL {label}: {exc}")
            failures.append(label)
    print(f"Summary: {passed} passed, {len(failures)} failed.")
    return 0 if not failures else 1

def main():
    parser = argparse.ArgumentParser()
    modes = parser.add_mutually_exclusive_group(required=True)
    modes.add_argument("--selfhost", action="store_true", help="launch repository web/server.py on ephemeral port")
    modes.add_argument("--origin", action="store_true", help="check already-running VPS origin")
    parser.add_argument("--port", type=int, default=8788)
    parser.add_argument("--host", default="127.0.0.1")
    parser.add_argument("--root", type=Path, default=Path("/opt/family-hubs-web"))
    args = parser.parse_args()
    if args.selfhost:
        root = REPO / "web"
        if str(root) not in sys.path:
            sys.path.insert(0, str(root))
        os.environ["FAMILY_HUBS_WEB_ROOT"] = str(root)
        spec = importlib.util.spec_from_file_location("familyhub_web_server", root / "server.py")
        module = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(module)
        with ThreadingHTTPServer(("127.0.0.1", 0), module.Handler) as server:
            thread = threading.Thread(target=server.serve_forever, daemon=True)
            thread.start()
            try:
                return run_checks("127.0.0.1", server.server_port, root)
            finally:
                server.shutdown()
                thread.join(timeout=5)
    return run_checks(args.host, args.port, args.root)

if __name__ == "__main__":
    raise SystemExit(main())
