package com.familyhubs.app

import android.Manifest
import android.graphics.Bitmap
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.BatteryManager
import android.content.IntentFilter
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontWeight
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
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.firebase.firestore.ListenerRegistration
import kotlinx.coroutines.launch
import java.util.Locale

private val Lime = Color(0xFF006E49)
private val GreenDark = Color(0xFF004C35)
private val GreenSoft = Color(0xFFE3F4E9)
private val Dark = Color(0xFFF5F9F6)
private val Panel = Color.White
private val Ink = Color(0xFF193D2D)
private val TextMuted = Color(0xFF60796B)
private val familyPalette = lightColorScheme(
    primary = Lime,
    onPrimary = Color.White,
    background = Dark,
    onBackground = Ink,
    surface = Panel,
    onSurface = Ink,
    secondary = GreenDark,
    onSecondary = Color.White,
    surfaceVariant = GreenSoft,
    onSurfaceVariant = TextMuted,
    outline = Color(0xFFB7D7C4),
    error = Color(0xFFC73845)
)

class MainActivity : ComponentActivity() {
    private val firebaseAuth = FirebaseAuth.getInstance()
    private val auth = AuthRepository(firebaseAuth)
    private val profiles = UserProfileRepository()
    private val familyRepo = FamilyRepository()
    private var currentUser by mutableStateOf<FirebaseUser?>(null)
    private var info by mutableStateOf("")
    private var loading by mutableStateOf(false)
    private var verificationId by mutableStateOf<String?>(null)
    private var families by mutableStateOf<List<FamilyInfo>>(emptyList())
    private var selected by mutableStateOf<FamilyInfo?>(null)
    private var members by mutableStateOf<List<FamilyMember>>(emptyList())
    private var sosEntries by mutableStateOf<List<FamilySOS>>(emptyList())
    private var locationMap by mutableStateOf<Map<String, FamilyLocation>>(emptyMap())
    private var deviceMap by mutableStateOf<Map<String, FamilyDeviceStatus>>(emptyMap())
    private var inviteCode by mutableStateOf("")
    private var pendingInvite by mutableStateOf("")
    private var tab by mutableIntStateOf(0)
    private var detailMemberUid by mutableStateOf<String?>(null)
    private var familyListener: ListenerRegistration? = null
    private var memberListener: ListenerRegistration? = null
    private var sosListener: ListenerRegistration? = null
    private val locationListeners = mutableListOf<ListenerRegistration>()
    private val deviceListeners = mutableListOf<ListenerRegistration>()
    private val credentials by lazy { CredentialManager.create(this) }

