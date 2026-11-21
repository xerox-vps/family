package com.familyhubs.app

import android.Manifest
import android.app.AppOpsManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Process
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.Worker
import androidx.work.WorkerParameters
import androidx.work.WorkManager
import java.util.Calendar
import java.util.concurrent.TimeUnit

/** All app usage and manual clip counters remain local to this member's phone. */
data class SocialPlatform(
    val id: String,
    val title: String,
    val packages: List<String>,
    val clipType: String
)

object UsageInsights {
    val platforms = listOf(
        SocialPlatform("tiktok", "TikTok", listOf(
            "com.zhiliaoapp.musically", "com.ss.android.ugc.trill"
        ), "Videos"),
        SocialPlatform("instagram", "Instagram", listOf(
            "com.instagram.android"
        ), "Reels"),
        SocialPlatform("facebook", "Facebook", listOf(
            "com.facebook.katana", "com.facebook.lite"
        ), "Reels"),
        SocialPlatform("youtube", "YouTube", listOf(
            "com.google.android.youtube"
        ), "Shorts")
    )
    private const val PREFS = "familyhub_local_usage_controls_v1"
    private const val UNIQUE_WORK = "familyhub_opt_in_usage_warnings"
    private const val NOTIFICATION_CHANNEL = "familyhub_usage_limit"
    private const val DEFAULT_LIMIT_MIN = 60

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun hasAccess(context: Context): Boolean {
        val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
        return appOps.checkOpNoThrow(
            AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName
        ) == AppOpsManager.MODE_ALLOWED
    }

    fun todayKey(): String {
        val cal = Calendar.getInstance()
        return "${cal.get(Calendar.YEAR)}-${cal.get(Calendar.DAY_OF_YEAR)}"
    }

    private fun startOfToday(): Long = Calendar.getInstance().apply {
        set(Calendar.HOUR_OF_DAY, 0)
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    fun usageMinutesToday(context: Context): Map<String, Long> {
        if (!hasAccess(context)) return emptyMap()
        val manager = context.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
        val stats = manager.queryAndAggregateUsageStats(
            startOfToday(), System.currentTimeMillis()
        ).orEmpty()
        return platforms.associate { platform ->
            val ms = platform.packages.sumOf { stats[it]?.totalTimeInForeground ?: 0L }
            platform.id to (ms / 60_000L).coerceAtLeast(0L)
        }
    }

    fun manualClipCount(context: Context, platform: SocialPlatform): Int =
        prefs(context).getInt("clip_${todayKey()}_${platform.id}", 0)

    fun incrementManualClip(context: Context, platform: SocialPlatform): Int {
        val next = (manualClipCount(context, platform) + 1).coerceAtMost(100000)
        prefs(context).edit().putInt("clip_${todayKey()}_${platform.id}", next).apply()
        return next
    }

    fun limitMinutes(context: Context): Int =
        prefs(context).getInt("limit_minutes", DEFAULT_LIMIT_MIN).coerceIn(15, 240)

    fun setLimitMinutes(context: Context, value: Int) {
        prefs(context).edit().putInt("limit_minutes", value.coerceIn(15, 240)).apply()
    }

    fun warningsEnabled(context: Context): Boolean =
        prefs(context).getBoolean("warnings_enabled", false)

    fun enableWarnings(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean("warnings_enabled", enabled).apply()
        val worker = WorkManager.getInstance(context)
        if (enabled) {
            createNotificationChannel(context)
            val request = PeriodicWorkRequestBuilder<UsageWarningWorker>(
                15, TimeUnit.MINUTES
            ).build()
            worker.enqueueUniquePeriodicWork(
                UNIQUE_WORK, ExistingPeriodicWorkPolicy.UPDATE, request
            )
        } else worker.cancelUniqueWork(UNIQUE_WORK)
    }

    fun createNotificationChannel(context: Context) {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.createNotificationChannel(
            NotificationChannel(
                NOTIFICATION_CHANNEL, "Family Hub screen-time warnings",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = "Opt-in app-usage reminders on this phone only"
            }
        )
    }

    /**
     * Show a clearly labelled test notification, without pretending the member
     * exceeded a real daily screen-time limit. Nothing is uploaded to Firebase.
     */
    fun sendTestWarning(context: Context): Boolean {
        if (!warningsEnabled(context) || !hasAccess(context)) return false
        if (Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED) return false
        createNotificationChannel(context)
        val open = PendingIntent.getActivity(
            context, 613, Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            }, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = Notification.Builder(context, NOTIFICATION_CHANNEL)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("Family Hub · সতর্কতা পরীক্ষা")
            .setContentText("এটি একটি টেস্ট নোটিফিকেশন; ব্যবহারসীমা অতিক্রম করেননি।")
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        (context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
            .notify(6699, notification)
        return true
    }

    fun notifyIfOverLimit(context: Context) {
        if (!warningsEnabled(context) || !hasAccess(context)) return
        if (Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED) return
        val values = usageMinutesToday(context)
        val threshold = limitMinutes(context)
        val store = prefs(context)
        val today = todayKey()
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        createNotificationChannel(context)
        val open = PendingIntent.getActivity(
            context, 612, Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            }, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        for ((index, platform) in platforms.withIndex()) {
            val minutes = values[platform.id] ?: continue
            if (minutes < threshold) continue
            val key = "warned_${today}_${platform.id}"
            if (store.getBoolean(key, false)) continue
            val notification = Notification.Builder(context, NOTIFICATION_CHANNEL)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle("${platform.title} ব্যবহারের সতর্কতা")
                .setContentText("আজ ${minutes} মিনিট ব্যবহার হয়েছে, সীমা ${threshold} মিনিট।")
                .setContentIntent(open)
                .setAutoCancel(true)
                .build()
            manager.notify(6600 + index, notification)
            store.edit().putBoolean(key, true).apply()
        }
    }
}

class UsageWarningWorker(context: Context, params: WorkerParameters) :
    Worker(context, params) {
    override fun doWork(): Result =
        try {
            UsageInsights.notifyIfOverLimit(applicationContext)
            Result.success()
        } catch (_: SecurityException) {
            Result.success()
        } catch (_: Exception) {
            Result.retry()
        }
}
