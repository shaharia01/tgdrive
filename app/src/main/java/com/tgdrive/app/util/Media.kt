package com.tgdrive.app.util

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.core.content.ContextCompat

/** One photo or video in the phone's gallery. */
data class MediaItem(
    val id: Long,
    val uri: Uri,
    val name: String,
    val size: Long,
    val mime: String,
    val takenMs: Long,
    val bucketId: Long,
    val bucketName: String,
    val isVideo: Boolean,
)

data class BucketInfo(val id: Long, val name: String, val count: Int)

/** Everything that touches the phone's gallery (MediaStore). Call the heavy functions off the main thread. */
object Media {

    fun permissions(): Array<String> =
        if (Build.VERSION.SDK_INT >= 33) {
            arrayOf(
                Manifest.permission.READ_MEDIA_IMAGES,
                Manifest.permission.READ_MEDIA_VIDEO,
                Manifest.permission.ACCESS_MEDIA_LOCATION,
            )
        } else {
            arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.ACCESS_MEDIA_LOCATION)
        }

    private fun granted(context: Context, permission: String) =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    fun hasAccess(context: Context): Boolean =
        if (Build.VERSION.SDK_INT >= 33) {
            granted(context, Manifest.permission.READ_MEDIA_IMAGES)
        } else {
            granted(context, Manifest.permission.READ_EXTERNAL_STORAGE)
        }

    private fun hasLocation(context: Context) = granted(context, Manifest.permission.ACCESS_MEDIA_LOCATION)

    /** All photos and videos on the phone, newest first. */
    fun scan(context: Context): List<MediaItem> {
        if (!hasAccess(context)) return emptyList()
        val out = ArrayList<MediaItem>()
        try {
            query(context, MediaStore.Images.Media.EXTERNAL_CONTENT_URI, false, out)
            query(context, MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true, out)
        } catch (e: SecurityException) {
            return emptyList()
        }
        out.sortByDescending { it.takenMs }
        return out
    }

    private fun query(context: Context, base: Uri, video: Boolean, out: MutableList<MediaItem>) {
        val projection = arrayOf(
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.MIME_TYPE,
            MediaStore.MediaColumns.DATE_TAKEN,
            MediaStore.MediaColumns.DATE_MODIFIED,
            MediaStore.MediaColumns.BUCKET_ID,
            MediaStore.MediaColumns.BUCKET_DISPLAY_NAME,
        )
        context.contentResolver.query(base, projection, null, null, null)?.use { c ->
            while (c.moveToNext()) {
                val id = c.getLong(0)
                val name = c.getString(1) ?: continue
                val size = if (c.isNull(2)) 0L else c.getLong(2)
                val mime = c.getString(3) ?: if (video) "video/*" else "image/*"
                val taken = if (c.isNull(4)) 0L else c.getLong(4)
                val modified = if (c.isNull(5)) 0L else c.getLong(5) * 1000
                val bucketId = if (c.isNull(6)) 0L else c.getLong(6)
                val bucketName = c.getString(7) ?: "Other"
                out.add(
                    MediaItem(
                        id = id,
                        uri = ContentUris.withAppendedId(base, id),
                        name = name,
                        size = size,
                        mime = mime,
                        takenMs = if (taken > 0) taken else modified,
                        bucketId = bucketId,
                        bucketName = bucketName,
                        isVideo = video,
                    )
                )
            }
        }
    }

    fun buckets(items: List<MediaItem>): List<BucketInfo> =
        items.groupBy { it.bucketId }.map { (id, list) -> BucketInfo(id, list.first().bucketName, list.size) }

    /** A photo's EXIF location is hidden unless the original is requested explicitly (and permitted). */
    fun originalOrSelf(context: Context, uri: Uri): Uri {
        if (uri.authority != MediaStore.AUTHORITY || !hasLocation(context)) return uri
        return try {
            MediaStore.setRequireOriginal(uri)
        } catch (e: Exception) {
            uri
        }
    }

    /** Is the content at [uri] still readable? */
    fun exists(context: Context, uri: Uri): Boolean = try {
        context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { true } ?: false
    } catch (e: Exception) {
        false
    }

    /** Finds a file on this phone with the same name and size (e.g. the original that was backed up). */
    fun findLocal(context: Context, name: String, size: Long, mime: String): Uri? {
        if (size <= 0) return null
        return try {
            val files = MediaStore.Files.getContentUri("external")
            context.contentResolver.query(
                files,
                arrayOf(MediaStore.MediaColumns._ID),
                "${MediaStore.MediaColumns.DISPLAY_NAME} = ? AND ${MediaStore.MediaColumns.SIZE} = ?",
                arrayOf(name, size.toString()),
                null,
            )?.use { c ->
                if (!c.moveToFirst()) return null
                val base = when {
                    mime.startsWith("image/") -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                    mime.startsWith("video/") -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                    else -> files
                }
                ContentUris.withAppendedId(base, c.getLong(0))
            }
        } catch (e: Exception) {
            null
        }
    }

    /** Opens the file in whatever app the user has for it. Returns false if no app can. */
    fun open(context: Context, uri: Uri, mime: String): Boolean {
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, mime)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            context.startActivity(intent)
            true
        } catch (e: ActivityNotFoundException) {
            false
        }
    }
}
