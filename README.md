# Family Hubs • Private Family Management

**Status (2026-11-23):** Family Hubs Web and the default Android `0.5.1-beta` download are online. The latest **separately release-signed, non-debuggable `1.0.0-rc2`** APK is available at https://app.xeroxhub.site/downloads/FamilyHub-1.0.0-rc2.apk. CI release build, Android v2/v3 signature, public SHA-256 and **21/21 VPS origin smoke tests** passed. The least-privilege 30-minute release health timer passes **16/16** tests. **Still a testing release candidate:** Firebase release SHA registration, independent signing-key backup and two real Android-phone GPS/screen/login/SOS tests remain blockers. See [RC2 release report](RELEASES/1.0.0-rc2.md).

- **Website:** https://xeroxhub.site
- **Family Web App:** https://app.xeroxhub.site
- **Admin host:** https://admin.xeroxhub.site (role-guarded operator UI deployed; no platform administrator claim or live metrics publisher configured yet)
- **API host:** https://api.xeroxhub.site/healthz (health/status only, NOT a production API)
- **Firebase project:** `familyhubst`
- **Android applicationId:** `com.familyhubs.app`
- **Repository:** https://github.com/xerox-vps/family
- **Deployment & smoke test report:** [DEPLOYMENT.md](DEPLOYMENT.md) (historical rollout), with current **21/21** origin tests and **16/16** signed APK/TLS checks in release operations.
- **Auth domains:** Firebase public configuration confirmed `xeroxhub.site`, `app.xeroxhub.site`, and `admin.xeroxhub.site` authorized as of 2026-11-21. Real-device Google sign-in still needs testing.

## Bangladesh design refresh (2026-11-21)

The presentation follows the approved eight-screen green/white reference: **Login, Home, Family Members, Member Detail, Location, App Usage, Safety, Family & Administration**. Both the Family Web app and the restricted operator Web console use the same visual identity.

- **Web**: 5 tabs (Home, Family, Location, Safety, More), responsive light panels, Bangla-first copy, real Firebase family lists, location-consent controls, QR invitations, device status and SOS. The UI does not invent live location or connected status.
- **Android**: 5 tabs, Bengali login, member details, once-only location sharing, device/battery consent, SOS, **local-only** 24-hour app usage via explicit Android Usage Access and a link to Android's Private DNS settings.
- **Still not implemented**: always-on background-start GPS (foreground live GPS requires manual opt-in), location history, geofencing alerts, remote app-usage monitoring, uninstall restrictions, paid plans and reliable push SOS notifications. Consented screen preview is implemented but **not yet verified on two physical phones**. Settings links and labelled planned features are not working protection services.
- **Operations**: static site hosted on the VPS behind Cloudflare Tunnel. The platform admin dashboard remains restricted by trusted Firebase `platformAdmin` custom claims; no public browser admin writes.

**Firebase status:** On 2026-11-21, the project owner shared Cloud Shell output showing Firestore Rules **Deploy complete** for `familyhubst`, and Firebase Console showed Email/Password, Phone, Google and Apple providers enabled. This does **not** establish that Android Google sign-in, SMS, family joining or SOS are operational on two phones.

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
| Platform admin console | Role-gated login and read-only metrics UI only | Not applicable |
| Local app usage | Not available on web | On-device-only 24-hour report after user grants Usage Access |
| Private DNS settings | Not a DNS filtering service | Opens Android DNS settings only; user configures it |
| Member-approved screen preview | Owner-only viewer on Device Board; device test pending | Explicit Android MediaProjection approval, foreground notification, Stop; device test pending |
| Background-start GPS, geo-history and geofencing | Not implemented | Not implemented |
| Paid billing and managed child devices | Not implemented | Not implemented |

**Significant blockers:** Current GitHub CI and real-phone tests must succeed, Google OAuth needs Android signing fingerprints and approved production domains, and two-device family flows have not been verified. Firestore rules were reported deployed by Cloud Shell, but production access still needs verification. Do not rely on this Beta for emergency operations.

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

## Android Google Sign-In: CLI OAuth fingerprint synchronization

**Current blocker:** The tracked `app/google-services.json` contains an Android OAuth
SHA-1 different from the signing key of the GitHub Actions APK. Google Sign-In
may fail even though the APK compiles and the Google provider is enabled.

The project owner can complete the *debug-only* setup from the authenticated
Cloud Shell session, without sharing tokens or service-account credentials:

```bash
cd ~/family
git pull --ff-only
bash scripts/sync-firebase-android-oauth.sh
git diff -- app/google-services.json
git add app/google-services.json
git commit -m "Refresh Firebase OAuth for current CI debug signing certificate"
git push
```

The script registers the CI SHA-1 and SHA-256 to Firebase Android App
`1:481145837343:android:d6934f1f16cf1e66d5422a`, downloads the
official Firebase Android SDK config and validates its project/package/CI
SHA-1 before updating the repository file. Firebase CLI authorization is
required. Test Google login on a real Android device after the next APK
build. For a release APK, register the release-signing key separately and
replace debug-only certificate references in App Links.

