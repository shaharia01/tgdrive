package com.tgdrive.app.work

import android.content.Context
import android.net.Uri
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import com.tgdrive.app.data.Kind
import com.tgdrive.app.data.TransferEntity
import com.tgdrive.app.graph
import com.tgdrive.app.util.FolderPath
import com.tgdrive.app.util.Media
import com.tgdrive.app.util.MediaItem
import com.tgdrive.app.util.Saf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Promotes the worker to a foreground service so Android keeps it alive during long transfers.
 * Android 12+ refuses this for background-started work in some situations; the transfer still runs then
 * (just without the guarantee), so a refusal is not an error.
 */
private suspend fun CoroutineWorker.tryForeground(info: ForegroundInfo) {
    try {
        setForeground(info)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // ignore
    }
}

/** Runs the queue of transfers the user started by hand. */
class TransferWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun getForegroundInfo() =
        Notifications.foregroundInfo(applicationContext, Notifications.ID_TRANSFERS, "TgDrive transfers", 0, 0)

    override suspend fun doWork(): Result {
        val g = applicationContext.graph
        if (!g.prefs.hasSession) return Result.success()
        return try {
            g.engine.runQueue(applicationContext, auto = false) { title, done, total ->
                tryForeground(Notifications.foregroundInfo(applicationContext, Notifications.ID_TRANSFERS, title, done, total))
            }
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure()
        }
    }
}

/**
 * Automatic backup. Finds new photos and videos in the gallery folders the user switched on (and new files in
 * any watched documents folders), queues them newest first, and uploads them. Gallery items are queued a batch
 * at a time so a library of tens of thousands of photos never floods the database.
 *
 * Its constraints (an unmetered network when "Wi-Fi only" is on) are set by [Scheduler].
 */
class AutoSyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun getForegroundInfo() =
        Notifications.foregroundInfo(applicationContext, Notifications.ID_AUTO, "Backing up", 0, 0)

    override suspend fun doWork(): Result {
        val g = applicationContext.graph
        if (!g.prefs.hasSession || !g.prefs.autoSync) return Result.success()
        return try {
            g.db.transfers().requeueFailedAuto()
            val known = g.db.transfers().allSyncKeys().toHashSet()
            known.addAll(g.db.synced().mediaKeys())

            val todo = ArrayDeque(mediaToBackUp(known))
            queueDocumentFolders()

            var rounds = 0
            do {
                var queued = 0
                while (queued < BATCH && todo.isNotEmpty()) {
                    queueMedia(todo.removeFirst())
                    queued++
                }
                if (g.db.transfers().pendingAutoCount() == 0) break
                g.engine.runQueue(applicationContext, auto = true) { title, done, total ->
                    tryForeground(Notifications.foregroundInfo(applicationContext, Notifications.ID_AUTO, "Backing up: $title", done, total))
                }
                rounds++
            } while (todo.isNotEmpty() && rounds < MAX_ROUNDS)
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.retry()
        }
    }

    /** Gallery items in the enabled folders that have not been uploaded or queued yet, newest first. */
    private suspend fun mediaToBackUp(known: Set<String>): List<MediaItem> {
        val g = applicationContext.graph
        if (!Media.hasAccess(applicationContext)) return emptyList()
        val enabled = g.db.backupBuckets().enabled().map { it.bucketId }.toSet()
        if (enabled.isEmpty()) return emptyList()
        val items = withContext(Dispatchers.IO) { Media.scan(applicationContext) }
        g.repo.syncBuckets(items)
        // Empty files can't be stored in Telegram, so skip them instead of failing forever.
        return items.filter { it.bucketId in enabled && it.size > 0 && "m:${it.id}" !in known }
    }

    private suspend fun queueMedia(item: MediaItem) {
        val g = applicationContext.graph
        val bucket = item.bucketName.replace("/", "-").trim().ifEmpty { "Other" }
        g.db.transfers().insert(
            TransferEntity(
                kind = Kind.UP,
                name = item.name,
                folderPath = FolderPath.join("Photos", bucket),
                source = item.uri.toString(),
                size = item.size,
                auto = true,
                syncKey = "m:${item.id}",
            )
        )
    }

    /** Folders chosen with the system folder picker (documents, downloads, ...). */
    private suspend fun queueDocumentFolders() {
        val g = applicationContext.graph
        for (folder in g.db.syncFolders().all()) {
            val items = try {
                withContext(Dispatchers.IO) { Saf.scan(applicationContext, Uri.parse(folder.treeUri)) }
            } catch (e: Exception) {
                continue // permission to this folder was revoked
            }
            for (item in items) {
                if (item.modified < folder.sinceMs) continue
                val key = "${item.uri}#${item.modified}#${item.size}"
                if (g.db.synced().count(key) > 0) continue
                if (g.db.transfers().bySyncKey(key) != null) continue
                g.db.transfers().insert(
                    TransferEntity(
                        kind = Kind.UP,
                        name = item.name,
                        folderPath = FolderPath.join(folder.target, item.relDir),
                        source = item.uri.toString(),
                        size = item.size,
                        auto = true,
                        syncKey = key,
                    )
                )
            }
        }
    }

    private companion object {
        const val BATCH = 40
        const val MAX_ROUNDS = 5000
    }
}

/**
 * Fires shortly after the gallery changes (a new photo or video), like Google Photos' instant backup,
 * then starts a backup pass and arms itself again for the next change.
 */
class MediaTriggerWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val g = applicationContext.graph
        if (g.prefs.hasSession && g.prefs.autoSync) {
            Scheduler.syncNow(applicationContext, g.prefs)
            Scheduler.armMediaTrigger(applicationContext, g.prefs, fromWorker = true)
        }
        return Result.success()
    }
}
