package com.familyhubs.app

import com.google.firebase.auth.FirebaseUser
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore

class UserProfileRepository(
    private val db: FirebaseFirestore = FirebaseFirestore.getInstance()
) {
    fun createIfMissing(user: FirebaseUser) {
        val doc = db.collection("users").document(user.uid)
        doc.get().addOnSuccessListener { snapshot ->
            if (!snapshot.exists()) {
                doc.set(mapOf(
                    "uid" to user.uid,
                    "displayName" to (user.displayName?.takeIf { it.isNotBlank() }?.take(80) ?: "Member"),
                    "createdAt" to FieldValue.serverTimestamp()
                ))
            }
        }
    }
}
