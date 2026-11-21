# Family Hub Deployment & Verification

Updated: 2026-11-21. Project: `familyhubst`. Android application: `com.familyhubs.app`.

## Deployment topology

- Public: `https://xeroxhub.site`, `https://app.xeroxhub.site`, `https://admin.xeroxhub.site`.
- Public status only: `https://api.xeroxhub.site/healthz`. The API is **not a deployed production application backend**; other API routes deliberately return HTTP 503.
- Cloudflare: active zone `xeroxhub.site`, tunnel `xero-forge-vps` -> `http://127.0.0.1:8788` on VPS, all four names proxied.
- VPS: `family-hubs-web.service` (enabled), Python `web/server.py` on loopback, static assets in `/opt/family-hubs-web`.
- Firebase: Authentication + native Firestore in `asia-south1`. Android and web clients access Firebase using security rules, not the VPS.
- APK: `0.3.0-beta`, CI debug-signed, for testing only; not a public production release.

## Deployment confirmation (2026-11-21)

- VPS static HTML/JS/QR/Android App Links (7 assets) matched corresponding GitHub files byte-for-byte before re-deploy.
- Deployed Firestore Rules matched the `firestore.rules` file byte-for-byte.
- Tracked `web/server.py` was deployed with an atomic file replacement and the systemd service was restarted successfully.
- `python3 /opt/family-hubs-web/smoke_familyhub.py --origin`: **16 passed, 0 failed**.
- External HTTPS: Web, Admin and App Links return **200 OK**. Admin sends `X-Robots-Tag: noindex, nofollow`.
- Unsupported API route returns 503, as intended. Unknown host/route and path traversal return 404. Static POST is rejected with 405.
- Firebase Identity Toolkit invalid credential test: `INVALID_EMAIL`, as expected.
- Firestore unauthenticated list of `families` and `admin_metrics`: both **403 PERMISSION_DENIED**.
- GitHub Actions Web static checks, server smoke tests, Firestore Rules emulator tests and latest Android debug build passed.
- Firebase console/audit confirms Email/Password, Phone, Google and Apple providers enabled. Android debug signing fingerprints (SHA-1 and SHA-256) are registered.

## One outstanding Firebase Authentication configuration

A live read of Identity Toolkit's public project configuration on 2026-11-21 showed only these authorized redirect domains:

```text
localhost
familyhubst.firebaseapp.com
familyhubst.web.app
```

The custom origins `xeroxhub.site`, `app.xeroxhub.site` and `admin.xeroxhub.site` are missing; web OAuth is **not verified** and is expected to reject unapproved domains. The connected Firebase audit action can read config but cannot patch it.

In the project owner's already authenticated **Google Cloud Shell**:

```bash
cd ~/family
git pull --ff-only
python3 scripts/configure_auth_domains.py
python3 scripts/configure_auth_domains.py --apply
```

This adds only missing Family Hub authorized domains via Google's Identity Platform API using the logged-in owner's access token. It preserves existing domains and verifies the result; never paste Google access tokens or service-account JSON into chat or GitHub.

Afterwards, check the Firebase console at Authentication -> Settings -> Authorized domains, then test Google Sign-In from `https://app.xeroxhub.site`.

## Android OAuth and signed APK

The CI debug APK's SHA-1 and SHA-256 fingerprints are registered with Firebase. The checked-in `app/google-services.json` is an older snapshot containing a different Android OAuth SHA-1. To synchronize it from the authenticated owner's Cloud Shell:

```bash
cd ~/family
git pull --ff-only
bash scripts/sync-firebase-android-oauth.sh
git diff -- app/google-services.json
```

Review and commit the refreshed client config only when its Firebase project, package and debug certificate are validated. The actual Google sign-in must still be tested on a phone.

Source builds: GitHub Actions -> `Android debug APK` -> latest successful run -> `familyhubst-debug-apk`. Release signing and secure keystore management are still required for public distribution.

## Repeatable checks

### CI (on push)

- `node --check web/app.js` and `node --check web/admin.js`.
- `node tests/web_static.test.mjs`.
- `python3 scripts/smoke_familyhub.py --selfhost`, exercising the actual Python server in a temporary process.
- `npx firebase emulators:exec --only firestore --project demo-familyhubst "npm run test:rules"`.
- `gradle :app:assembleDebug` for Android changes.

### Live VPS

```bash
sudo systemctl status family-hubs-web.service
python3 /opt/family-hubs-web/smoke_familyhub.py --origin
```

Run the same smoke test after every static-asset sync or server restart. Do not delete Firebase collections/users when re-deploying web assets. Keep deployments atomic and back up the server file before replacing it.

## Functional test checklist (not yet verified on two real devices)

1. Sign up and sign in with Email/Password on Web and Android.
2. After authorized domains and SHA config are correct, test Google login on both.
3. Create a family as owner, generate QR code, join on a second account.
4. Verify the owner may view only member-consented location and device-status snapshots.
5. Revoke consent; confirm prior location/device status is removed and no longer readable.
6. Send SOS from member and resolve on owner view. **SOS is an in-app message, not emergency dispatch.**
7. Test App Links with the actual debug-signed APK and a family invitation.
8. Manually confirm phone layout, copy/share, system permission dialogs and account logout.

## Features not production-ready

Background GPS, history/geofencing, remote screen sharing, cross-device app-usage reporting, actual DNS-filtering infrastructure, push SOS alerts, subscriptions, owner provisioning/aggregate metrics, and release-signing remain unimplemented or unverified.

**Do not market or rely on this Beta as a complete emergency or child-safety system.**
