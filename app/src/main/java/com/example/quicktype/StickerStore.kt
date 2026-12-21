package com.example.quicktype

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest

/**
 * The user's saved stickers and GIFs, kept in the app's private storage (files/stickers).
 * They are added from the phone's gallery or shared to QuickType from other apps, and
 * sent into chats through [StickerProvider].
 */
object StickerStore {
    const val AUTHORITY = "com.example.quicktype.stickers"
    const val MAX_BYTES = 20L * 1024 * 1024

    fun dir(ctx: Context): File = File(ctx.filesDir, "stickers").apply { mkdirs() }

    /** PNG copies made for apps that only accept PNG. */
    fun convertedDir(ctx: Context): File = File(ctx.cacheDir, "sticker_png").apply { mkdirs() }

    fun isGif(file: File) = file.extension.equals("gif", ignoreCase = true)

    /** The MIME type WhatsApp (and apps copying it) accepts for real stickers, animated or not. */
    const val WA_STICKER_MIME = "image/webp.wasticker"

    /** True for an animated WebP (VP8X header with the animation flag) or a GIF. */
    fun isAnimated(file: File): Boolean = runCatching {
        if (isGif(file)) return true
        val h = ByteArray(21)
        val n = file.inputStream().use { it.read(h) }
        n == 21 && String(h, 0, 4) == "RIFF" && String(h, 8, 8) == "WEBPVP8X" && (h[20].toInt() and 0x02) != 0
    }.getOrDefault(false)

    /** Newest first. [gifs] picks the GIF tab or the sticker tab. */
    fun list(ctx: Context, gifs: Boolean): List<File> =
        dir(ctx).listFiles().orEmpty()
            .filter { mimeOf(it) != null && isGif(it) == gifs && it.isFile }
            .map { it to it.lastModified() } // read each date once: there can be thousands
            .sortedByDescending { it.second }
            .map { it.first }

    /** The stickers (or GIFs) sent most, most first, then most recently sent. */
    fun mostUsed(ctx: Context, gifs: Boolean, limit: Int = 60): List<File> {
        val uses = Prefs.stickerUses(ctx)
        if (uses.isEmpty()) return emptyList()
        return uses.entries
            .sortedWith(compareByDescending<Map.Entry<String, Pair<Int, Long>>> { it.value.first }.thenByDescending { it.value.second })
            .map { File(dir(ctx), it.key) }
            .filter { isGif(it) == gifs && it.isFile }
            .take(limit)
    }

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
    fun import(ctx: Context, uri: Uri): Boolean = importOne(ctx, uri, null) == Outcome.ADDED

    private enum class Outcome { ADDED, DUPLICATE, FAILED }

    /**
     * Imports all of [uris], skipping images that are already saved (same bytes).
     * Blocking. Returns how many were added and how many were already there.
     */
    fun importAll(ctx: Context, uris: List<Uri>): Pair<Int, Int> {
        val known = dir(ctx).listFiles().orEmpty()
            .filter { it.isFile && mimeOf(it) != null }
            .mapNotNull { runCatching { hash(it) }.getOrNull() }
            .toHashSet()
        val outcomes = uris.map { importOne(ctx, it, known) }
        return outcomes.count { it == Outcome.ADDED } to outcomes.count { it == Outcome.DUPLICATE }
    }

    private fun hash(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { inp ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = inp.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    /** Copies one image in; with [known] (hashes of saved images) it skips duplicates. */
    private fun importOne(ctx: Context, uri: Uri, known: MutableSet<String>?): Outcome = runCatching {
        val input = ctx.contentResolver.openInputStream(uri) ?: return Outcome.FAILED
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
                        return Outcome.FAILED
                    }
                    out.write(buf, 0, n)
                }
            }
        }
        val ext = sniff(tmp)
        if (ext == null) {
            tmp.delete()
            return Outcome.FAILED
        }
        if (known != null && !known.add(hash(tmp))) {
            tmp.delete()
            return Outcome.DUPLICATE
        }
        val saved = tmp.renameTo(File(dir(ctx), "${System.currentTimeMillis()}_${(1000..9999).random()}.$ext"))
        if (saved) Outcome.ADDED else Outcome.FAILED
    }.getOrDefault(Outcome.FAILED)

    /** Works out the real image type from the file's first bytes (gif, png, webp, jpg), or null. */
    fun sniff(file: File): String? {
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
