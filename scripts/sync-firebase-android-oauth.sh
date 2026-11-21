#!/usr/bin/env bash
# Sync the Firebase Android OAuth clients for the current CI debug APK.
# Run only from an authenticated Firebase CLI shell with project-owner access.
# No service-account credentials are written to the repository or APK.
set -euo pipefail

ROOT="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"
PROJECT_ID="familyhubst"
ANDROID_APP_ID="1:481145837343:android:d6934f1f16cf1e66d5422a"
PACKAGE_NAME="com.familyhubs.app"
# Debug signing key from the project's GitHub Actions workflow.
CI_SHA1="EE:2D:6E:10:17:2B:B2:BE:8F:7F:30:C1:57:DE:41:4E:9B:0F:19:4F"
CI_SHA256="97:49:34:29:ED:85:27:C6:53:74:3F:AE:FF:4A:50:62:2F:60:EF:7E:1B:42:71:B4:2C:82:2E:8B:AB:94:32:57"

for executable in firebase python3; do
  if ! command -v "$executable" >/dev/null 2>&1; then
    printf 'Missing required command: %s\n' "$executable" >&2
    exit 1
  fi
done

printf 'Checking Android Firebase app in project %s...\n' "$PROJECT_ID"
firebase apps:list ANDROID --project "$PROJECT_ID" >/dev/null

existing="$(firebase apps:android:sha:list "$ANDROID_APP_ID" --project "$PROJECT_ID")"
for sha in "$CI_SHA1" "$CI_SHA256"; do
  normalized="${sha//:/}"
  if printf '%s' "$existing" | tr -d ':' | grep -qi "$normalized"; then
    printf 'Fingerprint already registered: %s\n' "$sha"
  else
    printf 'Registering debug signing fingerprint: %s\n' "$sha"
    firebase apps:android:sha:create "$ANDROID_APP_ID" "$sha" --project "$PROJECT_ID"
  fi
done

tmp_dir="$(mktemp -d)"
trap 'rm -rf -- "$tmp_dir"' EXIT
firebase apps:sdkconfig ANDROID "$ANDROID_APP_ID" \
  --project "$PROJECT_ID" -o "$tmp_dir/google-services.json"

python3 - "$tmp_dir/google-services.json" "$CI_SHA1" "$PROJECT_ID" "$PACKAGE_NAME" <<'PY'
import json
import sys
from pathlib import Path

path = Path(sys.argv[1])
expected_sha1 = sys.argv[2].replace(":", "").lower()
expected_project = sys.argv[3]
expected_package = sys.argv[4]
config = json.loads(path.read_text(encoding="utf-8"))
if config.get("project_info", {}).get("project_id") != expected_project:
    raise SystemExit("Firebase project ID mismatch; refusing to overwrite local config.")
client = next(
    (c for c in config.get("client", [])
     if c.get("client_info", {}).get("android_client_info", {}).get("package_name")
     == expected_package),
    None,
)
if not client:
    raise SystemExit("Android package not present in SDK config; refusing to overwrite.")
sha1_clients = [
    c.get("android_info", {}).get("certificate_hash", "").replace(":", "").lower()
    for c in client.get("oauth_client", [])
    if c.get("client_type") == 1
]
if expected_sha1 not in sha1_clients:
    raise SystemExit(
        "CI debug SHA-1 is missing from returned Android OAuth clients. "
        "Verify Firebase config propagation before committing."
    )
print("Validated Firebase project, Android package and CI debug SHA-1.")
PY

install -m 0644 "$tmp_dir/google-services.json" "$ROOT/app/google-services.json"
printf '\nValidated Android SDK config written to: %s\n' "$ROOT/app/google-services.json"
printf 'Use git diff to review and commit only the refreshed client configuration.\n'
printf 'Then rebuild the Android debug APK and test Google sign-in on an actual phone.\n'
