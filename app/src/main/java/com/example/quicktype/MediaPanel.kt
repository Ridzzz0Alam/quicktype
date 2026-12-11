package com.example.quicktype

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Typeface
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.LruCache
import android.util.TypedValue
import android.view.Gravity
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
        /** Back to the letter keys. */
        fun closePanel()
        fun sendSticker(file: File)
        /** Open the app to add stickers from the phone. */
        fun addStickers()
        /** Sound + haptic for a tap. */
        fun tapFeedback(view: View)
    }

    enum class Tab { EMOJI, CLIPBOARD, STICKERS, GIFS }

    private var tab = Tab.EMOJI
    private var emojiCategory = -1 // -1 = recent
    private val content = FrameLayout(context)
    private val bottomBar = LinearLayout(context)
    private val main = Handler(Looper.getMainLooper())

    // Sticker thumbnails: decoded off the main thread, kept in a small cache.
    private val loader = Executors.newSingleThreadExecutor()
    private val thumbs = LruCache<String, Drawable>(48)

    init {
        orientation = VERTICAL
        isClickable = true // touches stay in the panel, never reach the keys underneath
        addView(content, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        addView(bottomBar, LayoutParams(LayoutParams.MATCH_PARENT, dp(44)))
    }

    /** Show the panel, rebuilt with the current theme. [startTab] null = the last tab used. */
    fun show(startTab: Tab? = null) {
        if (startTab != null) tab = startTab
        if (emojiCategory == -1 && Prefs.recentEmoji(context).isEmpty()) emojiCategory = 0
        setBackgroundColor(host.palette.kbBg)
        buildBottomBar()
        buildContent()
    }

    /** Stop animated GIFs while the panel isn't visible. */
    fun onHidden() {
        thumbs.snapshot().values.forEach { (it as? AnimatedImageDrawable)?.stop() }
    }

    /** The clipboard changed: refresh if it's on screen. */
    fun onClipboardChanged() {
        if (isShown && tab == Tab.CLIPBOARD) buildContent()
    }

    fun release() {
        loader.shutdownNow()
        thumbs.evictAll()
    }

    // ---------------------------------------------------------------- bottom bar

    private fun buildBottomBar() {
        val p = host.palette
        bottomBar.removeAllViews()
        bottomBar.orientation = HORIZONTAL
        bottomBar.gravity = Gravity.CENTER_VERTICAL
        bottomBar.setPadding(dp(4), dp(2), dp(4), dp(4))

        bottomBar.addView(barButton("ABC", 1.3f, special = true) { host.closePanel() })
        listOf(Tab.EMOJI to "😀", Tab.CLIPBOARD to "Clipboard", Tab.STICKERS to "Stickers", Tab.GIFS to "GIF")
            .forEach { (t, label) ->
                val selected = t == tab
                bottomBar.addView(barButton(label, if (t == Tab.EMOJI) 0.9f else 1.4f, selected = selected) {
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
            background = ThemePalette.roundedCard(context, fill = p.kbKeySpecial, radiusDp = 8f)
            layoutParams = LayoutParams(0, LayoutParams.MATCH_PARENT, 1.1f).apply { setMargins(dp(3), dp(3), dp(3), dp(3)) }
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
            setTextSize(TypedValue.COMPLEX_UNIT_SP, if (label.length <= 2) 18f else 13f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(if (selected) p.onBrand else p.kbKeyText)
            background = when {
                selected -> ThemePalette.roundedCard(context, fill = p.brandStart, radiusDp = 8f)
                special -> ThemePalette.roundedCard(context, fill = p.kbKeySpecial, radiusDp = 8f)
                else -> null
            }
            layoutParams = LayoutParams(0, LayoutParams.MATCH_PARENT, weight).apply { setMargins(dp(3), dp(3), dp(3), dp(3)) }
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
        val strip = LinearLayout(context).apply { orientation = HORIZONTAL }
        val tabs = listOf(-1 to EmojiData.RECENT_ICON) + EmojiData.categories.mapIndexed { i, c -> i to c.icon }
        tabs.forEach { (idx, icon) ->
            strip.addView(TextView(context).apply {
                text = icon
                gravity = Gravity.CENTER
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
                alpha = if (idx == emojiCategory) 1f else 0.55f
                background = if (idx == emojiCategory) {
                    ThemePalette.roundedCard(context, fill = p.brandSoft, stroke = p.brandStart, radiusDp = 8f)
                } else null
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
            selector = android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT)
            adapter = object : BaseAdapter() {
                override fun getCount() = items.size
                override fun getItem(position: Int) = items[position]
                override fun getItemId(position: Int) = position.toLong()
                override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
                    val tv = (convertView as? TextView) ?: TextView(context).apply {
                        gravity = Gravity.CENTER
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 25f)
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

    private fun clipboardView(): View {
        val p = host.palette
        if (!Prefs.clipboardHistoryEnabled(context)) {
            return message("Clipboard history is off.\nTurn it on in QuickType → Keyboard Settings.")
        }
        val items = Prefs.clipboardItems(context)
        val root = LinearLayout(context).apply { orientation = VERTICAL }
        root.addView(LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(4), dp(8), dp(2))
            addView(TextView(context).apply {
                text = "Tap to paste · only kept on this phone"
                setTextColor(p.kbMutedText)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
            })
            if (items.isNotEmpty()) addView(TextView(context).apply {
                text = "Clear all"
                setTextColor(p.brandStart)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                typeface = Typeface.DEFAULT_BOLD
                setPadding(dp(8), dp(6), dp(8), dp(6))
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
            selector = android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT)
            isVerticalScrollBarEnabled = false
            adapter = object : BaseAdapter() {
                override fun getCount() = items.size
                override fun getItem(position: Int) = items[position]
                override fun getItemId(position: Int) = position.toLong()
                override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
                    val text = items[position]
                    return LinearLayout(context).apply {
                        orientation = HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(dp(8), dp(3), dp(8), dp(3))
                        addView(TextView(context).apply {
                            this.text = text.replace('\n', ' ')
                            maxLines = 2
                            ellipsize = TextUtils.TruncateAt.END
                            setTextColor(p.kbKeyText)
                            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                            setPadding(dp(12), dp(9), dp(12), dp(9))
                            background = ThemePalette.roundedCard(context, fill = p.kbKey, radiusDp = 10f)
                            layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
                            setOnClickListener {
                                host.tapFeedback(it)
                                host.typeText(text)
                            }
                        })
                        addView(ImageView(context).apply {
                            setImageResource(R.drawable.ic_close)
                            setColorFilter(p.kbMutedText)
                            setPadding(dp(9), dp(9), dp(9), dp(9))
                            contentDescription = "Remove"
                            layoutParams = LayoutParams(dp(36), dp(36)).apply { marginStart = dp(4) }
                            setOnClickListener {
                                host.tapFeedback(it)
                                Prefs.removeClipboardItem(context, text)
                                buildContent()
                            }
                        })
                    }
                }
            }
        }
        root.addView(list, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        return root
    }

    private fun stickerView(gifs: Boolean): View {
        val p = host.palette
        val files = StickerStore.list(context, gifs)
        val root = LinearLayout(context).apply { orientation = VERTICAL }
        root.addView(TextView(context).apply {
            text = if (files.isEmpty()) {
                "No ${if (gifs) "GIFs" else "stickers"} yet. Tap + to add from your phone, or share one to QuickType from any app."
            } else {
                "Tap to send · works in apps that accept ${if (gifs) "GIFs" else "images"}"
            }
            setTextColor(p.kbMutedText)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(dp(12), dp(4), dp(12), dp(4))
        })
        val cell = dp(72)
        val grid = GridView(context).apply {
            numColumns = 4
            stretchMode = GridView.STRETCH_COLUMN_WIDTH
            verticalSpacing = dp(6)
            horizontalSpacing = dp(6)
            setPadding(dp(8), dp(2), dp(8), dp(4))
            clipToPadding = false
            isVerticalScrollBarEnabled = false
            selector = android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT)
            adapter = object : BaseAdapter() {
                override fun getCount() = files.size + 1 // first cell: "+"
                override fun getItem(position: Int): Any? = if (position == 0) null else files[position - 1]
                override fun getItemId(position: Int) = position.toLong()
                override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
                    if (position == 0) {
                        return TextView(context).apply {
                            text = "+"
                            gravity = Gravity.CENTER
                            setTextColor(p.brandStart)
                            setTextSize(TypedValue.COMPLEX_UNIT_SP, 28f)
                            background = ThemePalette.roundedCard(context, fill = p.kbKey, stroke = p.brandStart, radiusDp = 12f)
                            layoutParams = AbsListView.LayoutParams(AbsListView.LayoutParams.MATCH_PARENT, cell)
                        }
                    }
                    val iv = (convertView as? ImageView) ?: ImageView(context).apply {
                        scaleType = ImageView.ScaleType.FIT_CENTER
                        setPadding(dp(4), dp(4), dp(4), dp(4))
                        background = ThemePalette.roundedCard(context, fill = p.kbKey, radiusDp = 12f)
                        layoutParams = AbsListView.LayoutParams(AbsListView.LayoutParams.MATCH_PARENT, cell)
                    }
                    bindThumb(iv, files[position - 1], cell)
                    return iv
                }
                override fun getViewTypeCount() = 2
                override fun getItemViewType(position: Int) = if (position == 0) 0 else 1
            }
            setOnItemClickListener { _, view, position, _ ->
                host.tapFeedback(view)
                if (position == 0) host.addStickers() else host.sendSticker(files[position - 1])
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
            (cached as? AnimatedImageDrawable)?.start()
            return
        }
        iv.setImageDrawable(null)
        loader.execute {
            val d = runCatching { decode(file, sizePx) }.getOrNull() ?: return@execute
            main.post {
                thumbs.put(key, d)
                if (iv.tag == key) {
                    iv.setImageDrawable(d)
                    (d as? AnimatedImageDrawable)?.start()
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
}
