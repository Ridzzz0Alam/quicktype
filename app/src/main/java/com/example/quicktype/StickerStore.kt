package com.example.quicktype

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import java.io.File
import java.io.FileOutputStream

/**
 * The user's saved stickers and GIFs, kept in the app's private storage (files/stickers).
 * They are added from the phone's gallery or shared to QuickType from other apps, and
 * sent into chats through [StickerProvider].
 */
object StickerStore {
    const val AUTHORITY = "com.example.quicktype.stickers"
    private const val MAX_BYTES = 20L * 1024 * 1024

    fun dir(ctx: Context): File = File(ctx.filesDir, "stickers").apply { mkdirs() }

    /** PNG copies made for apps that only accept PNG. */
    fun convertedDir(ctx: Context): File = File(ctx.cacheDir, "sticker_png").apply { mkdirs() }

    fun isGif(file: File) = file.extension.equals("gif", ignoreCase = true)

    /** Newest first. [gifs] picks the GIF tab or the sticker tab. */
    fun list(ctx: Context, gifs: Boolean): List<File> =
        dir(ctx).listFiles().orEmpty()
            .filter { it.isFile && mimeOf(it) != null && isGif(it) == gifs }
            .sortedByDescending { it.lastModified() }

    fun count(ctx: Context): Int = dir(ctx).listFiles().orEmpty().count { it.isFile && mimeOf(it) != null }

    fun mimeOf(file: File): String? = when (file.extension.lowercase()) {
        "gif" -> "image/gif"
        "png" -> "image/png"
        "webp" -> "image/webp"
        "jpg", "jpeg" -> "image/jpeg"
        else -> null
    }

    /**
     * Copies an image from [uri] into the sticker folder. Blocking: run it off the main thread.
     * Returns false if it isn't a GIF/PNG/WebP/JPEG or is too large.
     */
    fun import(ctx: Context, uri: Uri): Boolean = runCatching {
        val input = ctx.contentResolver.openInputStream(uri) ?: return false
        val tmp = File(dir(ctx), ".import_${System.nanoTime()}")
        input.use { inp ->
            FileOutputStream(tmp).use { out ->
                val buf = ByteArray(64 * 1024)
                var total = 0L
                while (true) {
                    val n = inp.read(buf)
                    if (n < 0) break
                    total += n
                    if (total > MAX_BYTES) {
                        out.close()
                        tmp.delete()
                        return false
                    }
                    out.write(buf, 0, n)
                }
            }
        }
        val ext = sniff(tmp)
        if (ext == null) {
            tmp.delete()
            return false
        }
        tmp.renameTo(File(dir(ctx), "${System.currentTimeMillis()}_${(1000..9999).random()}.$ext"))
    }.getOrDefault(false)

    /** Works out the real image type from the file's first bytes. */
    private fun sniff(file: File): String? {
        val h = ByteArray(12)
        val n = file.inputStream().use { it.read(h) }
        if (n < 12) return null
        fun at(i: Int, s: String) = s.indices.all { h[i + it] == s[it].code.toByte() }
        return when {
            at(0, "GIF8") -> "gif"
            h[0] == 0x89.toByte() && at(1, "PNG") -> "png"
            at(0, "RIFF") && at(8, "WEBP") -> "webp"
            h[0] == 0xFF.toByte() && h[1] == 0xD8.toByte() -> "jpg"
            else -> null
        }
    }

    fun delete(file: File) {
        file.delete()
    }

    fun uriFor(ctx: Context, file: File): Uri {
        val folder = if (file.parentFile == convertedDir(ctx)) "c" else "s"
        return Uri.parse("content://$AUTHORITY/$folder/${Uri.encode(file.name)}")
    }

    /** The file a provider URI points to, or null if it isn't one of ours. */
    fun resolve(ctx: Context, uri: Uri): File? {
        val seg = uri.pathSegments
        if (seg.size != 2) return null
        val name = seg[1]
        if (name.isEmpty() || name.contains('/') || name.startsWith(".")) return null
        val base = when (seg[0]) {
            "s" -> dir(ctx)
            "c" -> convertedDir(ctx)
            else -> return null
        }
        return File(base, name).takeIf { it.isFile && it.parentFile == base }
    }

    /** A PNG version of a static sticker, for apps that don't take WebP/JPEG. Blocking. */
    fun pngCopy(ctx: Context, file: File): File? {
        val out = File(convertedDir(ctx), file.nameWithoutExtension + ".png")
        if (out.isFile) return out
        val bmp = BitmapFactory.decodeFile(file.path) ?: return null
        FileOutputStream(out).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bmp.recycle()
        return out
    }
}
