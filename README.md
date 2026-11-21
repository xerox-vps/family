# Family Hubs • Private Family Management

**Status:** Web Beta deployed and Android debug APK builds successfully. Production launch is **not complete**.

- **Website:** https://xeroxhub.site
- **Family Web App:** https://app.xeroxhub.site
- **Admin host:** https://admin.xeroxhub.site (role-guarded operator UI deployed; no platform administrator claim or live metrics publisher configured yet)
- **API host:** https://api.xeroxhub.site/healthz (health/status only, NOT a production API)
- **Firebase project:** `familyhubst`
- **Android applicationId:** `com.familyhubs.app`
- **Repository:** https://github.com/xerox-vps/family

## Implemented code

| Feature | Web | Android |
|---|---|---|
| Firebase email/password login | Code complete; live rules/auth must be verified | Code complete, build tested |
| Firebase Google login | Code complete, requires authorized domains | Code complete, requires correct signing fingerprints |
| Phone OTP | Not in Web Beta | Code complete, real SMS requires project billing/verification |
| Create family | Implemented | Implemented |
| Member invite (128-bit, 71-72h expiry) | Implemented, local QR generator | Implemented, offline QR generator |
| Join family with invite | Implemented | Implemented via code or Android App Link |
| Owner/member role | Implemented | Implemented |
| Per-family relationship (Parent, Partner, Child, etc.) | Implemented | Implemented |
| Opt-in device/battery status | Owner read-only display | Member-initiated status sharing and revoke |
| Consent-based location | Web active-tab updates | One-time, user-initiated share |
| Stop sharing and remove last location | Implemented | Implemented |
| Emergency SOS to family owner | Implemented | Implemented |
| Firestore rules tests | Emulator tests | Shared backend rules |
| Domain + HTTPS | Cloudflare Tunnel | Android App Links JSON |
| Platform admin console | Role-gated login and read-only metrics UI only | Not applicable |\n| Paid billing, managed child devices, private DNS, screen sharing | Not yet implemented | Not yet implemented |

**Significant blockers:** Firestore production rules are not deployed, Google login needs production Firebase auth configuration. No real two-device/phone end-to-end test has been completed. The project is not suitable for production family safety operations yet.

## Architecture

The Android app and Web Beta share **Firebase Authentication and Firestore**. They do not proxy private location through the VPS. Public web assets are served from the isolated `family-hubs-web.service` on loopback port `8788`, through the existing Cloudflare Tunnel. No personal user data is stored on the VPS by this static web service.

Firestore paths:
```
/users/{uid}
/users/{uid}/families/{fid}
/families/{fid}
/families/{fid}/members/{uid}
/families/{fid}/locations/{uid}
/families/{fid}/sos/{sosId}
/invites/{128-bit-hex-token}
```
Firestore is deny-by-default; members cannot enable another member's location sharing. Invites require an active authenticated account; the code is a secret and must be shared privately. Family owner reads only opt-in locations. Clearing consent deletes the last published location.

## Android APK on a phone

1. Open the `Android debug APK` workflow in GitHub Actions.
2. Select the latest **successful** run and download the `familyhubst-debug-apk` artifact.
3. Extract `app-debug.apk` from the ZIP, then install it on your own Android phone.
4. This is a **debug-only** build. Signing uses a cached CI test key and is NOT suitable for distribution as a stable production release. A durable release signing key must be stored securely as GitHub Actions secrets or a keystore service.

For Firebase Android Google Login, register the current CI testing signing certificate:
- SHA-1: `EE:2D:6E:10:17:2B:B2:BE:8F:7F:30:C1:57:DE:41:4E:9B:0F:19:4F`
- SHA-256: `97:49:34:29:ED:85:27:C6:53:74:3F:AE:FF:4A:50:62:2F:60:EF:7E:1B:42:71:B4:2C:82:2E:8B:AB:94:32:57`

After registering the fingerprints, retrieve the updated Android `google-services.json` and commit it to `app/google-services.json`. Our currently checked-in config previously contained a different debug certificate; do not assume Google Login is already functional.

App Links `https://app.xeroxhub.site/?invite=<code>` use `web/.well-known/assetlinks.json` and the cached debug signing fingerprint. A different signing key requires updating this JSON.

## Production Firebase steps

**Critical:** Passing local Firestore tests does not publish security rules to the Firebase backend.

The repo contains `.github/workflows/firebase-deploy.yml`, a **manual** workflow for publishing Firestore rules. It requires a GitHub Actions environment `firebase-production` and a secret named `FIREBASE_SERVICE_ACCOUNT` holding a least-privilege Google service account JSON with the permissions to deploy Firebase security rules. Never store this secret in code, tickets or APKs. Alternatively deploy from an already-authenticated Firebase CLI session. Avoid the admin SDK/service account in any browser/Android binary.

For Web Firebase Google Sign-In, under Firebase Authentication > Settings > Authorized domains allow:
- `xeroxhub.site`
- `app.xeroxhub.site`
- `admin.xeroxhub.site` only if web Google sign-in is offered there.

Verify Email/Password, Google and Phone Auth providers are enabled. Real phone SMS may require a billing plan and Android app verification.

## Local Firebase rule checks

```sh
npm install
npx firebase emulators:exec --only firestore --project demo-familyhubst "npm run test:rules"
```

CI uses the `Firestore security rules tests` GitHub workflow to run these assertions. Changes to rules should not be deployed without passing tests and reviewing security implications.

## Production backlog

- Secure verified Firebase signup/login on **two real devices**.
- Deploy and verify production Firestore rules and Google OAuth configuration.
- Provision the legitimate service owner with a Firebase `platformAdmin=true` custom claim using a trusted Firebase Admin SDK backend; never allow browser clients to assign claims. Publish aggregate admin metrics from trusted infrastructure only. The operator page already denies unprivileged access.
- Add member approval, family settings, invite expiration/revocation maintenance and audit logs.
- Add privacy-first location history/geofencing with retention controls and transparent opt-in.
- Add reliable SOS notifications through a secure server-side messaging service; on-screen SOS is not equivalent to calling emergency services.
- Add DNS filtering as a separately consented infrastructure service; HTTPS web hosting is not Android Private DNS.
- Add subscriptions/bKash/Nagad only after receiving legitimate merchant credentials and completing compliance testing.
- Add Android release-signing, upgrade-safe builds, monitoring, backups, abuse protection and production QA.

## Privacy boundaries

No hidden tracking, password collection, silent screen capture or forced uninstall/permission lock. Android permissions and system controls remain under the phone owner's control. Family member location is user-initiated and revocable.

**Device status privacy:** No automatic or background battery collection. Android members explicitly publish a status snapshot and can revoke/delete it. Family owners can read it only while the member has enabled device-status sharing.

QR encoder for the web UI is based on `davidshimjs/qrcodejs` under the MIT license (bundled in `web/vendor/LICENSE-qrcodejs.txt`). Android QR support uses `com.google.zxing:core`.