## Direct Android Beta download

- **Website:** https://app.xeroxhub.site
- **Currently published APK:** https://app.xeroxhub.site/downloads/FamilyHub-0.5.1-beta.apk
- **Published version:** `0.5.1-beta` (`versionCode=11`), `com.familyhubs.app`, Android 8.0+.
- **Separately signed release candidate:** https://app.xeroxhub.site/downloads/FamilyHub-1.0.0-rc2.apk (`versionCode=14`), for clean-install and two-phone validation only. This is not the default stable download; [read release gates](RELEASES/1.0.0-rc2.md).
- **Published APK size:** 23,575,895 bytes. **VPS SHA-256:** `b42922f070142496570cd20b63b4fba7c3a68c3fb7f562d0339b6d4ead71bd5a`.
- **Next CI APK:** `0.5.2-beta` (`versionCode=12`), from [successful GitHub Actions #45062815043](https://github.com/xerox-vps/family/actions/runs/45062815043). Download its `familyhubst-debug-apk` artifact; it is **not yet the public website APK**.
- **New APK integrity:** 23,575,895 bytes, SHA-256 `7765bd2ed5f31aa35e74fbd5672eb3e09f941d5ec9eea7163d19b04e4ab5c71f`; artifact ZIP and internal APK passed ZIP integrity tests.
- **Screen-stop improvement in 0.5.2-beta:** After an explicit Stop or service teardown, Android attempts to DELETE the last screen frame through the authenticated relay, queued after any in-flight upload. If network cleanup fails or the process is killed, the existing server TTL limits frames to five seconds.
- **Deployment checks:** 20/20 origin smoke tests passed, including normal APK download, HTTP 206 byte-range resume and HTTP 416 invalid ranges.
- **Location updates:** Consent-driven Android foreground-service location sharing attempts an initial fresh fix immediately and refreshes fixes while stationary. When both Android location providers are unavailable, service stops; stale positions are labelled as stale. Web preview refreshes relative location age every 30 seconds without falsely presenting old positions as live.
- **Screen time:** On-device TikTok, Instagram, Facebook and YouTube usage duration, a clearly labelled **manual** clips counter (automatic Reels/Shorts watched-count is unavailable from standard Android Usage Access), configurable local daily limits, delayed opt-in warning notifications, and an explicit **test warning** notification.
- **Privacy:** Users opt in; local app usage and manual clip counts are not uploaded to Firebase. Location sharing requires explicit permission and an ongoing visible notification with a Stop action. Do not infer remote device management or exact per-video viewing from these features.
- **Remaining validation:** Test both phones joining a family, screen-capture consent and Stop revocation, owner viewer, foreground/background transitions, GPS stale handling, Google sign-in, SOS, map preview, Android notification permission and daily warning scheduling with physical devices before relying on the beta for family safety.
- **Distribution:** Debug-signed APK for testing, not a production Play Store release.

See [FEATURES_0.4.0_BETA.md](FEATURES_0.4.0_BETA.md) for a concise feature and privacy specification.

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

**Critical:** Emulator tests alone do not publish rules. The owner showed a successful `firebase deploy --only firestore:rules --project familyhubst` from Cloud Shell on 2026-11-21; independently verify deployed rules and access on both family accounts before wider use.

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
- Independently verify recently deployed production Firestore rules and configure Google OAuth domains and Android SHA fingerprints.
- Provision the legitimate service owner with a Firebase `platformAdmin=true` custom claim using a trusted Firebase Admin SDK backend; never allow browser clients to assign claims. Publish aggregate admin metrics from trusted infrastructure only. The operator page already denies unprivileged access.
- Add member approval, family settings, invite expiration/revocation maintenance and audit logs.
- Add privacy-first location history/geofencing with retention controls and transparent opt-in.
- Add reliable SOS notifications through a secure server-side messaging service; on-screen SOS is not equivalent to calling emergency services.
- Add DNS filtering as a separately consented infrastructure service; HTTPS web hosting is not Android Private DNS.
- Add subscriptions/bKash/Nagad only after receiving legitimate merchant credentials and completing compliance testing.
- Add Android release-signing, upgrade-safe builds, monitoring, backups, abuse protection and production QA.

## Privacy boundaries

No hidden tracking, password collection, silent screen capture or forced uninstall/permission lock. Android permissions and system controls remain under the phone owner's control. Family member location is user-initiated and revocable.

**Device status privacy:** No automatic or background battery collection. Android members explicitly publish a status snapshot and can revoke/delete it. Family owners can read it only while the member has enabled device-status sharing. Android app usage is **local-only**, opt-in via Android Usage Access and never uploads usage to Firestore.

QR encoder for the web UI is based on `davidshimjs/qrcodejs` under the MIT license (bundled in `web/vendor/LICENSE-qrcodejs.txt`). Android QR support uses `com.google.zxing:core`.
