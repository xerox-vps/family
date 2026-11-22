import { readFileSync } from "node:fs";
import assert from "node:assert/strict";

const html = readFileSync("web/index.html", "utf8");
const app = readFileSync("web/app.js", "utf8");
const qr = readFileSync("web/vendor/qrcode.min.js", "utf8");
const assetlinks = JSON.parse(readFileSync("web/.well-known/assetlinks.json", "utf8"));
const adminHTML = readFileSync("web/admin.html", "utf8");
const adminJS = readFileSync("web/admin.js", "utf8");
const ids = [...html.matchAll(/\bid="([^"]+)"/g)].map(m => m[1]);
assert.equal(ids.length, new Set(ids).size, "Duplicate HTML element ID");
assert(html.includes('<script type="module" src="/app.js"></script>'), "Missing app JS");
assert(html.includes('src="/vendor/qrcode.min.js"'), "Missing local QR dependency");
assert(html.includes("class=\"device-stack\""), "Missing design visual");

const domRefs = [...app.matchAll(/\$\("([A-Za-z0-9_-]+)"\)/g)].map(m=>m[1]);
const missingIds = [...new Set(domRefs)].filter(id => !ids.includes(id));
assert.deepEqual(missingIds, [], "JavaScript references missing DOM IDs");

assert(html.includes("id=\"devices-list\""), "Device status UI missing");
assert(app.includes("deviceSharingEnabled"), "Device consent reader missing");
assert(app.includes("sharingEnabled"), "Location consent reader missing");
assert(app.includes("signInWithPopup"), "Firebase auth code missing");
assert(app.includes("getFirestore"), "Firestore not wired");
assert(app.includes("QRCode"), "QR generator not wired");
assert(qr.includes("QRCode"), "QR library unexpectedly missing");
const adminIds = [...adminHTML.matchAll(/\bid="([^"]+)"/g)].map(m=>m[1]);
const adminDOMRefs = [...adminJS.matchAll(/\$\("([A-Za-z0-9_-]+)"\)/g)].map(m=>m[1]);
assert.equal(adminIds.length, new Set(adminIds).size, "Duplicate admin IDs");
assert.deepEqual([...new Set(adminDOMRefs)].filter(id=>!adminIds.includes(id)), [],
  "Admin JS references missing DOM IDs");
assert(adminJS.includes("getIdTokenResult") && adminJS.includes("platformAdmin"),
  "Admin claim enforcement missing");
assert(adminJS.includes("admin_metrics") && !adminJS.includes("setDoc("),
  "Admin dashboard should read verified metrics, never write them from a browser");
assert(adminHTML.includes('src="/admin.js"'), "Admin script not included");
assert.equal(assetlinks.length, 1);
assert.equal(assetlinks[0].target.package_name,"com.familyhubs.app");
assert(assetlinks[0].target.sha256_cert_fingerprints.length>=1);
assert(html.includes("id=\"auth-form\""),"Login form missing");
assert(html.includes('id="invite-auth-note"'), "Pending invite not shown before sign-in");
assert(html.includes('id="invite-join-note"'), "Pending invite not shown after sign-in");
assert(html.includes('id="join-family-card"'), "Invite acceptance card missing");
assert(app.includes('pendingInviteCode = /^[a-f0-9]{32}$/'), "Private invite validation is missing");
assert(app.includes('$("invite-input").value = pendingInviteCode'), "Invite code not preserved after sign-in");
assert(app.includes('$("join-family-card").scrollIntoView'), "Invite acceptance form not surfaced");
assert(app.includes('!user || !pendingInviteCode'), "Pending invite post-auth notice not gated");
const expectedViews = ["overview", "members", "location", "safety", "account"];
for (const view of expectedViews) {
  assert(html.includes('id="' + view + '-panel"'), "Missing " + view + " view");
  assert(html.includes('data-nav="' + view + '"'), "Missing " + view + " navigation");
}
assert(html.includes('id="home-members"'), "Home member cards missing");
assert(html.includes('id="device-board-home"'), "Home device board missing");
assert(html.includes('id="device-board-family"'), "Family device board missing");
assert(html.includes('id="feature-roadmap"'), "Feature roadmap missing");
assert(html.includes('id="screen-live-viewer"'), "Real opt-in screen viewer missing");
assert(html.includes('id="live-screen-frame"'), "Real screen image slot missing");
assert(html.includes('id="live-screen-close"'), "Stop viewing control missing");
assert(app.includes('async function fetchLiveScreenFrame()'), "Live screen fetch missing");
assert(app.includes('const token = await viewer.getIdToken()') &&
  app.includes('"/api/screen/"') && app.includes('signal: controller.signal'),
  "Authenticated, abortable screen image request missing");
const relay = readFileSync("web/screen_relay.py","utf8");
assert(relay.includes("FRAME_TTL = 5.0"), "Ephemeral frame TTL missing");
assert(relay.includes('mode == "publisher"') && relay.includes('mode == "viewer"') === false &&
  relay.includes('self.allowed(token, uid, family, member, "viewer")'),
  "Screen frames must distinguish owner viewers from members");
