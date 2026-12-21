package com.tgdrive.app.work

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import androidx.core.app.NotificationCompat
import androidx.work.ForegroundInfo

object Notifications {
    private const val CHANNEL = "transfers"
    const val ID_TRANSFERS = 1001
    const val ID_AUTO = 1002

    fun ensureChannel(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, "Transfers", NotificationManager.IMPORTANCE_LOW).apply {
                    description = "Progress of uploads and downloads"
                    setShowBadge(false)
                }
            )
        }
    }

    fun progress(context: Context, title: String, done: Long, total: Long): Notification {
        val b = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setContentTitle(title)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        if (total > 0) {
            val pct = ((done * 100) / total).toInt().coerceIn(0, 100)
            b.setProgress(100, pct, false).setContentText("$pct%")
        } else {
            b.setProgress(0, 0, true)
        }
        return b.build()
    }

    fun foregroundInfo(context: Context, id: Int, title: String, done: Long, total: Long): ForegroundInfo =
        ForegroundInfo(
            id,
            progress(context, title, done, total),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
        )
}
