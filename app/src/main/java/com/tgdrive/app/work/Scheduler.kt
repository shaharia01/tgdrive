package com.tgdrive.app.work

import android.content.Context
import android.provider.MediaStore
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.tgdrive.app.data.Prefs
import com.tgdrive.app.util.Media
import java.util.concurrent.TimeUnit

object Scheduler {
    private const val PERIODIC = "auto-sync-periodic"
    private const val AUTO_NOW = "auto-sync-now"
    private const val MEDIA = "auto-sync-media-trigger"
    private const val MANUAL = "transfers"

    private fun autoConstraints(prefs: Prefs) = Constraints.Builder()
        .setRequiredNetworkType(if (prefs.wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
        .build()

    /** (Re)applies the auto-sync settings: a periodic check every 15 minutes, or nothing when it is off. */
    fun scheduleAutoSync(context: Context, prefs: Prefs) {
        val wm = WorkManager.getInstance(context)
        if (!prefs.autoSync || !prefs.hasSession) {
            wm.cancelUniqueWork(PERIODIC)
            wm.cancelUniqueWork(AUTO_NOW)
            wm.cancelUniqueWork(MEDIA)
            return
        }
        val request = PeriodicWorkRequestBuilder<AutoSyncWorker>(15, TimeUnit.MINUTES)
            .setConstraints(autoConstraints(prefs))
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 1, TimeUnit.MINUTES)
            .build()
        // UPDATE so that flipping the Wi-Fi-only switch takes effect immediately.
        wm.enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.UPDATE, request)
        armMediaTrigger(context, prefs, fromWorker = false)
    }

    /**
     * Wakes the app a few seconds after the gallery changes, so new photos are backed up straight away.
     * A one-shot job, so it has to be armed again each time it fires ([fromWorker] chains the next one).
     */
    fun armMediaTrigger(context: Context, prefs: Prefs, fromWorker: Boolean) {
        val wm = WorkManager.getInstance(context)
        if (!prefs.autoSync || !prefs.hasSession || !Media.hasAccess(context)) {
            wm.cancelUniqueWork(MEDIA)
            return
        }
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(if (prefs.wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
            .addContentUriTrigger(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, true)
            .addContentUriTrigger(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true)
            .setTriggerContentUpdateDelay(15, TimeUnit.SECONDS)
            .setTriggerContentMaxDelay(60, TimeUnit.SECONDS)
            .build()
        val request = OneTimeWorkRequestBuilder<MediaTriggerWorker>().setConstraints(constraints).build()
        wm.enqueueUniqueWork(
            MEDIA,
            // From outside, replace any waiting trigger (settings may have changed). From the trigger itself,
            // queue the next one behind the running one instead of cancelling it.
            if (fromWorker) ExistingWorkPolicy.APPEND_OR_REPLACE else ExistingWorkPolicy.REPLACE,
            request,
        )
    }

    /** Check the watched folders right now (still honours the Wi-Fi-only constraint). */
    fun syncNow(context: Context, prefs: Prefs) {
        if (!prefs.hasSession) return
        val request = OneTimeWorkRequestBuilder<AutoSyncWorker>()
            .setConstraints(autoConstraints(prefs))
            .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(AUTO_NOW, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
    }

    /** Start (or extend) the worker that runs manual uploads and downloads. */
    fun kickTransfers(context: Context) {
        val request = OneTimeWorkRequestBuilder<TransferWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(MANUAL, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
    }

    fun cancelAll(context: Context) {
        WorkManager.getInstance(context).cancelAllWork()
    }
}