    private val requestLocationPermission = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        if (permissions.values.any { it }) sharePositionOnce()
        else info = "Location permission was denied. Nothing was shared."
    }

    private val authListener = FirebaseAuth.AuthStateListener { instance ->
        val next = instance.currentUser
        if (currentUser?.uid != next?.uid) {
            detachAll()
            currentUser = next
            if (next != null) {
                profiles.createIfMissing(next)
                watchFamilies(next)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        pendingInvite = extractInvite(intent)
        if (pendingInvite.isNotBlank()) tab = 1
        window.statusBarColor = android.graphics.Color.rgb(0, 76, 53)
        window.navigationBarColor = android.graphics.Color.rgb(0, 76, 53)
        firebaseAuth.addAuthStateListener(authListener)
        setContent {
            MaterialTheme(colorScheme = familyPalette, shapes = Shapes(
                small = RoundedCornerShape(12.dp),
                medium = RoundedCornerShape(16.dp),
                large = RoundedCornerShape(22.dp)
            )) {
                Surface(modifier = Modifier.fillMaxSize(), color = Dark) {
                    val user = currentUser
                    if (user == null) {
                        LoginScreen(
                            info, loading, verificationId != null,
                            onRegister = { e, p -> perform { cb -> auth.register(e, p, cb) } },
                            onLogin = { e, p -> perform { cb -> auth.login(e, p, cb) } },
                            onReset = { e -> perform { cb -> auth.reset(e, cb) } },
                            onGoogle = ::googleSignIn,
                            onStartPhone = ::startPhone,
                            onVerifyPhone = ::verifyPhone
                        )
                    } else {
                        DashboardScreen(user)
                    }
                }
            }
        }
    }

    private fun extractInvite(incoming: Intent?): String {
        val url = incoming?.data ?: return ""
        if (url.scheme != "https" || url.host != "app.xeroxhub.site") return ""
        val code = url.getQueryParameter("invite")?.lowercase() ?: return ""
        return code.takeIf { Regex("^[0-9a-f]{32}$").matches(it) } ?: ""
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        pendingInvite = extractInvite(intent)
        if (pendingInvite.isNotBlank()) tab = 1
    }

    private fun perform(start: ((Result<Unit>) -> Unit) -> Unit) {
        loading = true
        info = ""
        start { result ->
            loading = false
            info = result.fold(
                onSuccess = { "Saved successfully" },
                onFailure = { it.localizedMessage ?: "Request failed" }
            )
        }
    }

    private fun detachSelection() {
        memberListener?.remove(); memberListener = null
        sosListener?.remove(); sosListener = null
        locationListeners.forEach { it.remove() }
        locationListeners.clear()
        deviceListeners.forEach { it.remove() }
        deviceListeners.clear()
        members = emptyList()
        sosEntries = emptyList()
        locationMap = emptyMap()
        deviceMap = emptyMap()
    }

    private fun detachAll() {
        familyListener?.remove(); familyListener = null
        detachSelection()
        families = emptyList()
        selected = null
        inviteCode = ""
        tab = 0
        detailMemberUid = null
    }

    private fun watchFamilies(user: FirebaseUser) {
        familyListener?.remove()
        familyListener = familyRepo.watchFamilies(user, update = { list ->
            if (firebaseAuth.currentUser?.uid != user.uid) return@watchFamilies
            val oldId = selected?.id
            families = list
            val next = list.firstOrNull { it.id == oldId } ?: list.firstOrNull()
            if (next?.id != oldId) chooseFamily(next)
            else selected = next
        }, fail = { info = it.localizedMessage ?: "Can't load families" })
    }

    private fun chooseFamily(family: FamilyInfo?) {
        detachSelection()
        selected = family
        inviteCode = ""
        val user = firebaseAuth.currentUser ?: return
        if (family == null) return
        memberListener = familyRepo.watchMembers(family, user.uid, update = { list ->
            if (selected?.id != family.id) return@watchMembers
            members = list
            locationListeners.forEach { it.remove() }
            locationListeners.clear()
            deviceListeners.forEach { it.remove() }
            deviceListeners.clear()
            locationMap = emptyMap()
            deviceMap = emptyMap()
            if (family.role == "owner") {
                list.filter { it.sharingEnabled }.take(30).forEach { m ->
                    val sub = familyRepo.watchLocation(family.id, m.uid, update = { loc ->
                        if (selected?.id != family.id) return@watchLocation
                        locationMap = if (loc == null) locationMap - m.uid
                        else locationMap + (m.uid to loc)
                    }, fail = { /* permission is enforced by Firestore */ })
                    locationListeners.add(sub)
                }
                list.filter { it.deviceSharingEnabled }.take(30).forEach { m ->
                    val sub = familyRepo.watchDeviceStatus(family.id, m.uid, update = { status ->
                        if (selected?.id != family.id) return@watchDeviceStatus
                        deviceMap = if (status == null) deviceMap - m.uid
                        else deviceMap + (m.uid to status)
                    }, fail = { /* denied unless the member opts in */ })
                    deviceListeners.add(sub)
                }
            }
        }, fail = { info = it.localizedMessage ?: "Can't load members" })
        if (family.role == "owner") {
            sosListener = familyRepo.watchSOS(family.id,
                update = { if (selected?.id == family.id) sosEntries = it },
                fail = { info = it.localizedMessage ?: "Can't load SOS" })
        }
    }

    private fun createFamily(name: String) {
        val user = firebaseAuth.currentUser ?: return
        perform { done -> familyRepo.createFamily(user, name, done) }
    }

    private fun joinFamily(invite: String, relationship: String) {
        val user = firebaseAuth.currentUser ?: return
        perform { done -> familyRepo.joinFamily(user, invite, relationship, done) }
    }

    private fun makeInvite() {
        val user = firebaseAuth.currentUser ?: return
        val family = selected ?: return
        loading = true
        familyRepo.createInvite(user, family) { result ->
            loading = false
            result.onSuccess {
                inviteCode = it
                info = "Invite created. Code expires after 71 hours."
            }.onFailure { info = it.localizedMessage ?: "Invite creation failed" }
        }
    }

    private fun revokeInvite() {
        val code = inviteCode
        if (code.isBlank()) return
        loading = true
        familyRepo.revokeInvite(code) { result ->
            loading = false
            info = result.fold(onSuccess = {
                inviteCode = ""
                "Invite revoked."
            }, onFailure = { it.localizedMessage ?: "Couldn't revoke invite" })
        }
    }

    private fun copyInvite() {
        if (inviteCode.isEmpty()) return
        val url = "https://app.xeroxhub.site/?invite=" + inviteCode
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("Family Hubs private invite", url))
        info = "Private invite link copied. Share only with a family member."
    }

    private fun shareInvite() {
        if (inviteCode.isEmpty()) return
        val url = "https://app.xeroxhub.site/?invite=" + inviteCode
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, "Join my Family Hubs group: " + url)
        }
        startActivity(Intent.createChooser(intent, "Share private invite"))
    }

    private fun leaveFamily() {
        val user = firebaseAuth.currentUser ?: return
        val family = selected ?: return
        if (family.role == "owner") {
            info = "Family owners cannot leave without transferring ownership."
            return
        }
        perform { done -> familyRepo.leaveFamily(family.id, user.uid, done) }
    }

    private fun stopSharing() {
        val user = firebaseAuth.currentUser ?: return
        val family = selected ?: return
        perform { done -> familyRepo.setSharing(family.id, user.uid, false, done) }
    }

    private fun requestShareOnce() {
        if (selected == null || firebaseAuth.currentUser == null) return
        val granted = checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED ||
            checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        if (granted) sharePositionOnce()
        else requestLocationPermission.launch(arrayOf(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION
        ))
    }

    private fun sharePositionOnce() {
        val family = selected ?: return
        val user = firebaseAuth.currentUser ?: return
        val locManager = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val fine = checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        val coarse = checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        if (!fine && !coarse) {
            info = "No location permission. Nothing was shared."
            return
        }
        val provider = when {
            locManager.isProviderEnabled(LocationManager.NETWORK_PROVIDER) ->
                LocationManager.NETWORK_PROVIDER
            fine && locManager.isProviderEnabled(LocationManager.GPS_PROVIDER) ->
                LocationManager.GPS_PROVIDER
            else -> {
                info = "Turn on Location Services before sharing."
                return
            }
        }
        loading = true
        info = "Getting your location. Your family only sees it after you approve sharing."
        try {
            val received: (Location?) -> Unit = { location ->
                if (location == null) {
                    loading = false
                    info = "Location unavailable. Try in an area with a signal."
                } else {
                    familyRepo.setSharing(family.id, user.uid, true) { consent ->
                        if (consent.isFailure) {
                            loading = false
                            info = consent.exceptionOrNull()?.localizedMessage ?: "Sharing not enabled"
                        } else {
                            familyRepo.shareCurrentLocation(
                                family.id, user.uid,
                                location.latitude, location.longitude,
                                location.accuracy.toDouble()
                            ) { uploaded ->
                                loading = false
                                info = uploaded.fold(
                                    onSuccess = {
                                        "Location shared once. Disable sharing to delete it."
                                    },
                                    onFailure = { it.localizedMessage ?: "Could not share location" }
                                )
                            }
                        }
                    }
                }
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                locManager.getCurrentLocation(provider, null, mainExecutor) { received(it) }
            } else {
                locManager.requestSingleUpdate(provider, object : LocationListener {
                    override fun onLocationChanged(location: Location) { received(location) }
                }, Looper.getMainLooper())
            }
        } catch (e: Exception) {
            loading = false
            info = e.localizedMessage ?: "Could not access location"
        }
    }

    private fun publishDeviceStatus() {
        val family = selected ?: return
        val user = firebaseAuth.currentUser ?: return
        val battery = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = battery?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = battery?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        val percent = if (level >= 0 && scale > 0) (level * 100 / scale) else -1
        if (percent !in 0..100) {
            info = "Battery data is unavailable on this device."
            return
        }
        val status = battery?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL
        val model = (Build.MANUFACTURER + " " + Build.MODEL).trim().take(80)
        loading = true
        familyRepo.setDeviceSharing(family.id, user.uid, true) { consent ->
            if (consent.isFailure) {
                loading = false
                info = consent.exceptionOrNull()?.localizedMessage ?: "Could not enable sharing"
            } else {
                familyRepo.publishDeviceStatus(
                    family.id, user.uid, percent, charging, model
                ) { result ->
                    loading = false
                    info = result.fold(
                        onSuccess = { "Device status shared once. Stop to delete the status." },
                        onFailure = { it.localizedMessage ?: "Device status unavailable" }
                    )
                }
            }
        }
    }

    private fun stopDeviceStatus() {
        val user = firebaseAuth.currentUser ?: return
        val family = selected ?: return
        perform { done -> familyRepo.setDeviceSharing(family.id, user.uid, false, done) }
    }

    private fun sendSOS(message: String) {
        val user = firebaseAuth.currentUser ?: return
        val family = selected ?: return
        perform { done -> familyRepo.createSOS(family.id, user.uid, message, done) }
    }

    private fun signOut() {
        firebaseAuth.signOut()
        verificationId = null
        info = "Signed out"
        lifecycleScope.launch {
            runCatching { credentials.clearCredentialState(ClearCredentialStateRequest()) }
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
                    info = "Google Login needs registered SHA and updated Firebase OAuth configuration."
                    return@launch
                }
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
                    info = "Google credential type is not supported."
                }
            } catch (e: Exception) {
                loading = false
                val error = e.localizedMessage.orEmpty()
                info = when {
                    error.contains("28439") || error.contains("disabled the feature", ignoreCase = true) ->
                        "Google sign-in prompts are disabled on this phone. Try email sign-in."
                    error.contains("canceled", ignoreCase = true) || error.contains("cancelled", ignoreCase = true) ->
                        "Google sign-in cancelled."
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

    @Composable
    private fun DashboardScreen(user: FirebaseUser) {
        val navigation = listOf(
            Triple("হোম", Icons.Rounded.Home, 0),
            Triple("পরিবার", Icons.Rounded.People, 1),
            Triple("লোকেশন", Icons.Rounded.LocationOn, 2),
            Triple("সুরক্ষা", Icons.Rounded.Favorite, 3),
            Triple("আরও", Icons.Rounded.MoreHoriz, 4)
        )
        Scaffold(
            containerColor = Dark,
            bottomBar = {
                NavigationBar(
                    containerColor = Color.White,
                    tonalElevation = 1.dp
                ) {
                    navigation.forEach { (title, symbol, index) ->
                        NavigationBarItem(
                            selected = tab == index && detailMemberUid == null,
                            onClick = { tab = index; detailMemberUid = null },
                            icon = {
                                Icon(
                                    imageVector = symbol,
                                    contentDescription = title,
                                    modifier = Modifier.size(22.dp)
                                )
                            },
                            label = { Text(title, style = MaterialTheme.typography.labelSmall) },
                            alwaysShowLabel = true,
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = Lime,
                                selectedTextColor = Lime,
                                unselectedIconColor = TextMuted,
                                unselectedTextColor = TextMuted,
                                indicatorColor = GreenSoft
                            )
                        )
                    }
                }
            }
        ) { insets ->
            Column(
                Modifier.fillMaxSize().padding(insets).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(0.dp)
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth().background(
                        GreenDark,
                        RoundedCornerShape(bottomStart = 25.dp, bottomEnd = 25.dp)
                    ).padding(horizontal = 19.dp, vertical = 18.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                            Box(Modifier.size(32.dp).background(Color.White,
                                RoundedCornerShape(9.dp)), contentAlignment = Alignment.Center) {
                                Icon(Icons.Rounded.People, contentDescription = null,
                                    tint = GreenDark, modifier = Modifier.size(23.dp))
                            }
                            Text("Family Hub", color = Color.White,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold)
                        }
                        Text("BETA", color = Color(0xFFD1FFE4),
                            style = MaterialTheme.typography.labelSmall)
                    }
                    Text(
                        if (detailMemberUid != null) "সদস্যের বিস্তারিত"
                        else when (tab) {
                            0 -> "আমার পরিবার"
                            1 -> "পরিবারের সদস্য"
                            2 -> "লোকেশন"
                            3 -> "নিরাপত্তা ও সুরক্ষা"
                            else -> "সেটিংস"
                        },
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold,
                        color = Color.White
                    )
                    Text(
                        selected?.name ?: "আপনার ব্যক্তিগত Family Space",
                        color = Color(0xFFC5E9D7),
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                Column(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 18.dp),
                    verticalArrangement = Arrangement.spacedBy(15.dp)
                ) {
                    if (loading) LinearProgressIndicator(
                        modifier = Modifier.fillMaxWidth(), color = Lime)
                    if (info.isNotBlank()) {
                        Card(colors = CardDefaults.cardColors(containerColor = GreenSoft)) {
                            Text(info, Modifier.fillMaxWidth().padding(14.dp), color = Ink)
                        }
                    }
                    val detail = members.firstOrNull { it.uid == detailMemberUid }
                    if (detail != null) {
                        MemberDetailTab(detail, user)
                    } else {
                        when (tab) {
                            0 -> HomeTab()
                            1 -> FamilyTab(user)
                            2 -> LocationTab(user)
                            3 -> SafetyTab(user)
                            else -> MoreTab(user)
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                }
            }
        }
    }

    @Composable
    private fun HomeTab() {
        Text("পরিবারের সারসংক্ষেপ", style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold, color = Ink)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(9.dp)) {
            MetricCard("পরিবার", families.size.toString(), Modifier.weight(1f))
            MetricCard("সদস্য", members.size.toString(), Modifier.weight(1f))
            MetricCard("সক্রিয় SOS",
                sosEntries.count { it.status == "active" }.toString(), Modifier.weight(1f))
        }
        if (families.isEmpty()) {
            EmptyMessage("এখনও কোনো পরিবার নেই। Family ট্যাব থেকে তৈরি করুন বা যোগ দিন।")
        } else {
            if (families.size > 1) {
                Subheading("আমার পরিবার")
                families.forEach { family ->
                    Card(
                        onClick = { chooseFamily(family) },
                        colors = CardDefaults.cardColors(containerColor = Panel)
                    ) {
                        Row(Modifier.fillMaxWidth().padding(15.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically) {
                            Column {
                                Text(family.name, fontWeight = FontWeight.Bold, color = Ink)
                                Text(if (family.role == "owner") "Admin" else "Member",
                                    color = TextMuted, style = MaterialTheme.typography.bodySmall)
                            }
                            if (selected?.id == family.id) {
                                Icon(Icons.Rounded.CheckCircle, contentDescription = "Selected",
                                    tint = Lime)
                            } else Icon(Icons.Rounded.ChevronRight, contentDescription = "Select",
                                tint = Lime)
                        }
                    }
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically) {
                Subheading("পরিবারের সদস্য")
                TextButton(onClick = { tab = 1 }) { Text("সব দেখুন") }
            }
            if (members.isEmpty()) {
                EmptyMessage("সদস্যদের তালিকা লোড হচ্ছে অথবা এখনও কেউ যুক্ত হয়নি।")
            } else members.forEach { member ->
                FamilyMemberRow(
                    member,
                    battery = deviceMap[member.uid]?.battery,
                    onClick = { detailMemberUid = member.uid }
                )
            }
        }
        Card(colors = CardDefaults.cardColors(containerColor = GreenSoft)) {
            Row(Modifier.fillMaxWidth().padding(14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Icon(Icons.Rounded.VerifiedUser, contentDescription = null, tint = Lime)
                Column {
                    Text("গোপনীয়তা আপনার নিয়ন্ত্রণে",
                        fontWeight = FontWeight.Bold, color = Ink)
                    Text("সদস্য নিজে অনুমতি দিলে তবেই অবস্থান বা ডিভাইসের তথ্য শেয়ার হবে।",
                        style = MaterialTheme.typography.bodySmall, color = TextMuted)
                }
            }
        }
    }

    @Composable
    private fun FamilyTab(user: FirebaseUser) {
        var name by remember { mutableStateOf("") }
        var joinCode by remember(pendingInvite) { mutableStateOf(pendingInvite) }
        var relationship by remember { mutableStateOf("") }
        SectionTitle("Family network", "Your people, securely connected.")
        Subheading("Selected family")
        Text(selected?.name ?: "No family selected", color = Lime,
            fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleLarge)
        if (families.size > 1) {
            families.forEach { family ->
                FilterChip(
                    selected = selected?.id == family.id, onClick = { chooseFamily(family) },
                    label = { Text(family.name) }
                )
            }
        }
        if (selected != null) {
            Subheading("Members")
            if (members.isEmpty()) EmptyMessage("No member data yet.")
            members.forEach { member ->
                Card(colors = CardDefaults.cardColors(containerColor = Panel)) {
                    Column(Modifier.fillMaxWidth().padding(15.dp),
                        verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        Text(member.name, fontWeight = FontWeight.Bold)
                        Text(
                            member.relationship + " · " + member.role +
                                if (member.uid == user.uid) " · You" else "",
                            color = TextMuted, style = MaterialTheme.typography.bodySmall
                        )
                        Text(
                            "Location: " + if (member.sharingEnabled) "shared" else "off",
                            color = if (member.sharingEnabled) Lime else TextMuted,
                            style = MaterialTheme.typography.bodySmall
                        )
                        Text(
                            "Device status: " + if (member.deviceSharingEnabled) "shared" else "off",
                            color = if (member.deviceSharingEnabled) Lime else TextMuted,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
            }
            if (selected?.role == "owner") {
                Subheading("Invite a member")
                Text("One-time private share code. Expires in 71 hours.",
                    color = TextMuted, style = MaterialTheme.typography.bodySmall)
                Button(onClick = ::makeInvite, enabled = !loading) { Text("Create invite") }
                if (inviteCode.isNotBlank()) {
                    SelectionCard(inviteCode)
                    val qrBitmap = remember(inviteCode) {
                        runCatching {
                            val value = "https://app.xeroxhub.site/?invite=" + inviteCode
                            val qr = QRCodeWriter().encode(
                                value, BarcodeFormat.QR_CODE, 400, 400,
                                mapOf(EncodeHintType.MARGIN to 1)
                            )
                            val pixels = IntArray(400 * 400) { index ->
                                if (qr.get(index % 400, index / 400)) {
                                    android.graphics.Color.BLACK
                                } else android.graphics.Color.WHITE
                            }
                            Bitmap.createBitmap(400, 400, Bitmap.Config.ARGB_8888).also {
                                it.setPixels(pixels, 0, 400, 0, 0, 400, 400)
                            }
                        }.getOrNull()
                    }
                    if (qrBitmap != null) {
                        Card(colors = CardDefaults.cardColors(containerColor = Color.White)) {
                            Image(
                                bitmap = qrBitmap.asImageBitmap(),
                                contentDescription = "Private family invite QR code",
                                modifier = Modifier.padding(12.dp).size(190.dp)
                            )
                        }
                    }
                    Text("Scan this QR on the family member's own phone.",
                        style = MaterialTheme.typography.bodySmall, color = TextMuted)
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedButton(onClick = ::copyInvite) { Text("Copy link") }
                        OutlinedButton(onClick = ::shareInvite) { Text("Share") }
                    }
                    TextButton(onClick = ::revokeInvite) { Text("Revoke invite") }
                }
            }
        }
        if (selected?.role == "member") {
            var showLeaveConfirmation by remember { mutableStateOf(false) }
            if (showLeaveConfirmation) {
                AlertDialog(
                    onDismissRequest = { showLeaveConfirmation = false },
                    title = { Text("Leave this family?") },
                    text = { Text("You'll lose access to this family. Your shared location will be deleted.") },
                    confirmButton = {
                        TextButton(onClick = {
                            showLeaveConfirmation = false
                            leaveFamily()
                        }) { Text("Leave") }
                    },
                    dismissButton = {
                        TextButton(onClick = { showLeaveConfirmation = false }) {
                            Text("Cancel")
                        }
                    }
                )
            }
            OutlinedButton(onClick = { showLeaveConfirmation = true }) {
                Text("Leave selected family")
            }
        }
        HorizontalDivider(color = Color(0xFF374736))
        Subheading("Create a family")
        OutlinedTextField(name, onValueChange = { name = it.take(80) },
            label = { Text("Family name") }, modifier = Modifier.fillMaxWidth(),
            singleLine = true)
        Button(onClick = { createFamily(name); name = "" },
            enabled = !loading && name.trim().isNotBlank()) { Text("Create family") }
        HorizontalDivider(color = Color(0xFF374736))
        Subheading("Join an existing family")
        if (pendingInvite.isNotBlank()) {
            Text("Invite link received. Tap Join family.",
                color = Lime, style = MaterialTheme.typography.bodySmall)
        }
        OutlinedTextField(joinCode, onValueChange = { joinCode = it.take(32) },
            label = { Text("32-character private invite") },
            modifier = Modifier.fillMaxWidth(), singleLine = true)
        OutlinedTextField(relationship, onValueChange = { relationship = it.take(40) },
            label = { Text("Relationship (Parent, Partner, Child, Sibling...)") },
            modifier = Modifier.fillMaxWidth(), singleLine = true)
        Button(onClick = {
            joinFamily(joinCode, relationship)
            pendingInvite = ""
            joinCode = ""
        },
            enabled = !loading && joinCode.length == 32) { Text("Join family") }
    }

    @Composable
    private fun SafetyTab(user: FirebaseUser) {
        var message by remember { mutableStateOf("") }
        SectionTitle("Your safety, your choice.", "Nothing is shared without your permission.")
        val family = selected
        if (family == null) {
            EmptyMessage("Create or select a family before using safety features.")
            return
        }
        val mine = members.firstOrNull { it.uid == user.uid }
        Card(colors = CardDefaults.cardColors(containerColor = Panel)) {
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(11.dp)) {
                Text("My location", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
                Text("One-time location sharing only. No background tracking.",
                    color = TextMuted, style = MaterialTheme.typography.bodySmall)
                Text(if (mine?.sharingEnabled == true) "Sharing ON" else "Sharing OFF",
                    fontWeight = FontWeight.Bold,
                    color = if (mine?.sharingEnabled == true) Lime else TextMuted)
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = ::requestShareOnce,
                        enabled = !loading && mine != null,
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Share location once") }
                    if (mine?.sharingEnabled == true) {
                        OutlinedButton(
                            onClick = ::stopSharing,
                            enabled = !loading,
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("Stop sharing") }
                    }
                }
            }
        }
        Card(colors = CardDefaults.cardColors(containerColor = Panel)) {
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(11.dp)) {
                Text("Device & battery", fontWeight = FontWeight.Bold,
                    style = MaterialTheme.typography.titleMedium)
                Text("Publish your battery percentage, charging state and device model once. " +
                    "No hidden monitoring or background updates.",
                    color = TextMuted, style = MaterialTheme.typography.bodySmall)
                Text(if (mine?.deviceSharingEnabled == true) "Device status ON" else "Device status OFF",
                    fontWeight = FontWeight.Bold,
                    color = if (mine?.deviceSharingEnabled == true) Lime else TextMuted)
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = ::publishDeviceStatus,
                        enabled = !loading && mine != null,
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Share device status") }
                    if (mine?.deviceSharingEnabled == true) {
                        OutlinedButton(
                            onClick = ::stopDeviceStatus,
                            enabled = !loading,
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("Stop sharing") }
                    }
                }
            }
        }
        if (family.role == "owner") {
            Subheading("Shared device status")
            val consentedDevices = members.filter { it.deviceSharingEnabled }
            if (consentedDevices.isEmpty()) EmptyMessage("Nobody has shared device status.")
            consentedDevices.forEach { member ->
                val status = deviceMap[member.uid]
                Card(colors = CardDefaults.cardColors(containerColor = Panel)) {
                    Column(Modifier.fillMaxWidth().padding(14.dp)) {
                        Text(member.name, fontWeight = FontWeight.Bold)
                        Text(if (status == null) "Waiting for device update"
                        else status.model + " • " + status.battery + "% • " +
                            if (status.charging) "Charging" else "Not charging",
                            style = MaterialTheme.typography.bodySmall, color = TextMuted)
                    }
                }
            }
        }
        if (family.role == "owner") {
            Subheading("Shared with this family")
            val consented = members.filter { it.sharingEnabled }
            if (consented.isEmpty()) EmptyMessage("No member currently shares a location.")
            consented.forEach { member ->
                val loc = locationMap[member.uid]
                Card(colors = CardDefaults.cardColors(containerColor = Panel)) {
                    Column(Modifier.fillMaxWidth().padding(13.dp)) {
                        Text(member.name, fontWeight = FontWeight.Bold)
                        Text(if (loc == null) "Waiting for member to share"
                        else String.format(Locale.US, "%.5f, %.5f  ±%.0f m",
                            loc.lat, loc.lng, loc.accuracy),
                            style = MaterialTheme.typography.bodySmall, color = TextMuted)
                        if (loc != null) {
                            TextButton(onClick = {
                                startActivity(Intent(Intent.ACTION_VIEW,
                                    android.net.Uri.parse("https://www.google.com/maps?q=" +
                                        loc.lat + "," + loc.lng)))
                            }) { Text("View on map ↗") }
                        }
                    }
                }
            }
        }
        HorizontalDivider(color = Color(0xFF374736))
        Subheading("SOS request")
        Text("This message reaches your family dashboard. It does not call emergency services.",
            color = TextMuted, style = MaterialTheme.typography.bodySmall)
        OutlinedTextField(message, onValueChange = { message = it.take(400) },
            label = { Text("Message") }, modifier = Modifier.fillMaxWidth(), maxLines = 3)
        Button(onClick = { sendSOS(message); message = "" }, enabled = !loading,
            colors = ButtonDefaults.buttonColors(
                containerColor = Color(0xFFAA515A), contentColor = Ink
            )) { Text("Send SOS to family") }
        if (family.role == "owner") {
            Subheading("SOS inbox")
            if (sosEntries.isEmpty()) EmptyMessage("No SOS reports.")
            sosEntries.forEach { event ->
                Card(colors = CardDefaults.cardColors(containerColor = Panel)) {
                    Column(Modifier.fillMaxWidth().padding(15.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("SOS · " + event.status.uppercase(Locale.US),
                            fontWeight = FontWeight.Bold,
                            color = if (event.status == "active") Color(0xFFFFAEB7) else Lime)
                        Text(event.message)
                        if (event.status == "active") {
                            TextButton(onClick = {
                                perform { done -> familyRepo.resolveSOS(family.id, event.id, done) }
                            }) { Text("Mark resolved") }
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun AccountTab(user: FirebaseUser) {
        SectionTitle("Your account", "Identity and privacy settings.")
        Card(colors = CardDefaults.cardColors(containerColor = Panel)) {
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(11.dp)) {
                Text("Signed in as", color = TextMuted)
                Text(user.email ?: user.phoneNumber ?: "Member", fontWeight = FontWeight.Bold)
                Text("Email verified: " + if (user.isEmailVerified) "Yes" else "No",
                    style = MaterialTheme.typography.bodySmall)
                Text("User ID: " + user.uid,
                    style = MaterialTheme.typography.labelSmall, color = TextMuted)
                OutlinedButton(onClick = ::signOut) { Text("Sign out") }
            }
        }
        EmptyMessage("Privacy: location can only be published when you tap Share. " +
            "Uninstalling the app and removing permissions remain under your control.")
    }

    override fun onDestroy() {
        firebaseAuth.removeAuthStateListener(authListener)
        detachAll()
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
        Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 26.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(
                Modifier.size(46.dp).background(Lime, RoundedCornerShape(13.dp)),
                contentAlignment = Alignment.Center
            ) {
                Text("F", color = Dark, style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Black)
            }
            Column {
                Text("Family Hubs", style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold, color = Ink)
                Text("PRIVATE FAMILY SPACE", style = MaterialTheme.typography.labelSmall,
                    color = TextMuted)
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Your family. One place.", color = Ink,
                fontWeight = FontWeight.Bold, style = MaterialTheme.typography.headlineSmall)
            Text("Create your private family group and stay in touch.",
                color = TextMuted, style = MaterialTheme.typography.bodyMedium)
        }
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = Panel)
        ) {
            Column(
                Modifier.fillMaxWidth().padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = !usePhone,
                        onClick = { usePhone = false },
                        label = { Text("Email") }
                    )
                    FilterChip(
                        selected = usePhone,
                        onClick = { usePhone = true },
                        label = { Text("Phone OTP") }
                    )
                }
                Text(if (usePhone) "Verify your phone" else "Sign in to continue",
                    style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                if (!usePhone) {
                    OutlinedTextField(
                        email, { email = it },
                        label = { Text("Email address") },
                        singleLine = true, modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        password, { password = it },
                        label = { Text("Password") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true, modifier = Modifier.fillMaxWidth()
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
                    ) { Text("Create account") }
                    TextButton(
                        onClick = { onReset(email) },
                        enabled = !loading && email.isNotBlank()
                    ) { Text("Forgot password?") }
                    HorizontalDivider(color = Color(0xFF35474B))
                    OutlinedButton(
                        onClick = onGoogle,
                        enabled = !loading,
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Continue with Google") }
                } else {
                    OutlinedTextField(
                        phone, { phone = it },
                        label = { Text("Phone number (+880...)") },
                        singleLine = true, modifier = Modifier.fillMaxWidth()
                    )
                    Button(
                        onClick = { onStartPhone(phone) },
                        enabled = !loading && phone.isNotBlank(),
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Send SMS code") }
                    if (hasPhoneCode) {
                        OutlinedTextField(
                            code, { code = it },
                            label = { Text("6-digit SMS code") },
                            singleLine = true, modifier = Modifier.fillMaxWidth()
                        )
                        Button(
                            onClick = { onVerifyPhone(code) },
                            enabled = !loading && Regex("^[0-9]{6}$").matches(code),
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("Verify code") }
                    }
                    Text("Real SMS may require Firebase billing. Never share an OTP.",
                        color = TextMuted, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        if (loading) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        if (info.isNotBlank()) {
            Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF253A35))) {
                Text(info, modifier = Modifier.fillMaxWidth().padding(14.dp), color = Ink)
            }
        }
        Text(
            "Location and device status are only shared when you choose.",
            color = TextMuted, style = MaterialTheme.typography.bodySmall
        )
    }
}

@Composable
private fun SectionTitle(title: String, description: String) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(title, color = Ink, fontWeight = FontWeight.Black,
            style = MaterialTheme.typography.headlineMedium)
        Text(description, color = TextMuted, style = MaterialTheme.typography.bodySmall)
    }
}
@Composable
private fun Subheading(text: String) {
    Text(text, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = Ink)
}
@Composable
private fun EmptyMessage(text: String) {
    Card(colors = CardDefaults.cardColors(containerColor = Panel)) {
        Text(text, Modifier.fillMaxWidth().padding(18.dp),
            style = MaterialTheme.typography.bodyMedium, color = TextMuted)
    }
}
@Composable
private fun MetricCard(title: String, value: String, modifier: Modifier = Modifier) {
    Card(modifier = modifier, colors = CardDefaults.cardColors(containerColor = Panel)) {
        Column(Modifier.padding(17.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
            Text(title, color = TextMuted, style = MaterialTheme.typography.bodySmall)
            Text(value, color = Lime, fontWeight = FontWeight.Black,
                style = MaterialTheme.typography.headlineLarge)
        }
    }
}
@Composable
private fun SelectionCard(text: String) {
    Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF263C22))) {
        Text(text, Modifier.fillMaxWidth().padding(15.dp), color = Lime,
            style = MaterialTheme.typography.bodyMedium)
    }
}
