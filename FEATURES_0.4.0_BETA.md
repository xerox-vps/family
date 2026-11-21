# Family Hub 0.4.0 Beta | Location & Usage Systems

**Project:** `familyhubst` | **Android:** `com.familyhubs.app` | **Date:** 2026-11-21

## Android live location

- A family member explicitly turns on **Live location** in the Location tab.
- Android requests Location (fine/coarse) and, where applicable, visible Notification permission.
- The app starts `LiveLocationService` only from a visible Activity with a foreground notification and permanent **Stop sharing** action.
- Location updates are throttled to at most approximately one write per 20 seconds using GPS/network when available. Actual frequency and accuracy depend on permissions, signal and battery rules.
- Firebase `families/{familyId}/locations/{memberUid}` stores only the member's latest coordinates, accuracy and server timestamp. The member's `sharingEnabled` consent is checked server-side by existing Firestore rules.
- A member can stop sharing via the app or notification. Stop immediately releases Android location listeners and queues an atomic Firestore consent revocation + last-position deletion; while offline, cloud deletion may be delayed until sync.
- The app does **not** start tracking at boot or automatically after a force stop. No `ACCESS_BACKGROUND_LOCATION` is requested.
- Both owner and member can preview the member's own shared position; only the owner can view other members' opted-in positions.
- Locations older than two minutes are marked **old**, not **live**. The Android screen and Web UI update the label every ~30 seconds while open.

## Map previews

- Web and Android map previews use an explicitly user-initiated OpenStreetMap embed.
- The page does not contact the map service until the user clicks to load a map. Loading sends the selected coordinates to OpenStreetMap. The user is told this before loading.
- Firestore remains the only location source. Maps do not silently collect more device location or expose other members' positions.
- Web foreground location sharing still needs the page open. The Android user-started foreground location service can keep sharing with its notification while the app is not on screen.

## Android social app usage

- **TikTok, Instagram, Facebook/Facebook Lite, YouTube** daily foreground usage from Android `UsageStatsManager` after the member explicitly grants **Usage Access**.
- Daily time may be approximate because Android aggregates application usage in OS reporting windows.
- **Reels/Shorts/video counts are local MANUAL tallies**. There is no honest or reliable exact count available from basic Android Usage Access. The UI never mislabels these as automatic.
- Daily manual tally resets with the local day and is kept in app-private preferences.
- No app usage, history, clip count or app list is sent to Firebase or the Family Owner in this version.

## Opt-in usage warnings

- Member sets a per-app daily alert threshold (30, 60, 90 or 120 minutes).
- Member explicitly enables warning notifications. If required, Android asks for Notifications permission.
- `WorkManager` checks usage no more frequently than roughly every 15 minutes; Doze/battery optimization can delay it.
- If the threshold is crossed, a single local notification per app per day is sent to **that phone only**.
- Switch-off cancels recurring work. Usage Access removal prevents usage polling.
- **Remote parent warnings, per-Reel automatic detection and cross-device usage dashboards are not implemented.** These require separate consent, service design, Firestore access rules and real-device testing.

## Testing and release

- Android source compiles on GitHub Actions CI; this is a **debug-signed beta** and not a store production release.
- Web static validation and current VPS origin smoke tests pass.
- No simulated location is shown as real user position. Both two-phone live GPS testing and Android runtime notification-permission testing still need hands-on validation.
- Existing Firestore rules remain unchanged; no family members, authentication records, history or production collections were cleared.
- A safety alert in this app is not a substitute for emergency calling or local emergency services.
