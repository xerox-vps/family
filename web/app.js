import { initializeApp } from "https://www.gstatic.com/firebasejs/13.4.0/firebase-app.js";
import {
  getAuth, onAuthStateChanged, createUserWithEmailAndPassword,
  signInWithEmailAndPassword, sendPasswordResetEmail, GoogleAuthProvider,
  signInWithPopup, signOut
} from "https://www.gstatic.com/firebasejs/13.4.0/firebase-auth.js";
import {
  getFirestore, collection, doc, getDoc, setDoc, addDoc,
  updateDoc, deleteDoc, writeBatch, onSnapshot, query, orderBy,
  limit, serverTimestamp, Timestamp
} from "https://www.gstatic.com/firebasejs/13.4.0/firebase-firestore.js";

// Public Firebase client configuration. This is not an admin credential.
// Web Firebase Authentication uses the project API key and auth domain.
const firebaseConfig = {
  apiKey: "AIzaSyAXoEebhfJNT-Ogb5KfC3PsKEXRkTNSnEc",
  authDomain: "familyhubst.firebaseapp.com",
  projectId: "familyhubst"
};
const firebaseApp = initializeApp(firebaseConfig);
const auth = getAuth(firebaseApp);
const db = getFirestore(firebaseApp);
const $ = id => document.getElementById(id);
const escapeHtml = text => String(text ?? "").replace(/[&<>"']/g, c =>
  ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" }[c])
);
const niceDate = stamp => {
  try { return stamp?.toDate?.().toLocaleString() || "Just now"; }
  catch { return "Recently"; }
};
const errorText = error => {
  const code = String(error?.code || "");
  if (code === "permission-denied" || code.includes("permission-denied")) {
    $("rules-warning").classList.remove("hidden");
    return "This action was blocked by family access permissions. Check the selected family and your role.";
  }
  const messages = {
    "auth/unauthorized-domain": "This domain must be added in Firebase Authentication > Settings > Authorized domains.",
    "auth/invalid-credential": "Incorrect email or password.",
    "auth/email-already-in-use": "This email already has an account.",
    "auth/weak-password": "Please use a stronger password.",
    "auth/popup-blocked": "Browser blocked the Google sign-in popup.",
    "auth/popup-closed-by-user": "Google sign-in was closed.",
    "auth/network-request-failed": "Network unavailable. Check your connection.",
    "auth/operation-not-allowed": "This sign-in method must be enabled in Firebase."
  };
  return messages[code] || error?.message?.slice(0, 200) || "Something went wrong.";
};
const toast = (message, error = false) => {
  const element = $("toast");
  element.textContent = message;
  element.classList.remove("hidden");
  element.classList.toggle("error", !!error);
  clearTimeout(toast.timer);
  toast.timer = setTimeout(() => element.classList.add("hidden"), 6000);
};
const busy = async action => {
  $("loading").classList.remove("hidden");
  try { await action(); }
  catch(e) { console.error("Family Hubs operation failed:", e?.code || e?.name); toast(errorText(e), true); }
  finally { $("loading").classList.add("hidden"); }
};

let currentUser = null;
let families = [];
let selected = null;
let members = [];
let locationMap = new Map();
let deviceMap = new Map();
let currentInvite = null;
let watchId = null;
let lastPositionSent = 0;
let unsubIndex = null, unsubMembers = null, unsubSos = null;
let unsubLocations = [];
let unsubDevices = [];
let mode = "login";
let currentPanel = "overview";
let activeSosCount = null;
let previewMemberUid = null;
let previewMapLoaded = false;
let liveScreenUid = null;
let liveScreenTimer = null;
let liveFrameUrl = null;
let liveScreenBusy = false;
let liveScreenGeneration = 0;
let liveScreenController = null;

// A private invite does not grant access on its own. Preserve the code until the
// invited member signs in and explicitly accepts the membership.
const rawInviteCode = new URLSearchParams(window.location.search)
  .get("invite")?.trim().toLowerCase() || "";
const pendingInviteCode = /^[a-f0-9]{32}$/.test(rawInviteCode) ? rawInviteCode : "";

function stopListeners() {
  stopLiveViewer();
  unsubIndex?.(); unsubMembers?.(); unsubSos?.();
  unsubIndex = unsubMembers = unsubSos = null;
  unsubLocations.forEach(fn => fn());
  unsubLocations = [];
  unsubDevices.forEach(fn => fn());
  unsubDevices = [];
  deviceMap.clear();
  stopWatchOnly();
  families = [];
  selected = null;
  members = [];
  locationMap.clear();
  activeSosCount = null;
  previewMemberUid = null;
  previewMapLoaded = false;
  if ($("map-preview-frame")) $("map-preview-frame").removeAttribute("src");
  currentInvite = null;
}
function stopWatchOnly() {
  if (watchId !== null && navigator.geolocation) {
    navigator.geolocation.clearWatch(watchId);
  }
  watchId = null;
}
function setPanel(panel) {
  // Leaving the screen viewer stops requests instead of polling unseen frames.
  if (panel !== "overview" && liveScreenUid !== null) stopLiveViewer();
  currentPanel = panel;
  const primary = panel === "location" || panel === "safety" ? "overview" : panel;
  for (const tab of ["overview", "members", "location", "safety", "account"]) {
    $(tab + "-panel").classList.toggle("hidden", panel !== tab);
    const item = document.querySelector('.app-layout>aside .nav[data-nav="' + tab + '"]');
    item?.classList.toggle("active", primary === tab);
    item?.setAttribute("aria-current", primary === tab ? "page" : "false");
  }
  renderHomeStatus();
  if (panel === "members" || panel === "location" || panel === "safety") renderSelection();
  // A location that was fresh ten minutes ago must not still say "live"
  // when someone opens the tab without a new Firestore event.
  if (panel === "location") renderLocations();
  window.scrollTo(0, 0);
}
function displayAuthUser(user) {
  $("auth").classList.toggle("hidden", !!user);
  $("app").classList.toggle("hidden", !user);
  $("logout").classList.toggle("hidden", !user);
  if (!user) return;
  $("hello").textContent = user.displayName?.trim()?.split(" ")[0]
    ? "স্বাগতম, " + user.displayName.trim().split(" ")[0] : "আমার পরিবার";
  $("user-label").textContent = user.email || user.phoneNumber || "Signed-in member";
  $("account-email").textContent = "Email: " + (user.email || "Not linked");
  $("account-uid").textContent = "User ID: " + user.uid;
  if (user.email && !user.emailVerified) {
    toast("Email not verified yet. You can verify it from your email.");
  }
}
async function ensureProfile(user) {
  const ref = doc(db, "users", user.uid);
  const data = await getDoc(ref);
  if (!data.exists()) {
    await setDoc(ref, {
      uid: user.uid,
      displayName: (user.displayName || user.email?.split("@")[0] || "Member").trim().slice(0, 80),
      createdAt: serverTimestamp()
    });
  }
}

async function loadFamilyIndex(user) {
  unsubIndex?.();
  unsubIndex = onSnapshot(collection(db, "users", user.uid, "families"), async snap => {
    const previous = selected?.id;
    const entries = await Promise.all(snap.docs.map(async index => {
      try {
        const family = await getDoc(doc(db, "families", index.id));
        return family.exists() ? { id: index.id, ...family.data(), role: index.data().role } : null;
      } catch { return null; }
    }));
    if (currentUser?.uid !== user.uid) return;
    families = entries.filter(Boolean);
    selected = families.find(f => f.id === previous)
      || families.find(f => f.id === sessionStorage.getItem("family-hubs-selected"))
      || families[0] || null;
    renderFamilies();
    await selectFamily(selected?.id || null);
  }, err => toast(errorText(err), true));
}

function renderFamilies() {
  $("count-families").textContent = String(families.length);
  $("family-list").innerHTML = families.length
    ? families.map(f => '<button class="family ' + (selected?.id === f.id ? "active" : "") +
      '" data-family="' + escapeHtml(f.id) + '"><span><strong>' + escapeHtml(f.name) +
      '</strong><br><span class="help">' + escapeHtml(f.role) +
      '</span></span><span aria-hidden="true">→</span></button>').join("")
    : '<div class="empty">No families yet. Create your first private group.</div>';
  $("family-list").querySelectorAll("[data-family]").forEach(btn => {
    btn.addEventListener("click", () => selectFamily(btn.dataset.family));
  });
}

function ownMember() { return members.find(m => m.uid === currentUser?.uid); }

async function selectFamily(id) {
  stopLiveViewer();
  unsubMembers?.(); unsubMembers = null;
  unsubSos?.(); unsubSos = null;
  unsubLocations.forEach(fn => fn()); unsubLocations = [];
  unsubDevices.forEach(fn => fn()); unsubDevices = [];
  locationMap.clear(); deviceMap.clear(); members = []; activeSosCount = null;
  previewMemberUid = null;
  previewMapLoaded = false;
  $("map-preview-frame").removeAttribute("src");
  selected = families.find(f => f.id === id) || null;
  if (selected) sessionStorage.setItem("family-hubs-selected", selected.id);
  else sessionStorage.removeItem("family-hubs-selected");
  renderFamilies();
  renderSelection();
  if (!selected || !currentUser) return;
  const fid = selected.id;
  if (selected.role === "owner") {
    unsubMembers = onSnapshot(collection(db, "families", fid, "members"), snapshot => {
      if (selected?.id !== fid) return;
      members = snapshot.docs.map(d => d.data());
      if (liveScreenUid && !members.some(m => m.uid === liveScreenUid)) stopLiveViewer();
      renderMembers(); refreshLocationListeners(); refreshDeviceListeners();
    }, err => toast(errorText(err), true));
    unsubSos = onSnapshot(query(collection(db, "families", fid, "sos"), orderBy("createdAt", "desc"), limit(12)),
      snapshot => {
        if (selected?.id !== fid) return;
        const entries = snapshot.docs.map(d => ({id:d.id, ...d.data()}));
        activeSosCount = entries.filter(s => s.status === "active").length;
        renderSOS(entries);
        renderHomeStatus();
      },
      err => toast(errorText(err), true));
  } else {
    unsubMembers = onSnapshot(doc(db, "families", fid, "members", currentUser.uid), snap => {
      if (selected?.id !== fid) return;
      members = snap.exists() ? [snap.data()] : [];
      renderMembers(); refreshLocationListeners(); refreshDeviceListeners();
    }, err => toast(errorText(err), true));
    $("sos-list").innerHTML = '<p class="help">Only the Family Owner can see the SOS inbox.</p>';
  }
}

function renderSelection() {
  const yes = !!selected;
  $("family-details").classList.toggle("hidden", !yes);
  $("no-family-members").classList.toggle("hidden", yes);
  $("safety-details").classList.toggle("hidden", !yes);
  $("no-family-safety").classList.toggle("hidden", yes);
  $("location-details").classList.toggle("hidden", !yes);
  $("no-family-location").classList.toggle("hidden", yes);
  if (!selected) {
    $("count-members").textContent = "0";
    $("share-state").textContent = "Off";
    return;
  }
  $("selected-family-name").textContent = selected.name;
  $("role-badge").textContent = selected.role === "owner" ? "পরিবারের Admin" : "সদস্য";
  $("invite-create").classList.toggle("hidden", selected.role !== "owner");
  $("invite-box").classList.toggle("hidden", !currentInvite || currentInvite.familyId !== selected.id);
  $("leave-family").classList.toggle("hidden", selected.role === "owner");
  renderMembers();
  renderHomeStatus();
}
function renderMembers() {
  $("count-members").textContent = String(members.length);
  const own = ownMember();
  $("share-state").textContent = own?.sharingEnabled ? "On" : "Off";
  $("location-status").textContent = own?.sharingEnabled ? "লোকেশন শেয়ার হচ্ছে" : "লোকেশন বন্ধ";
  $("toggle-location").textContent = own?.sharingEnabled ? "শেয়ার বন্ধ করুন" : "লোকেশন শেয়ার করুন";
  $("toggle-location").classList.toggle("danger", !!own?.sharingEnabled);
  renderHomeStatus();
  renderDeviceBoards();
  if (!selected) return;
  $("members-list").innerHTML = members.length
    ? members.map(m => '<div class="member line"><div class="flex"><span class="avatar">' +
      escapeHtml((m.displayName || "M")[0]?.toUpperCase()) + '</span><div><strong>' +
      escapeHtml(m.displayName || "Member") + '</strong><div class="help">' +
      escapeHtml(m.relationship || "Family member") + " · " +
      escapeHtml(m.role) + (m.uid === currentUser?.uid ? " · You" : "") +
      '</div></div></div><span class="chip">' +
      (m.sharingEnabled ? "লোকেশন শেয়ারড" : "লোকেশন প্রাইভেট") +
      '</span><span class="chip">' + (m.deviceSharingEnabled ? "ডিভাইস শেয়ারড" : "ডিভাইস প্রাইভেট") +
      '</span></div>').join("")
    : '<div class="empty">No enrolled members.</div>';
  const home = $("home-members");
  if (home) {
    home.innerHTML = members.length
      ? members.map(m => '<div class="home-member"><span class="avatar">' +
        escapeHtml((m.displayName || "M")[0]?.toUpperCase()) + '</span>' +
        '<div class="home-member-info"><strong>' + escapeHtml(m.displayName || "Member") +
        '</strong><small>' + escapeHtml(m.relationship || "Family member") + '</small></div>' +
        '<span class="chip">' + (m.sharingEnabled ? "লোকেশন শেয়ারড" : "লোকেশন প্রাইভেট") +
        '</span></div>').join("")
      : '<div class="empty">সদস্য দেখা যাবে পরিবার তৈরি বা Join করার পর।</div>';
  }
}
function refreshLocationListeners() {
  unsubLocations.forEach(fn => fn()); unsubLocations = [];
  locationMap.clear(); renderLocations();
  if (!selected) return;
  const familyId = selected.id;
  const allowed = selected.role === "owner"
    ? members.filter(m => m.sharingEnabled)
    : members.filter(m => m.uid === currentUser?.uid && m.sharingEnabled);
  for (const m of allowed) {
    const listener = onSnapshot(doc(db, "families", familyId, "locations", m.uid),
      snapshot => {
        if (selected?.id !== familyId) return;
        if (snapshot.exists()) locationMap.set(m.uid, snapshot.data());
        else locationMap.delete(m.uid);
        renderLocations();
        renderHomeStatus();
      },
      err => {
        locationMap.delete(m.uid);
        renderLocations();
        renderHomeStatus();
        if (err.code !== "permission-denied") toast(errorText(err), true);
      });
    unsubLocations.push(listener);
  }
}
// Refresh relative location age while the location tab is visible, even if
// the device stops sending fixes. This never requests GPS or reads new data.
setInterval(() => {
  if (!currentUser || !selected) return;
  if (currentPanel === "location") renderLocations();
  if (currentPanel === "overview") { renderHomeStatus(); renderDeviceBoards(); }
}, 30_000);
function locationAgeLabel(stamp) {
  const millis = stamp?.toMillis?.();
  if (!Number.isFinite(millis)) return {text:"সময় নিশ্চিত নয়", fresh:false};
  const age = Math.max(0, Date.now() - millis);
  const minutes = Math.floor(age / 60000);
  return age <= 120000 ? {text:"সাম্প্রতিক · " + (minutes || "<1") + " মিনিট আগে", fresh:true}
    : {text:"পুরোনো · " + minutes + " মিনিট আগে", fresh:false};
}
function validSharedPosition(pos) {
  const lat = Number(pos?.lat), lng = Number(pos?.lng);
  return Number.isFinite(lat) && Number.isFinite(lng) &&
    lat >= -90 && lat <= 90 && lng >= -180 && lng <= 180;
}
function renderHomeStatus() {
  const status = $("home-location-status");
  const locationDetail = $("home-location-detail");
  const warning = $("home-warning-count");
  const warningDetail = $("home-warning-detail");
  if (!status || !locationDetail || !warning || !warningDetail) return;
  status.classList.remove("attention");
  warning.classList.remove("attention");
  const shared = selected ? members.filter(m => m.sharingEnabled) : [];
  const latest = shared.map(member => ({ member, point: locationMap.get(member.uid) }))
    .filter(entry => validSharedPosition(entry.point))
    .sort((a,b) => (b.point.updatedAt?.toMillis?.() || 0) - (a.point.updatedAt?.toMillis?.() || 0))[0];
  if (latest) {
    const age = locationAgeLabel(latest.point.updatedAt);
    status.textContent = age.fresh ? "সাম্প্রতিক অবস্থান" : "পুরোনো অবস্থান";
    status.classList.toggle("attention", !age.fresh);
    locationDetail.textContent = (latest.member.displayName || "সদস্য") + " · " + age.text;
  } else {
    status.textContent = shared.length ? "অবস্থান অপেক্ষমাণ" : "লোকেশন বন্ধ";
    locationDetail.textContent = shared.length ? "অনুমতি আছে, তবে এখনো নতুন অবস্থান আসেনি।"
      : "কোনো সদস্যের লোকেশন শেয়ার করা হচ্ছে না।";
  }
  if (selected?.role === "owner") {
    warning.textContent = activeSosCount === null ? "লোড হচ্ছে" : String(activeSosCount);
    warningDetail.textContent = activeSosCount === null ? "জরুরি বার্তা যাচাই হচ্ছে।"
      : activeSosCount ? "অমীমাংসিত SOS বার্তা আছে।" : "কোনো সক্রিয় SOS বার্তা নেই।";
    warning.classList.toggle("attention", Number(activeSosCount) > 0);
  } else {
    warning.textContent = "—";
    warningDetail.textContent = "SOS Inbox কেবল পরিবারের Admin দেখতে পারবেন।";
  }
}
function osmEmbedUrl(pos) {
  const lat = Number(pos.lat), lon = Number(pos.lng);
  // A fixed bounded preview avoids embedding a remote API credential.
  const delta = 0.007;
  const bbox = [
    Math.max(-180,lon-delta), Math.max(-90,lat-delta),
    Math.min(180,lon+delta), Math.min(90,lat+delta)
  ].map(v=>v.toFixed(6)).join(",");
  return "https://www.openstreetmap.org/export/embed.html?bbox=" +
    encodeURIComponent(bbox) + "&layer=mapnik&marker=" +
    encodeURIComponent(lat.toFixed(6)+","+lon.toFixed(6));
}
function renderMapPreview() {
  const panel = $("map-preview-panel");
  const iframe = $("map-preview-frame");
  const member = members.find(m => m.uid === previewMemberUid && m.sharingEnabled);
  const point = member ? locationMap.get(member.uid) : null;
  if (!selected || (!((selected.role === "owner") ||
      (previewMemberUid === currentUser?.uid))) ||
      !member || !validSharedPosition(point)) {
    panel.classList.add("hidden");
    iframe.removeAttribute("src");
    previewMemberUid = null;
    previewMapLoaded = false;
    return;
  }
  panel.classList.remove("hidden");
  $("map-preview-name").textContent = member.displayName || "সদস্যের অবস্থান";
  const age = locationAgeLabel(point.updatedAt);
  $("map-preview-meta").textContent = age.text + " · ±" +
    Math.round(Number(point.accuracy)||0) + "m";
  $("map-preview-meta").className = "help " + (age.fresh ? "location-fresh" : "location-stale");
  $("map-preview-load").classList.toggle("hidden",previewMapLoaded);
  iframe.classList.toggle("hidden",!previewMapLoaded);
  if (previewMapLoaded) {
    const source = osmEmbedUrl(point);
    if (iframe.getAttribute("src") !== source) iframe.setAttribute("src",source);
  } else iframe.removeAttribute("src");
}
function renderLocations() {
  const target = $("shared-locations");
  if (!selected) {
    target.innerHTML = '<div class="empty">আগে একটি Family নির্বাচন করুন।</div>';
    renderMapPreview();
    return;
  }
  const visible = members.filter(m => m.sharingEnabled &&
    (selected.role === "owner" || m.uid === currentUser?.uid) &&
    validSharedPosition(locationMap.get(m.uid)));
  target.innerHTML = visible.length ? visible.map(m => {
    const pos = locationMap.get(m.uid);
    const age = locationAgeLabel(pos.updatedAt);
    return '<div class="member"><div class="line"><strong>' +
      escapeHtml(m.displayName || "সদস্য") + '</strong><span class="' +
      (age.fresh ? "location-fresh" : "location-stale") + '">' +
      escapeHtml(age.text) + '</span></div>' +
      '<p class="help">Accuracy ±' + Math.round(Number(pos.accuracy)||0) +
      'm · ' + escapeHtml(niceDate(pos.updatedAt)) + '</p>' +
      '<button type="button" class="btn secondary small map-member-button" data-preview-uid="' +
      escapeHtml(m.uid) + '">Map preview</button></div>';
  }).join("") : '<div class="empty">অনুমোদিত লোকেশন পাওয়া যায়নি।</div>';
  target.querySelectorAll("[data-preview-uid]").forEach(button => {
    button.addEventListener("click", () => {
      previewMemberUid = button.dataset.previewUid;
      previewMapLoaded = false;
      renderMapPreview();
      $("map-preview-panel").scrollIntoView({behavior:"smooth",block:"nearest"});
    });
  });
  renderMapPreview();
  renderDeviceBoards();
}
$("map-preview-close").addEventListener("click", () => {
  previewMemberUid = null;
  previewMapLoaded = false;
  renderMapPreview();
});
$("map-preview-load").addEventListener("click", () => {
  if (!previewMemberUid || !selected ||
    !(selected.role === "owner" || previewMemberUid === currentUser?.uid)) return;
  previewMapLoaded = true;
  renderMapPreview();
});

/**
 * Consent-first Device Board. Phone-shaped tiles are a schematic status view,
 * NEVER a screenshot or an implied remote screen stream.
 * Only real Firestore snapshots are presented as actual device information.
 */

function stopLiveViewer() {
  // Invalidate every in-flight Firebase token, network response and image blob.
  // A stopped or changed viewer must never repaint a previous family frame.
  liveScreenGeneration += 1;
  liveScreenController?.abort();
  liveScreenController = null;
  if (liveScreenTimer !== null) clearInterval(liveScreenTimer);
  liveScreenTimer = null;
  liveScreenUid = null;
  liveScreenBusy = false;
  if (liveFrameUrl) URL.revokeObjectURL(liveFrameUrl);
  liveFrameUrl = null;
  const img = $("live-screen-frame");
  if (img) { img.removeAttribute("src"); img.classList.add("hidden"); }
  $("screen-live-viewer")?.classList.add("hidden");
}
async function fetchLiveScreenFrame() {
  if (liveScreenBusy || !liveScreenUid || selected?.role !== "owner" || !auth.currentUser) return;
  const familyId = selected.id, memberId = liveScreenUid;
  const viewer = auth.currentUser;
  const generation = liveScreenGeneration;
  const controller = new AbortController();
  liveScreenController = controller;
  liveScreenBusy = true;
  const isCurrentViewer = () => !controller.signal.aborted &&
    generation === liveScreenGeneration &&
    liveScreenUid === memberId &&
    selected?.id === familyId &&
    selected?.role === "owner" &&
    auth.currentUser?.uid === viewer.uid &&
    members.some(m => m.uid === memberId);
  try {
    const token = await viewer.getIdToken();
    if (!isCurrentViewer()) return;
    const endpoint = "/api/screen/" + encodeURIComponent(familyId) + "/" +
      encodeURIComponent(memberId);
    const response = await fetch(endpoint, {
      headers: { Authorization: "Bearer " + token },
      cache: "no-store",
      credentials: "omit",
      redirect: "error",
      signal: controller.signal
    });
    if (!isCurrentViewer()) return;
    if (response.status === 204) {
      $("live-screen-status").textContent =
        "এখনো লাইভ ফ্রেম আসেনি। সদস্যকে নিজের Android অ্যাপ থেকে Screen Share চালু করতে হবে।";
      $("live-screen-frame").classList.add("hidden");
      if (liveFrameUrl) URL.revokeObjectURL(liveFrameUrl);
      liveFrameUrl = null;
      $("live-screen-frame").removeAttribute("src");
      return;
    }
    if (response.status === 401 || response.status === 403) {
      stopLiveViewer();
      toast("শুধু এই Family-এর Owner অনুমোদিত স্ক্রিন দেখতে পারবেন।", true);
      return;
    }
    if (!response.ok || !response.headers.get("Content-Type")?.startsWith("image/jpeg")) {
      throw Error("Screen service is unavailable (" + response.status + ")");
    }
    const jpeg = await response.blob();
    if (!isCurrentViewer()) return;
    if (jpeg.size < 100 || jpeg.size > 160000) throw Error("Unexpected screen frame");
    const next = URL.createObjectURL(jpeg);
    const previous = liveFrameUrl;
    liveFrameUrl = next;
    $("live-screen-frame").src = next;
    $("live-screen-frame").classList.remove("hidden");
    $("live-screen-status").textContent = "লাইভ স্ক্রিন · শেষ ফ্রেম " +
      new Date().toLocaleTimeString("bn-BD");
    if (previous) URL.revokeObjectURL(previous);
  } catch {
    if (isCurrentViewer()) {
      $("live-screen-status").textContent = "লাইভ স্ক্রিন সার্ভারের সাথে যোগাযোগ হয়নি।";
    }
  } finally {
    // Do not reset a newer viewer's request after an older response finishes.
    if (liveScreenController === controller) {
      liveScreenController = null;
      liveScreenBusy = false;
    }
  }
}
function openLiveViewer(uid) {
  if (!selected || selected.role !== "owner" ||
      !members.some(member => member.uid === uid)) return;
  stopLiveViewer();
  liveScreenUid = uid;
  const member = members.find(m => m.uid === uid);
  $("screen-live-viewer").classList.remove("hidden");
  $("live-screen-name").textContent = (member?.displayName || "Family member") + " · Live Screen";
  $("live-screen-status").textContent = "সদস্যের অনুমোদিত স্ক্রিনের অপেক্ষায়...";
  liveScreenTimer = setInterval(fetchLiveScreenFrame, 1600);
  fetchLiveScreenFrame();
  setPanel("overview");
  $("screen-live-viewer").scrollIntoView({ behavior: "smooth", block: "start" });
}
$("live-screen-close").addEventListener("click", stopLiveViewer);
// Do not keep authenticated screen polling after the owner leaves this page.
document.addEventListener("visibilitychange", () => {
  if (document.hidden) stopLiveViewer();
});
window.addEventListener("pagehide", stopLiveViewer);

function renderDeviceBoards() {
  const home = $("device-board-home");
  const family = $("device-board-family");
  if (!home && !family) return;
  const allowed = selected ? members.filter(m =>
    selected.role === "owner" || m.uid === currentUser?.uid
  ) : [];
  const body = allowed.length ? allowed.map(m => {
    const status = m.deviceSharingEnabled ? deviceMap.get(m.uid) : null;
    const location = m.sharingEnabled ? locationMap.get(m.uid) : null;
    const position = validSharedPosition(location) ? location : null;
    const deviceTime = status?.updatedAt?.toMillis?.() || 0;
    const deviceAge = deviceTime ? Math.max(0, Date.now() - deviceTime) : null;
    const deviceFresh = deviceAge !== null && deviceAge <= 120_000;
    const ageLabel = deviceAge === null ? "কোনো স্ট্যাটাস নেই"
      : deviceFresh ? "সাম্প্রতিক আপডেট"
      : Math.floor(deviceAge / 60000) + " মিনিট আগের তথ্য";
    const battery = status && Number.isFinite(Number(status.battery))
      ? Math.min(100, Math.max(0, Math.round(Number(status.battery)))) : null;
    const model = status?.model ? escapeHtml(status.model) : "Android ফোন";
    const locAge = position ? locationAgeLabel(position.updatedAt) : null;
    const locText = !m.sharingEnabled ? "লোকেশন প্রাইভেট"
      : !position ? "GPS আপডেট আসেনি" : locAge.text;
    const batteryText = battery === null ? "ব্যাটারি শেয়ার হয়নি" : battery + "% ব্যাটারি";
    const updatedBadge = !m.deviceSharingEnabled ? "ডিভাইস প্রাইভেট"
      : (deviceFresh ? "সাম্প্রতিক ডিভাইস আপডেট" : "পুরোনো / অনুপস্থিত আপডেট");
    const uid = escapeHtml(m.uid);
    return '<article class="device-board-card">' +
      '<div class="device-board-top"><span class="device-board-avatar">' +
        escapeHtml((m.displayName || "F").slice(0,1).toUpperCase()) +
        '</span><span class="device-board-identity"><strong>' +
        escapeHtml(m.displayName || "Family member") + '</strong><small>' +
        escapeHtml(m.relationship || "Family member") + ' · ' +
        (m.uid === currentUser?.uid ? "নিজের ফোন" : "পরিবারের ফোন") +
        '</small></span><span class="device-board-connection ' +
        (deviceFresh ? 'is-recent' : '') + '">' +
        escapeHtml(updatedBadge) + '</span></div>' +
      '<div class="device-board-main">' +
        '<div class="device-phone" aria-label="ফোনের স্ট্যাটাস প্রিভিউ, লাইভ স্ক্রিন নয়">' +
          '<div class="device-phone-notch"></div>' +
          '<div class="device-phone-screen">' +
            '<div class="device-phone-status"><span>Family Hub</span><span>' +
              (battery === null ? '—' : battery + '%') + '</span></div>' +
            '<div class="device-phone-icon" aria-hidden="true">⌁</div>' +
            '<strong>Screen Preview</strong>' +
            '<span class="screen-private">এটি লাইভ স্ক্রিন নয়</span>' +
            '<div class="screen-preview-divider"></div>' +
            '<span class="phone-line">⌖ ' + escapeHtml(locText) + '</span>' +
            '<span class="phone-line">▣ ' + escapeHtml(batteryText) + '</span>' +
            '<span class="phone-line">◷ ' + escapeHtml(ageLabel) + '</span>' +
          '</div><div class="device-phone-home"></div>' +
        '</div>' +
        '<div class="device-board-info">' +
          '<div class="device-board-model">' + model + '</div>' +
          '<div class="device-board-facts">' +
            '<div><span>Battery</span><strong>' +
              (battery === null ? '—' : battery + '%') + '</strong></div>' +
            '<div><span>Charging</span><strong>' +
              (status ? (status.charging ? 'হ্যাঁ' : 'না') : '—') + '</strong></div>' +
            '<div><span>Location</span><strong>' +
              (position ? (locAge.fresh ? 'সাম্প্রতিক' : 'পুরোনো') : '—') + '</strong></div>' +
            '<div><span>Screen Share</span><strong>প্রিভিউ দেখুন</strong></div>' +
          '</div><p class="device-board-age">' +
          (status ? 'ডিভাইস স্ট্যাটাস: ' + escapeHtml(niceDate(status.updatedAt))
            : 'সদস্য নিজে ডিভাইস স্ট্যাটাস শেয়ার করলে এখানে দেখা যাবে।') +
          '</p>' +
          (position ? '<button type="button" class="btn secondary small board-location" data-board-location="' +
            uid + '">লোকেশন দেখুন</button>' : '') +
          (selected.role === "owner" ?
            '<button type="button" class="btn secondary small board-screen" data-board-screen="' +
              uid + '">লাইভ স্ক্রিন দেখুন</button>' : '') +
          '<div class="board-warning">ফোনের ছবি স্ট্যাটাস লেআউট। সদস্য সম্মতি দিলে লাইভ স্ক্রিন আলাদাভাবে দেখুন।</div>' +
        '</div>' +
      '</div></article>';
  }).join("") : '<div class="empty">' +
    (selected ? 'এখনো কোনো Family Member পাওয়া যায়নি।'
      : 'Device Board দেখতে আগে পরিবার তৈরি করুন বা আমন্ত্রণ গ্রহণ করুন।') + '</div>';
  for (const container of [home, family]) {
    if (!container) continue;
    container.innerHTML = body;
    container.querySelectorAll("[data-board-screen]").forEach(button => {
      button.addEventListener("click", () => openLiveViewer(button.dataset.boardScreen));
    });
    container.querySelectorAll("[data-board-location]").forEach(button => {
      button.addEventListener("click", () => {
        const uid = button.dataset.boardLocation;
        if (!selected || !(selected.role === "owner" || uid === currentUser?.uid)) return;
        const m = members.find(p => p.uid === uid && p.sharingEnabled);
        if (!m || !validSharedPosition(locationMap.get(uid))) return;
        setPanel("location");
        previewMemberUid = uid;
        previewMapLoaded = false;
        renderMapPreview();
      });
    });
  }
  if ($("device-board-count")) $("device-board-count").textContent =
    allowed.length + " টি সদস্যের ফোন";
}
function refreshDeviceListeners() {
  unsubDevices.forEach(fn => fn()); unsubDevices = [];
  deviceMap.clear();
  renderDevices();
  renderDeviceBoards();
  if (!selected || !currentUser) return;
  const familyId = selected.id;
  // Firestore allows each member to read their own opted-in status. Without
  // this listener a member's Device Board wrongly appears permanently empty.
  const readable = selected.role === "owner"
    ? members.filter(m => m.deviceSharingEnabled).slice(0, 30)
    : members.filter(m => m.uid === currentUser.uid && m.deviceSharingEnabled);
  for (const member of readable) {
    const unsubscribe = onSnapshot(
      doc(db, "families", familyId, "devices", member.uid),
      snapshot => {
        if (selected?.id !== familyId) return;
        if (snapshot.exists()) deviceMap.set(member.uid, snapshot.data());
        else deviceMap.delete(member.uid);
        renderDevices();
        renderDeviceBoards();
      },
      err => {
        deviceMap.delete(member.uid);
        renderDevices();
        renderDeviceBoards();
        if (err.code !== "permission-denied") toast(errorText(err), true);
      }
    );
    unsubDevices.push(unsubscribe);
  }
}
function renderDevices() {
  const target = $("devices-list");
  if (!selected || selected.role !== "owner") {
    target.innerHTML = '<div class="empty">Device status is private by default.</div>';
    return;
  }
  const visible = members.filter(m => m.deviceSharingEnabled && deviceMap.has(m.uid));
  target.innerHTML = visible.length ? visible.map(m => {
    const d = deviceMap.get(m.uid);
    const battery = Math.max(0, Math.min(100, Math.round(Number(d.battery || 0))));
    return '<div class="member"><div class="line"><strong>' + escapeHtml(m.displayName) +
      '</strong><span class="chip">Opted in</span></div>' +
      '<div class="help">' + escapeHtml(d.model || "Android") + ' · ' + battery +
      '% battery · ' + (d.charging ? "Charging" : "Not charging") +
      ' · ' + escapeHtml(niceDate(d.updatedAt)) + '</div></div>';
  }).join("") : '<div class="empty">No consented device status has been shared yet.</div>';
}

function renderSOS(entries) {
  $("sos-list").innerHTML = entries.length ? entries.map(s =>
    '<div class="member"><div class="line"><strong>' + escapeHtml(s.status === "active" ? "SOS active" : "Resolved") +
    '</strong><span class="help">' + escapeHtml(niceDate(s.createdAt)) + '</span></div>' +
    '<div class="small-txt">' + escapeHtml(s.message || "SOS") + '</div>' +
    (s.status === "active" ? '<button class="btn secondary small" data-resolve="' +
      escapeHtml(s.id) + '">Mark resolved</button>' : "") + '</div>').join("")
    : '<div class="empty">No SOS reports yet.</div>';
  $("sos-list").querySelectorAll("[data-resolve]").forEach(button => {
    button.addEventListener("click", () => busy(async () => {
      if (!selected || selected.role !== "owner") return;
      await updateDoc(doc(db, "families", selected.id, "sos", button.dataset.resolve),
        { status: "resolved" });
      toast("SOS marked resolved.");
    }));
  });
}

onAuthStateChanged(auth, async user => {
  stopListeners();
  currentUser = user;
  displayAuthUser(user);
  $("invite-auth-note").classList.toggle("hidden", !!user || !pendingInviteCode);
  $("invite-join-note").classList.toggle("hidden", !user || !pendingInviteCode);
  if (!user) return;
  setPanel(pendingInviteCode ? "members" : "overview");
  if (pendingInviteCode) {
    $("invite-input").value = pendingInviteCode;
    // Never auto-join: the person must knowingly confirm joining this family.
    requestAnimationFrame(() => $("join-family-card").scrollIntoView({
      behavior: "smooth", block: "start"
    }));
  }
  await busy(async () => {
    await ensureProfile(user);
    await loadFamilyIndex(user);
  });
  if (pendingInviteCode) {
    toast("ইনভাইট পাওয়া গেছে। সম্পর্ক লিখে 'পরিবারে যুক্ত হন' চাপুন।");
  }
});

function setMode(next) {
  mode = next;
  $("tab-login").classList.toggle("active", mode === "login");
  $("tab-register").classList.toggle("active", mode === "register");
  $("auth-title").textContent = mode === "register" ? "নতুন অ্যাকাউন্ট তৈরি করুন" : "আপনার অ্যাকাউন্টে লগইন করুন";
  $("auth-submit").textContent = mode === "register" ? "অ্যাকাউন্ট তৈরি করুন" : "লগইন";
  $("password").autocomplete = mode === "register" ? "new-password" : "current-password";
}
$("tab-login").addEventListener("click", () => setMode("login"));
$("tab-register").addEventListener("click", () => setMode("register"));
$("auth-form").addEventListener("submit", e => {
  e.preventDefault();
  busy(async () => {
    const email = $("email").value.trim();
    const password = $("password").value;
    if (mode === "register") await createUserWithEmailAndPassword(auth, email, password);
    else await signInWithEmailAndPassword(auth, email, password);
  });
});
$("forgot").addEventListener("click", () => busy(async () => {
  const email = $("email").value.trim();
  if (!email) { toast("Enter your email above first.", true); return; }
  await sendPasswordResetEmail(auth, email);
  toast("If the email is registered, a reset link will arrive shortly.");
}));
$("google").addEventListener("click", () => busy(async () => {
  const provider = new GoogleAuthProvider();
  provider.setCustomParameters({ prompt: "select_account" });
  await signInWithPopup(auth, provider);
}));
$("logout").addEventListener("click", () => busy(async () => {
  if (watchId !== null && selected && currentUser) {
    await disableSharing().catch(() => {});
  }
  await signOut(auth);
}));
document.querySelectorAll("[data-nav]").forEach(button => {
  button.addEventListener("click", () => setPanel(button.dataset.nav));
});

$("create-family").addEventListener("submit", e => {
  e.preventDefault();
  busy(async () => {
    if (!currentUser) return;
    const name = $("family-name").value.trim();
    if (!name || name.length > 80) throw Error("Choose a family name.");
    const f = doc(collection(db, "families"));
    const batch = writeBatch(db);
    batch.set(f, { ownerUid: currentUser.uid, name, createdAt: serverTimestamp() });
    batch.set(doc(db, "families", f.id, "members", currentUser.uid), {
      uid: currentUser.uid, role: "owner", displayName: (currentUser.displayName || currentUser.email?.split("@")[0] || "Owner").slice(0,80),
      joinedAt: serverTimestamp(), sharingEnabled: false, inviteToken: "", relationship: "Owner"
    });
    batch.set(doc(db, "users", currentUser.uid, "families", f.id),
      { id:f.id, role:"owner", addedAt: serverTimestamp() });
    await batch.commit();
    $("family-name").value = "";
    sessionStorage.setItem("family-hubs-selected", f.id);
    toast("Family created. Generate an invite from Members.");
    setPanel("members");
  });
});
$("join-family").addEventListener("submit", e => {
  e.preventDefault();
  busy(async () => {
    if (!currentUser) return;
    const code = $("invite-input").value.trim().toLowerCase();
    const relationship = $("relationship-input").value.trim().slice(0,40) || "Family member";
    if (!/^[a-f0-9]{32}$/.test(code)) throw Error("Invite must be a 32-character hexadecimal code.");
    const inv = await getDoc(doc(db, "invites", code));
    if (!inv.exists()) throw Error("Invite not found or revoked.");
    const v = inv.data();
    if (!v.expiresAt || v.expiresAt.toMillis() <= Date.now()) throw Error("Invite expired.");
    const fid = v.familyId;
    const memberDoc = doc(db, "families", fid, "members", currentUser.uid);
    if ((await getDoc(memberDoc)).exists()) throw Error("Already a member of this family.");
    const batch = writeBatch(db);
    batch.set(memberDoc, {
      uid:currentUser.uid, role:"member",
      displayName:(currentUser.displayName || currentUser.email?.split("@")[0] || "Member").slice(0,80),
      joinedAt:serverTimestamp(), sharingEnabled:false, inviteToken:code,
      relationship
    });
    batch.set(doc(db, "users", currentUser.uid, "families", fid),
      { id:fid, role:"member", addedAt:serverTimestamp() });
    await batch.commit();
    $("invite-input").value = "";
    $("relationship-input").value = "";
    sessionStorage.setItem("family-hubs-selected", fid);
    window.history.replaceState(null, "", window.location.pathname);
    $("invite-join-note").classList.add("hidden");
    toast("পরিবারে যুক্ত হয়েছেন। লোকেশন শেয়ারিং বন্ধ আছে।");
    setPanel("members");
  });
});
function drawInviteQR() {
  const container = $("invite-qr");
  container.replaceChildren();
  if (!currentInvite || typeof window.QRCode !== "function") return;
  new window.QRCode(container, {
    text: "https://app.xeroxhub.site/?invite=" + currentInvite.code,
    width: 176,
    height: 176,
    colorDark: "#0c1510",
    colorLight: "#ffffff",
    correctLevel: window.QRCode.CorrectLevel.M
  });
}

function inviteHex() {
  const bytes = new Uint8Array(16);
  crypto.getRandomValues(bytes);
  return Array.from(bytes, b => b.toString(16).padStart(2, "0")).join("");
}
$("invite-create").addEventListener("click", () => busy(async () => {
  if (!currentUser || !selected || selected.role !== "owner") return;
  const code = inviteHex();
  await setDoc(doc(db, "invites", code), {
    familyId:selected.id, createdBy:currentUser.uid,
    createdAt:serverTimestamp(),
    expiresAt:Timestamp.fromDate(new Date(Date.now() + 72 * 3600 * 1000))
  });
  currentInvite = { code, familyId:selected.id };
  $("invite-value").textContent = code;
  $("invite-box").classList.remove("hidden");
  drawInviteQR();
  toast("Private invite generated. It expires in 72 hours.");
}));
$("copy-code").addEventListener("click", () => busy(async () => {
  if (!currentInvite) return;
  await navigator.clipboard.writeText(currentInvite.code);
  toast("Invite code copied.");
}));
$("copy-link").addEventListener("click", () => busy(async () => {
  if (!currentInvite) return;
  const link = "https://app.xeroxhub.site/?invite=" + currentInvite.code;
  await navigator.clipboard.writeText(link);
  toast("Invite link copied.");
}));
$("revoke-code").addEventListener("click", () => busy(async () => {
  if (!currentInvite || !selected || selected.role !== "owner") return;
  await deleteDoc(doc(db, "invites", currentInvite.code));
  currentInvite = null;
  $("invite-qr").replaceChildren();
  $("invite-box").classList.add("hidden");
  toast("Invite revoked.");
}));
$("leave-family").addEventListener("click", () => busy(async () => {
  if (!currentUser || !selected || selected.role === "owner") return;
  if (!window.confirm("Leave this family and stop sharing your location?")) return;
  stopWatchOnly();
  const fid = selected.id, uid = currentUser.uid;
  const batch = writeBatch(db);
  batch.delete(doc(db, "families", fid, "locations", uid));
  batch.delete(doc(db, "users", uid, "families", fid));
  batch.delete(doc(db, "families", fid, "members", uid));
  await batch.commit();
  toast("Left family.");
  setPanel("overview");
}));
async function disableSharing() {
  stopWatchOnly();
  if (!currentUser || !selected) return;
  const fid = selected.id, uid = currentUser.uid;
  // Stop consent before removing old location. In the same batch neither remains accessible.
  const batch = writeBatch(db);
  batch.update(doc(db, "families", fid, "members", uid), { sharingEnabled:false });
  batch.delete(doc(db, "families", fid, "locations", uid));
  await batch.commit();
  $("my-location").textContent = "Location sharing off.";
  toast("Location sharing stopped and last location removed.");
}
$("toggle-location").addEventListener("click", () => busy(async () => {
  if (!selected || !currentUser || !ownMember()) return;
  if (ownMember().sharingEnabled) {
    await disableSharing();
    return;
  }
  if (!("geolocation" in navigator)) throw Error("Geolocation isn't available in this browser.");
  if (!window.isSecureContext) throw Error("Location requires HTTPS.");
  const fid = selected.id, uid = currentUser.uid;
  // This action is initiated by the member, never the family owner.
  await updateDoc(doc(db, "families", fid, "members", uid), { sharingEnabled:true });
  lastPositionSent = 0;
  try {
    watchId = navigator.geolocation.watchPosition(async p => {
      if (selected?.id !== fid || currentUser?.uid !== uid) return;
      const now = Date.now();
      if (now - lastPositionSent < 15000) return;
      lastPositionSent = now;
      $("my-location").textContent = "Location sent at " + new Date(now).toLocaleTimeString() +
        " · Accuracy ±" + Math.round(p.coords.accuracy) + " m";
      try {
        await setDoc(doc(db, "families", fid, "locations", uid), {
          uid, lat:p.coords.latitude, lng:p.coords.longitude,
          accuracy:Math.min(10000,Math.max(0,p.coords.accuracy)),
          updatedAt:serverTimestamp()
        });
      } catch(error) { toast(errorText(error), true); }
    }, async error => {
      toast("Location permission unavailable: " + error.message, true);
      await disableSharing().catch(() => {});
    }, {enableHighAccuracy:true, timeout:20000, maximumAge:12000});
    toast("Location sharing requested. Your browser must allow it.");
  } catch(e) {
    await disableSharing().catch(() => {});
    throw e;
  }
}));
$("sos-form").addEventListener("submit", e => {
  e.preventDefault();
  busy(async () => {
    if (!selected || !currentUser) return;
    const message = $("sos-message").value.trim().slice(0,400) || "Please check on me.";
    await addDoc(collection(db,"families",selected.id,"sos"), {
      uid:currentUser.uid, message, createdAt:serverTimestamp(), status:"active"
    });
    $("sos-message").value = "";
    toast("SOS saved to the family inbox. This is NOT an emergency service call.");
  });
});

// Update freshness labels even if Firestore stops receiving GPS changes.
// This is read-only and runs only while the location view is visible.
window.setInterval(() => {
  if (!document.hidden && currentUser && selected && currentPanel === "location") {
    renderLocations();
  }
}, 30000);
