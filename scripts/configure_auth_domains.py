#!/usr/bin/env python3
"""Safely merge Family Hub OAuth authorized domains in Firebase Identity Platform.

Run in an *authenticated Google Cloud Shell* with rights to manage Firebase Auth:
    python3 scripts/configure_auth_domains.py           # read-only check
    python3 scripts/configure_auth_domains.py --apply   # additive update only
The OAuth access token is kept in memory; it is never written to disk or printed.
"""
import argparse
import json
import subprocess
import sys
import urllib.error
import urllib.request

PROJECT = "familyhubst"
EXPECTED_NUMBER = "481145837343"
DESIRED = ("xeroxhub.site", "app.xeroxhub.site", "admin.xeroxhub.site")
ENDPOINT = f"https://identitytoolkit.googleapis.com/admin/v2/projects/{PROJECT}/config"

def access_token():
    try:
        proc = subprocess.run(
            ["gcloud", "auth", "print-access-token"],
            check=True, capture_output=True, text=True, timeout=20
        )
    except (OSError, subprocess.CalledProcessError, subprocess.TimeoutExpired) as error:
        raise RuntimeError(
            "Cloud Shell is not authenticated. Run 'gcloud auth login' "
            "or select the correct Google Cloud account."
        ) from error
    token = proc.stdout.strip()
    if not token:
        raise RuntimeError("No Google Cloud access token returned.")
    return token

def api_request(method, token, *, payload=None, update_mask=None):
    url = ENDPOINT + ("?updateMask=authorizedDomains" if update_mask else "")
    body = None if payload is None else json.dumps(payload).encode("utf-8")
    request = urllib.request.Request(
        url, data=body, method=method,
        headers={
            "Authorization": "Bearer " + token,
            "Content-Type": "application/json",
            "Accept": "application/json"
        }
    )
    try:
        with urllib.request.urlopen(request, timeout=20) as response:
            return json.load(response)
    except urllib.error.HTTPError as error:
        try:
            obj = json.loads(error.read().decode("utf-8", "replace"))
            message = obj.get("error", {}).get("message", "Identity Platform API error")
        except Exception:
            message = "Identity Platform API error"
        raise RuntimeError(f"HTTP {error.code}: {str(message)[:180]}") from None

def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--apply", action="store_true",
                        help="Explicitly authorize an additive production Auth config change.")
    args = parser.parse_args()
    token = access_token()
    existing = api_request("GET", token)
    name = existing.get("name", "")
    if name and not (PROJECT in name or EXPECTED_NUMBER in name):
        raise RuntimeError(f"Unexpected Firebase project config identity: {name}")
    current = existing.get("authorizedDomains", [])
    if not isinstance(current, list) or not all(isinstance(x, str) for x in current):
        raise RuntimeError("Unable to safely read authorizedDomains.")
    desired = list(dict.fromkeys([*current, *DESIRED]))
    missing = [domain for domain in DESIRED if domain not in current]
    print(f"Project: {PROJECT}")
    print(f"Existing domains: {', '.join(current) or '(none)'}")
    print(f"Missing domains: {', '.join(missing) or '(none)'}")
    if not missing:
        print("PASS: All Family Hub authorized domains are configured.")
        return 0
    if not args.apply:
        print("Read-only check; no changes made. Run again with --apply in Cloud Shell.")
        return 2
    print("Applying additive authorizedDomains update only...")
    api_request("PATCH", token, payload={"authorizedDomains": desired}, update_mask=True)
    fresh = api_request("GET", token)
    final = fresh.get("authorizedDomains", [])
    if not all(domain in final for domain in DESIRED):
        raise RuntimeError("Verification failed: one or more domains are still missing.")
    if not all(domain in final for domain in current):
        raise RuntimeError("Verification failed: an existing domain was unexpectedly removed.")
    print("PASS: All Family Hub domains are authorized for Firebase Authentication.")
    return 0

if __name__ == "__main__":
    try:
        raise SystemExit(main())
    except RuntimeError as e:
        print(f"ERROR: {e}", file=sys.stderr)
        raise SystemExit(1)
