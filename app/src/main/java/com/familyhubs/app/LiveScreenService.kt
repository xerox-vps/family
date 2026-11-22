package com.familyhubs.app

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import com.google.firebase.auth.FirebaseAuth
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Visible, explicitly user-authorized Android MediaProjection screen sharing.
 *
 * A member must tap Share Screen and approve Android's system capture prompt
 * for each session. A foreground notification with Stop remains visible.
 * JPEG frames are sent only over HTTPS to a Firebase-authenticated RAM relay.
 * Frames are never persisted on the device, in Firestore, or on the server.
 * The server authorizes reads using the actual family's ownerUid.
 *
 * Note: This is a low-frame-rate preview, not remote device control.
 */
class LiveScreenService : Service() {
    companion object {
        const val ACTION_START = "com.familyhubs.app.SCREEN_START"
        const val ACTION_STOP = "com.familyhubs.app.SCREEN_STOP"
        const val EXTRA_FAMILY = "screenFamilyId"
        const val EXTRA_UID = "screenMemberUid"
        const val EXTRA_RESULT = "captureResultCode"
        const val EXTRA_DATA = "captureConsent"
        private const val CHANNEL = "family_hub_live_screen"
        private const val NOTICE_ID = 4050
        private const val FRAME_INTERVAL_MS = 1500L
        private const val MAX_FRAME_BYTES = 155_000

        @Volatile private var liveFamily: String? = null
        @Volatile private var liveUid: String? = null

        fun isSharing(familyId: String, uid: String): Boolean =
            liveFamily == familyId && liveUid == uid

        fun activeFamilyFor(uid: String): String? = if (liveUid == uid) liveFamily else null

        fun start(context: Context, familyId: String, uid: String,
                  resultCode: Int, consent: Intent) {
            val request = Intent(context, LiveScreenService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_FAMILY, familyId)
                putExtra(EXTRA_UID, uid)
                putExtra(EXTRA_RESULT, resultCode)
                putExtra(EXTRA_DATA, consent)
            }
            context.startForegroundService(request)
        }

