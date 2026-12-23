package com.example.quicktype

import android.app.Activity
import android.app.Dialog
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.security.keystore.UserNotAuthenticatedException
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/**
 * Add, edit and delete vault logins. Opens only after [VaultUnlockActivity]; screenshots are
 * blocked, and the screen closes itself when you leave it so passwords don't stay on show.
 */
class VaultActivity : Activity() {

    private lateinit var p: AppPalette
    private lateinit var list: LinearLayout
    private var entries: List<VaultEntry> = emptyList()
    /** A change waiting for a fresh unlock (the last one ran out), and what to do once saved. */
    private var pendingSave: List<VaultEntry>? = null
    private var pendingDone: (() -> Unit)? = null
    private var openDialog: Dialog? = null
    /** "Delete this login?", which can sit on top of [openDialog]. */
    private var confirmDialog: Dialog? = null
    private var unlocked = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        p = ThemePalette.resolve(this)
        window.decorView.setBackgroundColor(p.screenBg)
        window.statusBarColor = p.screenBg
        window.navigationBarColor = p.screenBg
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            val mask = android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            window.insetsController?.setSystemBarsAppearance(if (p.isDark) 0 else mask, mask)
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = if (p.isDark) 0 else View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
        }
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(24), dp(20), dp(24))
            addView(TextView(this@VaultActivity).apply {
                text = "Password vault"
                setTextColor(p.textPrimary)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 26f)
                typeface = Typeface.DEFAULT_BOLD
            })
            addView(TextView(this@VaultActivity).apply {
                text = "Saved only on this phone and locked with your fingerprint or screen lock. " +
                    "In a login box, tap Passwords or Fill above the keys to use a login, or hold the emoji key anywhere. Passwords are never " +
                    "copied, sent to the AI or learned as words."
                setTextColor(p.textMuted)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setPadding(0, dp(6), 0, dp(16))
            })
            addView(button("+ Add login", primary = true) { editEntry(null) })
            addView(list, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(12) })
        }
        setContentView(ScrollView(this).apply {
            addView(root)
            // Keep clear of the status bar, camera cutout and gesture bar.
            setOnApplyWindowInsetsListener { v, insets ->
                @Suppress("DEPRECATION")
                v.setPadding(0, insets.systemWindowInsetTop, 0, insets.systemWindowInsetBottom)
                insets
            }
        })
        @Suppress("DEPRECATION")
        startActivityForResult(Intent(this, VaultUnlockActivity::class.java), REQUEST_OPEN)
    }

    @Deprecated("Activity result")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK) {
            if (requestCode == REQUEST_OPEN) finish()
            if (requestCode == REQUEST_SAVE) {
                // Not saved: the edit sheet is still open with the changes, so nothing is lost.
                pendingSave = null
                pendingDone = null
                Toast.makeText(this, "Not saved: unlock to save", Toast.LENGTH_SHORT).show()
            }
            return
        }
        unlocked = true
        entries = Vault.unlockedEntries().orEmpty()
        val list = pendingSave
        val done = pendingDone
        pendingSave = null
        pendingDone = null
        if (requestCode == REQUEST_SAVE && list != null) save(list, done)
        render()
    }

    override fun onStop() {
        super.onStop()
        // Leaving the screen closes it; it asks to unlock again next time.
        if (unlocked && !isChangingConfigurations && pendingSave == null) finish()
    }

    override fun onDestroy() {
        confirmDialog?.dismiss()
        confirmDialog = null
        openDialog?.dismiss()
        openDialog = null
        super.onDestroy()
    }

    /** Saves [newList]; [onDone] runs once it is saved (after a fresh unlock if one is needed). */
    private fun save(newList: List<VaultEntry>, onDone: (() -> Unit)? = null) {
        try {
            Vault.save(this, newList)
            entries = newList
            render()
            onDone?.invoke()
        } catch (e: UserNotAuthenticatedException) {
            pendingSave = newList
            pendingDone = onDone
            @Suppress("DEPRECATION")
            startActivityForResult(Intent(this, VaultUnlockActivity::class.java), REQUEST_SAVE)
        } catch (e: Exception) {
            Toast.makeText(this, "Could not save: ${e.javaClass.simpleName}", Toast.LENGTH_LONG).show()
        }
    }

    private fun render() {
        list.removeAllViews()
        if (entries.isEmpty()) {
            list.addView(TextView(this).apply {
                text = "No logins yet. Tap Add login to save your first one."
                setTextColor(p.textMuted)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                setPadding(0, dp(12), 0, 0)
            })
            return
        }
        entries.sortedBy { it.title.lowercase() }.forEach { e ->
            list.addView(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = ThemePalette.selectableRounded(this@VaultActivity, fill = p.cardBg, pressedFill = p.pillBg, radiusDp = 14f)
                setPadding(dp(16), dp(12), dp(16), dp(12))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = dp(8) }
                addView(TextView(this@VaultActivity).apply {
                    text = e.title
                    setTextColor(p.textPrimary)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                    typeface = Typeface.DEFAULT_BOLD
                })
                addView(TextView(this@VaultActivity).apply {
                    text = e.username.ifBlank { "(no username)" }
                    setTextColor(p.textMuted)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                })
                setOnClickListener { editEntry(e) }
            })
        }
    }

    /** Add (entry = null) or edit one login in a sheet. */
    private fun editEntry(entry: VaultEntry?) {
        val dialog = Dialog(this)
        openDialog = dialog
        dialog.setOnDismissListener { if (openDialog === dialog) openDialog = null }
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
        fun field(hintText: String, value: String, password: Boolean = false) = EditText(this).apply {
            hint = hintText
            setText(value)
            isSingleLine = true
            inputType = if (password) {
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            } else {
                InputType.TYPE_CLASS_TEXT
            }
            setTextColor(p.textPrimary)
            setHintTextColor(p.textMuted)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            background = ThemePalette.roundedCard(this@VaultActivity, fill = p.inputBg, stroke = p.cardBorder, radiusDp = 12f)
            setPadding(dp(14), dp(12), dp(14), dp(12))
        }
        val title = field("Site or app, e.g. Facebook", entry?.title.orEmpty())
        val user = field("Username or email", entry?.username.orEmpty()).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
        }
        val pass = field("Password", entry?.password.orEmpty(), password = true)
        var shown = false
        val eye = ImageView(this).apply {
            setImageResource(R.drawable.ic_eye)
            setColorFilter(p.textMuted)
            setPadding(dp(10), dp(10), dp(10), dp(10))
            contentDescription = "Show password"
            background = ThemePalette.softCircle(Color.TRANSPARENT, p.divider)
            setOnClickListener {
                shown = !shown
                pass.inputType = InputType.TYPE_CLASS_TEXT or
                    if (shown) InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD else InputType.TYPE_TEXT_VARIATION_PASSWORD
                pass.setSelection(pass.text.length)
                setImageResource(if (shown) R.drawable.ic_eye_off else R.drawable.ic_eye)
                contentDescription = if (shown) "Hide password" else "Show password"
            }
        }
        val error = TextView(this).apply {
            setTextColor(p.brandStart)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            visibility = View.GONE
        }
        val sheet = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = ThemePalette.roundedCard(this@VaultActivity, fill = p.sheetBg, radiusDp = 24f)
            setPadding(dp(20), dp(20), dp(20), dp(20))
            addView(TextView(this@VaultActivity).apply {
                text = if (entry == null) "Add login" else "Edit login"
                setTextColor(p.textPrimary)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
                typeface = Typeface.DEFAULT_BOLD
            })
            addView(title, rowParams())
            addView(user, rowParams())
            addView(LinearLayout(this@VaultActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(pass, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                addView(eye, LinearLayout.LayoutParams(dp(42), dp(42)).apply { marginStart = dp(6) })
            }, rowParams())
            addView(button("Make a strong password", primary = false) {
                pass.setText(Vault.generatePassword())
                if (!shown) eye.performClick()
            }, rowParams())
            addView(error)
            addView(button("Save", primary = true) {
                val t = title.text.toString().trim()
                val pw = pass.text.toString()
                if (t.isEmpty() || pw.isEmpty()) {
                    error.text = "Fill in the site and the password"
                    error.visibility = View.VISIBLE
                    return@button
                }
                val updated = VaultEntry(entry?.id ?: java.util.UUID.randomUUID().toString(), t, user.text.toString().trim(), pw, entry?.app.orEmpty())
                // The sheet closes only once it is saved: if the unlock is cancelled, the changes stay.
                save(entries.filter { it.id != updated.id } + updated) { dialog.dismiss() }
            }, rowParams(top = 16))
            if (entry != null) {
                addView(button("Delete", primary = false) {
                    confirmDelete(entry) { save(entries.filter { it.id != entry.id }) { dialog.dismiss() } }
                }, rowParams())
            }
        }
        dialog.setContentView(ScrollView(this).apply { addView(sheet) })
        dialog.window?.setLayout(
            (resources.displayMetrics.widthPixels * 0.92f).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT,
        )
        dialog.show()
    }

    private fun confirmDelete(entry: VaultEntry, onConfirm: () -> Unit) {
        val dialog = Dialog(this)
        confirmDialog = dialog
        dialog.setOnDismissListener { if (confirmDialog === dialog) confirmDialog = null }
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
        dialog.setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = ThemePalette.roundedCard(this@VaultActivity, fill = p.sheetBg, radiusDp = 24f)
            setPadding(dp(20), dp(20), dp(20), dp(20))
            addView(TextView(this@VaultActivity).apply {
                text = "Delete ${entry.title}?"
                setTextColor(p.textPrimary)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
                typeface = Typeface.DEFAULT_BOLD
            })
            addView(TextView(this@VaultActivity).apply {
                text = "This login is removed from the vault. It can't be undone."
                setTextColor(p.textMuted)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setPadding(0, dp(6), 0, 0)
            })
            addView(button("Delete", primary = true) {
                dialog.dismiss()
                onConfirm()
            }, rowParams(top = 16))
            addView(button("Cancel", primary = false) { dialog.dismiss() }, rowParams())
        })
        dialog.window?.setLayout(
            (resources.displayMetrics.widthPixels * 0.85f).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT,
        )
        dialog.show()
    }

    private fun button(label: String, primary: Boolean, onClick: () -> Unit) = TextView(this).apply {
        text = label
        gravity = Gravity.CENTER
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        typeface = Typeface.DEFAULT_BOLD
        setPadding(0, dp(13), 0, dp(13))
        if (primary) {
            setTextColor(p.onBrand)
            background = ThemePalette.orangeGradient(this@VaultActivity, p, radiusDp = 22f)
        } else {
            setTextColor(p.brandStart)
            background = ThemePalette.selectableRounded(this@VaultActivity, fill = p.brandSoft, pressedFill = p.pillBg, radiusDp = 22f)
        }
        setOnClickListener { onClick() }
    }

    private fun rowParams(top: Int = 10) = LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT,
    ).apply { topMargin = dp(top) }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private companion object {
        const val REQUEST_OPEN = 1
        const val REQUEST_SAVE = 2
    }
}
