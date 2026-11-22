#!/usr/bin/env bash
# Offline release signing on a trusted, owner-controlled machine.
# Never put a keystore, passphrase, signed JWT, or password file in Git.
set -Eeuo pipefail
umask 077

usage() {
  echo "Usage: FAMILYHUB_RELEASE_KEYSTORE=/secure/key.p12 FAMILYHUB_RELEASE_PASSWORD_FILE=/secure/passfile $0 unsigned.apk signed.apk" >&2
  exit 2
}
[[ $# -eq 2 ]] || usage
input="$1"
output="$2"
keystore="${FAMILYHUB_RELEASE_KEYSTORE:-}"
passfile="${FAMILYHUB_RELEASE_PASSWORD_FILE:-}"
keyalias="${FAMILYHUB_RELEASE_KEY_ALIAS:-familyhubs}"

[[ -f "$input" && -s "$input" ]] || { echo "ERROR: unsigned release APK missing" >&2; exit 2; }
[[ -n "$keystore" && -f "$keystore" ]] || { echo "ERROR: keystore missing" >&2; exit 2; }
[[ -n "$passfile" && -s "$passfile" ]] || { echo "ERROR: signing password file missing" >&2; exit 2; }
[[ ! -e "$output" ]] || { echo "ERROR: destination already exists (will not overwrite)" >&2; exit 2; }
[[ "$input" != "$output" ]] || usage
for tool in apksigner zipalign sha256sum; do command -v "$tool" >/dev/null || { echo "Missing $tool" >&2; exit 2; }; done

# Both build and signer verification must fail closed.
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
zipalign -p -f 4 "$input" "$work/aligned.apk" >/dev/null
apksigner sign \
  --ks "$keystore" \
  --ks-key-alias "$keyalias" \
  --ks-pass "file:$passfile" \
  --key-pass "file:$passfile" \
  --out "$work/signed.apk" \
  "$work/aligned.apk"
apksigner verify --verbose --print-certs "$work/signed.apk" > "$work/verification.txt"
grep -Eq '^Verified using v2 scheme \(APK Signature Scheme v2\): true' "$work/verification.txt" || {
  echo "ERROR: v2 signature was not verified" >&2
  exit 1
}
install -m 0644 "$work/signed.apk" "$output"
printf 'Signed APK: %s\n' "$output"
printf 'SHA-256: '
sha256sum "$output" | cut -d' ' -f1
grep -E '^Signer #1 certificate SHA-(1|256) digest:' "$work/verification.txt"
