package com.familyhubs.app

import android.app.Activity
import com.google.firebase.FirebaseException
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.GoogleAuthProvider
import com.google.firebase.auth.PhoneAuthCredential
import com.google.firebase.auth.PhoneAuthOptions
import com.google.firebase.auth.PhoneAuthProvider
import java.util.concurrent.TimeUnit

class AuthRepository(private val auth: FirebaseAuth = FirebaseAuth.getInstance()) {
    fun register(email: String, password: String, done: (Result<Unit>) -> Unit) {
        auth.createUserWithEmailAndPassword(email.trim(), password)
            .addOnCompleteListener { task ->
                if (task.isSuccessful) {
                    auth.currentUser?.sendEmailVerification()
                    done(Result.success(Unit))
                } else done(Result.failure(task.exception ?: Exception("Registration failed")))
            }
    }
    fun login(email: String, password: String, done: (Result<Unit>) -> Unit) {
        auth.signInWithEmailAndPassword(email.trim(), password)
            .addOnCompleteListener { task ->
                if (task.isSuccessful) done(Result.success(Unit))
                else done(Result.failure(task.exception ?: Exception("Sign-in failed")))
            }
    }
    fun reset(email: String, done: (Result<Unit>) -> Unit) {
        auth.sendPasswordResetEmail(email.trim()).addOnCompleteListener { task ->
            if (task.isSuccessful) done(Result.success(Unit))
            else done(Result.failure(task.exception ?: Exception("Reset failed")))
        }
    }
    fun google(idToken: String, done: (Result<Unit>) -> Unit) {
        val credential = GoogleAuthProvider.getCredential(idToken, null)
        auth.signInWithCredential(credential).addOnCompleteListener { task ->
            if (task.isSuccessful) done(Result.success(Unit))
            else done(Result.failure(task.exception ?: Exception("Google sign-in failed")))
        }
    }
    fun sendPhoneCode(
        activity: Activity,
        e164Phone: String,
        onSent: (String) -> Unit,
        done: (Result<Unit>) -> Unit
    ) {
        require(Regex("""^\+[1-9][0-9]{7,14}$""").matches(e164Phone)) { "Use +8801XXXXXXXXX format" }
        val callbacks = object: PhoneAuthProvider.OnVerificationStateChangedCallbacks() {
            override fun onVerificationCompleted(c: PhoneAuthCredential) {
                phoneCredential(c, done)
            }
            override fun onVerificationFailed(e: FirebaseException) {
                done(Result.failure(e))
            }
            override fun onCodeSent(id: String, token: PhoneAuthProvider.ForceResendingToken) {
                onSent(id)
            }
        }
        PhoneAuthProvider.verifyPhoneNumber(
            PhoneAuthOptions.newBuilder(auth)
                .setPhoneNumber(e164Phone)
                .setActivity(activity)
                .setTimeout(60L, TimeUnit.SECONDS)
                .setCallbacks(callbacks)
                .build()
        )
    }
    fun verifyPhoneCode(id: String, code: String, done: (Result<Unit>) -> Unit) {
        phoneCredential(PhoneAuthProvider.getCredential(id, code), done)
    }
    private fun phoneCredential(c: PhoneAuthCredential, done: (Result<Unit>) -> Unit) {
        auth.signInWithCredential(c).addOnCompleteListener { task ->
            if (task.isSuccessful) done(Result.success(Unit))
            else done(Result.failure(task.exception ?: Exception("Phone sign-in failed")))
        }
    }
}
