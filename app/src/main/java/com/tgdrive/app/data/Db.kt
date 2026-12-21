package com.tgdrive.app.data

import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import kotlinx.coroutines.flow.Flow

object Kind {
    const val UP = "UP"
    const val DOWN = "DOWN"
}

object Status {
    const val QUEUED = "QUEUED"
    const val RUNNING = "RUNNING"
    const val DONE = "DONE"
    const val FAILED = "FAILED"
    const val CANCELLED = "CANCELLED"
}

/** A Telegram forum topic. [path] is the topic title, e.g. "Photos/2026". */
@Entity(tableName = "folders")
data class FolderEntity(
    @PrimaryKey val topicId: Long,
    val path: String,
)

/** A file message in the storage group, cached locally so browsing never waits on the network. */
@Entity(tableName = "files", indices = [Index("topicId")])
data class FileEntity(
    @PrimaryKey val msgId: Long,
    val topicId: Long,
    val name: String,
    val size: Long,
    val mime: String,
    val dateMs: Long,
)

@Entity(tableName = "transfers")
data class TransferEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val kind: String,
    val name: String,
    /** UP: destination folder path ("" = root). */
    val folderPath: String = "",
    /** UP: content:// uri of the source file. */
    val source: String = "",
    /** DOWN: Telegram message id. */
    val msgId: Long = 0,
    val size: Long = 0,
    val done: Long = 0,
    val status: String = Status.QUEUED,
    val error: String? = null,
    /** True for rows created by Wi-Fi auto-sync (processed by the auto-sync worker). */
    val auto: Boolean = false,
    val syncKey: String? = null,
    /** DOWN: open the file as soon as it has finished downloading. */
    val openAfter: Boolean = false,
    /** DOWN: where the finished download was saved. */
    val resultUri: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
)

/** Remembers which local files auto-sync has already uploaded. */
@Entity(tableName = "synced")
data class SyncedEntity(
    @PrimaryKey val syncKey: String,
    val at: Long,
)

/** A phone folder that auto-sync watches. */
@Entity(tableName = "sync_folders")
data class SyncFolderEntity(
    @PrimaryKey val treeUri: String,
    val label: String,
    /** Telegram folder path the files go to. Sub-folders become "<target>/<sub>". */
    val target: String,
    /** Only files modified at or after this time are uploaded (0 = everything). */
    val sinceMs: Long,
)

/** A gallery folder on the phone (MediaStore bucket) and whether it is backed up. */
@Entity(tableName = "backup_buckets")
data class BackupBucketEntity(
    @PrimaryKey val bucketId: Long,
    val name: String,
    val enabled: Boolean,
)

/** Where a Telegram file was saved on this phone, so it can be opened without downloading again. */
@Entity(tableName = "links")
data class LinkEntity(
    @PrimaryKey val msgId: Long,
    val uri: String,
)

@Dao
interface FolderDao {
    @Query("SELECT * FROM folders")
    fun observeAll(): Flow<List<FolderEntity>>

    @Query("SELECT * FROM folders")
    suspend fun all(): List<FolderEntity>

    @Query("SELECT * FROM folders WHERE path = :path LIMIT 1")
    suspend fun byPath(path: String): FolderEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(item: FolderEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(items: List<FolderEntity>)

    @Query("DELETE FROM folders WHERE topicId = :id")
    suspend fun delete(id: Long)

    @Query("DELETE FROM folders")
    suspend fun clear()
}

@Dao
interface FileDao {
    @Query("SELECT * FROM files WHERE topicId = :topicId ORDER BY name COLLATE NOCASE")
    fun observeInTopic(topicId: Long): Flow<List<FileEntity>>

    @Query("SELECT * FROM files WHERE msgId = :id")
    suspend fun get(id: Long): FileEntity?

    @Query("SELECT * FROM files WHERE mime LIKE 'image/%' OR mime LIKE 'video/%' ORDER BY dateMs DESC")
    fun observeMedia(): Flow<List<FileEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(item: FileEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(items: List<FileEntity>)

    @Query("DELETE FROM files WHERE msgId = :id")
    suspend fun delete(id: Long)

    @Query("DELETE FROM files WHERE topicId = :topicId")
    suspend fun deleteTopic(topicId: Long)

    @Query("DELETE FROM files WHERE topicId != 1 AND topicId NOT IN (SELECT topicId FROM folders)")
    suspend fun deleteOrphans()

    @Query("DELETE FROM files")
    suspend fun clear()
}

@Dao
interface TransferDao {
    @Query("SELECT * FROM transfers ORDER BY id DESC LIMIT 300")
    fun observeAll(): Flow<List<TransferEntity>>

    @Insert
    suspend fun insert(item: TransferEntity): Long

    @Query("SELECT * FROM transfers WHERE id = :id")
    suspend fun get(id: Long): TransferEntity?

