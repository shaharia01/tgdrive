package com.tgdrive.app.tg

import android.content.Context
import android.net.Uri
import androidx.room.withTransaction
import com.tgdrive.app.AppGraph
import com.tgdrive.app.data.BackupBucketEntity
import com.tgdrive.app.data.FileEntity
import com.tgdrive.app.data.FolderEntity
import com.tgdrive.app.data.Kind
import com.tgdrive.app.data.Status
import com.tgdrive.app.data.TransferEntity
import com.tgdrive.app.util.FolderPath
import com.tgdrive.app.util.Media
import com.tgdrive.app.util.MediaItem
import com.tgdrive.app.util.Saf
import com.tgdrive.app.work.Scheduler
import com.tgdrive.app.work.TransferRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

const val ROOT_TOPIC = 1L

enum class LoginResult { SIGNED_IN, PASSWORD_NEEDED }

/** All Telegram-facing logic: login, folder/file operations and keeping the local index current. */
class Repository(private val g: AppGraph) {
    private val readyLock = Mutex()
    private val topicLock = Mutex()
    private var ready = false

    val folders: Flow<List<FolderEntity>> get() = g.db.folders().observeAll()

    fun filesIn(topicId: Long): Flow<List<FileEntity>> = g.db.files().observeInTopic(topicId)

    // ------------------------------------------------------------------ login

    suspend fun startLogin(apiId: Int, apiHash: String, phone: String) {
        ready = false
        g.bridge.init(apiId, apiHash, null)
        g.bridge.sendCode(phone)
        g.prefs.apiId = apiId
        g.prefs.apiHash = apiHash
    }

    suspend fun submitCode(code: String): LoginResult {
        val needsPassword = g.bridge.signInCode(code)
        if (needsPassword) return LoginResult.PASSWORD_NEEDED
        finishLogin()
        return LoginResult.SIGNED_IN
    }

    suspend fun submitPassword(password: String) {
        g.bridge.signInPassword(password)
        finishLogin()
    }

    private suspend fun finishLogin() {
        g.prefs.session = g.bridge.sessionString()
        g.prefs.accountName = runCatching { g.bridge.me() }.getOrNull()
        // The login code is already spent here, so don't fail the whole sign-in if group setup hiccups:
        // ensureReady() creates or finds the storage group again the next time it is needed.
        val peer = runCatching { g.bridge.ensureStorage() }.getOrNull()
        if (peer != null) {
            g.prefs.storageId = peer.id
            g.prefs.storageHash = peer.hash
            ready = true
        }
    }

    /** Connects with the saved session (once per process). Throws if there is no usable session. */
    suspend fun ensureReady() {
        readyLock.withLock {
            if (ready) return
            val apiHash = g.prefs.apiHash
            val session = g.prefs.session
            if (g.prefs.apiId == 0 || apiHash.isNullOrEmpty() || session.isNullOrEmpty()) {
                throw IllegalStateException("Not signed in")
            }
            if (!g.bridge.init(g.prefs.apiId, apiHash, session)) {
                throw IllegalStateException("AuthKeyUnregistered: the session is no longer valid")
            }
            if (g.prefs.storageId == 0L) {
                val peer = g.bridge.ensureStorage()
                g.prefs.storageId = peer.id
                g.prefs.storageHash = peer.hash
            } else {
                g.bridge.setStorage(StoragePeer(g.prefs.storageId, g.prefs.storageHash))
            }
            ready = true
        }
    }

    suspend fun logout(context: Context) {
        Scheduler.cancelAll(context)
        runCatching { g.bridge.logout() }
        ready = false
        g.prefs.clearAccount()
        withContext(Dispatchers.IO) { g.db.clearAllTables() }
    }

    // ------------------------------------------------------------------ index

    /** Pulls the folder list and any new files from Telegram into the local cache. */
    suspend fun refresh(full: Boolean = false) {
        ensureReady()
        val topics = g.bridge.listTopics()
        val since = if (full) 0L else g.prefs.lastMsgId
        val result = g.bridge.syncMessages(since)
        g.db.withTransaction {
            g.db.folders().clear()
            g.db.folders().insertAll(topics.map { FolderEntity(it.id, FolderPath.normalize(it.title)) })
            if (full) g.db.files().clear()
            g.db.files().upsertAll(
                result.files.map { FileEntity(it.id, it.topic, it.name, it.size, it.mime, it.dateMs) }
            )
            g.db.files().deleteOrphans()
        }
        g.prefs.lastMsgId = maxOf(result.maxId, since)
    }

