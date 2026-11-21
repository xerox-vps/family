package com.familyhubs.app

import com.google.android.gms.tasks.Task
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.SetOptions
import com.google.firebase.Timestamp
import java.security.SecureRandom
import java.util.Date

/** Shared Firestore schema with the Family Hubs web dashboard.
 * Changes only the authenticated account's data, never another device's permissions.
 */
data class FamilyInfo(val id: String, val name: String, val role: String, val ownerUid: String)
data class FamilyMember(
    val uid: String,
    val name: String,
    val role: String,
    val sharingEnabled: Boolean,
    val deviceSharingEnabled: Boolean,
    val relationship: String
)
data class FamilyDeviceStatus(
    val uid: String,
    val battery: Int,
    val charging: Boolean,
    val model: String,
    val updatedAt: Date?
)
data class FamilyLocation(
    val uid: String,
    val lat: Double,
    val lng: Double,
    val accuracy: Double,
    val updatedAt: Date?
)
data class FamilySOS(
    val id: String,
    val uid: String,
    val message: String,
    val status: String,
    val createdAt: Date?
)

class FamilyRepository(private val db: FirebaseFirestore = FirebaseFirestore.getInstance()) {
    private val rand = SecureRandom()

    private fun <T> report(task: Task<T>, done: (Result<Unit>) -> Unit) {
        task.addOnCompleteListener { done(
            if (it.isSuccessful) Result.success(Unit)
            else Result.failure(it.exception ?: IllegalStateException("Firebase request failed"))
        ) }
    }
    private fun displayName(user: FirebaseUser): String =
        (user.displayName?.trim()?.takeIf { it.isNotBlank() }
            ?: user.email?.substringBefore("@")?.takeIf { it.isNotBlank() }
            ?: "Member").take(80)

    fun createFamily(user: FirebaseUser, name: String, done: (Result<Unit>) -> Unit) {
        val trimmed = name.trim()
        if (trimmed.isEmpty() || trimmed.length > 80) {
            done(Result.failure(IllegalArgumentException("Enter a family name (1-80 chars)")))
            return
        }
        val family = db.collection("families").document()
        val batch = db.batch()
        batch.set(family, mapOf(
            "ownerUid" to user.uid,
            "name" to trimmed,
            "createdAt" to FieldValue.serverTimestamp()
        ))
        batch.set(family.collection("members").document(user.uid), mapOf(
            "uid" to user.uid,
            "role" to "owner",
            "displayName" to displayName(user),
            "joinedAt" to FieldValue.serverTimestamp(),
            "sharingEnabled" to false,
            "inviteToken" to "",
            "relationship" to "Owner"
        ))
        batch.set(db.collection("users").document(user.uid).collection("families").document(family.id),
            mapOf("id" to family.id, "role" to "owner", "addedAt" to FieldValue.serverTimestamp()))
        report(batch.commit(), done)
    }

    fun joinFamily(user: FirebaseUser, input: String, relationship: String,
                   done: (Result<Unit>) -> Unit) {
        val code = input.trim().lowercase()
        if (!Regex("^[0-9a-f]{32}$").matches(code)) {
            done(Result.failure(IllegalArgumentException("Enter the 32-character invite code")))
            return
        }
        db.collection("invites").document(code).get().addOnCompleteListener { task ->
            if (!task.isSuccessful) {
                done(Result.failure(task.exception ?: IllegalArgumentException("Invite unavailable")))
                return@addOnCompleteListener
            }
            val invite = task.result
            if (invite == null || !invite.exists()) {
                done(Result.failure(IllegalArgumentException("Invite unavailable")))
                return@addOnCompleteListener
            }
            val id = invite.getString("familyId")
            val expiresAt = invite.getTimestamp("expiresAt")?.toDate()
            if (id.isNullOrBlank() || expiresAt == null || !expiresAt.after(Date())) {
                done(Result.failure(IllegalArgumentException("Invite expired")))
                return@addOnCompleteListener
            }
            val memberDoc = db.collection("families").document(id)
                .collection("members").document(user.uid)
            memberDoc.get().addOnCompleteListener { old ->
                if (!old.isSuccessful) {
                    done(Result.failure(old.exception ?: IllegalStateException("Could not check membership")))
                    return@addOnCompleteListener
                }
                if (old.result?.exists() == true) {
                    done(Result.failure(IllegalArgumentException("You're already in this family")))
                    return@addOnCompleteListener
                }
                val batch = db.batch()
                batch.set(memberDoc, mapOf(
                    "uid" to user.uid,
                    "role" to "member",
                    "displayName" to displayName(user),
                    "joinedAt" to FieldValue.serverTimestamp(),
                    "sharingEnabled" to false,
                    "inviteToken" to code,
                    "relationship" to relationship.trim().ifBlank { "Family member" }.take(40)
                ))
                batch.set(db.collection("users").document(user.uid)
                    .collection("families").document(id), mapOf(
                    "id" to id,
                    "role" to "member",
                    "addedAt" to FieldValue.serverTimestamp()
                ))
                report(batch.commit(), done)
            }
        }
    }

