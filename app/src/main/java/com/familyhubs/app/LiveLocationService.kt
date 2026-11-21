package com.familyhubs.app

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore

/**
 * Explicit opt-in, Android foreground location sharing. There is no boot receiver,
 * hidden start, background permission request, or unconditional location upload.
 * The user can stop it from an always-visible foreground-service notification.
 */
class LiveLocationService : Service() {
    companion object {
        const val ACTION_START = "com.familyhubs.app.LOCATION_START"
        const val ACTION_STOP = "com.familyhubs.app.LOCATION_STOP"
        const val EXTRA_FAMILY = "familyId"
        const val EXTRA_USER = "memberUid"
        const val CHANNEL_ID = "family_hub_live_location"
        private const val NOTIFICATION_ID = 3045
        private const val MIN_INTERVAL_MS = 20_000L
        // No movement threshold: stationary family members should still receive
        // periodic fresh fixes instead of appearing stale on the dashboard.

        @Volatile private var activeFamily: String? = null
        @Volatile private var activeUser: String? = null
        fun isRunningFor(familyId: String, userId: String): Boolean =
            activeFamily == familyId && activeUser == userId

        fun activeFamilyFor(userId: String): String? =
            if (activeUser == userId) activeFamily else null

        fun start(context: Context, familyId: String, uid: String) {
            val intent = Intent(context, LiveLocationService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_FAMILY, familyId)
                putExtra(EXTRA_USER, uid)
            }
            context.startForegroundService(intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context, LiveLocationService::class.java).apply {
                action = ACTION_STOP
            }
            context.startService(intent)
        }
    }

    private val auth by lazy { FirebaseAuth.getInstance() }
    private val db by lazy { FirebaseFirestore.getInstance() }
    private val repo by lazy { FamilyRepository(db) }
    private val locationManager by lazy { getSystemService(LOCATION_SERVICE) as LocationManager }
    private var familyId: String? = null
    private var userId: String? = null
    private var listening = false
    private var stopping = false
    private var lastUploadedAt = 0L

    private val listener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            val fid = familyId ?: return
            val uid = userId ?: return
            if (stopping || auth.currentUser?.uid != uid) {
                stopAndRevoke()
                return
            }
            if (!location.latitude.isFinite() || !location.longitude.isFinite()) return
            if (location.accuracy < 0 || location.accuracy > 10000) return
            // Never promote an old cached GPS fix to a recent "live" position.
            if (location.time <= 0L ||
                System.currentTimeMillis() - location.time > 120_000L) return
            val time = SystemClock.elapsedRealtime()
            if (lastUploadedAt != 0L && time - lastUploadedAt < MIN_INTERVAL_MS) return
            lastUploadedAt = time
            repo.shareCurrentLocation(
                fid, uid, location.latitude, location.longitude,
                location.accuracy.toDouble()
            ) { result ->
                if (result.isFailure &&
                    result.exceptionOrNull()?.message?.contains("PERMISSION_DENIED", true) == true) {
                    stopAndRevoke()
                }
            }
        }

        override fun onProviderDisabled(provider: String) {
            // Both GPS and network providers may be toggled independently.
            // Never keep a location foreground service running without a usable provider.
            if (!locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER) &&
                !locationManager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) {
                stopAndRevoke()
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID, "Family Hub live location", NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Visible while you choose to share your live location with a family"
                setShowBadge(false)
            }
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopAndRevoke()
            return START_NOT_STICKY
        }
        if (intent?.action != ACTION_START) {
            stopSelf()
            return START_NOT_STICKY
        }
        val fid = intent.getStringExtra(EXTRA_FAMILY)?.takeIf { it.length in 8..128 }
        val uid = intent.getStringExtra(EXTRA_USER)?.takeIf { it.isNotBlank() }
        if (fid == null || uid == null || auth.currentUser?.uid != uid) {
            stopSelf()
            return START_NOT_STICKY
        }
        // Prevent switching an existing share between families without explicit stop.
        if (activeFamily != null && (activeFamily != fid || activeUser != uid)) {
            stopAndRevoke()
            return START_NOT_STICKY
        }
        familyId = fid
        userId = uid
        activeFamily = fid
        activeUser = uid
        if (!hasLocationPermission()) {
            stopAndRevoke()
            return START_NOT_STICKY
        }
        try {
            val notification = buildNotification()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
                )
            } else startForeground(NOTIFICATION_ID, notification)
        } catch (_: RuntimeException) {
            stopAndRevoke()
            return START_NOT_STICKY
        }
        // Re-check Firestore consent using the authenticated member's own document.
        db.collection("families").document(fid)
            .collection("members").document(uid).get().addOnCompleteListener { task ->
                if (stopping || familyId != fid || userId != uid) return@addOnCompleteListener
                val doc = task.result
                if (!task.isSuccessful || doc?.exists() != true ||
                    doc.getBoolean("sharingEnabled") != true) {
                    stopAndRevoke()
                    return@addOnCompleteListener
                }
                beginUpdates(fid, uid)
            }
        return START_NOT_STICKY
    }

    private fun hasLocationPermission(): Boolean =
        checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    private fun buildNotification(): Notification {
        val open = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPending = PendingIntent.getActivity(
            this, 3045, open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopPending = PendingIntent.getService(
            this, 3046, Intent(this, LiveLocationService::class.java).apply {
                action = ACTION_STOP
            }, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setContentTitle("Family Hub · লাইভ লোকেশন চালু")
            .setContentText("আপনার অনুমতিতে পরিবারের সঙ্গে লোকেশন শেয়ার হচ্ছে")
            .setContentIntent(openPending)
            .setOngoing(true)
            .setCategory(Notification.CATEGORY_SERVICE)
            .addAction(Notification.Action.Builder(
                android.R.drawable.ic_media_pause, "শেয়ার বন্ধ করুন", stopPending
            ).build())
            .build()
    }

    private fun beginUpdates(fid: String, uid: String) {
        if (stopping || listening || auth.currentUser?.uid != uid) return
        val fine = checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        var registered = false
        try {
            if (fine && locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                locationManager.requestLocationUpdates(
                    LocationManager.GPS_PROVIDER, MIN_INTERVAL_MS, 0f, listener,
                    Looper.getMainLooper()
                )
                registered = true
            }
            if (locationManager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) {
                locationManager.requestLocationUpdates(
                    LocationManager.NETWORK_PROVIDER, MIN_INTERVAL_MS, 0f, listener,
                    Looper.getMainLooper()
                )
                registered = true
            }
        } catch (_: SecurityException) {
            stopAndRevoke()
            return
        } catch (_: IllegalArgumentException) {
            stopAndRevoke()
            return
        }
        if (!registered) {
            stopAndRevoke()
            return
        }
        listening = true
        activeFamily = fid
        activeUser = uid

        // Request a fresh first fix immediately, instead of relying on the
        // periodic callback to produce the initial location update.
        // The shared listener still enforces auth, consent, freshness and the
        // upload interval. A null/unavailable fix is not uploaded.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val quickProvider = when {
                locationManager.isProviderEnabled(LocationManager.NETWORK_PROVIDER) ->
                    LocationManager.NETWORK_PROVIDER
                fine && locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER) ->
                    LocationManager.GPS_PROVIDER
                else -> null
            }
            if (quickProvider != null) {
                try {
                    locationManager.getCurrentLocation(quickProvider, null, mainExecutor) { fix ->
                        if (fix != null && !stopping &&
                            familyId == fid && userId == uid) {
                            listener.onLocationChanged(fix)
                        }
                    }
                } catch (_: SecurityException) {
                    stopAndRevoke()
                } catch (_: IllegalArgumentException) {
                    // Periodic location updates remain active if this provider
                    // declines an immediate fix.
                }
            }
        }
    }

    private fun stopAndRevoke() {
        if (stopping) return
        stopping = true
        if (listening) {
            runCatching { locationManager.removeUpdates(listener) }
            listening = false
        }
        activeFamily = null
        activeUser = null
        val fid = familyId
        val uid = userId
        familyId = null
        userId = null
        // Revoke consent and delete last location atomically, even when stopping
        // from the system notification while the UI is not open.
        if (fid != null && uid != null && auth.currentUser?.uid == uid) {
            // Firestore may be offline; keep the revocation queued for sync but
            // stop the Android location service immediately on user request.
            repo.setSharing(fid, uid, false) { }
        }
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        if (listening) runCatching { locationManager.removeUpdates(listener) }
        listening = false
        activeFamily = null
        activeUser = null
        if (!stopping && familyId != null && userId != null &&
            auth.currentUser?.uid == userId) {
            repo.setSharing(familyId!!, userId!!, false) { }
        }
        super.onDestroy()
    }
}
