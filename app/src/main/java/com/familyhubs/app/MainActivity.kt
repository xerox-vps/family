package com.familyhubs.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.lifecycle.lifecycleScope
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseUser
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val firebaseAuth = FirebaseAuth.getInstance()
    private val auth = AuthRepository(firebaseAuth)
    private val profiles = UserProfileRepository()
    private var currentUser by mutableStateOf<FirebaseUser?>(null)
    private var info by mutableStateOf("")
    private var loading by mutableStateOf(false)
    private var verificationId by mutableStateOf<String?>(null)
    private val credentials by lazy { CredentialManager.create(this) }
    private val listener = FirebaseAuth.AuthStateListener { instance ->
        currentUser = instance.currentUser
        instance.currentUser?.let(profiles::createIfMissing)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        currentUser = firebaseAuth.currentUser
        firebaseAuth.addAuthStateListener(listener)
        setContent {
            MaterialTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    if (currentUser != null) {
                        SignedInScreen(currentUser!!, info) {
                            firebaseAuth.signOut()
                            verificationId = null
                            info = "Signed out"
                            lifecycleScope.launch {
                                runCatching { credentials.clearCredentialState(ClearCredentialStateRequest()) }
                            }
                        }
                    } else {
                        LoginScreen(
                            info, loading, verificationId != null,
                            onRegister = { e, p -> perform { cb -> auth.register(e, p, cb) } },
                            onLogin = { e, p -> perform { cb -> auth.login(e, p, cb) } },
                            onReset = { e -> perform { cb -> auth.reset(e, cb) } },
                            onGoogle = ::googleSignIn,
                            onStartPhone = ::startPhone,
                            onVerifyPhone = ::verifyPhone
                        )
                    }
                }
            }
        }
    }

    private fun perform(start: ((Result<Unit>) -> Unit) -> Unit) {
        loading = true
        info = ""
        start { result ->
            loading = false
            info = result.fold(
                onSuccess = { "Completed. Check email verification if required." },
                onFailure = { it.localizedMessage ?: "Request failed" }
            )
        }
    }

    private fun googleSignIn() {
        loading = true
        info = ""
        lifecycleScope.launch {
            try {
                val id = resources.getIdentifier("default_web_client_id", "string", packageName)
                if (id == 0) {
                    loading = false
                    info = "Google Login needs SHA-1/256 and updated google-services.json"
                    return@launch
                }
                // Explicit Google button: use the button flow, not the One Tap
                // bottom sheet. The bottom sheet can be disabled in account settings.
                val opt = GetSignInWithGoogleOption.Builder(
                    serverClientId = getString(id)
                ).build()
                val response = credentials.getCredential(
                    context = this@MainActivity,
                    request = GetCredentialRequest.Builder().addCredentialOption(opt).build()
                )
                val credential = response.credential
                if (credential is CustomCredential &&
                    credential.type == GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL
                ) {
                    val token = GoogleIdTokenCredential.createFrom(credential.data).idToken
                    perform { cb -> auth.google(token, cb) }
                } else {
                    loading = false
                    info = "Unsupported Google credential"
                }
            } catch (e: Exception) {
                loading = false
                val error = e.localizedMessage.orEmpty()
                info = when {
                    error.contains("28439") || error.contains("disabled the feature", ignoreCase = true) ->
                        "Google sign-in prompts may be disabled on this phone. In Google Account settings, enable Sign-in with Google prompts or use email login."
                    error.contains("canceled", ignoreCase = true) || error.contains("cancelled", ignoreCase = true) ->
                        "Google sign-in was cancelled."
                    else -> "Google sign-in unavailable: " + (error.ifBlank { e.javaClass.simpleName })
                }
            }
        }
    }

    private fun startPhone(phone: String) {
        loading = true
        info = ""
        try {
            auth.sendPhoneCode(this, phone.trim(), {
                verificationId = it
                loading = false
                info = "Code sent. Type SMS code."
            }, { result ->
                loading = false
                info = result.fold(
                    onSuccess = { "Phone verified" },
                    onFailure = { it.localizedMessage ?: "Phone verification failed" }
                )
            })
        } catch (e: IllegalArgumentException) {
            loading = false
            info = e.localizedMessage ?: "Invalid phone number"
        }
    }

    private fun verifyPhone(code: String) {
        val id = verificationId ?: run { info = "Send a code first"; return }
        if (!Regex("^[0-9]{6}$").matches(code.trim())) {
            info = "Enter six digits"
            return
        }
        perform { cb -> auth.verifyPhoneCode(id, code.trim(), cb) }
    }

    override fun onDestroy() {
        firebaseAuth.removeAuthStateListener(listener)
        super.onDestroy()
    }
}

@Composable
private fun LoginScreen(
    info: String,
    loading: Boolean,
    hasPhoneCode: Boolean,
    onRegister: (String, String) -> Unit,
    onLogin: (String, String) -> Unit,
    onReset: (String) -> Unit,
    onGoogle: () -> Unit,
    onStartPhone: (String) -> Unit,
    onVerifyPhone: (String) -> Unit
) {
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var phone by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var usePhone by remember { mutableStateOf(false) }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("Family Hubs", style = MaterialTheme.typography.headlineLarge)
        Text("Secure sign-in • Family safety")
        if (!usePhone) {
            OutlinedTextField(email, { email = it }, label = { Text("Email") }, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(
                password, { password = it }, label = { Text("Password") },
                visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth()
            )
            Button(
                onClick = { onLogin(email, password) },
                enabled = !loading && email.isNotBlank() && password.isNotBlank(),
                modifier = Modifier.fillMaxWidth()
            ) { Text("Sign in") }
            OutlinedButton(
                onClick = { onRegister(email, password) },
                enabled = !loading && email.isNotBlank() && password.length >= 6,
                modifier = Modifier.fillMaxWidth()
            ) { Text("Register") }
            TextButton(onClick = { onReset(email) }, enabled = !loading && email.isNotBlank()) {
                Text("Forgot password?")
            }
            OutlinedButton(onClick = onGoogle, enabled = !loading, modifier = Modifier.fillMaxWidth()) {
                Text("Continue with Google")
            }
            TextButton(onClick = { usePhone = true }) { Text("Use phone OTP") }
        } else {
            OutlinedTextField(
                phone, { phone = it }, label = { Text("Phone (+880...)") },
                modifier = Modifier.fillMaxWidth()
            )
            Button(
                onClick = { onStartPhone(phone) },
                enabled = !loading && phone.isNotBlank(),
                modifier = Modifier.fillMaxWidth()
            ) { Text("Send SMS code") }
            if (hasPhoneCode) {
                OutlinedTextField(code, { code = it }, label = { Text("SMS OTP") }, modifier = Modifier.fillMaxWidth())
                Button(
                    onClick = { onVerifyPhone(code) },
                    enabled = !loading && Regex("^[0-9]{6}$").matches(code),
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Verify OTP") }
            }
            Text("Real SMS may require Blaze billing. Never share OTP.")
            TextButton(onClick = { usePhone = false }) { Text("Use email") }
        }
        if (loading) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        if (info.isNotBlank()) Text(info)
    }
}

@Composable
private fun SignedInScreen(user: FirebaseUser, info: String, onSignOut: () -> Unit) {
    Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Signed in", style = MaterialTheme.typography.headlineLarge)
        Text("UID: ${user.uid}")
        Text("Email: ${user.email ?: "Not provided"}")
        Text("Verified: ${user.isEmailVerified}")
        Text("Family invitation and safety tools will be added later.")
        if (info.isNotBlank()) Text(info)
        Button(onClick = onSignOut) { Text("Sign out") }
    }
}
