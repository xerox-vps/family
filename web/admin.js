import { initializeApp } from "https://www.gstatic.com/firebasejs/13.4.0/firebase-app.js";
import {
  getAuth, onAuthStateChanged, signInWithEmailAndPassword,
  GoogleAuthProvider, signInWithPopup, getIdTokenResult, signOut
} from "https://www.gstatic.com/firebasejs/13.4.0/firebase-auth.js";
import {
  getFirestore, doc, getDoc
} from "https://www.gstatic.com/firebasejs/13.4.0/firebase-firestore.js";

const app = initializeApp({
  apiKey: "AIzaSyAXoEebhfJNT-Ogb5KfC3PsKEXRkTNSnEc",
  authDomain: "familyhubst.firebaseapp.com",
  projectId: "familyhubst"
}, "family-hubs-admin");
const auth = getAuth(app);
const db = getFirestore(app);
const $ = id => document.getElementById(id);
const states = ["login", "denied", "operator"];

const show = state => {
  for(const v of states) $(v + "-view").classList.toggle("hidden", v !== state);
};
const notify = value => {
  const box = $("message");
  box.textContent = value;
  box.classList.remove("hidden");
};
const genericError = error => {
  const code = String(error?.code || "");
  if (code === "auth/unauthorized-domain")
    return "Admin sign-in needs this domain in Firebase Authorized domains.";
  if (code === "permission-denied")
    return "Firestore rejected this operation: administrator permission required.";
  if (code.startsWith("auth/"))
    return "Authentication unsuccessful. Check your account and credentials.";
  return "The operation could not be completed.";
};
const numberLabel = value => Number.isFinite(value) && value >= 0
  ? Intl.NumberFormat("en-US").format(Math.round(value)) : "—";

$("admin-login").addEventListener("submit", async event => {
  event.preventDefault();
  const button = event.currentTarget.querySelector('button[type="submit"]');
  button.disabled = true;
  try {
    await signInWithEmailAndPassword(
      auth, $("admin-email").value.trim(), $("admin-password").value
    );
    $("admin-password").value = "";
  } catch (e) {
    notify(genericError(e));
  } finally {
    button.disabled = false;
  }
});
$("admin-google").addEventListener("click", async () => {
  try {
    const provider = new GoogleAuthProvider();
    provider.setCustomParameters({ prompt:"select_account" });
    await signInWithPopup(auth, provider);
  } catch (e) {
    notify(genericError(e));
  }
});
const logout = () => signOut(auth).catch(e => notify(genericError(e)));
$("denied-signout").addEventListener("click", logout);
$("operator-signout").addEventListener("click", logout);

async function healthCheck() {
  const el = $("health-status");
  el.textContent = "Checking…";
  try {
    const response = await fetch("/healthz", {
      cache: "no-store", method: "GET", credentials: "omit"
    });
    el.textContent = response.ok ? "Origin online (HTTPS)" : "Origin degraded";
  } catch {
    el.textContent = "Origin unavailable";
  }
}
$("refresh-health").addEventListener("click", healthCheck);

onAuthStateChanged(auth, async user => {
  $("message").classList.add("hidden");
  if (!user) {
    show("login");
    return;
  }
  try {
    // The Firestore rules separately enforce the same signed claim.
    // Client checks only control the UI. They never grant server authority.
    const token = await getIdTokenResult(user, true);
    if (token.claims.platformAdmin !== true) {
      $("denied-message").textContent =
        "Signed in, but no platformAdmin claim is assigned to this account. " +
        "Family-owner privileges do not grant access to the service-provider console.";
      show("denied");
      return;
    }
    $("admin-welcome").textContent = user.email || "Verified operator";
    show("operator");
    healthCheck();
    try {
      const snapshot = await getDoc(doc(db,"admin_metrics","summary"));
      if (!snapshot.exists()) {
        $("metrics-note").textContent =
          "Admin identity verified. The trusted metrics publisher has not been deployed yet.";
        return;
      }
      const values=snapshot.data();
      $("metric-families").textContent = numberLabel(values.familyCount);
      $("metric-users").textContent = numberLabel(values.activeUsers);
      $("metric-sos").textContent = numberLabel(values.activeSOS);
      $("metrics-note").textContent = "Aggregate figures from the trusted backend. No member locations are listed.";
    } catch (e) {
      $("metrics-note").textContent = genericError(e);
    }
  } catch (e) {
    $("denied-message").textContent = genericError(e);
    show("denied");
  }
});
