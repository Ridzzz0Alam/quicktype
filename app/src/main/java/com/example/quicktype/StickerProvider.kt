package com.example.quicktype

import android.content.ClipDescription
import android.content.ContentProvider
import android.content.ContentValues
import android.content.res.AssetFileDescriptor
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import java.io.FileNotFoundException

/**
 * Lets a chat app read one sticker the keyboard sends it. Not exported: apps only get
 * read access to the single file the keyboard hands them (a temporary URI grant).
 */
class StickerProvider : ContentProvider() {

    override fun onCreate(): Boolean = true

    override fun getType(uri: Uri): String? =
        context?.let { StickerStore.resolve(it, uri) }?.let { StickerStore.mimeOf(it) }

    override fun getStreamTypes(uri: Uri, mimeTypeFilter: String): Array<String>? {
        val mime = getType(uri) ?: return null
        val types = if (mime == "image/webp") arrayOf(mime, StickerStore.WA_STICKER_MIME) else arrayOf(mime)
        return types.filter { ClipDescription.compareMimeTypes(it, mimeTypeFilter) }.toTypedArray().ifEmpty { null }
    }

    // Also hands a WebP over when an app asks for WhatsApp's sticker type.
    override fun openTypedAssetFile(uri: Uri, mimeTypeFilter: String, opts: Bundle?): AssetFileDescriptor? {
        if (getStreamTypes(uri, mimeTypeFilter) == null) return super.openTypedAssetFile(uri, mimeTypeFilter, opts)
        return AssetFileDescriptor(openFile(uri, "r"), 0, AssetFileDescriptor.UNKNOWN_LENGTH)
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw SecurityException("Read only")
        val file = context?.let { StickerStore.resolve(it, uri) } ?: throw FileNotFoundException(uri.toString())
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun query(
        uri: Uri, projection: Array<out String>?, selection: String?,
        selectionArgs: Array<out String>?, sortOrder: String?,
    ): Cursor? {
        val file = context?.let { StickerStore.resolve(it, uri) } ?: return null
        val cols = projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        val row = cols.map {
            when (it) {
                OpenableColumns.DISPLAY_NAME -> file.name
                OpenableColumns.SIZE -> file.length()
                else -> null
            }
        }
        return MatrixCursor(cols, 1).apply { addRow(row) }
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = throw UnsupportedOperationException()
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
}
