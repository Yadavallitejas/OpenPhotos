package com.qaxlabs.openphotos.data.engine

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.work.ForegroundInfo
import com.qaxlabs.openphotos.MainActivity
import com.qaxlabs.openphotos.R
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Manages the low-overhead backup progress and completion notification.
 */
@Singleton
class BackupNotificationHelper @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    companion object {
        const val CHANNEL_ID = "openphotos_backup_channel"
        const val NOTIFICATION_ID = 4102
        private const val MIN_UPDATE_INTERVAL_MS = 900L
    }

    @Volatile
    private var lastNotifyAtMs: Long = 0L

    private val notificationManager: NotificationManager?
        get() = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager

    fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = notificationManager ?: return
            val existing = manager.getNotificationChannel(CHANNEL_ID)
            if (existing == null) {
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    "Telegram Vault Backup",
                    NotificationManager.IMPORTANCE_LOW,
                ).apply {
                    description = "Shows background progress while backing up photos and videos"
                    setShowBadge(false)
                }
                manager.createNotificationChannel(channel)
            }
        }
    }

    private fun canPostNotifications(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    private fun contentPendingIntent(): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        return PendingIntent.getActivity(
            context,
            0,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    fun buildProgressNotification(
        title: String,
        contentText: String,
        completed: Int,
        total: Int,
        indeterminate: Boolean,
    ): Notification {
        ensureChannel()
        val safeMax = total.coerceAtLeast(1)
        val safeProgress = completed.coerceIn(0, safeMax)
        return NotificationCompat.Builder(context, CHANNEL_ID)
            .setContentTitle(title)
            .setContentText(contentText)
            .setSmallIcon(R.drawable.ic_stat_openphotos)
            .setContentIntent(contentPendingIntent())
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setProgress(safeMax, safeProgress, indeterminate)
            .build()
    }

    fun createForegroundInfo(
        title: String = "Backing up to Telegram Vault",
        contentText: String = "Preparing backup queue…",
        completed: Int = 0,
        total: Int = 0,
    ): ForegroundInfo {
        val notification = buildProgressNotification(
            title = title,
            contentText = contentText,
            completed = completed,
            total = total,
            indeterminate = total <= 0,
        )
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )
        } else {
            ForegroundInfo(NOTIFICATION_ID, notification)
        }
    }

    fun showProgress(
        filename: String?,
        completed: Int,
        total: Int,
        bytesUploaded: Long = 0L,
        totalBytes: Long = 0L,
        waitingReason: String? = null,
        force: Boolean = false,
    ) {
        if (!canPostNotifications()) return
        val now = System.currentTimeMillis()
        if (!force && now - lastNotifyAtMs < MIN_UPDATE_INTERVAL_MS) return
        lastNotifyAtMs = now

        val title = if (waitingReason != null) {
            "Backup paused"
        } else if (total > 0) {
            "Backing up $completed of $total"
        } else {
            "Backing up to Telegram Vault"
        }

        val percentSuffix = if (totalBytes > 0L && bytesUploaded > 0L) {
            val pct = ((bytesUploaded * 100L) / totalBytes).coerceIn(0L, 100L)
            " ($pct%)"
        } else ""

        val text = when {
            waitingReason != null -> waitingReason
            !filename.isNullOrBlank() -> "$filename$percentSuffix"
            else -> "Uploading photos and videos safely…"
        }

        val notification = buildProgressNotification(
            title = title,
            contentText = text,
            completed = completed,
            total = total,
            indeterminate = total <= 0 && waitingReason == null,
        )
        runCatching { notificationManager?.notify(NOTIFICATION_ID, notification) }
    }

    fun showCompleted(completedCount: Int, failedCount: Int) {
        if (!canPostNotifications()) return
        ensureChannel()
        lastNotifyAtMs = System.currentTimeMillis()

        val text = if (failedCount > 0) {
            "$completedCount backed up • $failedCount failed"
        } else {
            "$completedCount item(s) safely backed up"
        }

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setContentTitle("Backup complete")
            .setContentText(text)
            .setSmallIcon(R.drawable.ic_stat_openphotos)
            .setContentIntent(contentPendingIntent())
            .setOngoing(false)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setProgress(0, 0, false)
            .build()

        runCatching { notificationManager?.notify(NOTIFICATION_ID, notification) }
    }

    fun cancel() {
        runCatching { notificationManager?.cancel(NOTIFICATION_ID) }
    }
}
