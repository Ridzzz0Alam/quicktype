package com.example.quicktype

import android.app.KeyguardManager
import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.security.keystore.UserNotAuthenticatedException
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** One saved login. */
data class VaultEntry(
    val id: String = UUID.randomUUID().toString(),
    val title: String,
    val username: String,
    val password: String,
    /** The app it was saved from (package name), so it can be offered first there. */
    val app: String = "",
)

/**
 * The password vault, kept only on this phone.
 *
 * Entries are stored as one AES-GCM encrypted file in no-backup storage. The key lives in the
 * Android Keystore (hardware-backed where the phone has it) and can only be used for a few
 * minutes after the user unlocks with fingerprint or screen lock ([VaultUnlockActivity]).
 * Nothing here is ever sent to the AI, learned as words, or put on the clipboard.
 */
object Vault {
    private const val KEY_ALIAS = "quicktype_vault"
    private const val FILE = "vault.bin"
    private const val TAG_KEY_ALIAS = "quicktype_vault_tags"
    /** How long the Keystore key stays usable after an unlock. */
    const val KEY_VALID_SECONDS = 300
    /** How long the keyboard keeps the decrypted list after an unlock. */
    private const val CACHE_MS = 2 * 60 * 1000L

    // Read from the keyboard / settings UI thread and from backup threads.
    @Volatile private var cache: List<VaultEntry>? = null
    @Volatile private var cacheUntil = 0L

    /** Set when the keyboard asked for an unlock: open the vault list when the keyboard comes back. */
    @Volatile var keyboardWantsList = false

    /** The vault needs a screen lock (PIN, pattern or password); the key can't exist without one. */
    fun deviceSecure(ctx: Context): Boolean =
        (ctx.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager).isDeviceSecure

    @Synchronized
    fun unlockedEntries(): List<VaultEntry>? {
        if (SystemClock.elapsedRealtime() > cacheUntil) cache = null
        return cache
    }

    @Synchronized
    fun lock() {
        cache = null
        cacheUntil = 0L
    }

    /**
     * Decrypts the vault and keeps it for [CACHE_MS]. Call right after the user unlocked.
     * Throws [UserNotAuthenticatedException] when the unlock has run out.
     */
    @Synchronized
    fun open(ctx: Context): List<VaultEntry> {
        val list = read(ctx)
        cache = list
        cacheUntil = SystemClock.elapsedRealtime() + CACHE_MS
        return list
    }

    /** Encrypts and saves [list]. Throws [UserNotAuthenticatedException] when the unlock has run out. */
    @Synchronized
    fun save(ctx: Context, list: List<VaultEntry>) {
        val arr = JSONArray()
        list.forEach {
            arr.put(JSONObject().put("id", it.id).put("title", it.title).put("user", it.username)
                .put("pass", it.password).put("app", it.app))
        }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val data = cipher.iv + cipher.doFinal(arr.toString().toByteArray(Charsets.UTF_8))
        val tmp = File(ctx.noBackupFilesDir, "$FILE.tmp")
        tmp.writeBytes(data)
        if (!tmp.renameTo(File(ctx.noBackupFilesDir, FILE))) error("Could not save the vault")
        cache = list
        cacheUntil = SystemClock.elapsedRealtime() + CACHE_MS
        writeTags(ctx, list)
    }