    fun watchFamilies(
        user: FirebaseUser,
        update: (List<FamilyInfo>) -> Unit,
        fail: (Exception) -> Unit
    ): ListenerRegistration {
        return db.collection("users").document(user.uid)
            .collection("families").addSnapshotListener { snapshot, error ->
                if (error != null) { fail(error); return@addSnapshotListener }
                val indexes = snapshot?.documents.orEmpty()
                if (indexes.isEmpty()) { update(emptyList()); return@addSnapshotListener }
                val collected = mutableListOf<FamilyInfo>()
                var remaining = indexes.size
                for (index in indexes) {
                    db.collection("families").document(index.id).get()
                        .addOnCompleteListener { familyTask ->
                            val data = if (familyTask.isSuccessful) familyTask.result else null
                            if (data != null && data.exists()) {
                                collected.add(FamilyInfo(
                                    id = index.id,
                                    name = data.getString("name") ?: "Family",
                                    role = index.getString("role") ?: "member",
                                    ownerUid = data.getString("ownerUid") ?: ""
                                ))
                            }
                            remaining--
                            if (remaining == 0) update(collected.sortedBy { it.name.lowercase() })
                        }
                }
            }
    }

    private fun memberFrom(doc: DocumentSnapshot) = FamilyMember(
        uid = doc.getString("uid") ?: doc.id,
        name = doc.getString("displayName") ?: "Member",
        role = doc.getString("role") ?: "member",
        sharingEnabled = doc.getBoolean("sharingEnabled") ?: false,
        deviceSharingEnabled = doc.getBoolean("deviceSharingEnabled") ?: false,
        relationship = doc.getString("relationship") ?: "Family member"
    )

    fun watchMembers(
        family: FamilyInfo, uid: String,
        update: (List<FamilyMember>) -> Unit,
        fail: (Exception) -> Unit
    ): ListenerRegistration {
        val ref = db.collection("families").document(family.id).collection("members")
        return if (family.role == "owner") {
            ref.addSnapshotListener { snapshot, error ->
                if (error != null) { fail(error); return@addSnapshotListener }
                update(snapshot?.documents.orEmpty().map(::memberFrom))
            }
        } else {
            ref.document(uid).addSnapshotListener { snap, error ->
                if (error != null) { fail(error); return@addSnapshotListener }
                update(if (snap?.exists() == true) listOf(memberFrom(snap)) else emptyList())
            }
        }
    }

    fun createInvite(user: FirebaseUser, family: FamilyInfo, done: (Result<String>) -> Unit) {
        if (family.role != "owner" || family.ownerUid != user.uid) {
            done(Result.failure(IllegalArgumentException("Only an owner may invite")))
            return
        }
        val bytes = ByteArray(16)
        rand.nextBytes(bytes)
        val code = bytes.joinToString("") { "%02x".format(it.toInt() and 0xff) }
        val payload = mapOf(
            "familyId" to family.id,
            "createdBy" to user.uid,
            "createdAt" to FieldValue.serverTimestamp(),
            "expiresAt" to Timestamp(Date(System.currentTimeMillis() + 71L * 60 * 60 * 1000))
        )
        db.collection("invites").document(code).set(payload).addOnCompleteListener {
            if (it.isSuccessful) done(Result.success(code))
            else done(Result.failure(it.exception ?: IllegalStateException("Invite not created")))
        }
    }

    fun revokeInvite(code: String, done: (Result<Unit>) -> Unit) {
        report(db.collection("invites").document(code).delete(), done)
    }

    fun setSharing(
        familyId: String, userId: String, enable: Boolean,
        done: (Result<Unit>) -> Unit
    ) {
        val family = db.collection("families").document(familyId)
        val member = family.collection("members").document(userId)
        if (enable) {
            report(member.update("sharingEnabled", true), done)
        } else {
            val batch = db.batch()
            batch.update(member, "sharingEnabled", false)
            batch.delete(family.collection("locations").document(userId))
            report(batch.commit(), done)
        }
    }

    fun setDeviceSharing(familyId: String, uid: String, enabled: Boolean,
                         done: (Result<Unit>) -> Unit) {
        val family = db.collection("families").document(familyId)
        val member = family.collection("members").document(uid)
        if (enabled) {
            report(member.update("deviceSharingEnabled", true), done)
        } else {
            val batch = db.batch()
            batch.update(member, "deviceSharingEnabled", false)
            batch.delete(family.collection("devices").document(uid))
            report(batch.commit(), done)
        }
    }

