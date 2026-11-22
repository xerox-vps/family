#!/usr/bin/env node
/**
 * Exercise the real browser viewer functions without Firebase or real screen
 * frames. Verify an old async response cannot repaint a closed/new viewer.
 */
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import vm from "node:vm";

const source = readFileSync("web/app.js", "utf8");
const begin = source.indexOf("function stopLiveViewer()");
const end = source.indexOf("function renderDeviceBoards()", begin);
assert(begin >= 0 && end > begin, "screen viewer functions missing");

function deferred() {
  let resolve, reject;
  const promise = new Promise((yes, no) => { resolve = yes; reject = no; });
  return { promise, resolve, reject };
}
const drain = async () => {
  for (let i = 0; i < 8; i++) await Promise.resolve();
};
const elements = new Map();
function element(name) {
  if (!elements.has(name)) {
    const classes = new Set(["hidden"]);
    elements.set(name, {
      classList: {
        add: (...names) => names.forEach(name => classes.add(name)),
        remove: (...names) => names.forEach(name => classes.delete(name)),
        contains: name => classes.has(name)
      },
      src: undefined,
      textContent: "",
      attributes: {},
      removeAttribute(name) { if (name === "src") this.src = undefined; delete this.attributes[name]; },
      addEventListener() {},
      scrollIntoView() {}
    });
  }
  return elements.get(name);
}

let tokenQueue = [], pendingResponses = [], fetched = [], urls = [], revoked = [], notices = [];
let currentTokenFn = () => {
  const task = tokenQueue.shift();
  assert(task, "unexpected Firebase token fetch");
  return task.promise;
};
const owner = { uid: "owner123", getIdToken: () => currentTokenFn() };
const ctx = {
  $: element,
  auth: { currentUser: owner },
  selected: { id: "family123", role: "owner" },
  members: [{ uid: "member123", displayName: "Person" }],
  toast: (...args) => notices.push(args),
  setPanel: () => {},
  document: { hidden: false, addEventListener() {} },
  window: { addEventListener() {} },
  URL: {
    createObjectURL(blob) { assert(blob.size > 0); const url = "blob:" + (urls.length + 1); urls.push(url); return url; },
    revokeObjectURL(url) { revoked.push(url); }
  },
  AbortController,
  encodeURIComponent,
  Date,
  setInterval: () => 77,
  clearInterval: () => {},
  fetch: (url, options) => {
    fetched.push({ url, options });
    const pending = deferred();
    pendingResponses.push(pending);
    return pending.promise;
  }
};
vm.createContext(ctx);
vm.runInContext(`let liveScreenTimer = null, liveScreenUid = null, liveScreenBusy = false;
let liveScreenGeneration = 0, liveScreenController = null, liveFrameUrl = null;
${source.slice(begin, end)}`, ctx);

const start = () => vm.runInContext('openLiveViewer("member123")', ctx);
const stop = () => vm.runInContext("stopLiveViewer()", ctx);
const hidden = () => element("live-screen-frame").classList.contains("hidden");
const requestToken = () => { const d = deferred(); tokenQueue.push(d); return d; };

assert(hidden(), "screen starts hidden");

// 1. Closing before the Firebase token resolves must not send any request.
const token1 = requestToken();
start();
stop();
token1.resolve("private-auth-token");
await drain();
assert.equal(fetched.length, 0, "closed viewer fetched a screen with an old token");
assert(hidden(), "closed viewer revealed a frame");

// 2. Network requests are aborted; a non-cooperating fetch must not repaint.
const token2 = requestToken();
start();
token2.resolve("private-auth-token");
await drain();
assert.equal(fetched.length, 1, "owner viewer did not request a frame");
assert.equal(fetched[0].options.signal.aborted, false);
stop();
assert.equal(fetched[0].options.signal.aborted, true, "Stop did not abort request");
pendingResponses.shift().resolve({
  status: 200, ok: true, headers: { get: () => "image/jpeg" },
  blob: async () => ({ size: 1000 })
});
await drain();
assert(hidden(), "old network reply revealed a frame after Stop");
assert.equal(urls.length, 0, "stale reply created a live-image URL");

// 3. Closing after headers, before the image bytes arrive, must also be safe.
const token3 = requestToken();
start();
token3.resolve("private-auth-token");
await drain();
assert.equal(fetched.length, 2);
const blobPending = deferred();
pendingResponses.shift().resolve({
  status: 200, ok: true, headers: { get: () => "image/jpeg" },
  blob: () => blobPending.promise
});
await drain();
stop();
blobPending.resolve({ size: 1000 });
await drain();
assert(hidden(), "slow image blob revealed a frame after Stop");
assert.equal(urls.length, 0);

// 4. Reopening the same member should not allow a previous session to repaint.
const staleToken = requestToken();
start();
stop();
const freshToken = requestToken();
start();
staleToken.resolve("old-token");
freshToken.resolve("new-token");
await drain();
assert.equal(fetched.length, 3, "old viewer fetched after reopen");
assert.equal(fetched[2].options.headers.Authorization, "Bearer new-token");
pendingResponses.shift().resolve({
  status: 200, ok: true, headers: { get: () => "image/jpeg" },
  blob: async () => ({ size: 1000 })
});
await drain();
assert.equal(urls.length, 1, "fresh viewer did not show allowed image");
assert(!hidden(), "fresh viewer did not reveal consented image");
stop();
assert(hidden());
assert.deepEqual(revoked, ["blob:1"], "Stop must revoke last object URL");

// 5. The viewer must reject an owner role change before applying the frame.
const token5 = requestToken();
start();
token5.resolve("private-auth-token");
await drain();
assert.equal(fetched.length, 4);
ctx.selected.role = "member";
pendingResponses.shift().resolve({
  status: 200, ok: true, headers: { get: () => "image/jpeg" },
  blob: async () => ({ size: 1000 })
});
await drain();
assert(hidden(), "non-owner was able to repaint a previous screen frame");
stop();

console.log("PASS: stop, aborted requests, stale blobs, viewer generation, same-member reopen, owner role.");
