package com.example.quicktype

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Typeface
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.LruCache
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.AbsListView
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import java.io.File
import java.util.concurrent.Executors

/**
 * The panel that replaces the letter keys when the emoji key is tapped:
 * Emoji, Clipboard history, Stickers and GIFs, with ABC and backspace along the bottom.
 */
@SuppressLint("ViewConstructor")
class MediaPanel(context: Context, private val host: Host) : LinearLayout(context) {

    interface Host {
        val palette: AppPalette
        /** Type text (an emoji or a clipboard item) into the app. */
        fun typeText(text: String)
        fun backspace()
        /** Deletes the last word (backspace held down for a while). */
        fun backspaceWord()
        /** Backspace was pressed / lifted after deleting whole words (for Undo). */
        fun holdDeleteStarted()
        fun holdDeleteEnded()
        /** Back to the letter keys. */
        fun closePanel()
        /** Write an AI reply to this copied message. */
        fun replyTo(text: String)
        fun sendSticker(file: File)
        /** Open the app to add stickers from the phone. */
        fun addStickers()
        /** Sound + haptic for a tap. */
        fun tapFeedback(view: View)
    }

    enum class Tab { EMOJI, CLIPBOARD, STICKERS, GIFS }

    private var tab = Tab.EMOJI
    private var emojiCategory = -1 // -1 = recent
    private val topDivider = View(context)
    private val content = FrameLayout(context)
    private val bottomDivider = View(context)
    private val bottomBar = LinearLayout(context)
    private val main = Handler(Looper.getMainLooper())

    // Backspace in the bottom bar, held down
    private val holdDelete = HoldToDelete(
        main, { host.backspace() }, { host.backspaceWord() }, { host.holdDeleteStarted() }, { host.holdDeleteEnded() },
    )

    // Sticker thumbnails: decoded off the main thread, kept in a small cache.
    private val loader = Executors.newSingleThreadExecutor()
    private val thumbs = LruCache<String, Drawable>(48)

    init {
        orientation = VERTICAL
        isClickable = true // touches stay in the panel, never reach the keys underneath
        addView(topDivider, LayoutParams(LayoutParams.MATCH_PARENT, dp(1)))
        addView(content, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        addView(bottomDivider, LayoutParams(LayoutParams.MATCH_PARENT, dp(1)))
        addView(bottomBar, LayoutParams(LayoutParams.MATCH_PARENT, dp(46)))
    }

    /** Show the panel, rebuilt with the current theme. [startTab] null = the last tab used. */
    fun show(startTab: Tab? = null) {
        if (startTab != null) tab = startTab
        if (emojiCategory == -1 && Prefs.recentEmoji(context).isEmpty()) emojiCategory = 0
        val p = host.palette
        setBackgroundColor(p.kbBg)
        topDivider.setBackgroundColor(p.divider)
        bottomDivider.setBackgroundColor(p.divider)
        buildBottomBar()
        buildContent()
    }

    /** Stop animated GIFs and repeat timers while the panel isn't visible. */
    fun onHidden() {
        stopBackspaceRepeat()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            thumbs.snapshot().values.forEach { (it as? AnimatedImageDrawable)?.stop() }
        }
    }

    /** The clipboard changed: refresh if it's on screen. */
    fun onClipboardChanged() {
        if (isShown && tab == Tab.CLIPBOARD) buildContent()
    }

    fun release() {
        stopBackspaceRepeat()
        loader.shutdownNow()
        thumbs.evictAll()
    }

    private fun stopBackspaceRepeat() {
        holdDelete.stop()
    }

    // ---------------------------------------------------------------- bottom bar

