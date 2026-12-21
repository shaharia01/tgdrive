package com.tgdrive.app.util

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns

/** Helpers for files and folders chosen through the system picker (Storage Access Framework). */
object Saf {
    data class Meta(val name: String, val size: Long)

    data class Item(
        val uri: Uri,
        val name: String,
        val size: Long,
        val modified: Long,
        /** Folder of the file below the chosen root, "" if directly inside it. */
        val relDir: String,
    )

    fun meta(resolver: ContentResolver, uri: Uri): Meta {
        var name = uri.lastPathSegment ?: "file"
        var size = -1L
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                if (!c.isNull(0)) name = c.getString(0)
                if (!c.isNull(1)) size = c.getLong(1)
            }
        }
        return Meta(name, size)
    }

    /** Display name of a picked tree, e.g. "Camera". */
    fun treeName(context: Context, tree: Uri): String {
        val docUri = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        var name: String? = null
        context.contentResolver.query(docUri, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)
            ?.use { c -> if (c.moveToFirst() && !c.isNull(0)) name = c.getString(0) }
        return name ?: "Folder"
    }

    /** All regular, non-hidden files below [tree] (sub-folders included, up to 8 levels deep). */
    fun scan(context: Context, tree: Uri): List<Item> {
        val out = ArrayList<Item>()
        walk(context.contentResolver, tree, DocumentsContract.getTreeDocumentId(tree), "", out, 0)
        return out
    }

    private fun walk(
        resolver: ContentResolver,
        tree: Uri,
        docId: String,
        rel: String,
        out: MutableList<Item>,
        depth: Int,
    ) {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
        )
        val subDirs = ArrayList<Pair<String, String>>()
        resolver.query(children, projection, null, null, null)?.use { c ->
            while (c.moveToNext()) {
                val id = c.getString(0) ?: continue
                val name = c.getString(1) ?: continue
                if (name.startsWith(".")) continue // hidden files, .thumbnails, .trashed-*
                val mime = c.getString(2)
                if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                    subDirs.add(id to name)
                } else {
                    val size = if (c.isNull(3)) -1L else c.getLong(3)
                    val modified = if (c.isNull(4)) 0L else c.getLong(4)
                    out.add(
                        Item(DocumentsContract.buildDocumentUriUsingTree(tree, id), name, size, modified, rel)
                    )
                }
            }
        }
        if (depth < 8) {
            for ((id, name) in subDirs) {
                walk(resolver, tree, id, if (rel.isEmpty()) name else "$rel/$name", out, depth + 1)
            }
        }
    }
}