    fun publishDeviceStatus(familyId: String, uid: String, battery: Int,
                            charging: Boolean, model: String,
                            done: (Result<Unit>) -> Unit) {
        if (battery !in 0..100) {
            done(Result.failure(IllegalArgumentException("Battery percentage unavailable")))
            return
        }
        report(db.collection("families").document(familyId)
            .collection("devices").document(uid).set(mapOf(
                "uid" to uid,
                "battery" to battery,
                "charging" to charging,
                "model" to model.trim().take(80),
                "updatedAt" to FieldValue.serverTimestamp()
            )), done)
    }

    fun watchDeviceStatus(familyId: String, uid: String,
                          update: (FamilyDeviceStatus?) -> Unit,
                          fail: (Exception) -> Unit): ListenerRegistration {
        return db.collection("families").document(familyId)
            .collection("devices").document(uid).addSnapshotListener { snap, error ->
                if (error != null) { fail(error); return@addSnapshotListener }
                update(if (snap?.exists() == true) FamilyDeviceStatus(
                    uid = uid,
                    battery = snap.getLong("battery")?.toInt() ?: 0,
                    charging = snap.getBoolean("charging") ?: false,
                    model = snap.getString("model") ?: "Android",
                    updatedAt = snap.getTimestamp("updatedAt")?.toDate()
                ) else null)
            }
    }

    fun shareCurrentLocation(
        familyId: String, userId: String, lat: Double, lng: Double,
        accuracy: Double, done: (Result<Unit>) -> Unit
    ) {
        if (!lat.isFinite() || !lng.isFinite() || lat !in -90.0..90.0 ||
            lng !in -180.0..180.0 || !accuracy.isFinite()) {
            done(Result.failure(IllegalArgumentException("Invalid location")))
            return
        }
        val ref = db.collection("families").document(familyId)
            .collection("locations").document(userId)
        report(ref.set(mapOf(
            "uid" to userId,
            "lat" to lat,
            "lng" to lng,
            "accuracy" to accuracy.coerceIn(0.0, 10000.0),
            "updatedAt" to FieldValue.serverTimestamp()
        )), done)
    }

    fun watchLocation(
        familyId: String, uid: String,
        update: (FamilyLocation?) -> Unit,
        fail: (Exception) -> Unit
    ): ListenerRegistration {
        return db.collection("families").document(familyId)
            .collection("locations").document(uid).addSnapshotListener { doc, error ->
                if (error != null) { fail(error); return@addSnapshotListener }
                update(if (doc?.exists() == true) FamilyLocation(
                    uid = uid,
                    lat = doc.getDouble("lat") ?: 0.0,
                    lng = doc.getDouble("lng") ?: 0.0,
                    accuracy = doc.getDouble("accuracy") ?: 0.0,
                    updatedAt = doc.getTimestamp("updatedAt")?.toDate()
                ) else null)
            }
    }

    fun createSOS(
        familyId: String, userId: String, message: String,
        done: (Result<Unit>) -> Unit
    ) {
        val text = message.trim().take(400).ifBlank { "Please check on me." }
        report(db.collection("families").document(familyId).collection("sos")
            .document().set(mapOf(
                "uid" to userId,
                "message" to text,
                "createdAt" to FieldValue.serverTimestamp(),
                "status" to "active"
            )), done)
    }

    fun watchSOS(
        familyId: String, update: (List<FamilySOS>) -> Unit,
        fail: (Exception) -> Unit
    ): ListenerRegistration {
        return db.collection("families").document(familyId).collection("sos")
            .orderBy("createdAt", Query.Direction.DESCENDING).limit(20)
            .addSnapshotListener { snapshot, error ->
                if (error != null) { fail(error); return@addSnapshotListener }
                update(snapshot?.documents.orEmpty().map { doc ->
                    FamilySOS(doc.id, doc.getString("uid") ?: "",
                        doc.getString("message") ?: "",
                        doc.getString("status") ?: "active",
                        doc.getTimestamp("createdAt")?.toDate())
                })
            }
    }

    fun resolveSOS(familyId: String, sosId: String, done: (Result<Unit>) -> Unit) {
        report(db.collection("families").document(familyId).collection("sos")
            .document(sosId).update("status", "resolved"), done)
    }

    fun leaveFamily(familyId: String, uid: String, done: (Result<Unit>) -> Unit) {
        val batch = db.batch()
        batch.delete(db.collection("families").document(familyId).collection("locations").document(uid))
        batch.delete(db.collection("users").document(uid).collection("families").document(familyId))
        batch.delete(db.collection("families").document(familyId).collection("members").document(uid))
        report(batch.commit(), done)
    }
}