        fun stop(context: Context) {
            context.startService(
                Intent(context, LiveScreenService::class.java).setAction(ACTION_STOP)
            )
        }
    }

    private val auth by lazy { FirebaseAuth.getInstance() }
    private val projectionManager by lazy {
        getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
    }
    private var familyId: String? = null
    private var uid: String? = null
    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var captureThread: HandlerThread? = null
    private var captureHandler: Handler? = null
    private val ioExecutor = Executors.newSingleThreadExecutor()
    private val uploading = AtomicBoolean(false)
    private var lastFrameAt = 0L
    @Volatile private var stopped = false
    // The last verified Firebase token stays in RAM only so Stop can remove
    // the last published frame even if the member signs out immediately.
    @Volatile private var lastIdToken: String? = null

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            // Triggered if Android revokes capture or the user stops system sharing.
            stopSelf()
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).createNotificationChannel(
            NotificationChannel(CHANNEL, "Family Hub screen sharing",
                NotificationManager.IMPORTANCE_LOW).apply {
                description = "Always visible while your screen is shared with the Family Owner"
                setShowBadge(false)
            }
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (intent?.action != ACTION_START || projection != null) {
            if (projection == null) stopSelf()
            return START_NOT_STICKY
        }
        val family = intent.getStringExtra(EXTRA_FAMILY)
        val member = intent.getStringExtra(EXTRA_UID)
        val resultCode = intent.getIntExtra(EXTRA_RESULT, Activity.RESULT_CANCELED)
        @Suppress("DEPRECATION")
        val consent = if (Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableExtra(EXTRA_DATA, Intent::class.java)
        } else intent.getParcelableExtra(EXTRA_DATA)
        if (family.isNullOrBlank() || family.length !in 8..128 ||
            member.isNullOrBlank() || member != auth.currentUser?.uid ||
            resultCode != Activity.RESULT_OK || consent == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        // A new capture cannot silently switch the target family mid-session.
        if (liveUid != null && (liveUid != member || liveFamily != family)) {
            stopSelf()
            return START_NOT_STICKY
        }
        stopped = false
        familyId = family
        uid = member
        try {
            // Android 14+ requires the mediaProjection FGS before getMediaProjection.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NOTICE_ID, notification(),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
                )
            } else {
                startForeground(NOTICE_ID, notification())
            }
            val media = projectionManager.getMediaProjection(resultCode, consent)
                ?: throw IllegalStateException("Capture consent no longer available")
            projection = media
            captureThread = HandlerThread("FamilyHubScreenPreview").also { it.start() }
            captureHandler = Handler(captureThread!!.looper)
            media.registerCallback(projectionCallback, captureHandler)
            val metrics = resources.displayMetrics
            val width = metrics.widthPixels.coerceAtLeast(1)
            val height = metrics.heightPixels.coerceAtLeast(1)
            val targetWidth = width.coerceAtMost(480)
            val targetHeight = ((height.toLong() * targetWidth) / width)
                .toInt().coerceIn(1, 1600)
            val reader = ImageReader.newInstance(
                targetWidth, targetHeight, PixelFormat.RGBA_8888, 2
            )
            imageReader = reader
            reader.setOnImageAvailableListener({ source -> onFrame(source) }, captureHandler)
            display = media.createVirtualDisplay(
                "FamilyHubConsentedPreview", targetWidth, targetHeight,
                metrics.densityDpi, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                reader.surface, null, captureHandler
            )
            liveFamily = family
            liveUid = member
        } catch (_: Exception) {
            stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun onFrame(source: ImageReader) {
        val image = try { source.acquireLatestImage() } catch (_: Exception) { null }
            ?: return
        try {
            if (stopped || auth.currentUser?.uid != uid || familyId == null) {
                stopSelf()
                return
            }
            val now = SystemClock.elapsedRealtime()
            if (now - lastFrameAt < FRAME_INTERVAL_MS || !uploading.compareAndSet(false, true)) {
                return
            }
            lastFrameAt = now
            val plane = image.planes.firstOrNull()
            if (plane == null || plane.pixelStride != 4) {
                uploading.set(false)
                return
            }
            val fullWidth = plane.rowStride / plane.pixelStride
            val sourceBitmap = Bitmap.createBitmap(
                fullWidth, image.height, Bitmap.Config.ARGB_8888
            )
            try {
                sourceBitmap.copyPixelsFromBuffer(plane.buffer)
                val cut = Bitmap.createBitmap(
                    sourceBitmap, 0, 0, image.width, image.height
                )
                try {
                    val output = ByteArrayOutputStream(100_000)
                    cut.compress(Bitmap.CompressFormat.JPEG, 55, output)
                    var frame = output.toByteArray()
                    if (frame.size > MAX_FRAME_BYTES) {
                        output.reset()
                        cut.compress(Bitmap.CompressFormat.JPEG, 35, output)
                        frame = output.toByteArray()
                    }
                    if (frame.size !in 100..MAX_FRAME_BYTES) {
                        uploading.set(false)
                        return
                    }
                    sendFrame(frame)
                } finally {
                    cut.recycle()
                }
            } finally {
                sourceBitmap.recycle()
            }
        } catch (_: Exception) {
            uploading.set(false)
        } finally {
            image.close()
        }
    }

    private fun sendFrame(jpeg: ByteArray) {
        val fid = familyId
        val member = uid
        val user = auth.currentUser
        if (stopped || fid == null || member == null || user?.uid != member) {
            uploading.set(false)
            return
        }
        user.getIdToken(false).addOnCompleteListener { task ->
            val token = task.result?.token
            if (stopped || !task.isSuccessful || token.isNullOrEmpty()) {
                uploading.set(false)
                return@addOnCompleteListener
            }
            lastIdToken = token
            try {
                ioExecutor.execute {
                    try {
                        if (stopped || uid != member || familyId != fid) return@execute
                        val connection = URL(
                            "https://app.xeroxhub.site/api/screen/$fid/$member"
                        ).openConnection() as HttpURLConnection
                        try {
                            connection.requestMethod = "POST"
                            connection.connectTimeout = 8_000
                            connection.readTimeout = 8_000
                            connection.doOutput = true
                            connection.instanceFollowRedirects = false
                            connection.setRequestProperty("Authorization", "Bearer $token")
                            connection.setRequestProperty("Content-Type", "image/jpeg")
                            connection.setFixedLengthStreamingMode(jpeg.size)
                            connection.outputStream.use { it.write(jpeg) }
                            if (connection.responseCode == 401 ||
                                connection.responseCode == 403) {
                                // Unauthorized viewers/publishers never receive a frame.
                                Handler(Looper.getMainLooper()).post { stopSelf() }
                            }
                        } finally {
                            connection.disconnect()
                        }
                    } catch (_: Exception) {
                        // Network failures never trigger silent retries after Stop.
                    } finally {
                        uploading.set(false)
                    }
                }
            } catch (_: Exception) {
                uploading.set(false)
            }
        }
    }

    private fun notification(): Notification {
        val open = PendingIntent.getActivity(
            this, 4050,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stop = PendingIntent.getService(
            this, 4051,
            Intent(this, LiveScreenService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_family_hub)
            .setContentTitle("Family Hub · Screen Sharing")
            .setContentText("আপনার স্ক্রিন Family Owner দেখতে পারছেন · Stop করতে চাপুন")
            .setContentIntent(open)
            .setOngoing(true)
            .setCategory(Notification.CATEGORY_SERVICE)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop", stop)
            .build()
    }

    override fun onDestroy() {
        // Stop new captures immediately. Any in-flight upload and the DELETE
        // run on the same single-thread queue, so a late POST cannot overwrite
        // the cleanup. The server's 5-second TTL remains the fallback if the
        // process is killed or the network disappears before DELETE completes.
        stopped = true
        val stopFamily = familyId
        val stopUid = uid
        val stopToken = lastIdToken
        familyId = null
        uid = null
        lastIdToken = null
        liveFamily = null
        liveUid = null
        imageReader?.setOnImageAvailableListener(null, null)
        display?.release()
        display = null
        imageReader?.close()
        imageReader = null
        try { projection?.unregisterCallback(projectionCallback) } catch (_: Exception) {}
        try { projection?.stop() } catch (_: Exception) {}
        projection = null
        captureHandler = null
        captureThread?.quitSafely()
        captureThread = null
        if (stopFamily != null && stopUid != null && !stopToken.isNullOrEmpty()) {
            try {
                ioExecutor.execute {
                    try {
                        val connection = URL(
                            "https://app.xeroxhub.site/api/screen/$stopFamily/$stopUid"
                        ).openConnection() as HttpURLConnection
                        try {
                            connection.requestMethod = "DELETE"
                            connection.connectTimeout = 4_000
                            connection.readTimeout = 4_000
                            connection.instanceFollowRedirects = false
                            connection.setRequestProperty("Authorization", "Bearer $stopToken")
                            connection.responseCode
                        } finally {
                            connection.disconnect()
                        }
                    } catch (_: Exception) {
                        // A lost network or killed process cannot retain server
                        // frames beyond their short expiration window.
                    }
                }
            } catch (_: Exception) { /* Executor already unavailable. */ }
        }
        ioExecutor.shutdown()
        super.onDestroy()
    }
}
