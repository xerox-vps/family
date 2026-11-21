import { readFileSync } from "node:fs";
import { initializeTestEnvironment, assertFails, assertSucceeds } from "@firebase/rules-unit-testing";
import firebase from "firebase/compat/app";
import "firebase/compat/firestore";

const ts = () => firebase.firestore.FieldValue.serverTimestamp();
const nowPlusHour = () => firebase.firestore.Timestamp.fromDate(new Date(Date.now()+3600_000));
const rules = readFileSync("firestore.rules", "utf8");
const env = await initializeTestEnvironment({
  projectId: "demo-familyhubst",
  firestore: {
    host: "127.0.0.1",
    port: 8080,
    rules
  }
});
let total = 0;
async function okay(name, promise) {
  await assertSucceeds(promise);
  console.log("PASS:", name);
  total++;
}
async function denied(name, promise) {
  await assertFails(promise);
  console.log("DENIED:", name);
  total++;
}
try {
  const owner = env.authenticatedContext("owner").firestore();
  const member = env.authenticatedContext("member").firestore();
  const attacker = env.authenticatedContext("attacker").firestore();
  const guest = env.unauthenticatedContext().firestore();

  await okay("own user profile", owner.doc("users/owner").set({
    uid:"owner", displayName:"Owner", createdAt:ts()
  }));
  await denied("other user profile inaccessible", member.doc("users/owner").get());
  await denied("guest can't create user", guest.doc("users/guest").set({
    uid:"guest", displayName:"Guest", createdAt:ts()
  }));

  const family = "fam-001";
  const start = owner.batch();
  start.set(owner.doc("families/"+family), {
    ownerUid:"owner",name:"My family",createdAt:ts()
  });
  start.set(owner.doc("families/"+family+"/members/owner"), {
    uid:"owner",role:"owner",displayName:"Owner",joinedAt:ts(),sharingEnabled:false,inviteToken:""
  });
  start.set(owner.doc("users/owner/families/"+family), {
    id:family,role:"owner",addedAt:ts()
  });
  await okay("create family and owner atomically", start.commit());
  await denied("outsider cannot view family", attacker.doc("families/"+family).get());
  await denied("outsider cannot list members", attacker.collection("families/"+family+"/members").get());

  const invite = "0123456789abcdef0123456789abcdef";
  await okay("owner creates expiring invite", owner.doc("invites/"+invite).set({
    familyId:family,createdBy:"owner",createdAt:ts(),expiresAt:nowPlusHour()
  }));
  await denied("outsider cannot create invite", attacker.doc("invites/aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa").set({
    familyId:family,createdBy:"attacker",createdAt:ts(),expiresAt:nowPlusHour()
  }));
  await denied("outsider cannot claim owner role", attacker.doc("families/"+family+"/members/attacker").set({
    uid:"attacker",role:"owner",displayName:"Attacker",joinedAt:ts(),
    sharingEnabled:false,inviteToken:invite
  }));

  const join = member.batch();
  join.set(member.doc("families/"+family+"/members/member"), {
    uid:"member",role:"member",displayName:"Member",joinedAt:ts(),
    sharingEnabled:false,inviteToken:invite
  });
  join.set(member.doc("users/member/families/"+family), {
    id:family,role:"member",addedAt:ts()
  });
  await okay("signed-in invited member joins atomically", join.commit());
  await denied("member cannot see other members' private invite field",
    member.doc("families/"+family+"/members/owner").get());
  await okay("member can set their own relationship label",
    member.doc("families/"+family+"/members/member").update({relationship:"Sibling"}));
  await denied("owner cannot rewrite another member's relationship",
    owner.doc("families/"+family+"/members/member").update({relationship:"Other"}));

  const point = {uid:"member",lat:23.78,lng:90.42,accuracy:19,updatedAt:ts()};
  await denied("location denied before consent",
    member.doc("families/"+family+"/locations/member").set(point));
  await okay("member can consent voluntarily",
    member.doc("families/"+family+"/members/member").update({sharingEnabled:true}));
  await okay("member may publish own current location",
    member.doc("families/"+family+"/locations/member").set(point));
  await okay("owner sees opted-in location",
    owner.doc("families/"+family+"/locations/member").get());
  await denied("outsider cannot view location",
    attacker.doc("families/"+family+"/locations/member").get());
  await denied("owner cannot forge another member's location",
    owner.doc("families/"+family+"/locations/member").update({lat:1,updatedAt:ts()}));

  const endShare=member.batch();
  endShare.update(member.doc("families/"+family+"/members/member"),{sharingEnabled:false});
  endShare.delete(member.doc("families/"+family+"/locations/member"));
  await okay("member revokes consent and clears location in a batch",endShare.commit());
  await denied("owner cannot view revoked location",
    owner.doc("families/"+family+"/locations/member").get());

  // Battery/device status is separate from location consent. Nobody can silently enable it.
  const deviceRef=member.doc("families/"+family+"/devices/member");
  const status={uid:"member",battery:61,charging:true,model:"Example Android",updatedAt:ts()};
  await denied("device status denied without explicit consent",deviceRef.set(status));
  await okay("member enables device status sharing",
    member.doc("families/"+family+"/members/member").update({deviceSharingEnabled:true}));
  await okay("member publishes their battery status",deviceRef.set(status));
  await okay("owner reads consented device data",
    owner.doc("families/"+family+"/devices/member").get());
  await denied("outsider cannot read device status",
    attacker.doc("families/"+family+"/devices/member").get());
  await denied("device battery must be 0-100",
    deviceRef.update({battery:150,updatedAt:ts()}));
  await denied("owner cannot forge another member's status",
    owner.doc("families/"+family+"/devices/member").update({charging:false,updatedAt:ts()}));

  const stopDevice=member.batch();
  stopDevice.update(member.doc("families/"+family+"/members/member"),{deviceSharingEnabled:false});
  stopDevice.delete(deviceRef);
  await okay("revoke device consent and delete status atomically",stopDevice.commit());
  await denied("owner cannot read revoked device status",
    owner.doc("families/"+family+"/devices/member").get());

  const admin = env.authenticatedContext("platform-admin", {platformAdmin:true}).firestore();
  await env.withSecurityRulesDisabled(async context => {
    await context.firestore().doc("admin_metrics/summary").set({
      familyCount:1, activeUsers:2, updatedAt:ts()
    });
  });
  await denied("ordinary member cannot read platform metrics",
    member.doc("admin_metrics/summary").get());
  await denied("family owner is not platform admin",
    owner.doc("admin_metrics/summary").get());
  await okay("custom-claim platform admin can read aggregate metrics",
    admin.doc("admin_metrics/summary").get());
  await denied("platform admin cannot write metrics from client",
    admin.doc("admin_metrics/summary").update({activeUsers:9999}));
  await denied("anonymous user cannot read platform metrics",
    guest.doc("admin_metrics/summary").get());

  await okay("member can create SOS", member.doc("families/"+family+"/sos/s1").set({
    uid:"member",message:"Need help",createdAt:ts(),status:"active"
  }));
  await okay("owner can see SOS",owner.collection("families/"+family+"/sos").get());
  await denied("outsider cannot see SOS",attacker.collection("families/"+family+"/sos").get());
  await okay("owner can resolve SOS",owner.doc("families/"+family+"/sos/s1").update({status:"resolved"}));
  console.log("Finished", total, "security assertions.");
} finally {
  await env.cleanup();
}
