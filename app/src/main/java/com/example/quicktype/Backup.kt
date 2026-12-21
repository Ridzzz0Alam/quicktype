package com.example.quicktype

import android.content.Context
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.SecureRandom
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Back up and restore, as one zip file the user saves wherever they like (Google Drive,
 * through Android's own save screen, so QuickType needs no Google sign-in).
 *
 * The zip holds `quicktype-backup.json` (saved emails, text shortcuts, My dictionary words and
 * the vault) and `stickers/` (the sticker and GIF files). Vault logins are encrypted with a
 * passphrase the user picks (PBKDF2 + AES-GCM): the phone's Keystore key can't leave the phone,
 * so the passphrase is what opens them on another phone. API keys and clipboard history are
 * never included. All functions here are blocking: run them off the main thread.
 */
object Backup {
    private const val MANIFEST = "quicktype-backup.json"
    private const val STICKERS = "stickers/"
    private const val ITERATIONS = 210_000
    private const val MIN_ITERATIONS = 100_000
    private const val MAX_ITERATIONS = 2_000_000
    private const val MAX_MANIFEST = 4 * 1024 * 1024
    private val EMAIL = Regex("^[^@\\s]+@[^@\\s]+\\.[a-zA-Z]{2,}$")

    class WrongPassphrase : Exception()

    /** What a restore found and did. [vault] is the still-locked vault part, if the backup has one. */
    data class Restored(
        val emails: Int, val shortcuts: Int, val words: Int, val stickers: Int,
        val vault: JSONObject?, val vaultCount: Int,
    )

    /** Writes the backup to [uri]. [vault] = logins to include (null: leave passwords out). */
    fun write(ctx: Context, uri: Uri, vault: List<VaultEntry>?, passphrase: String?) {
        val json = JSONObject()
            .put("version", 1)
            .put("created", System.currentTimeMillis())
            .put("emails", JSONArray(Prefs.savedEmails(ctx)))
            .put("shortcuts", JSONArray().apply {
                Prefs.snippets(ctx).forEach { put(JSONObject().put("key", it.key).put("text", it.text)) }
            })
            .put("words", JSONArray(Prefs.learnedWords(ctx).toList()))
        if (vault != null && passphrase != null) {
            json.put("vault", encryptVault(vault, passphrase))
            json.put("vaultCount", vault.size)
        }
        val out = ctx.contentResolver.openOutputStream(uri, "w") ?: error("Can't write there")
        ZipOutputStream(out.buffered()).use { zip ->
            // Images are already compressed: the fastest level keeps big sticker sets quick.
            zip.setLevel(java.util.zip.Deflater.BEST_SPEED)
            zip.putNextEntry(ZipEntry(MANIFEST))
            zip.write(json.toString().toByteArray(Charsets.UTF_8))
            zip.closeEntry()
            val buf = ByteArray(64 * 1024)
            StickerStore.dir(ctx).listFiles().orEmpty()
                .filter { it.isFile && StickerStore.mimeOf(it) != null }
                .forEach { f ->
                    zip.putNextEntry(ZipEntry(STICKERS + f.name).apply { time = f.lastModified() })
                    f.inputStream().use { inp ->
                        while (true) {
                            val n = inp.read(buf)
                            if (n < 0) break
                            zip.write(buf, 0, n)
                        }
                    }
                    zip.closeEntry()
                }
        }
    }

    /**
     * Restores everything except the vault from [uri], adding to what is already there
     * (nothing is deleted). The vault part comes back locked in [Restored.vault].
     * The file is read twice: first to check it really is a QuickType backup, and only then
     * to copy the stickers in, so a wrong zip changes nothing.
     */
    fun read(ctx: Context, uri: Uri): Restored {
        val m = readManifest(ctx, uri) ?: error("This isn't a QuickType backup")
        if (m.optInt("version") != 1) error("This backup is from a newer QuickType")
        val stickers = restoreStickers(ctx, uri)

        val emails = m.optJSONArray("emails")
        var addedEmails = 0
        if (emails != null) for (i in 0 until emails.length()) {
            val email = emails.optString(i).trim()
            if (EMAIL.matches(email) && Prefs.addSavedEmail(ctx, email)) addedEmails++
        }

        val shortcuts = m.optJSONArray("shortcuts")
        var addedShortcuts = 0
        if (shortcuts != null) {
            val now = Prefs.snippets(ctx)
            val have = now.map { it.key.lowercase() }.toMutableSet()
            val added = (0 until shortcuts.length()).mapNotNull {
                val o = shortcuts.optJSONObject(it) ?: return@mapNotNull null
                val key = o.optString("key").trim().removePrefix(";").lowercase()
                val text = o.optString("text")
                if (key.isEmpty() || !key.all { c -> c.isLetterOrDigit() } || text.isEmpty() || !have.add(key)) null
                else Snippet(key, text)
            }
            addedShortcuts = added.size
            if (added.isNotEmpty()) Prefs.setSnippets(ctx, now + added)
        }

        val words = m.optJSONArray("words")
        val addedWords = if (words == null) 0 else
            Prefs.addLearnedWords(ctx, (0 until words.length()).map { words.optString(it) })

        return Restored(addedEmails, addedShortcuts, addedWords, stickers, m.optJSONObject("vault"), m.optInt("vaultCount"))
    }

    /** The backup's settings file, or null if the zip has none (not a QuickType backup). */
    private fun readManifest(ctx: Context, uri: Uri): JSONObject? {
        val input = ctx.contentResolver.openInputStream(uri) ?: error("Can't open that file")
        ZipInputStream(input.buffered()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: return null
                if (entry.name != MANIFEST) continue
                val out = java.io.ByteArrayOutputStream()
                val buf = ByteArray(16 * 1024)
                while (true) {
                    val n = zip.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    if (out.size() > MAX_MANIFEST) error("This backup's settings file is too big")
                }
                return runCatching { JSONObject(out.toString("UTF-8")) }.getOrNull()
                    ?: error("This backup is damaged")
            }
        }
    }

    /** Copies in the backup's stickers that aren't on the phone yet. Returns how many. */
    private fun restoreStickers(ctx: Context, uri: Uri): Int {
        val input = ctx.contentResolver.openInputStream(uri) ?: error("Can't open that file")
        val dir = StickerStore.dir(ctx)
        var added = 0
        ZipInputStream(input.buffered()).use { zip ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val entry = zip.nextEntry ?: break
                if (!entry.name.startsWith(STICKERS) || entry.isDirectory) continue
                val name = File(entry.name).name // never a path: stays inside the sticker folder
                val target = File(dir, name)
                if (name.isEmpty() || name.startsWith(".") || StickerStore.mimeOf(target) == null || target.exists()) continue
                val tmp = File(dir, ".restore_${System.nanoTime()}")
                try {
                    var total = 0L
                    var tooBig = false
                    tmp.outputStream().use { out ->
                        while (true) {
                            val n = zip.read(buf)
                            if (n < 0) break
                            total += n
                            if (total > StickerStore.MAX_BYTES) { tooBig = true; break }
                            out.write(buf, 0, n)
                        }
                    }
                    // Only real images (checked by their first bytes, like a normal import).
                    if (!tooBig && StickerStore.sniff(tmp) != null && tmp.renameTo(target)) {
                        if (entry.time > 0) target.setLastModified(entry.time)
                        added++
                    }
                } finally {
                    if (tmp.exists()) tmp.delete()
                }
            }
        }
        return added
    }

    private fun encryptVault(list: List<VaultEntry>, passphrase: String): JSONObject {
        val arr = JSONArray()
        list.forEach {
            arr.put(JSONObject().put("title", it.title).put("user", it.username).put("pass", it.password).put("app", it.app))
        }
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, derive(passphrase, salt, ITERATIONS))
        val data = cipher.doFinal(arr.toString().toByteArray(Charsets.UTF_8))
        return JSONObject()
            .put("kdf", "PBKDF2WithHmacSHA256")
            .put("iterations", ITERATIONS)
            .put("salt", b64(salt))
            .put("iv", b64(cipher.iv))
            .put("data", b64(data))
    }

    /** Opens the vault part of a backup. Throws [WrongPassphrase] if [passphrase] doesn't fit. */
    fun decryptVault(vault: JSONObject, passphrase: String): List<VaultEntry> {
        if (vault.optString("kdf", "PBKDF2WithHmacSHA256") != "PBKDF2WithHmacSHA256") error("Unknown backup format")
        // A changed file could ask for 0 rounds (crash) or billions (hang): keep it in a sane range.
        val iterations = vault.optInt("iterations", ITERATIONS)
        if (iterations !in MIN_ITERATIONS..MAX_ITERATIONS) error("Unknown backup format")
        val key = derive(passphrase, unb64(vault.getString("salt")), iterations)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, unb64(vault.getString("iv"))))
        val json = try {
            cipher.doFinal(unb64(vault.getString("data"))).toString(Charsets.UTF_8)
        } catch (e: javax.crypto.AEADBadTagException) {
            throw WrongPassphrase()
        }
        val arr = JSONArray(json)
        return (0 until arr.length()).map {
            val o = arr.getJSONObject(it)
            VaultEntry(title = o.optString("title"), username = o.optString("user"), password = o.optString("pass"), app = o.optString("app"))
        }
    }

    private fun derive(passphrase: String, salt: ByteArray, iterations: Int): SecretKeySpec {
        val spec = PBEKeySpec(passphrase.toCharArray(), salt, iterations, 256)
        val bytes = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        spec.clearPassword()
        return SecretKeySpec(bytes, "AES")
    }

    private fun b64(b: ByteArray) = android.util.Base64.encodeToString(b, android.util.Base64.NO_WRAP)
    private fun unb64(s: String) = android.util.Base64.decode(s, android.util.Base64.NO_WRAP)
}