assert(relay.includes('MAX_JPEG = 160_000'), "Server frame size bound missing");
assert(app.includes('function renderDeviceBoards()'), "Device Board renderer missing");
assert(app.includes('screen-private') && app.includes('এটি লাইভ স্ক্রিন নয়'),
  "Device Board must label schematic phone tiles as NOT a live screen");
assert(app.includes('deviceAge <= 120_000'), "Device snapshots require stale/fresh labeling");
assert(app.includes('members.filter(m => m.uid === currentUser.uid && m.deviceSharingEnabled)'),
  "Opted-in members must see their own device status");
assert(app.includes('liveScreenGeneration') && app.includes('liveScreenController?.abort()') &&
  app.includes('generation === liveScreenGeneration'),
  "Stopping live viewer must invalidate pending authenticated frames");
assert(app.includes('document.addEventListener("visibilitychange"') &&
  app.includes('window.addEventListener("pagehide"'),
  "Invisible or closed screen viewers must stop polling");
assert(app.includes('selected.role === "owner" || m.uid === currentUser?.uid'),
  "Device Board must not show other member details to non-owner");
for (const id of ["home-location-status", "home-location-detail", "home-warning-count", "home-warning-detail"]) {
  assert(html.includes('id="' + id + '"'), "Missing home status: " + id);
}
assert(html.includes('class="quick-grid"'), "Home shortcut group missing");
assert(app.includes('function renderHomeStatus()'), "Home status renderer missing");
assert(app.includes('setPanel(pendingInviteCode ? "members" : "overview")'),
  "Pending invitation should open Family tab");
const aside = html.match(/<aside>([\s\S]*?)<\/aside>/)?.[1] || "";
assert.equal((aside.match(/class="nav(?: active)?"/g) || []).length, 3,
  "There must be three primary navigation choices");
for (const nav of ["overview","members","account"]) {
  assert(aside.includes('data-nav="' + nav + '"'), "Missing primary navigation " + nav);
}
assert(!aside.includes('data-nav="location"') && !aside.includes('data-nav="safety"'),
  "Location and safety should be Home shortcuts, not primary navigation");
assert(html.includes('id="location-details"'), "Consent location panel missing");
assert(html.includes("Family Hub BD: business-ready light UI"), "Approved green-white design missing");
assert(html.includes('id="map-preview-frame"'), "Live family map preview missing");
assert(html.includes('id="map-preview-load"'), "Explicit map consent control missing");
assert(app.includes('previewMapLoaded = false'), "Map must not load automatically");
assert(app.includes('locationAgeLabel'), "Location freshness labeling missing");
assert(app.includes('if (panel === "location") renderLocations()'),
  "Switching to location must re-check last fix age");
assert(app.includes('if (currentPanel === "location") renderLocations()') &&
  app.includes('if (currentPanel === "overview") { renderHomeStatus(); renderDeviceBoards(); }'),
  "Home and location freshness must update even when devices are idle");
assert(app.includes('osmEmbedUrl'), "Opt-in map URL builder missing");
const mapCsp = readFileSync("web/server.py", "utf8");
assert(mapCsp.includes("frame-src https://*.firebaseapp.com https://accounts.google.com https://www.openstreetmap.org"),
  "CSP does not permit consented map preview");
assert(html.includes('id="android-download"'), "Android download section missing");
assert(html.includes('href="/downloads/FamilyHub-0.5.1-beta.apk"'), "Versioned APK button missing");
assert(html.includes('download="FamilyHub-0.5.1-beta.apk"'), "APK download hint missing");
assert(html.includes('href="/downloads/FamilyHub-1.0.0-rc2.apk"'),
  "Latest signed release-candidate download missing");
assert(html.includes('debug-signed') && html.includes('1.0.0-rc2'),
  "APK signing migration warning is missing");
assert(readFileSync("web/server.py","utf8").includes('FamilyHub-1.0.0-rc2.apk'),
  "Signed RC2 must have an exact allowlisted route");
const staticServer = readFileSync("web/server.py", "utf8");
assert(staticServer.includes('APK_FILE = "FamilyHub-0.5.1-beta.apk"'), "APK route version mismatch");
assert(staticServer.includes('application/vnd.android.package-archive'), "APK MIME declaration missing");
assert(staticServer.includes('Accept-Ranges'), "APK resume support missing");
assert(adminHTML.includes("Family Hub business console visual system"),
  "Admin green-white design missing");
assert(app.includes('"overview", "members", "location", "safety", "account"'),
  "Location tab is not connected to page routing");
assert(app.includes('item?.setAttribute("aria-current"'),
  "Active navigation accessibility state missing");

console.log("PASS: HTML identifiers, JS references, QR library, App Links, Firebase consent UI.");
console.log("Validated", ids.length, "HTML IDs and",domRefs.length,"UI references.");
