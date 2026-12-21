package com.tgdrive.app.work

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import com.tgdrive.app.AppGraph
import com.tgdrive.app.data.FileEntity
import com.tgdrive.app.data.Kind
import com.tgdrive.app.data.LinkEntity
import com.tgdrive.app.data.Status
import com.tgdrive.app.data.SyncedEntity
import com.tgdrive.app.data.TransferEntity
import com.tgdrive.app.tg.ProgressListener
import com.tgdrive.app.util.Media
import com.tgdrive.app.util.friendlyError
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import java.net.URLConnection
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/** Ids of transfers the user cancelled while they were running. The Python side polls this. */
object TransferRegistry {
    private val cancelled = ConcurrentHashMap.newKeySet<Long>()
    fun cancel(id: Long) { cancelled.add(id) }
    fun isCancelled(id: Long) = cancelled.contains(id)
    fun forget(id: Long) { cancelled.remove(id) }
}

/** Runs queued transfers one after another. Used by both the manual and the auto-sync workers. */
class TransferEngine(private val g: AppGraph) {

    /** Processes every queued transfer of the given kind. Returns how many failed. */
    suspend fun runQueue(
        context: Context,
        auto: Boolean,
        report: suspend (title: String, done: Long, total: Long) -> Unit,
    ): Int {
        var failures = 0
        val dao = g.db.transfers()
        while (currentCoroutineContext().isActive) {
            val t = dao.nextQueued(auto) ?: break
            if (dao.claim(t.id) == 0) continue
            val progress = AtomicLong(0)
            val total = AtomicLong(t.size)
            val job = currentCoroutineContext()[Job]
            val listener = object : ProgressListener {
                override fun onProgress(done: Long, total0: Long): Boolean {
                    progress.set(done)
                    if (total0 > 0) total.set(total0)
                    return job?.isActive != false && !TransferRegistry.isCancelled(t.id)
                }
            }
            try {
                coroutineScope {
                    val ticker = launch {
                        while (true) {
                            val d = progress.get()
                            val tot = total.get()
                            dao.setDone(t.id, d)
                            if (tot > 0 && tot != t.size) dao.setSize(t.id, tot)
                            report(t.name, d, tot)
                            delay(600)
                        }
                    }
                    try {
                        val finished = if (t.kind == Kind.UP) upload(context, t, listener, total) else download(context, t, listener)
                        withContext(NonCancellable) {
                            when {
                                finished -> {
                                    dao.setDone(t.id, total.get().coerceAtLeast(progress.get()))
                                    dao.setStatus(t.id, Status.DONE, null)
                                    // Backed-up photos are remembered in `synced`; don't clutter the list with thousands of rows.
                                    if (t.auto) dao.delete(t.id)
                                }
                                TransferRegistry.isCancelled(t.id) -> dao.setStatus(t.id, Status.CANCELLED, null)
                                else -> dao.setStatus(t.id, Status.QUEUED, null) // interrupted; resumes later
                            }
                        }
                    } finally {
                        ticker.cancel()
                    }
                }
            } catch (e: CancellationException) {
                withContext(NonCancellable) {
                    val status = if (TransferRegistry.isCancelled(t.id)) Status.CANCELLED else Status.QUEUED
                    dao.setStatus(t.id, status, null)
                }
                throw e
            } catch (e: java.io.FileNotFoundException) {
                // The file was deleted or its permission revoked. Retrying can't help.
                withContext(NonCancellable) { dao.setStatus(t.id, Status.CANCELLED, "The file is no longer on this phone") }
            } catch (e: Throwable) {
                failures++
                withContext(NonCancellable) { dao.setStatus(t.id, Status.FAILED, friendlyError(e)) }
            } finally {
                TransferRegistry.forget(t.id)
            }
        }
        return failures
    }

    private suspend fun upload(
        context: Context,
        t: TransferEntity,
        listener: ProgressListener,
        total: AtomicLong,
    ): Boolean {
        g.repo.ensureReady()
        val uri = Media.originalOrSelf(context, Uri.parse(t.source))
        val mime = context.contentResolver.getType(uri)
            ?: URLConnection.guessContentTypeFromName(t.name)
            ?: "application/octet-stream"
        val topic = g.repo.ensureTopic(t.folderPath)
        val msgId = g.bridge.upload(
            context.contentResolver, context.cacheDir, uri, t.name, t.size, mime, topic, listener,
        )
        if (msgId < 0) return false
        g.db.files().upsert(
            FileEntity(msgId, topic, t.name, total.get().takeIf { it > 0 } ?: t.size, mime, System.currentTimeMillis())
        )
        t.syncKey?.let { g.db.synced().insert(SyncedEntity(it, System.currentTimeMillis())) }
        return true
    }

    private suspend fun download(context: Context, t: TransferEntity, listener: ProgressListener): Boolean {
        g.repo.ensureReady()
        val resolver = context.contentResolver
        val mime = g.db.files().get(t.msgId)?.mime ?: "application/octet-stream"
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, t.name)
            put(MediaStore.Downloads.MIME_TYPE, mime)
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/TgDrive")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val target = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw java.io.IOException("Couldn't create a file in Downloads")
        var ok = false
        try {
            val pfd = resolver.openFileDescriptor(target, "w")
                ?: throw java.io.IOException("Couldn't open the file in Downloads")
            ok = g.bridge.download(t.msgId, pfd.detachFd(), listener)
            return ok
        } finally {
            withContext(NonCancellable) {
                if (ok) {
                    resolver.update(target, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
                    g.db.transfers().setResult(t.id, target.toString())
                    g.db.links().upsert(LinkEntity(t.msgId, target.toString()))
                } else {
                    resolver.delete(target, null, null)
                }
            }
        }
    }
}