    private fun read(ctx: Context): List<VaultEntry> {
        val file = File(ctx.noBackupFilesDir, FILE)
        if (!file.exists()) {
            key() // make the key now, and fail here if it can't be used yet
            return emptyList()
        }
        val data = file.readBytes()
        if (data.size < 12 + 16) error("The vault file is damaged") // IV + GCM tag at least
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, data, 0, 12))
        val json = String(cipher.doFinal(data, 12, data.size - 12), Charsets.UTF_8)
        val arr = JSONArray(json)
        return (0 until arr.length()).map {
            val o = arr.getJSONObject(it)
            VaultEntry(o.getString("id"), o.optString("title"), o.optString("user"), o.optString("pass"), o.optString("app"))
        }
    }

    /** The Keystore key, made on first use. Needs a recent unlock to encrypt or decrypt. */
    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it.also { probe(it) } }
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setUserAuthenticationRequired(true)
            // Adding a new fingerprint must not make the saved passwords unreadable.
            .setInvalidatedByBiometricEnrollment(false)
            .apply {
                if (Build.VERSION.SDK_INT >= 30) {
                    setUserAuthenticationParameters(
                        KEY_VALID_SECONDS,
                        KeyProperties.AUTH_BIOMETRIC_STRONG or KeyProperties.AUTH_DEVICE_CREDENTIAL,
                    )
                } else {
                    @Suppress("DEPRECATION")
                    setUserAuthenticationValidityDurationSeconds(KEY_VALID_SECONDS)
                }
            }
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            .apply { init(spec) }
            .generateKey()
            .also { probe(it) }
    }

    /** Throws [UserNotAuthenticatedException] if the key can't be used without a new unlock. */
    private fun probe(key: SecretKey) {
        Cipher.getInstance("AES/GCM/NoPadding").init(Cipher.ENCRYPT_MODE, key)
    }

    // ---- what the keyboard may know while the vault is locked

    /**
     * Tags let the keyboard tell, while the vault is locked, whether a typed login is already
     * saved (no offer), saved with another password (offer "Update"), or new. They are HMACs
     * made with a second Keystore key that never leaves the phone, so they can't be guessed
     * back into passwords. The apps that have logins are kept too, for "Fill Instagram login".
     */
    private fun writeTags(ctx: Context, list: List<VaultEntry>) {
        val full = list.map { tag(it.app, it.username, it.password) }.toSet()
        val users = list.map { tag(it.app, it.username, null) }.toSet()
        val apps = list.map { it.app }.filter { it.isNotEmpty() }.toSet()
        ctx.getSharedPreferences("vault_tags", Context.MODE_PRIVATE).edit()
            .putStringSet("full", full).putStringSet("users", users).putStringSet("apps", apps)
            .putInt("count", list.size).apply()
    }

    private fun tags(ctx: Context, name: String): Set<String> =
        ctx.getSharedPreferences("vault_tags", Context.MODE_PRIVATE).getStringSet(name, null).orEmpty()

    enum class Known { NEW, OTHER_PASSWORD, SAME }

    fun known(ctx: Context, app: String, username: String, password: String): Known = runCatching {
        when {
            tag(app, username, password) in tags(ctx, "full") -> Known.SAME
            // In a browser the same email is often used on many sites, and a keyboard isn't told
            // the site: a different password there is a new login, not a changed one.
            isBrowser(app) -> Known.NEW
            tag(app, username, null) in tags(ctx, "users") -> Known.OTHER_PASSWORD
            else -> Known.NEW
        }
    }.getOrDefault(Known.NEW)

    fun hasLoginFor(ctx: Context, app: String): Boolean = app.isNotEmpty() && app in tags(ctx, "apps")

    private fun tag(app: String, username: String, password: String?): String {
        val mac = javax.crypto.Mac.getInstance("HmacSHA256")
        mac.init(tagKey())
        val bytes = mac.doFinal("$app\u0000${username.lowercase()}\u0000${password ?: "\u0001"}".toByteArray(Charsets.UTF_8))
        return android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)
    }

    private fun tagKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(TAG_KEY_ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_HMAC_SHA256, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(TAG_KEY_ALIAS, KeyProperties.PURPOSE_SIGN).build())
        }.generateKey()
    }

    /**
     * Saves [entry] (from the keyboard's "Save login?" card): replaces the login for the same app
     * and username, or adds it. Needs the vault unlocked.
     */
    @Synchronized
    fun addOrUpdate(ctx: Context, entry: VaultEntry) {
        mergeAll(ctx, listOf(entry))
    }

    /** Browsers: one app for every website, so logins there are told apart by their title too. */
    private val BROWSERS = setOf(
        "com.android.chrome", "com.chrome.beta", "com.brave.browser", "org.mozilla.firefox",
        "com.sec.android.app.sbrowser", "com.microsoft.emmx", "com.opera.browser", "com.opera.mini.native",
        "com.duckduckgo.mobile.android", "com.vivaldi.browser", "com.kiwibrowser.browser",
        "com.heytap.browser", "com.android.browser", "org.chromium.chrome",
    )

    fun isBrowser(app: String) = app in BROWSERS

    /**
     * The same login: same app and username. In a browser (or with no app) the title must
     * match too, because one browser holds logins for many sites.
     */
    private fun sameLogin(a: VaultEntry, b: VaultEntry): Boolean =
        a.app == b.app && a.username.equals(b.username, ignoreCase = true) &&
            (a.app.isNotEmpty() && !isBrowser(a.app) || a.title.equals(b.title, ignoreCase = true))

    /** True once the vault holds at least one login (known without unlocking). */
    fun hasData(ctx: Context): Boolean =
        ctx.getSharedPreferences("vault_tags", Context.MODE_PRIVATE).getInt("count", -1).let { n ->
            if (n >= 0) n > 0 else File(ctx.noBackupFilesDir, FILE).exists() // saved before the count existed
        }

    /**
     * Adds logins (from a backup, or the keyboard's Save card): the same login gets the new
     * password, the rest are added. Returns how many were added or changed. Needs an unlock.
     */
    @Synchronized
    fun mergeAll(ctx: Context, incoming: List<VaultEntry>): Int {
        var list = unlockedEntries() ?: open(ctx)
        var changed = 0
        incoming.forEach { e ->
            val same = list.firstOrNull { sameLogin(it, e) }
            when {
                same == null -> { list = list + e; changed++ }
                same.password != e.password -> {
                    list = list.map { if (it.id == same.id) same.copy(password = e.password) else it }
                    changed++
                }
            }
        }
        if (changed > 0) save(ctx, list)
        return changed
    }

    /** A login waiting to be saved once the user unlocks ([VaultUnlockActivity] saves it). */
    @Volatile var pendingSave: VaultEntry? = null

    /** A strong random password: letters, digits and a few symbols that most sites accept. */
    fun generatePassword(length: Int = 16): String {
        val lower = "abcdefghijkmnopqrstuvwxyz"
        val upper = "ABCDEFGHJKLMNPQRSTUVWXYZ"
        val digits = "23456789"
        val symbols = "!@#$%&*?-_"
        val all = lower + upper + digits + symbols
        val rnd = java.security.SecureRandom()
        while (true) {
            val pw = String(CharArray(length) { all[rnd.nextInt(all.length)] })
            if (pw.any { it in lower } && pw.any { it in upper } && pw.any { it in digits } && pw.any { it in symbols }) {
                return pw
            }
        }
    }
}
