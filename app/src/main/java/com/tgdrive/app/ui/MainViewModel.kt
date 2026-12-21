package com.tgdrive.app.ui

import android.app.Application
import android.content.Intent
import android.database.ContentObserver
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import java.io.File
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.tgdrive.app.data.BackupBucketEntity
import com.tgdrive.app.data.FileEntity
import com.tgdrive.app.data.Status
import com.tgdrive.app.data.SyncFolderEntity
import com.tgdrive.app.data.TransferEntity
import com.tgdrive.app.graph
import com.tgdrive.app.tg.LoginResult
import com.tgdrive.app.tg.ROOT_TOPIC
import com.tgdrive.app.util.FolderPath
import com.tgdrive.app.util.Media
import com.tgdrive.app.util.MediaItem
import com.tgdrive.app.util.Saf
import com.tgdrive.app.util.friendlyError
import com.tgdrive.app.work.Scheduler
import androidx.compose.ui.graphics.ImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.transform
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

enum class LoginStep { CREDENTIALS, CODE, PASSWORD }

data class FolderRow(val name: String, val path: String)

/** One tile in the Photos grid: a photo on the phone, or one that only exists in Telegram. */
data class GridEntry(
    val key: String,
    val dateMs: Long,
    val local: MediaItem?,
    val cloud: FileEntity?,
    val backedUp: Boolean,
) {
    val isVideo: Boolean get() = local?.isVideo ?: (cloud?.mime?.startsWith("video/") == true)
}

data class BackupStatus(val total: Int, val done: Int)

data class OpenRequest(val uri: Uri, val mime: String)