    @SuppressLint("ClickableViewAccessibility")
    private fun buildBottomBar() {
        val p = host.palette
        bottomBar.removeAllViews()
        bottomBar.orientation = HORIZONTAL
        bottomBar.gravity = Gravity.CENTER_VERTICAL
        bottomBar.setPadding(dp(4), dp(3), dp(4), dp(4))

        bottomBar.addView(barButton("ABC", 1.15f, special = true) { host.closePanel() })
        listOf(
            Triple(Tab.EMOJI, "😀", 0.85f),
            Triple(Tab.CLIPBOARD, "Clipboard", 1.45f),
            Triple(Tab.STICKERS, "Stickers", 1.35f),
            Triple(Tab.GIFS, "GIF", 0.95f),
        ).forEach { (t, label, weight) ->
            val selected = t == tab
            bottomBar.addView(barButton(label, weight, selected = selected) {
                if (tab != t) {
                    tab = t
                    show()
                }
            })
        }
        bottomBar.addView(ImageView(context).apply {
            setImageResource(R.drawable.ic_backspace)
            setColorFilter(p.kbKeyText)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setPadding(dp(8), dp(8), dp(8), dp(8))
            contentDescription = "Backspace"
            background = ThemePalette.selectableRounded(
                context, fill = p.kbKeySpecial, pressedFill = p.kbKeyPressed, radiusDp = 8f,
            )
            layoutParams = LayoutParams(0, LayoutParams.MATCH_PARENT, 1.1f).apply { setMargins(dp(3), dp(2), dp(3), dp(2)) }
            setOnTouchListener { v, ev ->
                when (ev.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        v.isPressed = true
                        host.tapFeedback(v)
                        holdDelete.start()
                        true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        v.isPressed = false
                        stopBackspaceRepeat()
                        true
                    }
                    else -> false
                }
            }
            // Kept for accessibility services (TalkBack).
            setOnClickListener {
                host.tapFeedback(it)
                host.backspace()
            }
        })
    }

    private fun barButton(
        label: String, weight: Float, special: Boolean = false, selected: Boolean = false, onClick: () -> Unit,
    ): TextView {
        val p = host.palette
        return TextView(context).apply {
            text = label
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(4), 0, dp(4), 0)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, when {
                label.length <= 2 -> 17.5f
                label.length <= 4 -> 12.5f
                else -> 12f
            })
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(if (selected) p.onBrand else p.kbKeyText)
            background = when {
                selected -> ThemePalette.selectableRounded(context, fill = p.brandStart, pressedFill = p.brandDark, radiusDp = 8f)
                special -> ThemePalette.selectableRounded(context, fill = p.kbKeySpecial, pressedFill = p.kbKeyPressed, radiusDp = 8f)
                else -> ThemePalette.selectableRounded(context, fill = Color.TRANSPARENT, pressedFill = p.kbKeyPressed, radiusDp = 8f)
            }
            layoutParams = LayoutParams(0, LayoutParams.MATCH_PARENT, weight).apply { setMargins(dp(2), dp(2), dp(2), dp(2)) }
            setOnClickListener {
                host.tapFeedback(it)
                onClick()
            }
        }
    }

    // ---------------------------------------------------------------- content

    private fun buildContent() {
        content.removeAllViews()
        when (tab) {
            Tab.EMOJI -> content.addView(emojiView())
            Tab.CLIPBOARD -> content.addView(clipboardView())
            Tab.STICKERS -> content.addView(stickerView(gifs = false))
            Tab.GIFS -> content.addView(stickerView(gifs = true))
        }
    }

    private fun emojiView(): View {
        val p = host.palette
        val root = LinearLayout(context).apply { orientation = VERTICAL }

        // Category strip
        val strip = LinearLayout(context).apply {
            orientation = HORIZONTAL
            setPadding(dp(4), dp(2), dp(4), dp(2))
        }
        val tabs = listOf(-1 to EmojiData.RECENT_ICON) + EmojiData.categories.mapIndexed { i, c -> i to c.icon }
        tabs.forEach { (idx, icon) ->
            val active = idx == emojiCategory
            strip.addView(TextView(context).apply {
                text = icon
                gravity = Gravity.CENTER
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
                alpha = if (active) 1f else 0.6f
                background = if (active) {
                    ThemePalette.selectableRounded(
                        context, fill = p.brandSoft, pressedFill = p.kbKeyPressed, stroke = p.brandStart, radiusDp = 8f,
                    )
                } else {
                    ThemePalette.selectableRounded(context, fill = Color.TRANSPARENT, pressedFill = p.kbKeyPressed, radiusDp = 8f)
                }
                layoutParams = LayoutParams(dp(40), dp(34)).apply { setMargins(dp(2), dp(2), dp(2), dp(2)) }
                setOnClickListener {
                    host.tapFeedback(it)
                    emojiCategory = idx
                    buildContent()
                }
            })
        }
        val stripScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            addView(strip)
        }
        root.addView(stripScroll, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        // Keep the selected category in view after the strip is rebuilt.
        val selectedIdx = tabs.indexOfFirst { it.first == emojiCategory }
        stripScroll.post {
            strip.getChildAt(selectedIdx)?.let { tabView ->
                val target = tabView.left - (stripScroll.width - tabView.width) / 2
                stripScroll.scrollTo(target.coerceAtLeast(0), 0)
            }
        }

        val items = if (emojiCategory == -1) Prefs.recentEmoji(context) else EmojiData.categories[emojiCategory].items
        if (items.isEmpty()) {
            root.addView(message("Emoji you use will show up here"), LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
            return root
        }
        val grid = GridView(context).apply {
            numColumns = 8
            stretchMode = GridView.STRETCH_COLUMN_WIDTH
            isVerticalScrollBarEnabled = false
            selector = ColorDrawable(Color.TRANSPARENT)
            adapter = object : BaseAdapter() {
                override fun getCount() = items.size
                override fun getItem(position: Int) = items[position]
                override fun getItemId(position: Int) = position.toLong()
                override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
                    val tv = (convertView as? TextView) ?: TextView(context).apply {
                        gravity = Gravity.CENTER
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 25f)
                        background = ThemePalette.selectableRounded(
                            context, fill = Color.TRANSPARENT, pressedFill = p.kbKeyPressed, radiusDp = 10f,
                        )
                        layoutParams = AbsListView.LayoutParams(AbsListView.LayoutParams.MATCH_PARENT, dp(44))
                    }
                    tv.text = items[position]
                    return tv
                }
            }
            setOnItemClickListener { _, view, position, _ ->
                host.tapFeedback(view)
                val emoji = items[position]
                host.typeText(emoji)
                Prefs.addRecentEmoji(context, emoji)
            }
        }
        root.addView(grid, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        return root
    }

    private class ClipHolder(val textView: TextView, val replyBtn: ImageView, val pinBtn: ImageView, val deleteBtn: ImageView)

    private fun clipboardView(): View {
        val p = host.palette
        if (!Prefs.clipboardHistoryEnabled(context)) {
            return message("Clipboard history is off.\nTurn it on in the QuickType app, under Keyboard Settings.")
        }
        // Pinned clips first (kept forever), then the history.
        val pinned = Prefs.pinnedClips(context)
        val items = pinned + Prefs.clipboardItems(context)
        val root = LinearLayout(context).apply { orientation = VERTICAL }
        root.addView(LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(4), dp(8), dp(2))
            addView(TextView(context).apply {
                text = "Tap to paste · 📌 keeps it · only on this phone"
                setTextColor(p.kbMutedText)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
            })
            if (items.size > pinned.size) addView(TextView(context).apply {
                text = "Clear all"
                setTextColor(p.brandStart)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                typeface = Typeface.DEFAULT_BOLD
                background = ThemePalette.selectableRounded(
                    context, fill = Color.TRANSPARENT, pressedFill = p.brandSoft, radiusDp = 8f,
                )
                setPadding(dp(10), dp(6), dp(10), dp(6))
                setOnClickListener {
                    host.tapFeedback(it)
                    Prefs.clearClipboardItems(context)
                    buildContent()
                }
            })
        })
        if (items.isEmpty()) {
            root.addView(message("Copy some text and it will show up here"), LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
            return root
        }
        val list = ListView(context).apply {
            divider = null
            selector = ColorDrawable(Color.TRANSPARENT)
            isVerticalScrollBarEnabled = false
            adapter = object : BaseAdapter() {
                override fun getCount() = items.size
                override fun getItem(position: Int) = items[position]
                override fun getItemId(position: Int) = position.toLong()
                override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
                    val row: View
                    val holder: ClipHolder
                    if (convertView != null && convertView.tag is ClipHolder) {
                        row = convertView
                        holder = convertView.tag as ClipHolder
                    } else {
                        val tv = TextView(context).apply {
                            maxLines = 2
                            ellipsize = TextUtils.TruncateAt.END
                            setTextColor(p.kbKeyText)
                            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                            setPadding(dp(12), dp(9), dp(12), dp(9))
                            background = ThemePalette.selectableRounded(
                                context, fill = p.kbKey, pressedFill = p.kbKeyPressed, stroke = p.cardBorder, radiusDp = 10f,
                            )
                            layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
                        }
                        fun iconButton(res: Int, desc: String) = ImageView(context).apply {
                            setImageResource(res)
                            setColorFilter(p.kbMutedText)
                            setPadding(dp(8), dp(8), dp(8), dp(8))
                            background = ThemePalette.softCircle(Color.TRANSPARENT, p.kbKeyPressed)
                            contentDescription = desc
                            layoutParams = LayoutParams(dp(34), dp(34)).apply { marginStart = dp(2) }
                        }
                        val reply = iconButton(R.drawable.ic_reply, "Write a reply to this")
                        val pin = iconButton(R.drawable.ic_pin, "Pin")
                        val del = iconButton(R.drawable.ic_close, "Remove")
                        holder = ClipHolder(tv, reply, pin, del)
                        row = LinearLayout(context).apply {
                            orientation = HORIZONTAL
                            gravity = Gravity.CENTER_VERTICAL
                            setPadding(dp(8), dp(3), dp(6), dp(3))
                            addView(tv)
                            addView(reply)
                            addView(pin)
                            addView(del)
                            tag = holder
                        }
                    }
                    val text = items[position]
                    val isPinned = position < pinned.size
                    holder.textView.text = text.replace('\n', ' ')
                    holder.textView.setOnClickListener {
                        host.tapFeedback(it)
                        host.typeText(text)
                    }
                    holder.replyBtn.setOnClickListener {
                        host.tapFeedback(it)
                        host.replyTo(text)
                    }
                    holder.pinBtn.setColorFilter(if (isPinned) p.brandStart else p.kbMutedText)
                    holder.pinBtn.contentDescription = if (isPinned) "Unpin" else "Pin"
                    holder.pinBtn.setOnClickListener {
                        host.tapFeedback(it)
                        if (isPinned) Prefs.unpinClip(context, text) else Prefs.pinClip(context, text)
                        buildContent()
                    }
                    // Pinned clips are removed by unpinning first, so they can't go by accident.
                    holder.deleteBtn.visibility = if (isPinned) View.INVISIBLE else View.VISIBLE
                    holder.deleteBtn.setOnClickListener {
                        host.tapFeedback(it)
                        Prefs.removeClipboardItem(context, text)
                        buildContent()
                    }
                    return row
                }
            }
        }
        root.addView(list, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        return root
    }

    private fun stickerView(gifs: Boolean): View {
        val p = host.palette
        val kind = if (gifs) "GIFs" else "stickers"
        val all = StickerStore.list(context, gifs)
        val used = if (all.isEmpty()) emptyList() else StickerStore.mostUsed(context, gifs)
        // Until something has been sent, "Most used" would be empty: show everything instead.
        val mostUsed = Prefs.stickersMostUsed(context) && used.isNotEmpty()
        val files = if (mostUsed) used else all
        val showAdd = !mostUsed
        val root = LinearLayout(context).apply { orientation = VERTICAL }

        // "Most used | All" switch, so favourites are one tap away even with thousands saved.
        val header = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(4), dp(8), dp(2))
        }
        if (all.isNotEmpty()) {
            fun pill(label: String, selected: Boolean, onTap: () -> Unit) = TextView(context).apply {
                text = label
                gravity = Gravity.CENTER
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(if (selected) p.onBrand else p.kbKeyText)
                background = if (selected) {
                    ThemePalette.selectableRounded(context, fill = p.brandStart, pressedFill = p.brandDark, radiusDp = 14f)
                } else {
                    ThemePalette.selectableRounded(context, fill = p.kbKey, pressedFill = p.kbKeyPressed, radiusDp = 14f)
                }
                setPadding(dp(12), dp(4), dp(12), dp(4))
                layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, dp(28)).apply { marginEnd = dp(6) }
                setOnClickListener {
                    host.tapFeedback(it)
                    onTap()
                }
            }
            if (used.isNotEmpty()) header.addView(pill("Most used", mostUsed) {
                if (!mostUsed) { Prefs.setStickersMostUsed(context, true); buildContent() }
            })
            header.addView(pill("All ${all.size}", !mostUsed) {
                if (mostUsed) { Prefs.setStickersMostUsed(context, false); buildContent() }
            })
        }
        header.addView(TextView(context).apply {
            text = when {
                all.isEmpty() -> "No $kind yet. Tap + to add from your phone, or share one to QuickType from any app."
                used.isEmpty() -> "Most used fills in as you send $kind"
                else -> "Tap to send"
            }
            setTextColor(p.kbMutedText)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(dp(4), 0, dp(4), 0)
        }, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        root.addView(header)
        val cell = dp(72)
        val grid = GridView(context).apply {
            numColumns = 4
            stretchMode = GridView.STRETCH_COLUMN_WIDTH
            verticalSpacing = dp(6)
            horizontalSpacing = dp(6)
            setPadding(dp(8), dp(2), dp(8), dp(4))
            clipToPadding = false
            isVerticalScrollBarEnabled = false
            selector = ColorDrawable(Color.TRANSPARENT)
            adapter = object : BaseAdapter() {
                val off = if (showAdd) 1 else 0 // first cell in "All": "+"
                override fun getCount() = files.size + off
                override fun getItem(position: Int): Any? = files.getOrNull(position - off)
                override fun getItemId(position: Int) = position.toLong()
                override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
                    if (showAdd && position == 0) {
                        return (convertView as? TextView) ?: TextView(context).apply {
                            text = "+"
                            gravity = Gravity.CENTER
                            setTextColor(p.brandStart)
                            setTextSize(TypedValue.COMPLEX_UNIT_SP, 28f)
                            background = ThemePalette.selectableRounded(
                                context, fill = p.kbKey, pressedFill = p.brandSoft, stroke = p.brandStart, radiusDp = 12f,
                            )
                            layoutParams = AbsListView.LayoutParams(AbsListView.LayoutParams.MATCH_PARENT, cell)
                        }
                    }
                    val iv = (convertView as? ImageView) ?: ImageView(context).apply {
                        scaleType = ImageView.ScaleType.FIT_CENTER
                        setPadding(dp(4), dp(4), dp(4), dp(4))
                        background = ThemePalette.selectableRounded(
                            context, fill = p.kbKey, pressedFill = p.kbKeyPressed, radiusDp = 12f,
                        )
                        clipToOutline = true
                        layoutParams = AbsListView.LayoutParams(AbsListView.LayoutParams.MATCH_PARENT, cell)
                    }
                    bindThumb(iv, files[position - off], cell)
                    return iv
                }
                override fun getViewTypeCount() = 2
                override fun getItemViewType(position: Int) = if (showAdd && position == 0) 0 else 1
            }
            setOnItemClickListener { _, view, position, _ ->
                host.tapFeedback(view)
                val off = if (showAdd) 1 else 0
                if (showAdd && position == 0) host.addStickers() else files.getOrNull(position - off)?.let(host::sendSticker)
            }
        }
        root.addView(grid, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        return root
    }

    private fun bindThumb(iv: ImageView, file: File, sizePx: Int) {
        val key = file.path
        iv.tag = key
        val cached = thumbs.get(key)
        if (cached != null) {
            iv.setImageDrawable(cached)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) (cached as? AnimatedImageDrawable)?.start()
            return
        }
        iv.setImageDrawable(null)
        loader.execute {
            val d = runCatching { decode(file, sizePx) }.getOrNull() ?: return@execute
            main.post {
                thumbs.put(key, d)
                if (iv.tag == key) {
                    iv.setImageDrawable(d)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) (d as? AnimatedImageDrawable)?.start()
                }
            }
        }
    }

    /** Small, animated-if-possible preview of a sticker. Runs on the loader thread. */
    private fun decode(file: File, sizePx: Int): Drawable? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val src = ImageDecoder.createSource(file)
            return ImageDecoder.decodeDrawable(src) { decoder, info, _ ->
                val longest = maxOf(info.size.width, info.size.height)
                decoder.setTargetSampleSize(maxOf(1, longest / (sizePx * 2)))
            }
        }
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, opts)
        opts.inSampleSize = maxOf(1, maxOf(opts.outWidth, opts.outHeight) / (sizePx * 2))
        opts.inJustDecodeBounds = false
        val bmp = BitmapFactory.decodeFile(file.path, opts) ?: return null
        return BitmapDrawable(resources, bmp)
    }

    private fun message(text: String): TextView = TextView(context).apply {
        this.text = text
        gravity = Gravity.CENTER
        setTextColor(host.palette.kbMutedText)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        setPadding(dp(24), dp(12), dp(24), dp(12))
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private companion object {
    }
}