    // ------------------------------------------------------------------ folders

    /** Topic id for [path], creating the topic if needed. The root folder is Telegram's General topic. */
    suspend fun ensureTopic(path: String): Long {
        val clean = FolderPath.normalize(path)
        if (clean.isEmpty()) return ROOT_TOPIC
        return topicLock.withLock {
            g.db.folders().byPath(clean)?.topicId ?: run {
                ensureReady()
                val id = g.bridge.createTopic(clean)
                g.db.folders().insert(FolderEntity(id, clean))
                id
            }
        }
    }

    suspend fun createFolder(path: String) {
        ensureTopic(path)
    }

    /** Renames a folder together with everything nested inside it. */
    suspend fun renameFolder(oldPath: String, newPath: String) {
        val target = FolderPath.normalize(newPath)
        if (target.isEmpty() || target == oldPath) return
        ensureReady()
        val affected = g.db.folders().all().filter { FolderPath.isSameOrInside(it.path, oldPath) }
        for (f in affected) {
            val renamed = target + f.path.removePrefix(oldPath)
            g.bridge.renameTopic(f.topicId, renamed)
            g.db.folders().insert(FolderEntity(f.topicId, renamed))
        }
    }

    /** Deletes a folder, everything nested inside it, and all their files, from Telegram. */
    suspend fun deleteFolder(path: String) {
        ensureReady()
        val affected = g.db.folders().all().filter { FolderPath.isSameOrInside(it.path, path) }
        for (f in affected) {
            g.bridge.deleteTopic(f.topicId)
            g.db.files().deleteTopic(f.topicId)
            g.db.folders().delete(f.topicId)
        }
    }

    suspend fun deleteFile(file: FileEntity) {
        ensureReady()
        g.bridge.deleteMessages(listOf(file.msgId))
        g.db.files().delete(file.msgId)
    }

    // ------------------------------------------------------------------ transfers

    suspend fun enqueueUploads(context: Context, folderPath: String, uris: List<Uri>) {
        for (uri in uris) {
            val meta = withContext(Dispatchers.IO) { Saf.meta(context.contentResolver, uri) }
            g.db.transfers().insert(
                TransferEntity(
                    kind = Kind.UP,
                    name = meta.name,
                    folderPath = FolderPath.normalize(folderPath),
                    source = uri.toString(),
                    size = meta.size,
                )
            )
        }
        Scheduler.kickTransfers(context)
    }

    /** Queues a download and returns its transfer id. With [open] the app opens the file when it is done. */
    suspend fun enqueueDownload(context: Context, file: FileEntity, open: Boolean = false): Long {
        val id = g.db.transfers().insert(
            TransferEntity(kind = Kind.DOWN, name = file.name, msgId = file.msgId, size = file.size, openAfter = open)
        )
        Scheduler.kickTransfers(context)
        return id
    }

    /**
     * A copy of [file] that is already on this phone, or null. Checks where we saved it earlier,
     * then looks for a file with the same name and size (such as the original that was backed up).
     */
    suspend fun resolveLocal(context: Context, file: FileEntity): Uri? = withContext(Dispatchers.IO) {
        val linked = g.db.links().get(file.msgId)?.uri?.let { Uri.parse(it) }
        if (linked != null && Media.exists(context, linked)) return@withContext linked
        val found = Media.findLocal(context, file.name, file.size, file.mime)
        if (found != null && Media.exists(context, found)) found else null
    }

    /** Remembers every gallery folder; Camera is switched on for backup the first time it is seen. */
    suspend fun syncBuckets(items: List<MediaItem>) {
        g.db.backupBuckets().insertIgnore(
            Media.buckets(items).map { BackupBucketEntity(it.id, it.name, enabled = it.name.equals("Camera", ignoreCase = true)) }
        )
    }

    suspend fun retry(context: Context, t: TransferEntity) {
        g.db.transfers().requeue(t.id)
        if (t.auto) Scheduler.syncNow(context, g.prefs) else Scheduler.kickTransfers(context)
    }

    suspend fun cancel(t: TransferEntity) {
        val current = g.db.transfers().get(t.id) ?: return
        if (current.status != Status.QUEUED && current.status != Status.RUNNING) return
        if (current.status == Status.RUNNING) TransferRegistry.cancel(t.id)
        g.db.transfers().setStatus(t.id, Status.CANCELLED, null)
    }
}