class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val g = app.graph
    private val ctx: Application = app

    // ------------------------------------------------------------------ messages

    val messages = MutableSharedFlow<String>(extraBufferCapacity = 8)

    private fun fail(e: Throwable) {
        messages.tryEmit(friendlyError(e))
    }

    private fun launchSafely(block: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                block()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Throwable) {
                fail(e)
            }
        }
    }

    // ------------------------------------------------------------------ login

    val loggedIn = MutableStateFlow(g.prefs.hasSession)
    val loginStep = MutableStateFlow(LoginStep.CREDENTIALS)
    val loginBusy = MutableStateFlow(false)
    val loginError = MutableStateFlow<String?>(null)

    private fun login(block: suspend () -> Unit) {
        viewModelScope.launch {
            loginBusy.value = true
            loginError.value = null
            try {
                block()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Throwable) {
                loginError.value = friendlyError(e)
            } finally {
                loginBusy.value = false
            }
        }
    }

    fun requestCode(apiIdText: String, apiHash: String, phone: String) {
        val apiId = apiIdText.trim().toIntOrNull()
        val hash = apiHash.trim()
        val number = phone.trim().replace(" ", "")
        when {
            apiId == null || apiId <= 0 -> loginError.value = "api_id must be a number."
            hash.length < 16 -> loginError.value = "api_hash looks too short. Copy it from my.telegram.org."
            !number.startsWith("+") || number.length < 8 ->
                loginError.value = "Enter the phone number with its country code, e.g. +8801XXXXXXXXX."
            else -> login {
                g.repo.startLogin(apiId, hash, number)
                loginStep.value = LoginStep.CODE
            }
        }
    }

    fun submitCode(code: String) {
        if (code.isBlank()) {
            loginError.value = "Enter the code Telegram sent you."
            return
        }
        login {
            when (g.repo.submitCode(code)) {
                LoginResult.PASSWORD_NEEDED -> loginStep.value = LoginStep.PASSWORD
                LoginResult.SIGNED_IN -> onSignedIn()
            }
        }
    }

    fun submitPassword(password: String) {
        if (password.isEmpty()) {
            loginError.value = "Enter your two-step verification password."
            return
        }
        login {
            g.repo.submitPassword(password)
            onSignedIn()
        }
    }

    fun backToCredentials() {
        loginStep.value = LoginStep.CREDENTIALS
        loginError.value = null
    }

    private fun onSignedIn() {
        accountName.value = g.prefs.accountName
        loggedIn.value = true
        loginStep.value = LoginStep.CREDENTIALS
        Scheduler.scheduleAutoSync(ctx, g.prefs)
        refresh(full = true) // load the (usually empty) drive in the background
    }

    fun signOut() {
        launchSafely {
            g.repo.logout(ctx)
            path.value = ""
            wifiOnly.value = g.prefs.wifiOnly
            autoSync.value = false
            backupConfigured.value = false
            mediaItems.value = emptyList()
            loginStep.value = LoginStep.CREDENTIALS
            loggedIn.value = false
        }
    }

    // ------------------------------------------------------------------ browsing

    val path = MutableStateFlow("")
    val refreshing = MutableStateFlow(false)
    val accountName = MutableStateFlow(g.prefs.accountName)

    private val folders = g.repo.folders
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val subFolders: StateFlow<List<FolderRow>> = combine(path, folders) { current, all ->
        val prefix = if (current.isEmpty()) "" else "$current/"
        all.asSequence()
            .map { it.path }
            .filter { it.startsWith(prefix) && it.length > prefix.length }
            .map { it.removePrefix(prefix).substringBefore('/') }
            .distinct()
            .sortedBy { it.lowercase() }
            .map { FolderRow(it, FolderPath.join(current, it)) }
            .toList()
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    @OptIn(ExperimentalCoroutinesApi::class)
    val files: StateFlow<List<FileEntity>> = combine(path, folders) { current, all ->
        all.firstOrNull { it.path == current }?.topicId ?: if (current.isEmpty()) ROOT_TOPIC else -1L
    }
        .distinctUntilChanged()
        .flatMapLatest { g.repo.filesIn(it) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    fun open(folderPath: String) {
        path.value = folderPath
    }

    fun up() {
        path.value = FolderPath.parent(path.value)
    }

    fun refresh(full: Boolean = false) {
        if (refreshing.value || !loggedIn.value) return
        viewModelScope.launch {
            refreshing.value = true
            try {
                g.repo.refresh(full)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Throwable) {
                val text = friendlyError(e)
                messages.tryEmit(text)
                val raw = e.message.orEmpty()
                if (raw.contains("AuthKeyUnregistered") || raw.contains("SessionRevoked") ||
                    raw.contains("UserDeactivated")
                ) {
                    g.repo.logout(ctx)
                    loggedIn.value = false
                }
            } finally {
                refreshing.value = false
            }
        }
    }

    init {
        if (loggedIn.value) refresh()
    }

    // ------------------------------------------------------------------ file and folder actions

    fun createFolder(name: String) {
        val clean = FolderPath.normalize(name)
        if (clean.isEmpty()) return
        launchSafely { g.repo.createFolder(FolderPath.join(path.value, clean)) }
    }

    fun renameFolder(oldPath: String, newName: String) {
        val leaf = FolderPath.normalize(newName).replace("/", " ").trim()
        if (leaf.isEmpty()) return
        launchSafely { g.repo.renameFolder(oldPath, FolderPath.join(FolderPath.parent(oldPath), leaf)) }
    }

    fun deleteFolder(folderPath: String) {
        launchSafely {
            g.repo.deleteFolder(folderPath)
            if (FolderPath.isSameOrInside(path.value, folderPath)) path.value = FolderPath.parent(folderPath)
        }
    }

    fun deleteFile(file: FileEntity) {
        launchSafely { g.repo.deleteFile(file) }
    }

    fun upload(uris: List<Uri>) {
        if (uris.isEmpty()) return
        for (uri in uris) {
            // Keep read access for the background worker, even if the app is restarted before it runs.
            runCatching {
                ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }
        val target = path.value
        launchSafely {
            g.repo.enqueueUploads(ctx, target, uris)
            messages.tryEmit("Uploading ${uris.size} file(s)…")
        }
    }

    fun download(file: FileEntity) {
        launchSafely {
            g.repo.enqueueDownload(ctx, file)
            messages.tryEmit("Downloading ${file.name} to Downloads/TgDrive")
        }
    }

    /** Link that opens a file (or its folder) in the Telegram app. */
    fun telegramLink(file: FileEntity?): Uri {
        val chat = g.prefs.storageId
        val topic = file?.topicId ?: ROOT_TOPIC
        val base = "https://t.me/c/$chat"
        return Uri.parse(
            when {
                file == null -> if (topic == ROOT_TOPIC) base + "/1" else "$base/$topic"
                topic == ROOT_TOPIC -> "$base/${file.msgId}"
                else -> "$base/$topic/${file.msgId}"
            }
        )
    }

    fun topicIdOfCurrent(): Long =
        folders.value.firstOrNull { it.path == path.value }?.topicId ?: ROOT_TOPIC

    // ------------------------------------------------------------------ photos and backup

    val mediaAccess = MutableStateFlow(Media.hasAccess(ctx))
    private val mediaItems = MutableStateFlow<List<MediaItem>>(emptyList())
    val backupConfigured = MutableStateFlow(g.prefs.backupConfigured)
    val backupStatus = MutableStateFlow(BackupStatus(0, 0))

    val buckets: StateFlow<List<BackupBucketEntity>> = g.db.backupBuckets().observeAll()
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val bucketCounts: StateFlow<Map<Long, Int>> = mediaItems
        .map { list -> list.groupingBy { it.bucketId }.eachCount() }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())

    /** Photos on the phone plus photos that only exist in Telegram, newest first. */
    val gridEntries: StateFlow<List<GridEntry>> = combine(mediaItems, g.db.files().observeMedia()) { local, cloud ->
        val remote = cloud.map { it.name to it.size }.toHashSet()
        val onPhone = local.map { it.name to it.size }.toHashSet()
        val entries = ArrayList<GridEntry>(local.size + cloud.size)
        for (m in local) {
            entries.add(GridEntry("l:${m.id}", m.takenMs, m, null, (m.name to m.size) in remote))
        }
        for (f in cloud) {
            if ((f.name to f.size) !in onPhone) entries.add(GridEntry("c:${f.msgId}", f.dateMs, null, f, true))
        }
        entries.sortByDescending { it.dateMs }
        entries as List<GridEntry>
    }
        .conflate() // uploads change the file list constantly: rebuild the grid at most about once a second
        .transform { emit(it); delay(800) }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private var loadJob: Job? = null

    /** Reads the gallery from the phone. */
    fun loadMedia() {
        if (!Media.hasAccess(ctx)) {
            mediaAccess.value = false
            return
        }
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            try {
                val items = withContext(Dispatchers.IO) { Media.scan(ctx) }
                mediaItems.value = items
                g.repo.syncBuckets(items)
                refreshBackupStatus()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Throwable) {
                fail(e)
            }
        }
    }

    fun onMediaPermissionResult() {
        val ok = Media.hasAccess(ctx)
        mediaAccess.value = ok
        if (ok) {
            loadMedia()
            Scheduler.scheduleAutoSync(ctx, g.prefs)
        } else {
            messages.tryEmit("Without access to your photos and videos there is nothing to back up.")
        }
    }

    fun refreshBackupStatus() {
        viewModelScope.launch(Dispatchers.IO) {
            val enabled = g.db.backupBuckets().enabled().map { it.bucketId }.toHashSet()
            val keys = g.db.synced().mediaKeys().toHashSet()
            val items = mediaItems.value.filter { it.bucketId in enabled && it.size > 0 }
            backupStatus.value = BackupStatus(items.size, items.count { "m:${it.id}" in keys })
        }
    }

    fun setBucketEnabled(id: Long, enabled: Boolean) {
        launchSafely {
            g.db.backupBuckets().setEnabled(id, enabled)
            refreshBackupStatus()
            if (enabled && g.prefs.autoSync) Scheduler.syncNow(ctx, g.prefs)
        }
    }

    fun setAllBuckets(enabled: Boolean) {
        launchSafely {
            g.db.backupBuckets().setAllEnabled(enabled)
            refreshBackupStatus()
            if (enabled && g.prefs.autoSync) Scheduler.syncNow(ctx, g.prefs)
        }
    }

    /** "Start backup": remember the folder choice, switch automatic backup on and begin. */
    fun startBackup() {
        g.prefs.backupConfigured = true
        backupConfigured.value = true
        setAutoSync(true)
    }

    private val mediaObserver = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) {
            reloadJob?.cancel()
            reloadJob = viewModelScope.launch {
                delay(1500)
                if (mediaAccess.value) loadMedia()
            }
        }
    }
    private var reloadJob: Job? = null

    init {
        ctx.contentResolver.registerContentObserver(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, true, mediaObserver)
        ctx.contentResolver.registerContentObserver(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true, mediaObserver)
        if (loggedIn.value && mediaAccess.value) loadMedia()
    }

    override fun onCleared() {
        ctx.contentResolver.unregisterContentObserver(mediaObserver)
        super.onCleared()
    }

    // ------------------------------------------------------------------ opening files

    val openEvents = MutableSharedFlow<OpenRequest>(extraBufferCapacity = 4)

    /** Set when a tapped file is not on this phone; the UI then asks whether to download it. */
    val notOnPhone = MutableStateFlow<FileEntity?>(null)

    private val pendingOpenId = MutableStateFlow<Long?>(null)

    /** The download the user is currently waiting on in order to open a file. */
    private val pendingTransfer = combine(pendingOpenId, g.db.transfers().observeAll()) { id, list ->
        id?.let { wanted -> list.firstOrNull { it.id == wanted } }
    }

    val opening: StateFlow<com.tgdrive.app.data.TransferEntity?> = pendingTransfer
        .map { t -> t?.takeIf { it.status == Status.QUEUED || it.status == Status.RUNNING } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    init {
        viewModelScope.launch {
            pendingTransfer.collect { t ->
                if (t == null) return@collect
                when (t.status) {
                    Status.DONE -> {
                        pendingOpenId.value = null
                        val uri = t.resultUri
                        if (uri != null) {
                            val mime = g.db.files().get(t.msgId)?.mime ?: "*/*"
                            openEvents.emit(OpenRequest(Uri.parse(uri), mime))
                        }
                    }
                    Status.FAILED -> {
                        pendingOpenId.value = null
                        messages.tryEmit(t.error ?: "Download failed.")
                    }
                    Status.CANCELLED -> pendingOpenId.value = null
                    else -> {}
                }
            }
        }
    }

    /** Photo or video that is on the phone: open it straight away. */
    fun openLocal(item: MediaItem) {
        openEvents.tryEmit(OpenRequest(item.uri, item.mime))
    }

    /** Opens a drive file from the phone if a copy exists here; otherwise asks what to do. */
    fun openFile(file: FileEntity) {
        launchSafely {
            val local = g.repo.resolveLocal(ctx, file)
            if (local != null) openEvents.emit(OpenRequest(local, file.mime)) else notOnPhone.value = file
        }
    }

    fun downloadAndOpen(file: FileEntity) {
        notOnPhone.value = null
        launchSafely { pendingOpenId.value = g.repo.enqueueDownload(ctx, file, open = true) }
    }

    fun cancelOpening() {
        val t = opening.value ?: return
        pendingOpenId.value = null
        launchSafely { g.repo.cancel(t) }
    }

    /** Preview picture for a photo that only exists in Telegram (cached on disk). */
    suspend fun cloudThumb(file: FileEntity): ImageBitmap? = Thumbs.cloud(ctx, file.msgId) { path ->
        g.bridge.thumb(file.msgId, path)
    }

    // ------------------------------------------------------------------ transfers

    val transfers: StateFlow<List<TransferEntity>> = g.db.transfers().observeAll()
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    fun cancel(t: TransferEntity) = launchSafely { g.repo.cancel(t) }
    fun retry(t: TransferEntity) = launchSafely { g.repo.retry(ctx, t) }
    fun clearFinished() = launchSafely { g.db.transfers().clearFinished() }

    // ------------------------------------------------------------------ settings

    val wifiOnly = MutableStateFlow(g.prefs.wifiOnly)
    val autoSync = MutableStateFlow(g.prefs.autoSync)

    val syncFolders: StateFlow<List<SyncFolderEntity>> = g.db.syncFolders().observeAll()
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    fun setWifiOnly(value: Boolean) {
        g.prefs.wifiOnly = value
        wifiOnly.value = value
        Scheduler.scheduleAutoSync(ctx, g.prefs)
    }

    fun setAutoSync(value: Boolean) {
        g.prefs.autoSync = value
        autoSync.value = value
        Scheduler.scheduleAutoSync(ctx, g.prefs)
        if (value) Scheduler.syncNow(ctx, g.prefs)
    }

    fun syncNow() {
        if (!g.prefs.autoSync) {
            messages.tryEmit("Turn on auto-sync first.")
            return
        }
        Scheduler.syncNow(ctx, g.prefs)
        messages.tryEmit("Checking watched folders…")
    }

    fun addSyncFolder(tree: Uri, includeExisting: Boolean) {
        runCatching {
            ctx.contentResolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        launchSafely {
            val label = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { Saf.treeName(ctx, tree) }
            g.db.syncFolders().insert(
                SyncFolderEntity(
                    treeUri = tree.toString(),
                    label = label,
                    target = FolderPath.join("Auto Upload", label),
                    sinceMs = if (includeExisting) 0L else System.currentTimeMillis(),
                )
            )
            if (g.prefs.autoSync) Scheduler.syncNow(ctx, g.prefs)
        }
    }

    fun removeSyncFolder(folder: SyncFolderEntity) {
        launchSafely {
            g.db.syncFolders().delete(folder.treeUri)
            runCatching {
                ctx.contentResolver.releasePersistableUriPermission(
                    Uri.parse(folder.treeUri), Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
        }
    }

    fun rebuildIndex() {
        refresh(full = true)
        messages.tryEmit("Rebuilding the index from Telegram…")
    }
}
