# xerox-hit

# Family Hubs • Android Firebase Starter

Firebase project: `familyhubst`
Android package: `com.familyhubs.app`

This is a first-stage Android app with Email/Password, Google ID token, Phone OTP and a private Firestore user profile. Family location sharing, device management and screen sharing are NOT implemented yet.

## Mobile-first APK build
1. Open this repository's **Actions** tab.
2. Select **Android debug APK** and press **Run workflow**.
3. When the job succeeds, open its **Artifacts** section and download `familyhubst-debug-apk`. The ZIP contains `app-debug.apk`.
4. The job's **Print debug certificate fingerprints** step shows the SHA-1/SHA-256 of the generated debug APK. Firebase Console → Project settings → Android app → Add fingerprint.
5. After adding SHA fingerprints, download fresh `google-services.json` from the same Firebase app and replace `app/google-services.json` in this repository. Google Sign-In requires a `default_web_client_id` from the updated config.

⚠ GitHub-hosted debug signing keys are ephemeral. A SHA from one Actions run may not work for APKs from later runs. For repeatable testing/distribution, configure a permanent signing keystore using GitHub Actions Secrets. Never commit `.jks` / private keys or service-account credentials.

## Firebase Console
- Authentication providers are shown enabled (Email/Password, Google, Phone).
- Firestore default database created in Production mode.
- The included `firestore.rules` matches the initial user-profile schema; **it is not deployed automatically by this workflow**.
- Phone authentication real SMS may require Firebase Blaze billing. Use fictional test numbers until billing is configured.

## Optional local build
Install Android SDK 35 and JDK 17, then run `gradle :app:assembleDebug` with Gradle 8.13. No Gradle wrapper binary is committed.

## Official Firebase agent skills
```sh
npx skills add firebase/agent-skills --agent=codex
```
