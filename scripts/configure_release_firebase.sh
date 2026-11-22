#!/usr/bin/env bash
# Run in the project's owner-authenticated Firebase Cloud Shell, from this repo.
# Idempotently register the *public* release certificate, refresh Android client
# config, and fail closed if the expected OAuth entries are not present.
set -Eeuo pipefail
umask 077

PROJECT="familyhubst"
APP_ID="1:481145837343:android:d6934f1f16cf1e66d5422a"
SHA1="5A:42:BF:72:28:C7:84:34:5F:75:10:82:2F:53:45:22:40:7C:50:0C"
SHA256="AB:5A:9A:2C:0E:44:10:3C:91:1B:66:7E:B3:69:7A:42:67:23:06:29:D4:B8:4B:FA:05:3A:3C:CC:6A:0B:D7:78"

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
for command_name in firebase python3; do
  command -v "$command_name" >/dev/null || { echo "Missing $command_name" >&2; exit 2; }
done
test -f "$ROOT/app/google-services.json" || {
  echo "Missing app/google-services.json. Run from the Family Hubs repo." >&2; exit 2;
}

list="$(firebase apps:android:sha:list "$APP_ID" --project "$PROJECT")"
present() {
  local normalized
  normalized="$(printf '%s' "$1" | tr -d ':' | tr '[:upper:]' '[:lower:]')"
  printf '%s\n' "$list" | tr -d ':' | tr '[:upper:]' '[:lower:]' | grep -Fq "$normalized"
}
if ! present "$SHA1"; then
  firebase apps:android:sha:create "$APP_ID" "$SHA1" --project "$PROJECT"
fi
if ! present "$SHA256"; then
  firebase apps:android:sha:create "$APP_ID" "$SHA256" --project "$PROJECT"
fi

list="$(firebase apps:android:sha:list "$APP_ID" --project "$PROJECT")"
present "$SHA1" || { echo "Release SHA-1 did not register" >&2; exit 1; }
present "$SHA256" || { echo "Release SHA-256 did not register" >&2; exit 1; }

config="$(mktemp)"
trap 'rm -f "$config"' EXIT
firebase apps:sdkconfig ANDROID "$APP_ID" --project "$PROJECT" -o "$config"

python3 - "$config" <<'PY'
import json
import sys

raw = json.load(open(sys.argv[1], encoding="utf-8"))
assert raw["project_info"]["project_id"] == "familyhubst", "Wrong project"
assert raw["project_info"]["project_number"] == "481145837343", "Wrong sender project"
clients = [
    c for c in raw.get("client", [])
    if c.get("client_info", {}).get("mobilesdk_app_id")
       == "1:481145837343:android:d6934f1f16cf1e66d5422a"
    and c.get("client_info", {}).get("android_client_info", {}).get("package_name")
       == "com.familyhubs.app"
]
assert len(clients) == 1, "Wrong package, missing app, or duplicate Android clients"
expected = "5a42bf7228c784345f7510822f534522407c500c"
oauth = clients[0].get("oauth_client", [])
certificate_hashes = [
    x.get("android_info", {}).get("certificate_hash", "").lower().replace(":", "")
    for x in oauth if x.get("client_type") == 1
]
assert expected in certificate_hashes, "Release SHA-1 Android OAuth client missing"
assert any(x.get("client_type") == 3 and x.get("client_id") for x in oauth), (
    "Web OAuth client ID missing; Android Google login would fail"
)
print("Firebase Android app, release SHA and web OAuth client verified.")
PY

# This config is a Firebase client configuration, NOT a service-account key.
# No Firebase admin credentials are embedded in the output file.
if cmp -s "$config" "$ROOT/app/google-services.json"; then
  echo "Android google-services.json already synchronized."
else
  install -m 0644 "$config" "$ROOT/app/google-services.json"
  echo "Updated app/google-services.json; review git diff, commit, rebuild and re-sign."
fi
echo "Firebase release certificate registration successful."
