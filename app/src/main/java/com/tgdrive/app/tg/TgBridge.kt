package com.tgdrive.app.tg

import android.content.ContentResolver
import android.net.Uri
import android.os.ParcelFileDescriptor
import com.chaquo.python.PyObject
import com.chaquo.python.Python
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

data class RemoteTopic(val id: Long, val title: String)
data class RemoteFile(
    val id: Long,
    val topic: Long,
    val name: String,
    val size: Long,
    val mime: String,
    val dateMs: Long,
)
data class SyncResult(val maxId: Long, val files: List<RemoteFile>)
data class StoragePeer(val id: Long, val hash: Long)

/** Called from the Python thread during a transfer. Return false to abort it. */
interface ProgressListener {
    fun onProgress(done: Long, total: Long): Boolean
}

/** Thin, typed wrapper around python/tgbackend.py. Every call blocks, so each runs on Dispatchers.IO. */
class TgBridge {
    private val module: PyObject by lazy { Python.getInstance().getModule("tgbackend") }

    private suspend fun <T> io(block: () -> T): T = withContext(Dispatchers.IO) { block() }

    private fun PyObject.asLong(): Long = this.toJava(Long::class.javaObjectType)
    private fun PyObject.asBool(): Boolean = this.toJava(Boolean::class.javaObjectType)

    // ---- login

    suspend fun init(apiId: Int, apiHash: String, session: String?): Boolean = io {
        module.callAttr("init", apiId, apiHash, session).toString() == "authorized"
    }

    suspend fun sendCode(phone: String) {
        io { module.callAttr("send_code", phone) }
    }

    /** Returns true when two-step verification (a password) is still needed. */
    suspend fun signInCode(code: String): Boolean = io {
        module.callAttr("sign_in_code", code).toString() == "password_needed"
    }

    suspend fun signInPassword(password: String) {
        io { module.callAttr("sign_in_password", password) }
    }

    suspend fun sessionString(): String = io { module.callAttr("session_string").toString() }

    suspend fun me(): String = io { module.callAttr("me").toString() }

    suspend fun logout() {
        io { module.callAttr("logout") }
    }

    // ---- storage group and folders

    suspend fun ensureStorage(): StoragePeer = io {
        val o = JSONObject(module.callAttr("ensure_storage").toString())
        StoragePeer(o.getLong("id"), o.getLong("hash"))
    }

    suspend fun setStorage(peer: StoragePeer) {
        io { module.callAttr("set_storage", peer.id, peer.hash) }
    }

    suspend fun listTopics(): List<RemoteTopic> = io {
        val arr = JSONArray(module.callAttr("list_topics").toString())
        (0 until arr.length()).map {
            val o = arr.getJSONObject(it)
            RemoteTopic(o.getLong("id"), o.getString("title"))
        }
    }

    suspend fun createTopic(title: String): Long = io {
        module.callAttr("create_topic", title).asLong()
    }

    suspend fun renameTopic(topicId: Long, title: String) {
        io { module.callAttr("rename_topic", topicId, title) }
    }

    suspend fun deleteTopic(topicId: Long) {
        io { module.callAttr("delete_topic", topicId) }
    }

    // ---- file index

    suspend fun syncMessages(sinceId: Long): SyncResult = io {
        val o = JSONObject(module.callAttr("sync_messages", sinceId).toString())
        val arr = o.getJSONArray("files")
        val files = (0 until arr.length()).map {
            val f = arr.getJSONObject(it)
            RemoteFile(
                id = f.getLong("id"),
                topic = f.getLong("topic"),
                name = f.getString("name"),
                size = f.getLong("size"),
                mime = f.getString("mime"),
                dateMs = f.getLong("date"),
            )
        }
        SyncResult(o.getLong("max_id"), files)
    }

    suspend fun deleteMessages(ids: List<Long>) {
        io { module.callAttr("delete_messages", JSONArray(ids).toString()) }
    }

    // ---- transfers

    /**
     * Uploads [uri] as an uncompressed document into the topic. Returns the new message id,
     * or -1 if the listener asked to stop.
     */
    suspend fun upload(
        resolver: ContentResolver,
        cacheDir: File,
        uri: Uri,
        name: String,
        size: Long,
        mime: String,
        topicId: Long,
        listener: ProgressListener,
    ): Long = io {
        val pfd = resolver.openFileDescriptor(uri, "r")
            ?: throw java.io.FileNotFoundException("Cannot open $uri")
        var result = module.callAttr("upload", pfd.detachFd(), name, size, mime, topicId, listener).asLong()
        if (result == -2L) {
            // The provider hands out a pipe (e.g. a cloud-backed file). Copy it to a normal file first.
            val tmp = File(cacheDir, "upload-" + UUID.randomUUID())
            try {
                resolver.openInputStream(uri)!!.use { input ->
                    tmp.outputStream().use { out -> input.copyTo(out) }
                }
                val copy = ParcelFileDescriptor.open(tmp, ParcelFileDescriptor.MODE_READ_ONLY)
                result = module.callAttr("upload", copy.detachFd(), name, tmp.length(), mime, topicId, listener).asLong()
            } finally {
                tmp.delete()
            }
        }
        result
    }

    /** Saves the preview image of a Telegram file to [path]. Returns false if the file has no preview. */
    suspend fun thumb(msgId: Long, path: String): Boolean = io {
        module.callAttr("thumb", msgId, path).asBool()
    }

    /** Streams a Telegram file into [fd] (Python closes it). Returns false if stopped early. */
    suspend fun download(msgId: Long, fd: Int, listener: ProgressListener): Boolean = io {
        module.callAttr("download", msgId, fd, listener).asBool()
    }
}
