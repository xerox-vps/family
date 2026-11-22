package com.familyhubs.app

import android.Manifest
import android.app.AppOpsManager
import android.app.usage.UsageStatsManager
import android.os.Process
import android.provider.Settings
import android.graphics.Bitmap
import android.graphics.BitmapFactory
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
import android.app.Activity
import android.media.projection.MediaProjectionManager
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import java.util.Locale
import java.io.File
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine
import org.osmdroid.config.Configuration
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker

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
    private var showUsage by mutableStateOf(false)
    private var requestContinuousLocation by mutableStateOf(false)
    private var locationServiceRevision by mutableIntStateOf(0)
    private var usageWarningsEnabled by mutableStateOf(false)
    private var warningPermissionPending = false
    private var familyListener: ListenerRegistration? = null
    private var memberListener: ListenerRegistration? = null
    private var sosListener: ListenerRegistration? = null
    private val locationListeners = mutableListOf<ListenerRegistration>()
    private val deviceListeners = mutableListOf<ListenerRegistration>()
    private val credentials by lazy { CredentialManager.create(this) }

    private val requestLocationPermission = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        val continuous = requestContinuousLocation
        requestContinuousLocation = false
        if (permissions.values.any { it }) {
            if (continuous) startLiveLocationWithConsent() else sharePositionOnce()
        } else info = "Location permission denied; nothing was shared."
    }

    private val requestLiveLocationNotification = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) requestLiveSharing()
        else info = "লাইভ লোকেশন চালু করতে দৃশ্যমান Notification অনুমতি প্রয়োজন।"
    }

    private val requestWarningNotification = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (warningPermissionPending) {
            warningPermissionPending = false
            if (granted) {
                UsageInsights.enableWarnings(this, true)
                usageWarningsEnabled = true
                info = "Usage Warning চালু হয়েছে।"
            } else info = "Notification permission ছাড়া warning চালু হবে না।"
        }
    }

    private fun setUsageWarnings(enabled: Boolean) {
        if (enabled && !UsageInsights.hasAccess(this)) {
            info = "প্রথমে নিজের ফোনে Usage Access দিতে হবে।"
            return
        }
        if (enabled && Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED) {
            warningPermissionPending = true
            requestWarningNotification.launch(Manifest.permission.POST_NOTIFICATIONS)
            return
        }
        UsageInsights.enableWarnings(this, enabled)
        usageWarningsEnabled = enabled
        if (enabled) UsageInsights.notifyIfOverLimit(this)
        info = if (enabled) "Usage Warning চালু হয়েছে।" else "Usage Warning বন্ধ।"
    }


    private var screenServiceRevision by mutableIntStateOf(0)

    private val requestScreenNotification = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) requestScreenShare()
        else info = "স্ক্রিন শেয়ার করতে দৃশ্যমান Notification অনুমতি প্রয়োজন।"
    }

    private val requestScreenConsent = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { response ->
        val family = selected
        val user = firebaseAuth.currentUser
        val approval = response.data
        if (response.resultCode != Activity.RESULT_OK || approval == null) {
            info = "স্ক্রিন শেয়ার করার অনুমতি দেওয়া হয়নি। কিছুই পাঠানো হয়নি।"
        } else if (family == null || user == null ||
            members.none { it.uid == user.uid }) {
            info = "আপনি এই Family-এর সদস্য নন।"
        } else {
            try {
                LiveScreenService.start(this, family.id, user.uid,
                    response.resultCode, approval)
                screenServiceRevision += 1
                info = "স্ক্রিন শেয়ার চালু হচ্ছে। ফোনে notification থেকে যেকোনো সময় Stop করতে পারবেন।"
            } catch (e: Exception) {
                info = "Screen Sharing চালু করা যায়নি: " +
                    (e.localizedMessage ?: "Permission unavailable")
            }
        }
    }

    private val authListener = FirebaseAuth.AuthStateListener { instance ->
        val next = instance.currentUser
        if (currentUser?.uid != next?.uid) {
            detachAll()
            currentUser = next
            if (next != null) {
                // Keep an incoming family invitation visible after login changes auth state.
                if (pendingInvite.isNotBlank()) tab = 1
                profiles.createIfMissing(next)
                watchFamilies(next)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        usageWarningsEnabled = UsageInsights.warningsEnabled(this)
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
                            pendingInvite.isNotBlank(),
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
        showUsage = false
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
            } else {
                // A member may preview only their own consented location.
                list.firstOrNull { it.uid == user.uid && it.sharingEnabled }?.let {
                    val sub = familyRepo.watchLocation(family.id, user.uid, update = { loc ->
                        if (selected?.id != family.id) return@watchLocation
                        locationMap = if (loc == null) locationMap - user.uid
                        else locationMap + (user.uid to loc)
                    }, fail = { /* Firestore enforces member-only reads */ })
                    locationListeners.add(sub)
                }
                // The member may also see their own opt-in device snapshot.
                list.firstOrNull { it.uid == user.uid && it.deviceSharingEnabled }?.let {
                    val sub = familyRepo.watchDeviceStatus(family.id, user.uid, update = { state ->
                        if (selected?.id != family.id) return@watchDeviceStatus
                        deviceMap = if (state == null) deviceMap - user.uid
                        else deviceMap + (user.uid to state)
                    }, fail = { /* private device rules enforced by Firestore */ })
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

    private fun joinFamily(
        invite: String, relationship: String, onSuccess: () -> Unit = {}
    ) {
        val user = firebaseAuth.currentUser ?: return
        loading = true
        info = ""
        familyRepo.joinFamily(user, invite.trim().lowercase(Locale.US), relationship) { result ->
            loading = false
            result.onSuccess {
                pendingInvite = ""
                tab = 1
                info = "পরিবারে যুক্ত হয়েছেন। লোকেশন শেয়ারিং বন্ধ আছে।"
                onSuccess()
            }.onFailure {
                // Keep the private invitation available for a corrected retry.
                info = it.localizedMessage ?: "পরিবারে যুক্ত হওয়া যায়নি। আবার চেষ্টা করুন।"
            }
        }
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
        val screenUid = firebaseAuth.currentUser?.uid
        if (screenUid != null && LiveScreenService.activeFamilyFor(screenUid) == selected?.id) {
            LiveScreenService.stop(this)
            screenServiceRevision += 1
        }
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
        if (LiveLocationService.isRunningFor(family.id, user.uid)) {
            LiveLocationService.stop(this)
            locationServiceRevision += 1
            info = "লাইভ লোকেশন বন্ধ হচ্ছে; সংরক্ষিত অবস্থান মুছে দেওয়া হবে।"
        } else {
            perform { done -> familyRepo.setSharing(family.id, user.uid, false, done) }
        }
    }

    private fun requestLiveSharing() {
        val user = firebaseAuth.currentUser ?: return
        val family = selected ?: return
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED) {
            requestLiveLocationNotification.launch(Manifest.permission.POST_NOTIFICATIONS)
            return
        }
        if (members.none { it.uid == user.uid }) {
            info = "প্রথমে নিজের Family membership সম্পূর্ণ করুন।"
            return
        }
        val granted = checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED ||
            checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        if (!granted) {
            requestContinuousLocation = true
            requestLocationPermission.launch(arrayOf(
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_COARSE_LOCATION
            ))
        } else startLiveLocationWithConsent()
    }

    private fun startLiveLocationWithConsent() {
        val user = firebaseAuth.currentUser ?: return
        val family = selected ?: return
        val manager = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val canUseGps = checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED &&
            manager.isProviderEnabled(LocationManager.GPS_PROVIDER)
        if (!canUseGps && !manager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) {
            info = "ফোনের Location Settings চালু করুন।"
            return
        }
        loading = true
        info = "Foreground notification-সহ লাইভ লোকেশন চালুর অনুরোধ করা হচ্ছে..."
        familyRepo.setSharing(family.id, user.uid, true) { result ->
            loading = false
            if (result.isFailure) {
                info = result.exceptionOrNull()?.localizedMessage ?: "Permission not granted"
                return@setSharing
            }
            try {
                // Call from the user's visible Activity (Android 14+ FGS restriction).
                LiveLocationService.start(this, family.id, user.uid)
                locationServiceRevision += 1
                info = "লাইভ লোকেশন চালু হচ্ছে। Notification থেকে যেকোনো সময় বন্ধ করতে পারবেন।"
            } catch (error: Exception) {
                familyRepo.setSharing(family.id, user.uid, false) { }
                info = error.localizedMessage ?: "Foreground location চালু করা যায়নি"
            }
        }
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


    private fun requestScreenShare() {
        val user = firebaseAuth.currentUser ?: return
        val family = selected ?: return
        if (members.none { it.uid == user.uid }) {
            info = "প্রথমে নিজের Family membership সম্পূর্ণ করুন।"
            return
        }
        if (LiveScreenService.activeFamilyFor(user.uid) != null) {
            info = "স্ক্রিন শেয়ার ইতিমধ্যে চালু আছে। আগে Stop করুন।"
            return
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
                PackageManager.PERMISSION_GRANTED) {
            requestScreenNotification.launch(Manifest.permission.POST_NOTIFICATIONS)
            return
        }
        try {
            val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE)
                as MediaProjectionManager
            // Always Android's visible system consent prompt; never auto-start.
            requestScreenConsent.launch(manager.createScreenCaptureIntent())
        } catch (e: Exception) {
            info = e.localizedMessage ?: "Android Screen Capture পাওয়া যাচ্ছে না।"
        }
    }

    private fun stopScreenShare() {
        val user = firebaseAuth.currentUser ?: return
        if (LiveScreenService.activeFamilyFor(user.uid) == null) return
        LiveScreenService.stop(this)
        screenServiceRevision += 1
        info = "স্ক্রিন শেয়ার বন্ধ করার অনুরোধ পাঠানো হয়েছে।"
    }

    private fun stopDeviceStatus() {
        val user = firebaseAuth.currentUser ?: return
        val family = selected ?: return
        perform { done -> familyRepo.setDeviceSharing(family.id, user.uid, false, done) }
    }

    private fun sendSOS(message: String, onSaved: () -> Unit) {
        val user = firebaseAuth.currentUser ?: return
        val family = selected ?: return
        loading = true
        info = ""
        familyRepo.createSOS(family.id, user.uid, message) { result ->
            loading = false
            result.fold(
                onSuccess = {
                    info = "SOS Family Owner-এর inbox-এ পাঠানো হয়েছে। জরুরি সেবায় কল করা হয়নি।"
                    onSaved()
                },
                onFailure = {
                    // Retain the message so the member can retry a failed SOS.
                    info = it.localizedMessage ?: "SOS পাঠানো যায়নি। আবার চেষ্টা করুন।"
                }
            )
        }
    }

    private fun signOut() {
        // Never leave a screen projection running after the member signs out.
        val uid = firebaseAuth.currentUser?.uid
        if (uid != null && LiveScreenService.activeFamilyFor(uid) != null) {
            LiveScreenService.stop(this)
            screenServiceRevision += 1
        }
        val user = firebaseAuth.currentUser
        val liveFamily = user?.uid?.let { LiveLocationService.activeFamilyFor(it) }
        fun finish() {
            firebaseAuth.signOut()
            verificationId = null
            info = "Signed out"
            lifecycleScope.launch {
                runCatching { credentials.clearCredentialState(ClearCredentialStateRequest()) }
            }
        }
        if (liveFamily != null && user != null) {
            LiveLocationService.stop(this)
            locationServiceRevision += 1
            // Revoke the actual live family, even if a different family is selected.
            familyRepo.setSharing(liveFamily, user.uid, false) { finish() }
        } else finish()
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
            Triple("সেটিংস", Icons.Rounded.MoreHoriz, 4)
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
                            selected = (tab == index || (index == 0 && tab in 2..3)) &&
                                detailMemberUid == null && !showUsage,
                            onClick = { tab = index; detailMemberUid = null; showUsage = false },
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
                    if (showUsage) {
                        AppUsageTab()
                    } else if (detail != null) {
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
        Subheading("আজকের গুরুত্বপূর্ণ অবস্থা")
        val ownSharing = members.firstOrNull {
            it.uid == firebaseAuth.currentUser?.uid
        }?.sharingEnabled == true
        Card(
            shape = RoundedCornerShape(18.dp),
            colors = CardDefaults.cardColors(containerColor = Color.White)
        ) {
            Column(Modifier.fillMaxWidth().padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(7.dp)) {
                Text("লোকেশন: " + if (ownSharing) "শেয়ারিং চালু" else "শেয়ারিং বন্ধ",
                    fontWeight = FontWeight.Bold, color = Ink)
                Text("আপনার অনুমতি ছাড়া লোকেশন শেয়ার হয় না। শেষ আপডেট লোকেশন স্ক্রিনে দেখুন।",
                    color = TextMuted, style = MaterialTheme.typography.bodySmall)
                val activeAlerts = sosEntries.count { it.status == "active" }
                Text("সক্রিয় SOS: $activeAlerts",
                    color = if (activeAlerts > 0) Color(0xFFB43742) else Lime,
                    style = MaterialTheme.typography.bodyMedium)
            }
        }
        Subheading("দ্রুত কাজ")
        ActionRow(Icons.Rounded.LocationOn, "লাইভ লোকেশন",
            "শেয়ারিং, শেষ আপডেট ও মানচিত্র প্রিভিউ") { tab = 2 }
        ActionRow(Icons.Rounded.Favorite, "SOS ও সতর্কতা",
            "জরুরি বার্তা ও ডিভাইসের অবস্থা") { tab = 3 }
        ActionRow(Icons.Rounded.MoreHoriz, "অনুমতি ও সেটিংস",
            "অ্যাপ ব্যবহার, warning এবং অ্যাকাউন্ট") { tab = 4 }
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
                Subheading("Device Board · পরিবারের ফোন")
                TextButton(onClick = { tab = 1 }) { Text("সব দেখুন") }
            }
            if (members.isEmpty()) {
                EmptyMessage("সদস্যদের তালিকা লোড হচ্ছে অথবা এখনও কেউ যুক্ত হয়নি।")
            } else members.forEach { member ->
                DeviceBoardCard(
                    member = member,
                    device = deviceMap[member.uid],
                    location = locationMap[member.uid],
                    onOpen = { detailMemberUid = member.uid },
                    onLocation = { locationMap[member.uid]?.let(::openLocationOnMap) }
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
        Subheading("পরিবারে যুক্ত হন")
        if (pendingInvite.isNotBlank()) {
            Card(colors = CardDefaults.cardColors(containerColor = GreenSoft)) {
                Text(
                    "Family Invitation পাওয়া গেছে। নিজের অ্যাকাউন্টে লগইন করার পর " +
                        "এই কোড আগেই বসানো আছে। সম্পর্ক লিখে Join নিশ্চিত করুন।",
                    Modifier.fillMaxWidth().padding(15.dp),
                    color = Ink,
                    style = MaterialTheme.typography.bodyMedium
                )
            }
        }
        OutlinedTextField(
            joinCode, onValueChange = { joinCode = it.trim().lowercase(Locale.US).take(32) },
            label = { Text("৩২ অক্ষরের ইনভাইট কোড") },
            modifier = Modifier.fillMaxWidth(), singleLine = true
        )
        OutlinedTextField(
            relationship, onValueChange = { relationship = it.take(40) },
            label = { Text("সম্পর্ক (সন্তান, বাবা, মা, ভাই-বোন...)") },
            modifier = Modifier.fillMaxWidth(), singleLine = true
        )
        Button(
            onClick = {
                joinFamily(joinCode, relationship) {
                    joinCode = ""
                    relationship = ""
                }
            },
            enabled = !loading && Regex("^[a-f0-9]{32}$").matches(joinCode),
            modifier = Modifier.fillMaxWidth()
        ) { Text("পরিবারে যুক্ত হন") }
        HorizontalDivider(color = GreenSoft)

        Subheading("Selected family")
        Text(selected?.name ?: "কোনো পরিবার নির্বাচিত নেই", color = Lime,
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
            Subheading("Device Board · Members")
            if (members.isEmpty()) EmptyMessage("No member data yet.")
            members.forEach { member ->
                DeviceBoardCard(
                    member = member,
                    device = deviceMap[member.uid],
                    location = locationMap[member.uid],
                    onOpen = { detailMemberUid = member.uid },
                    onLocation = { locationMap[member.uid]?.let(::openLocationOnMap) }
                )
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

    }

    private fun openLocationOnMap(location: FamilyLocation) {
        val mapUrl = "https://www.google.com/maps?q=" +
            location.lat + "," + location.lng
        try {
            startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(mapUrl)))
        } catch (_: Exception) {
            info = "Map app বা browser পাওয়া যায়নি।"
        }
    }

    private fun openPrivateDnsSettings() {
        try {
            val action = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P)
                "android.settings.PRIVATE_DNS_SETTINGS"
            else Settings.ACTION_WIRELESS_SETTINGS
            startActivity(Intent(action))
        } catch (_: Exception) {
            info = "এই ফোনে Private DNS settings খোলা যাচ্ছে না।"
        }
    }

    private fun hasUsageAccess(): Boolean {
        val manager = getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
        return manager.checkOpNoThrow(
            AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), packageName
        ) == AppOpsManager.MODE_ALLOWED
    }

    private fun getRecentUsage(): List<Pair<String, Long>> {
        if (!hasUsageAccess()) return emptyList()
        val manager = getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
        val now = System.currentTimeMillis()
        val from = now - 24L * 60 * 60 * 1000
        return manager.queryAndAggregateUsageStats(from, now).values
            .filter { it.totalTimeInForeground >= 60_000L }
            .sortedByDescending { it.totalTimeInForeground }
            .take(15)
            .map { it.packageName to it.totalTimeInForeground }
    }

    @Composable
    private fun LocationTab(user: FirebaseUser) {
        TextButton(onClick = { tab = 0 }) { Text("‹ হোমে ফিরুন") }
        var freshnessClock by remember { mutableLongStateOf(System.currentTimeMillis()) }
        LaunchedEffect(Unit) {
            while (true) {
                delay(30_000L)
                freshnessClock = System.currentTimeMillis()
            }
        }
        SectionTitle("লাইভ লোকেশন", "অনুমতি ছাড়া লোকেশন শেয়ার হয় না।")
        val family = selected
        if (family == null) {
            EmptyMessage("প্রথমে একটি Family তৈরি করুন অথবা Join করুন।")
            return
        }
        val mine = members.firstOrNull { it.uid == user.uid }
        val myPoint = if (mine?.sharingEnabled == true) locationMap[user.uid] else null
        Card(colors = CardDefaults.cardColors(containerColor = Panel)) {
            Column(
                Modifier.fillMaxWidth().padding(17.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Box(
                    Modifier.fillMaxWidth().height(165.dp).background(
                        GreenSoft, RoundedCornerShape(15.dp)
                    ), contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        Icon(Icons.Rounded.LocationOn,
                            contentDescription = null, modifier = Modifier.size(42.dp),
                            tint = Lime)
                        Text("লোকেশন শেয়ার করা সদস্যের তালিকা",
                            fontWeight = FontWeight.Bold, color = Ink)
                        Text("যার অনুমতি আছে, তার লোকেশন Map-এ খুলুন।",
                            style = MaterialTheme.typography.bodySmall, color = TextMuted)
                    }
                }
                Text(
                    if (mine?.sharingEnabled == true) "লোকেশন শেয়ার করার অনুমতি চালু"
                    else "আপনার লোকেশন প্রাইভেট",
                    color = if (mine?.sharingEnabled == true) Lime else TextMuted,
                    fontWeight = FontWeight.Bold
                )
                val runningLive = LiveLocationService.isRunningFor(family.id, user.uid)
                // This state bump forces a refresh after the service is requested.
                val uiRevision = locationServiceRevision
                val ageSeconds = myPoint?.updatedAt?.time?.let {
                    ((freshnessClock - it).coerceAtLeast(0L) / 1_000L)
                }
                Text(
                    when {
                        runningLive && ageSeconds != null && ageSeconds <= 120L ->
                            "Live sharing চলছে · সর্বশেষ আপডেট ${ageSeconds} সেকেন্ড আগে"
                        runningLive ->
                            "Live service চালু · নতুন GPS fix-এর অপেক্ষায়"
                        mine?.sharingEnabled == true -> "আগের লোকেশন শেয়ার করা আছে"
                        else -> "Live sharing বন্ধ"
                    },
                    color = if (runningLive) Lime else TextMuted,
                    style = MaterialTheme.typography.bodySmall
                )
                if (myPoint != null) {
                    Text(
                        String.format(
                            Locale.US, "সর্বশেষ: %.5f, %.5f · নির্ভুলতা ±%.0f মিটার",
                            myPoint.lat, myPoint.lng, myPoint.accuracy
                        ),
                        color = TextMuted, style = MaterialTheme.typography.bodySmall
                    )
                }
                if (runningLive) {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = GreenSoft),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(15.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(9.dp)
                        ) {
                            Icon(Icons.Rounded.CheckCircle, contentDescription = null,
                                tint = Lime)
                            Text("লাইভ লোকেশন চলছে", color = Ink,
                                fontWeight = FontWeight.Bold)
                        }
                    }
                } else {
                    Button(
                        onClick = ::requestLiveSharing,
                        enabled = !loading && mine != null,
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("লাইভ লোকেশন চালু করুন") }
                    OutlinedButton(
                        onClick = ::requestShareOnce,
                        enabled = !loading && mine != null,
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("লোকেশন একবার শেয়ার করুন") }
                }
                if (mine?.sharingEnabled == true) {
                    OutlinedButton(
                        onClick = ::stopSharing, enabled = !loading,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(if (runningLive) "লাইভ বন্ধ করুন ও লোকেশন মুছুন"
                            else "লোকেশন শেয়ার বন্ধ করুন")
                    }
                }
                Text(
                    "Live sharing শুধু আপনার হাতে চালু হয়; চলার সময় Android-এ স্থায়ী notification " +
                        "থাকবে। Notification থেকে Stop করা যায়। Location বন্ধ করলে সর্বশেষ অবস্থান মুছে যাবে।",
                    style = MaterialTheme.typography.bodySmall, color = TextMuted
                )
            }
        }
        if (family.role == "owner") {
            var previewMemberId by remember(family.id) { mutableStateOf<String?>(null) }
            Subheading("শেয়ার করা লোকেশন")
            val visible = members.filter { it.sharingEnabled }
            if (visible.isEmpty()) EmptyMessage("কোনো সদস্য এখন লোকেশন শেয়ার করছেন না।")
            visible.forEach { member ->
                val point = locationMap[member.uid]
                Card(colors = CardDefaults.cardColors(containerColor = Panel)) {
                    Column(Modifier.fillMaxWidth().padding(15.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(member.name, fontWeight = FontWeight.Bold, color = Ink)
                        Text(
                            if (point == null) "লোকেশনের আপডেটের অপেক্ষায়"
                            else String.format(
                                Locale.US, "%.5f, %.5f (±%.0f m) · %s",
                                point.lat, point.lng, point.accuracy,
                                if (point.updatedAt != null &&
                                    freshnessClock - point.updatedAt.time <= 120_000L
                                ) "সাম্প্রতিক" else "পুরোনো লোকেশন"
                            ),
                            color = TextMuted, style = MaterialTheme.typography.bodySmall
                        )
                        if (point != null) {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(onClick = { openLocationOnMap(point) }) {
                                    Icon(Icons.Rounded.OpenInNew,
                                        contentDescription = null, modifier = Modifier.size(17.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("বড় Map")
                                }
                                OutlinedButton(onClick = {
                                    previewMemberId = if (previewMemberId == member.uid)
                                        null else member.uid
                                }) { Text(if (previewMemberId == member.uid) "Preview বন্ধ"
                                    else "Map Preview") }
                            }
                            if (previewMemberId == member.uid) {
                                Text("Map Preview চালু করলে শেয়ার করা স্থানাঙ্ক " +
                                    "OpenStreetMap-এ পাঠানো হবে।",
                                    color = TextMuted,
                                    style = MaterialTheme.typography.bodySmall)
                                ConsentMapPreview(point)
                                OutlinedButton(onClick = { openLocationOnMap(point) }) {
                                    Text("ব্রাউজারে বড় Map খুলুন")
                                }
                            }
                        }
                    }
                }
            }
        } else {
            val ownPoint = myPoint
            if (ownPoint == null) {
                EmptyMessage("আপনি চাইলে Location Share করতে পারেন। তখন নিজের Map Preview-ও দেখতে পারবেন।")
            } else {
                var showOwnMap by remember(family.id) { mutableStateOf(false) }
                Card(colors = CardDefaults.cardColors(containerColor = Panel)) {
                    Column(Modifier.fillMaxWidth().padding(15.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("আমার শেয়ার করা লোকেশন", color = Ink,
                            fontWeight = FontWeight.Bold)
                        Text(
                            if (ownPoint.updatedAt != null &&
                                freshnessClock - ownPoint.updatedAt.time <= 120_000L
                            ) "সাম্প্রতিক লোকেশন" else "পুরোনো লোকেশন",
                            color = TextMuted,
                            style = MaterialTheme.typography.bodySmall
                        )
                        OutlinedButton(onClick = { showOwnMap = !showOwnMap }) {
                            Text(if (showOwnMap) "Map বন্ধ" else "নিজের Map Preview")
                        }
                        if (showOwnMap) {
                            Text("Preview চালু করলে OpenStreetMap স্থানাঙ্ক পাবে।",
                                color = TextMuted,
                                style = MaterialTheme.typography.bodySmall)
                            ConsentMapPreview(ownPoint)
                            OutlinedButton(onClick = { openLocationOnMap(ownPoint) }) {
                                Text("ব্রাউজারে বড় Map খুলুন")
                            }
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun MemberDetailTab(member: FamilyMember, user: FirebaseUser) {
        TextButton(onClick = { detailMemberUid = null }) {
            Icon(Icons.Rounded.ArrowBack, contentDescription = null)
            Spacer(Modifier.width(5.dp))
            Text("সদস্য তালিকায় ফিরে যান")
        }
        Card(colors = CardDefaults.cardColors(containerColor = Panel)) {
            Column(Modifier.fillMaxWidth().padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(Modifier.size(66.dp).background(GreenSoft, CircleShape),
                    contentAlignment = Alignment.Center) {
                    Text(member.name.take(1).uppercase(Locale.getDefault()),
                        color = Lime, fontWeight = FontWeight.Black,
                        style = MaterialTheme.typography.headlineMedium)
                }
                Text(member.name, fontWeight = FontWeight.Bold,
                    style = MaterialTheme.typography.headlineSmall, color = Ink)
                Text(member.relationship + " · " + member.role +
                    if (member.uid == user.uid) " · আপনি" else "",
                    color = TextMuted)
                HorizontalDivider(color = GreenSoft)
                Text(if (member.sharingEnabled) "লোকেশন: সম্মতিতে শেয়ার করা"
                    else "লোকেশন: প্রাইভেট", color = Lime)
                Text(if (member.deviceSharingEnabled) "ডিভাইস স্ট্যাটাস: শেয়ার করা"
                    else "ডিভাইস স্ট্যাটাস: প্রাইভেট", color = Lime)
                val status = deviceMap[member.uid]
                if (status != null) {
                    Text("ব্যাটারি: " + status.battery + "%", color = Ink)
                    Text("ডিভাইস: " + status.model,
                        color = TextMuted, style = MaterialTheme.typography.bodySmall)
                }
                val loc = locationMap[member.uid]
                if (loc != null) {
                    Button(onClick = { openLocationOnMap(loc) },
                        modifier = Modifier.fillMaxWidth()) {
                        Icon(Icons.Rounded.LocationOn, contentDescription = null)
                        Spacer(Modifier.width(5.dp))
                        Text("অনুমোদিত লোকেশন দেখুন")
                    }
                }
            }
        }

        val familyId = selected?.id
        if (selected?.role == "owner" && familyId != null) {
            var showLive by remember(familyId, member.uid) { mutableStateOf(false) }
            OutlinedButton(
                onClick = { showLive = !showLive }, modifier = Modifier.fillMaxWidth()
            ) {
                Text(if (showLive) "লাইভ স্ক্রিন দেখা বন্ধ করুন"
                    else "সদস্যের লাইভ স্ক্রিন দেখুন")
            }
            if (showLive) {
                OwnerLiveScreenPreview(familyId, member.uid)
            }
        }
        EmptyMessage("লোকেশন, স্ক্রিন বা ডিভাইসের অনুমতি সদস্য নিজে নিয়ন্ত্রণ করেন।")
    }

    @Composable
    private fun SafetyTab(user: FirebaseUser) {
        TextButton(onClick = { tab = 0 }) { Text("‹ হোমে ফিরুন") }
        var message by remember { mutableStateOf("") }
        SectionTitle("নিরাপত্তা ও সুরক্ষা", "SOS ও ডিভাইস স্ট্যাটাস একই জায়গায়।")
        val family = selected
        if (family == null) {
            EmptyMessage("সুরক্ষার ফিচার ব্যবহারের আগে পরিবার নির্বাচন করুন।")
            return
        }
        val mine = members.firstOrNull { it.uid == user.uid }
        Card(colors = CardDefaults.cardColors(containerColor = GreenSoft)) {
            Column(Modifier.fillMaxWidth().padding(17.dp),
                verticalArrangement = Arrangement.spacedBy(7.dp),
                horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(Icons.Rounded.VerifiedUser, contentDescription = null,
                    modifier = Modifier.size(40.dp), tint = Lime)
                Text("আপনার নিরাপত্তা আপনার নিয়ন্ত্রণে",
                    color = Ink, fontWeight = FontWeight.Bold)
                Text("সম্মতি ছাড়া কাউকে ট্র্যাক করা হয় না।",
                    style = MaterialTheme.typography.bodySmall, color = TextMuted)
            }
        }
        Card(colors = CardDefaults.cardColors(containerColor = Panel)) {
            Column(Modifier.fillMaxWidth().padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("ডিভাইস ও ব্যাটারি", fontWeight = FontWeight.Bold, color = Ink)
                Text("একবারের Device Status শেয়ার করা যায়। Background collection নেই।",
                    style = MaterialTheme.typography.bodySmall, color = TextMuted)
                Button(onClick = ::publishDeviceStatus,
                    enabled = !loading && mine != null,
                    modifier = Modifier.fillMaxWidth()) {
                    Text("ডিভাইস স্ট্যাটাস শেয়ার")
                }
                if (mine?.deviceSharingEnabled == true) {
                    OutlinedButton(onClick = ::stopDeviceStatus,
                        enabled = !loading, modifier = Modifier.fillMaxWidth()) {
                        Text("শেয়ার বন্ধ করুন")
                    }
                }
            }
        }
        Card(colors = CardDefaults.cardColors(containerColor = Panel)) {
            Column(Modifier.fillMaxWidth().padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(11.dp)) {
                Text("Live Screen Sharing", color = Ink,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold)
                Text(
                    "আপনি নিজে শুরু করলে Android-এর Screen Capture অনুমতি চাইবে। " +
                    "চালু থাকা অবস্থায় notification থাকবে এবং Family Owner " +
                    "ওয়েব Device Board থেকে দেখতে পারবেন। স্ক্রিনের ফ্রেম RAM-এ " +
                    "সর্বোচ্চ ৫ সেকেন্ড থাকে। এটি remote control নয়।",
                    color = TextMuted, style = MaterialTheme.typography.bodySmall
                )
                val revision = screenServiceRevision
                val sharing = LiveScreenService.isSharing(family.id, user.uid)
                if (sharing) {
                    Text("আপনার স্ক্রিন এখন শেয়ার হচ্ছে", color = Lime,
                        fontWeight = FontWeight.Bold)
                    OutlinedButton(
                        onClick = ::stopScreenShare, modifier = Modifier.fillMaxWidth()
                    ) { Text("স্ক্রিন শেয়ার বন্ধ করুন") }
                } else {
                    Button(
                        onClick = ::requestScreenShare,
                        enabled = !loading && mine != null &&
                            LiveScreenService.activeFamilyFor(user.uid) == null,
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("নিজের স্ক্রিন শেয়ার করুন") }
                }
                Text("স্ক্রিন শেয়ার স্বয়ংক্রিয়ভাবে চালু হয় না।",
                    color = TextMuted, style = MaterialTheme.typography.labelSmall)
            }
        }

        if (family.role == "owner") {
            Subheading("সম্মতিতে শেয়ার করা ডিভাইস")
            val visible = members.filter { it.deviceSharingEnabled }
            if (visible.isEmpty()) EmptyMessage("কেউ ডিভাইস স্ট্যাটাস শেয়ার করেননি।")
            visible.forEach { member ->
                val status = deviceMap[member.uid]
                Card(colors = CardDefaults.cardColors(containerColor = Panel)) {
                    Column(Modifier.fillMaxWidth().padding(14.dp)) {
                        Text(member.name, color = Ink, fontWeight = FontWeight.Bold)
                        Text(
                            if (status == null) "ডিভাইস আপডেটের অপেক্ষায়"
                            else status.model + " · " + status.battery + "% · " +
                                if (status.charging) "চার্জ হচ্ছে" else "চার্জ হচ্ছে না",
                            color = TextMuted, style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
            }
        }
        Card(colors = CardDefaults.cardColors(containerColor = Panel)) {
            Column(Modifier.fillMaxWidth().padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(9.dp)) {
                Text("Android Private DNS", fontWeight = FontWeight.Bold, color = Ink)
                Text("ফোনের নিজের Private DNS সেটিংস খুলবে। DNS সুরক্ষা অটো চালু হয় না।",
                    color = TextMuted, style = MaterialTheme.typography.bodySmall)
                OutlinedButton(onClick = ::openPrivateDnsSettings,
                    modifier = Modifier.fillMaxWidth()) { Text("Private DNS Settings খুলুন") }
                HorizontalDivider()
                Text("Geofencing ও DNS Filtering",
                    fontWeight = FontWeight.Bold, color = Ink)
                Text("Geofencing ও DNS Filtering এখনো নেই। উপরের Screen Sharing " +
                    "শুধু সদস্যের অনুমতিতে চলে, remote control নয়।",
                    color = TextMuted, style = MaterialTheme.typography.bodySmall)
            }
        }
        Card(colors = CardDefaults.cardColors(containerColor = Panel)) {
            Column(Modifier.fillMaxWidth().padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(11.dp)) {
                Text("জরুরি SOS", style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold, color = Color(0xFFBA3041))
                Text("Family Owner-এর SOS inbox-এ বার্তা যাবে। জরুরি সেবায় কল করবে না।",
                    color = TextMuted, style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(
                    message, onValueChange = { message = it.take(400) },
                    label = { Text("আপনার বার্তা") },
                    modifier = Modifier.fillMaxWidth(), maxLines = 3
                )
                Button(onClick = {
                    val submitted = message
                    sendSOS(submitted) {
                        // Never clear a newer draft or a failed SOS.
                        if (message == submitted) message = ""
                    }
                },
                    enabled = !loading,
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color(0xFFC63846), contentColor = Color.White
                    )
                ) { Text("SOS পাঠান") }
            }
        }
        if (family.role == "owner") {
            Subheading("SOS Inbox")
            if (sosEntries.isEmpty()) EmptyMessage("কোনো SOS রিপোর্ট নেই।")
            sosEntries.forEach { event ->
                Card(colors = CardDefaults.cardColors(containerColor = Panel)) {
                    Column(Modifier.fillMaxWidth().padding(15.dp),
                        verticalArrangement = Arrangement.spacedBy(7.dp)) {
                        Text("SOS · " + event.status.uppercase(Locale.US),
                            fontWeight = FontWeight.Bold,
                            color = if (event.status == "active")
                                Color(0xFFC63846) else Lime)
                        Text(event.message, color = Ink)
                        if (event.status == "active") {
                            TextButton(onClick = {
                                perform { done ->
                                    familyRepo.resolveSOS(family.id, event.id, done)
                                }
                            }) { Text("সমাধান হয়েছে") }
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun MoreTab(user: FirebaseUser) {
        SectionTitle("পরিবার ও প্রশাসন", "আপনার অ্যাকাউন্ট এবং সেটিংস।")
        ActionRow(Icons.Rounded.People, "পরিবার পরিচালনা",
            "পরিবার তৈরি, সদস্য ও ইনভাইট") { tab = 1 }
        ActionRow(Icons.Rounded.BarChart, "অ্যাপ ব্যবহার",
            "এই ফোনের নিজস্ব usage report, আলাদা অনুমতি লাগবে") {
            showUsage = true
        }
        ActionRow(Icons.Rounded.LocationOn, "লোকেশন ও সম্মতি",
            "লোকেশন শেয়ার বা বন্ধ করুন") { tab = 2 }
        ActionRow(Icons.Rounded.Favorite, "SOS ও নিরাপত্তা",
            "জরুরি বার্তা ও সদস্যের সম্মতিতে ডিভাইস অবস্থা") { tab = 3 }
        ActionRow(Icons.Rounded.Security, "Private DNS সেটিংস",
            "ফোনের নিজস্ব নিরাপত্তা সেটিংস") { openPrivateDnsSettings() }
        FeatureRoadmapCard()
        AccountTab(user)
    }

    @Composable
    private fun AppUsageTab() {
        var refresh by remember { mutableIntStateOf(0) }
        var countRefresh by remember { mutableIntStateOf(0) }
        var limit by remember { mutableIntStateOf(UsageInsights.limitMinutes(this@MainActivity)) }
        val allowed = remember(refresh) { UsageInsights.hasAccess(this@MainActivity) }
        val usage = remember(refresh, allowed) {
            if (allowed) UsageInsights.usageMinutesToday(this@MainActivity) else emptyMap()
        }
        TextButton(onClick = { showUsage = false }) {
            Icon(Icons.Rounded.ArrowBack, contentDescription = null)
            Spacer(Modifier.width(5.dp))
            Text("সেটিংসে ফিরে যান")
        }
        SectionTitle("সোশ্যাল অ্যাপ ব্যবহার", "TikTok · Instagram · Facebook · YouTube")
        Text(
            "এই ফোনের আজকের ব্যবহার, Family Owner-কে পাঠানো হয় না। " +
                "Android Usage Access দিয়ে Reel/Shorts সংখ্যা জানা যায় না। " +
                "নিচে ম্যানুয়ালি সংখ্যা যোগ করা যাবে।",
            color = TextMuted, style = MaterialTheme.typography.bodySmall
        )
        if (!allowed) {
            EmptyMessage("Usage Access অনুমতি ছাড়া অ্যাপ ব্যবহারের সময় পড়া হবে না।")
            Button(onClick = {
                try {
                    startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
                } catch (_: Exception) {
                    info = "Usage Access Settings খোলা যায়নি।"
                }
            }, modifier = Modifier.fillMaxWidth()) {
                Text("Usage Access Settings খুলুন")
            }
            OutlinedButton(onClick = { refresh += 1 },
                modifier = Modifier.fillMaxWidth()) { Text("অনুমতি পরীক্ষা করুন") }
        } else {
            OutlinedButton(onClick = { refresh += 1 },
                modifier = Modifier.fillMaxWidth()) { Text("আজকের ব্যবহার রিফ্রেশ") }
            UsageInsights.platforms.forEach { platform ->
                val minutes = usage[platform.id] ?: 0L
                val count = remember(countRefresh, platform.id) {
                    UsageInsights.manualClipCount(this@MainActivity, platform)
                }
                Card(colors = CardDefaults.cardColors(containerColor = Panel)) {
                    Column(Modifier.fillMaxWidth().padding(15.dp),
                        verticalArrangement = Arrangement.spacedBy(9.dp)) {
                        Row(Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(platform.title, color = Ink, fontWeight = FontWeight.Bold)
                            Text(minutes.toString() + " মিনিট",
                                color = if (minutes >= limit) Color(0xFFB66B25) else Lime,
                                fontWeight = FontWeight.Bold)
                        }
                        LinearProgressIndicator(
                            progress = { (minutes.toFloat() / limit).coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth(),
                            color = if (minutes >= limit) Color(0xFFB66B25) else Lime,
                            trackColor = GreenSoft
                        )
                        Row(Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween) {
                            Column(Modifier.weight(1f)) {
                                Text(platform.clipType + ": " + count + " (ম্যানুয়াল)",
                                    color = Ink, fontWeight = FontWeight.Medium)
                                Text("স্বয়ংক্রিয় count নয়",
                                    color = TextMuted,
                                    style = MaterialTheme.typography.labelSmall)
                            }
                            OutlinedButton(onClick = {
                                UsageInsights.incrementManualClip(this@MainActivity, platform)
                                countRefresh += 1
                            }) { Text("+ ১") }
                        }
                    }
                }
            }
        }
        Card(colors = CardDefaults.cardColors(containerColor = GreenSoft)) {
            Column(Modifier.fillMaxWidth().padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("নিজের ফোনে Usage Warning",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold, color = Ink)
                Text(
                    "সময়সীমা অতিক্রম করলে opt-in notification আসবে। Android প্রতি ১৫ মিনিট " +
                        "বা তার বেশি ব্যবধানে পরীক্ষা করে। ব্যাটারি সেভিংয়ে দেরি হতে পারে।",
                    color = TextMuted, style = MaterialTheme.typography.bodySmall
                )
                Row(Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically) {
                    Text("Warning চালু", color = Ink)
                    Switch(checked = usageWarningsEnabled,
                        onCheckedChange = { setUsageWarnings(it) })
                }
                Text("দৈনিক সময়সীমা: " + limit + " মিনিট", color = Ink)
                Row(Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    listOf(30, 60, 90, 120).forEach { value ->
                        FilterChip(
                            selected = value == limit,
                            onClick = {
                                limit = value
                                UsageInsights.setLimitMinutes(this@MainActivity, value)
                            },
                            label = { Text(value.toString() + "মি.") }
                        )
                    }
                }
                OutlinedButton(
                    enabled = allowed && usageWarningsEnabled,
                    modifier = Modifier.fillMaxWidth(),
                    onClick = {
                        try {
                            val sent = UsageInsights.sendTestWarning(this@MainActivity)
                            info = if (sent) "টেস্ট Notification পাঠানো হয়েছে। ফোনের Notification Panel দেখুন।"
                                else "Usage Access অথবা Notification permission চালু নেই।"
                        } catch (error: Exception) {
                            info = error.localizedMessage ?: "টেস্ট Notification পাঠানো যায়নি।"
                        }
                    }
                ) { Text("টেস্ট Warning পাঠান") }
                Text("সীমা ছাড়ালে প্রতি অ্যাপে দিনে একবার local warning; কোনো Firebase upload নয়।",
                    color = TextMuted, style = MaterialTheme.typography.labelSmall)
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
    invited: Boolean,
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
            .padding(horizontal = 17.dp, vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(17.dp)
    ) {
        Column(
            Modifier.fillMaxWidth().background(
                GreenDark, RoundedCornerShape(22.dp)
            ).padding(horizontal = 24.dp, vertical = 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(Modifier.size(63.dp).background(Color.White, RoundedCornerShape(18.dp)),
                contentAlignment = Alignment.Center) {
                Icon(Icons.Rounded.People, contentDescription = null,
                    tint = GreenDark, modifier = Modifier.size(39.dp))
            }
            Text("Family Hub", style = MaterialTheme.typography.headlineMedium,
                color = Color.White, fontWeight = FontWeight.Bold)
            Text("পরিবারের নিরাপত্তা ও যোগাযোগ",
                color = Color(0xFFD0F2E0), style = MaterialTheme.typography.bodyMedium)
            Text("আপনার পরিবার, এক জায়গায়",
                color = Color.White, style = MaterialTheme.typography.bodySmall)
        }
        if (invited) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = GreenSoft)
            ) {
                Text(
                    "Family Invitation পাওয়া গেছে। নিজের অ্যাকাউন্টে লগইন " +
                        "বা রেজিস্টার করুন। তারপর Join Family নিশ্চিত করবেন।",
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    color = Ink, style = MaterialTheme.typography.bodyMedium
                )
            }
        }
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = Panel)
        ) {
            Column(
                Modifier.fillMaxWidth().padding(19.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text("আপনার অ্যাকাউন্টে লগইন করুন",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold, color = Ink)
                Text("পরিবারের সব তথ্য একটি অ্যাকাউন্টে।",
                    color = TextMuted, style = MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = !usePhone,
                        onClick = { usePhone = false },
                        label = { Text("ইমেইল") }
                    )
                    FilterChip(
                        selected = usePhone,
                        onClick = { usePhone = true },
                        label = { Text("ফোন OTP") }
                    )
                }
                if (!usePhone) {
                    OutlinedTextField(
                        email, { email = it.trim().take(120) },
                        label = { Text("ইমেইল") },
                        singleLine = true, modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        password, { password = it },
                        label = { Text("পাসওয়ার্ড") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true, modifier = Modifier.fillMaxWidth()
                    )
                    Button(
                        onClick = { onLogin(email, password) },
                        enabled = !loading && email.isNotBlank() && password.isNotBlank(),
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("লগইন") }
                    OutlinedButton(
                        onClick = { onRegister(email, password) },
                        enabled = !loading && email.isNotBlank() && password.length >= 6,
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("নতুন অ্যাকাউন্ট তৈরি করুন") }
                    TextButton(
                        onClick = { onReset(email) },
                        enabled = !loading && email.isNotBlank()
                    ) { Text("পাসওয়ার্ড ভুলে গেছেন?") }
                    HorizontalDivider(color = GreenSoft)
                    OutlinedButton(
                        onClick = onGoogle, enabled = !loading,
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Google দিয়ে লগইন করুন") }
                } else {
                    OutlinedTextField(
                        phone, { phone = it },
                        label = { Text("ফোন নম্বর (+880...)") },
                        singleLine = true, modifier = Modifier.fillMaxWidth()
                    )
                    Button(
                        onClick = { onStartPhone(phone) },
                        enabled = !loading && phone.isNotBlank(),
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("OTP পাঠান") }
                    if (hasPhoneCode) {
                        OutlinedTextField(
                            code, { code = it.take(6) },
                            label = { Text("৬ সংখ্যার OTP") },
                            singleLine = true, modifier = Modifier.fillMaxWidth()
                        )
                        Button(
                            onClick = { onVerifyPhone(code) },
                            enabled = !loading && Regex("^[0-9]{6}$").matches(code),
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("OTP যাচাই করুন") }
                    }
                    Text("বাস্তব SMS-এর জন্য Firebase billing প্রয়োজন হতে পারে।",
                        color = TextMuted, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        if (loading) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        if (info.isNotBlank()) {
            Card(colors = CardDefaults.cardColors(containerColor = GreenSoft)) {
                Text(info, modifier = Modifier.fillMaxWidth().padding(14.dp), color = Ink)
            }
        }
        Text("শুধু অনুমতি দেওয়া তথ্যই পরিবারের সাথে শেয়ার করা হয়।",
            modifier = Modifier.fillMaxWidth(), color = TextMuted,
            style = MaterialTheme.typography.bodySmall, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
    }
}


@Composable
private fun ConsentMapPreview(point: FamilyLocation) {
    // No WebView/iframe: render tiles in a native Android MapView.
    // A map is created only after the member or viewer taps Preview.
    val lat = point.lat.coerceIn(-90.0, 90.0)
    val lng = point.lng.coerceIn(-180.0, 180.0)
    val coords = lat to lng
    Box(
        modifier = Modifier.fillMaxWidth().height(300.dp)
            .background(GreenSoft, RoundedCornerShape(12.dp))
    ) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { context ->
                Configuration.getInstance().apply {
                    // OSM tile servers require a stable, identifiable User-Agent.
                    userAgentValue = "FamilyHubAndroid/0.4.1 (https://app.xeroxhub.site)"
                    osmdroidBasePath = File(context.cacheDir, "familyhub-osm")
                    osmdroidTileCache = File(context.cacheDir, "familyhub-osm/tiles")
                }
                MapView(context).apply {
                    setTileSource(TileSourceFactory.MAPNIK)
                    setMultiTouchControls(true)
                    controller.setZoom(16.0)
                    controller.setCenter(GeoPoint(lat, lng))
                    overlays.add(Marker(this).apply {
                        position = GeoPoint(lat, lng)
                        title = "অনুমতিসহ শেয়ার করা অবস্থান"
                        setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
                    })
                    tag = coords
                    onResume()
                }
            },
            update = { map ->
                // Keep zoom/panning stable unless Firestore supplies new coordinates.
                if (map.tag != coords) {
                    map.overlays.filterIsInstance<Marker>().firstOrNull()?.position =
                        GeoPoint(lat, lng)
                    map.controller.animateTo(GeoPoint(lat, lng))
                    map.tag = coords
                    map.invalidate()
                }
            },
            onRelease = { map ->
                map.onPause()
                map.onDetach()
            }
        )
        Text(
            "© OpenStreetMap contributors",
            color = Ink,
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.align(Alignment.BottomEnd)
                .padding(7.dp)
                .background(Color.White.copy(alpha = 0.95f), RoundedCornerShape(5.dp))
                .padding(horizontal = 6.dp, vertical = 3.dp)
        )
    }
    Text(
        "Map লোড হতে ইন্টারনেট প্রয়োজন। খালি থাকলে নিচের বড় Map বাটন ব্যবহার করুন।",
        color = TextMuted, style = MaterialTheme.typography.bodySmall
    )
}


/**
 * A schematic device status board, not a remote screenshot.
 * Battery, model and GPS come only from opted-in Firestore snapshots.
 * Consented Android MediaProjection runs separately with a foreground
 * notification, explicit system approval and Stop controls.
 */
@Composable
private fun DeviceBoardCard(
    member: FamilyMember,
    device: FamilyDeviceStatus?,
    location: FamilyLocation?,
    onOpen: () -> Unit,
    onLocation: () -> Unit
) {
    val approvedDevice = if (member.deviceSharingEnabled) device else null
    val approvedLocation = if (member.sharingEnabled) location else null
    val recentDevice = approvedDevice?.updatedAt?.let {
        System.currentTimeMillis() - it.time in 0L..120_000L
    } ?: false
    val recentLocation = approvedLocation?.updatedAt?.let {
        System.currentTimeMillis() - it.time in 0L..120_000L
    } ?: false
    val battery = approvedDevice?.battery?.takeIf { it in 0..100 }
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(21.dp),
        colors = CardDefaults.cardColors(containerColor = Panel),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
    ) {
        Column(
            Modifier.fillMaxWidth().padding(15.dp),
            verticalArrangement = Arrangement.spacedBy(13.dp)
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(43.dp).background(GreenSoft, RoundedCornerShape(13.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        member.name.take(1).uppercase(Locale.getDefault()),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = Lime
                    )
                }
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(member.name, color = Ink, fontWeight = FontWeight.Bold)
                    Text(member.relationship, color = TextMuted,
                        style = MaterialTheme.typography.labelSmall)
                }
                Text(
                    when {
                        !member.deviceSharingEnabled -> "প্রাইভেট"
                        recentDevice -> "সাম্প্রতিক"
                        else -> "পুরোনো/অজানা"
                    },
                    color = if (recentDevice) Lime else TextMuted,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold
                )
            }
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(13.dp)
            ) {
                DevicePhonePreview(battery, recentLocation, member.sharingEnabled)
                Column(
                    Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(9.dp)
                ) {
                    Text(
                        approvedDevice?.model ?: "Android ফোন",
                        fontWeight = FontWeight.Bold,
                        style = MaterialTheme.typography.bodyMedium,
                        color = Ink
                    )
                    Text("Battery: " + (battery?.toString()?.plus("%") ?: "শেয়ার হয়নি"),
                        color = TextMuted, style = MaterialTheme.typography.bodySmall)
                    Text(
                        "Charging: " + if (approvedDevice == null) "—"
                            else if (approvedDevice.charging) "হ্যাঁ" else "না",
                        color = TextMuted, style = MaterialTheme.typography.bodySmall
                    )
                    Text(
                        "Location: " + if (approvedLocation == null) "প্রাইভেট/নেই"
                            else if (recentLocation) "সাম্প্রতিক" else "পুরোনো",
                        color = TextMuted, style = MaterialTheme.typography.bodySmall
                    )
                    Text("Screen Share: বন্ধ", color = TextMuted,
                        style = MaterialTheme.typography.bodySmall)
                    if (approvedDevice?.updatedAt != null) {
                        Text(
                            "শেষ আপডেট: " + java.text.DateFormat.getDateTimeInstance(
                                java.text.DateFormat.SHORT, java.text.DateFormat.SHORT
                            ).format(approvedDevice.updatedAt),
                            style = MaterialTheme.typography.labelSmall,
                            color = TextMuted
                        )
                    }
                }
            }
            Text(
                "এটি ফোনের স্ট্যাটাস লেআউট, লাইভ স্ক্রিন ভিডিও নয়।",
                style = MaterialTheme.typography.labelSmall, color = TextMuted
            )
            Row(Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                OutlinedButton(
                    onClick = onOpen,
                    modifier = Modifier.weight(1f)
                ) { Text("বিস্তারিত") }
                if (approvedLocation != null) {
                    OutlinedButton(
                        onClick = onLocation,
                        modifier = Modifier.weight(1f)
                    ) { Text("লোকেশন") }
                }
            }
        }
    }
}


/**
 * Owner-only live JPEG preview inside the Android Device Board detail.
 * Uses a Firebase ID token over HTTPS. Never stores screenshots in files.
 * The relay serves a frame only if Firestore confirms actual family owner.
 * This Composable polls only while the owner explicitly opens the viewer.
 */
@Composable
private fun OwnerLiveScreenPreview(familyId: String, memberUid: String) {
    var frame by remember(familyId, memberUid) { mutableStateOf<Bitmap?>(null) }
    var message by remember(familyId, memberUid) {
        mutableStateOf("সদস্যের Screen Share চালুর অপেক্ষায়।")
    }
    LaunchedEffect(familyId, memberUid) {
        while (true) {
            try {
                val token = suspendCoroutine<String?> { continuation ->
                    val user = FirebaseAuth.getInstance().currentUser
                    if (user == null) continuation.resume(null)
                    else user.getIdToken(false).addOnCompleteListener { task ->
                        continuation.resume(
                            if (task.isSuccessful) task.result?.token else null
                        )
                    }
                }
                if (token == null) {
                    message = "Viewer authentication নেই।"
                    frame = null
                } else {
                    val result = withContext(Dispatchers.IO) {
                        val connection = URL(
                            "https://app.xeroxhub.site/api/screen/$familyId/$memberUid"
                        ).openConnection() as HttpURLConnection
                        try {
                            connection.requestMethod = "GET"
                            connection.instanceFollowRedirects = false
                            connection.connectTimeout = 7_000
                            connection.readTimeout = 7_000
                            connection.setRequestProperty("Authorization", "Bearer $token")
                            connection.setRequestProperty("Cache-Control", "no-store")
                            val code = connection.responseCode
                            if (code == 200 &&
                                connection.contentType?.startsWith("image/jpeg") == true) {
                                val stream = ByteArrayOutputStream(80_000)
                                connection.inputStream.use { source ->
                                    val block = ByteArray(8192)
                                    while (stream.size() < 160_001) {
                                        val count = source.read(block)
                                        if (count < 0) break
                                        if (stream.size() + count > 160_000) break
                                        stream.write(block, 0, count)
                                    }
                                }
                                val bytes = stream.toByteArray()
                                if (bytes.size in 100..160_000) {
                                    Pair(code, BitmapFactory.decodeByteArray(
                                        bytes, 0, bytes.size
                                    ))
                                } else Pair(503, null)
                            } else Pair(code, null)
                        } finally {
                            connection.disconnect()
                        }
                    }
                    when (result.first) {
                        200 -> {
                            frame = result.second
                            message = if (frame == null) "ফ্রেম ডিকোড করা যায়নি।"
                                else "লাইভ স্ক্রিন · সাম্প্রতিক ফ্রেম"
                        }
                        204 -> {
                            frame = null
                            message = "স্ক্রিন শেয়ার বন্ধ, অথবা নতুন ফ্রেম আসেনি।"
                        }
                        401, 403 -> {
                            frame = null
                            message = "শুধু Family Owner লাইভ স্ক্রিন দেখতে পারবেন।"
                        }
                        else -> {
                            frame = null
                            message = "লাইভ স্ক্রিন সংযোগ পাওয়া যায়নি।"
                        }
                    }
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                frame = null
                message = "নেটওয়ার্ক বা Screen Relay কাজ করছে না।"
            }
            delay(1600L)
        }
    }
    Card(colors = CardDefaults.cardColors(containerColor = Panel)) {
        Column(
            Modifier.fillMaxWidth().padding(15.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text("Opt-in Live Screen", color = Ink,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold)
            Box(
                Modifier.width(225.dp).height(420.dp)
                    .background(Color(0xFF1B3325), RoundedCornerShape(24.dp))
                    .padding(9.dp),
                contentAlignment = Alignment.Center
            ) {
                val bmp = frame
                if (bmp != null) {
                    Image(
                        bitmap = bmp.asImageBitmap(),
                        contentDescription = "Family member's consented live screen",
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Fit
                    )
                } else {
                    Icon(
                        Icons.Rounded.Smartphone, contentDescription = null,
                        modifier = Modifier.size(54.dp),
                        tint = Color(0xFFE3F4E9)
                    )
                }
            }
            Text(message, style = MaterialTheme.typography.bodySmall, color = TextMuted)
            Text(
                "সদস্যের ফোনে Screen Share অনুমতি দিলে তবেই স্ক্রিন দেখা যাবে। " +
                "এখানে ভিডিও বা স্ক্রিনশট সংরক্ষণ করা হয় না।",
                style = MaterialTheme.typography.labelSmall,
                color = TextMuted
            )
        }
    }
}

@Composable
private fun DevicePhonePreview(
    battery: Int?,
    recentLocation: Boolean,
    locationEnabled: Boolean
) {
    Column(
        modifier = Modifier.width(116.dp).height(235.dp)
            .background(Color(0xFF263F33), RoundedCornerShape(23.dp))
            .padding(6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Box(
            Modifier.width(36.dp).height(5.dp)
                .background(Color(0xFF081C14), RoundedCornerShape(3.dp))
        )
        Column(
            Modifier.fillMaxWidth().weight(1f)
                .background(Color(0xFFE3F4E9), RoundedCornerShape(15.dp))
                .padding(8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(9.dp)
        ) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Family Hub", style = MaterialTheme.typography.labelSmall,
                    color = GreenDark)
                Text(battery?.toString()?.plus("%") ?: "—",
                    style = MaterialTheme.typography.labelSmall, color = GreenDark)
            }
            Icon(
                Icons.Rounded.Smartphone, contentDescription = null,
                tint = Lime, modifier = Modifier.size(30.dp)
            )
            Text("Screen Preview", fontWeight = FontWeight.Bold,
                style = MaterialTheme.typography.labelSmall, color = Ink)
            Text("স্ক্রিন শেয়ার নেই", color = TextMuted,
                style = MaterialTheme.typography.labelSmall)
            HorizontalDivider(color = Color(0xFFACD8BE))
            Text("ব্যাটারি: " + (battery?.toString()?.plus("%") ?: "—"),
                color = Ink, style = MaterialTheme.typography.labelSmall)
            Text(
                if (!locationEnabled) "লোকেশন: প্রাইভেট"
                else if (recentLocation) "GPS: সাম্প্রতিক"
                else "GPS: আপডেট নেই",
                color = Ink, style = MaterialTheme.typography.labelSmall
            )
        }
        Box(
            Modifier.width(29.dp).height(3.dp)
                .background(Color(0xFFB2CCB9), RoundedCornerShape(2.dp))
        )
    }
}

@Composable
private fun FeatureRoadmapCard() {
    val features = listOf(
        Triple("Family Login + Invite / QR", "চালু", true),
        Triple("Device Board + Phone Layout", "চালু", true),
        Triple("Live GPS (সম্মতিতে)", "Android-এ আছে", true),
        Triple("Location Map Preview", "Android-এ আছে", true),
        Triple("Battery + Device Snapshot", "একবারের আপডেট", true),
        Triple("SOS Inbox", "চালু", true),
        Triple("App Usage (নিজের ফোনে)", "চালু", true),
        Triple("Usage Limit Warning", "চালু", true),
        Triple("Reels / Shorts Counter", "ম্যানুয়াল", false),
        Triple("Real Screen Sharing", "Beta: সম্মতিতে", true),
        Triple("Location History + Geofence", "বাকি", false),
        Triple("Private DNS Filtering", "বাকি", false),
        Triple("Automatic Device Heartbeat", "বাকি", false),
        Triple("Managed Device Policies", "বাকি", false)
    )
    Card(
        colors = CardDefaults.cardColors(containerColor = Panel),
        shape = RoundedCornerShape(18.dp)
    ) {
        Column(
            Modifier.fillMaxWidth().padding(17.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text("Full Project Feature List", color = Ink, fontWeight = FontWeight.Bold,
                style = MaterialTheme.typography.titleMedium)
            Text("বাস্তবে চালু না হলে সেটাকে সফল বলা হচ্ছে না।",
                color = TextMuted, style = MaterialTheme.typography.bodySmall)
            features.forEach { (label, status, ready) ->
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(label, modifier = Modifier.weight(1f),
                        color = Ink, style = MaterialTheme.typography.bodySmall)
                    Spacer(Modifier.width(8.dp))
                    Text(status, color = if (ready) Lime else TextMuted,
                        fontWeight = FontWeight.SemiBold,
                        style = MaterialTheme.typography.labelSmall)
                }
                HorizontalDivider(color = GreenSoft)
            }
        }
    }
}

@Composable
private fun ActionRow(
    icon: ImageVector,
    title: String,
    description: String,
    onClick: () -> Unit
) {
    Card(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = Panel)
    ) {
        Row(Modifier.fillMaxWidth().padding(15.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(13.dp)) {
            Box(Modifier.size(40.dp).background(GreenSoft, RoundedCornerShape(12.dp)),
                contentAlignment = Alignment.Center) {
                Icon(icon, contentDescription = null, tint = Lime,
                    modifier = Modifier.size(22.dp))
            }
            Column(Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(title, fontWeight = FontWeight.Bold, color = Ink)
                Text(description, style = MaterialTheme.typography.bodySmall, color = TextMuted)
            }
            Icon(Icons.Rounded.ChevronRight, contentDescription = null,
                tint = TextMuted)
        }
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
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(title, color = TextMuted, style = MaterialTheme.typography.bodySmall)
            Text(value, color = Lime, fontWeight = FontWeight.Black,
                style = MaterialTheme.typography.headlineLarge)
        }
    }
}
@Composable
private fun SelectionCard(text: String) {
    Card(colors = CardDefaults.cardColors(containerColor = GreenSoft)) {
        Text(text, Modifier.fillMaxWidth().padding(15.dp), color = Ink,
            style = MaterialTheme.typography.bodyMedium)
    }
}