    @Query("SELECT * FROM transfers WHERE status = 'QUEUED' AND auto = :auto ORDER BY id LIMIT 1")
    suspend fun nextQueued(auto: Boolean): TransferEntity?

    @Query("SELECT * FROM transfers WHERE syncKey = :key LIMIT 1")
    suspend fun bySyncKey(key: String): TransferEntity?

    /** Atomically takes a queued row. Returns 0 if it was cancelled or claimed in the meantime. */
    @Query("UPDATE transfers SET status = 'RUNNING', error = NULL WHERE id = :id AND status = 'QUEUED'")
    suspend fun claim(id: Long): Int

    @Query("UPDATE transfers SET status = :status, error = :error WHERE id = :id")
    suspend fun setStatus(id: Long, status: String, error: String?)

    @Query("UPDATE transfers SET done = :done WHERE id = :id")
    suspend fun setDone(id: Long, done: Long)

    @Query("UPDATE transfers SET size = :size WHERE id = :id")
    suspend fun setSize(id: Long, size: Long)

    @Query("UPDATE transfers SET status = 'QUEUED', error = NULL, done = 0 WHERE id = :id")
    suspend fun requeue(id: Long)

    @Query("UPDATE transfers SET status = 'QUEUED' WHERE status = 'RUNNING'")
    suspend fun resetRunning()

    @Query("DELETE FROM transfers WHERE id = :id")
    suspend fun delete(id: Long)

    @Query("UPDATE transfers SET resultUri = :uri WHERE id = :id")
    suspend fun setResult(id: Long, uri: String?)

    /** Auto-backup items that failed (e.g. no network) get another chance on the next run. */
    @Query("UPDATE transfers SET status = 'QUEUED', error = NULL, done = 0 WHERE auto = 1 AND status = 'FAILED'")
    suspend fun requeueFailedAuto()

    @Query("SELECT COUNT(*) FROM transfers WHERE auto = 1 AND status IN ('QUEUED', 'RUNNING')")
    suspend fun pendingAutoCount(): Int

    @Query("SELECT syncKey FROM transfers WHERE syncKey IS NOT NULL")
    suspend fun allSyncKeys(): List<String>

    @Query("DELETE FROM transfers WHERE status IN ('DONE', 'CANCELLED')")
    suspend fun clearFinished()
}

@Dao
interface SyncedDao {
    @Query("SELECT COUNT(*) FROM synced WHERE syncKey = :key")
    suspend fun count(key: String): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(item: SyncedEntity)

    @Query("SELECT syncKey FROM synced WHERE syncKey LIKE 'm:%'")
    suspend fun mediaKeys(): List<String>

    @Query("DELETE FROM synced")
    suspend fun clear()
}

@Dao
interface SyncFolderDao {
    @Query("SELECT * FROM sync_folders ORDER BY label")
    fun observeAll(): Flow<List<SyncFolderEntity>>

    @Query("SELECT * FROM sync_folders")
    suspend fun all(): List<SyncFolderEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(item: SyncFolderEntity)

    @Query("DELETE FROM sync_folders WHERE treeUri = :uri")
    suspend fun delete(uri: String)
}

@Dao
interface BucketDao {
    @Query("SELECT * FROM backup_buckets ORDER BY name COLLATE NOCASE")
    fun observeAll(): Flow<List<BackupBucketEntity>>

    @Query("SELECT * FROM backup_buckets WHERE enabled = 1")
    suspend fun enabled(): List<BackupBucketEntity>

    /** Existing rows keep the user's choice; only folders seen for the first time are added. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnore(items: List<BackupBucketEntity>)

    @Query("UPDATE backup_buckets SET enabled = :enabled WHERE bucketId = :id")
    suspend fun setEnabled(id: Long, enabled: Boolean)

    @Query("UPDATE backup_buckets SET enabled = :enabled")
    suspend fun setAllEnabled(enabled: Boolean)
}

@Dao
interface LinkDao {
    @Query("SELECT * FROM links WHERE msgId = :id")
    suspend fun get(id: Long): LinkEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(item: LinkEntity)
}

@Database(
    entities = [
        FolderEntity::class,
        FileEntity::class,
        TransferEntity::class,
        SyncedEntity::class,
        SyncFolderEntity::class,
        BackupBucketEntity::class,
        LinkEntity::class,
    ],
    version = 2,
    exportSchema = false,
)
abstract class AppDb : RoomDatabase() {
    abstract fun folders(): FolderDao
    abstract fun files(): FileDao
    abstract fun transfers(): TransferDao
    abstract fun synced(): SyncedDao
    abstract fun syncFolders(): SyncFolderDao
    abstract fun backupBuckets(): BucketDao
    abstract fun links(): LinkDao
}
