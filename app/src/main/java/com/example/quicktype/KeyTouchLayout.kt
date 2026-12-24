package com.example.quicktype

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.ColorFilter
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.os.SystemClock
import android.widget.TextView
import android.view.HapticFeedbackConstants
import android.view.ViewConfiguration
import android.util.AttributeSet
import android.util.SparseArray
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout

/** What a key does. Attach one to each key view with [KeyTouchLayout.setAction]. */
class KeyAction(
    val kind: KeyKind = KeyKind.STANDARD,
    /** Repeat while held (backspace): fires on press, then keeps firing until release. */
    val repeats: Boolean = false,
    /** Characters offered when the key is held (accents). Asked at hold time, so case is current. */
    val alternates: (() -> List<String>)? = null,
    /** Types the alternate the finger was on when lifted. */
    val onAlternate: ((String) -> Unit)? = null,
    /**
     * Horizontal slide on the key (space bar): called with whole steps, negative = left.
     * With [slideNeedsHold], only a slide that starts after a short hold moves the cursor.
     */
    val onSlide: ((Int) -> Unit)? = null,
    /** A quick sideways flick is just a tap; the cursor moves only after a short hold (space bar). */
    val slideNeedsHold: Boolean = false,
    /** Holding the key runs this when the finger lifts, instead of typing it ("123": number pad). */
    val onHold: (() -> Unit)? = null,
    /** Show the key's label in a bubble above it while pressed (letters, digits, symbols). */
    val preview: Boolean = false,
    val onCommit: () -> Unit,
)

/**
 * The key area. It takes over all touches for the keys so fast typing never drops a tap:
 *
 * - Every touch goes to the NEAREST key, so the gaps between keys still count.
 * - Each finger is tracked on its own (multi-touch).
 * - Rolling: when a new finger lands while an earlier one is still down, the earlier
 *   key is typed immediately - fast typists overlap taps all the time.
 * - Sliding a little while lifting moves to the key under the finger instead of
 *   cancelling the tap, as a normal button would.
 * - Press feedback (sound/haptic) happens on finger-down, the moment you touch. The pressed
 *   colour stays at least [MIN_PRESSED_MS] so even very quick taps show, and the letter pops up
 *   in a bubble above the key (drawn in [previewHost]'s overlay, so it can go above the keys).
 * - Holding a key with [KeyAction.alternates] opens an accent strip; slide to pick, lift to type.
 * - Holding a key with [KeyAction.onHold] runs that when the finger lifts, instead of the key.
 * - Sliding sideways on a key with [KeyAction.onSlide] (space) moves the cursor instead of typing.
 *   With [KeyAction.slideNeedsHold], a quick flick is just a tap, and the cursor moves only
 *   when the finger holds still for a moment ([slideHoldMs]) before sliding.
 *
 * Keys keep their OnClickListener for accessibility services (TalkBack); normal
 * touches never reach them.
 */
class KeyTouchLayout @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null,
) : LinearLayout(context, attrs) {

    interface Listener {
        /** Finger went down on [key]: give feedback; start repeating if it repeats. */
        fun onKeyDown(key: View, action: KeyAction)
        /** The tap on [key] is complete: type it (or stop repeating). */
        fun onKeyUp(key: View, action: KeyAction, commit: Boolean)
    }

    var listener: Listener? = null

    /** Colours for the accent strip; set by the keyboard when the theme changes. */
    var popupFill = Color.DKGRAY
    var popupStroke = Color.argb(90, 255, 255, 255)
    var popupText = Color.WHITE
    var popupSelectedFill = Color.rgb(0xFF, 0x7A, 0x1A)
    var popupSelectedText = Color.WHITE

    /** Letter bubble above the pressed key. */
    var previewEnabled = true
    var previewTextSize = 30f * resources.displayMetrics.scaledDensity
    /** The view whose overlay the bubble is drawn in: the whole keyboard, so the top row's bubble fits. */
    var previewHost: View? = null
        set(value) {
            if (field === value) return
            field?.overlay?.remove(preview)
            field = value
            value?.overlay?.add(preview)
        }
    private val preview = KeyPreview()
    private val hidePreviewRunnable = Runnable { preview.hide() }
    private val hostLoc = IntArray(2)
    private val keyLoc = IntArray(2)

    /** key -> when it was pressed, and its pending un-press (see [MIN_PRESSED_MS]). */
    private val pressedAt = HashMap<View, Long>()
    private val unpress = HashMap<View, Runnable>()

    /** pointer id -> key currently under that finger */
    private val pointers = SparseArray<View>()
    private val rect = Rect()

    // Hold / slide state. Only one finger at a time can hold or slide (the newest one).
    private var gesturePointer = -1
    private var downX = 0f
    private var downY = 0f
    private var slideAnchorX = 0f
    private var sliding = false
    private var swiping = false
    private var swipeX = 0f
    /** The finger held a key with [KeyAction.onHold] long enough. */
    private var holdFired = false
    private var downTime = 0L
    /** The finger moved off the spot, so this is not a hold. */
    private var moved = false
    private val slideHoldMs = 250L
    /** How far a flick must travel to count as a swipe. */
    private val swipeMin = 36f * resources.displayMetrics.density
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private val slideStep = 11f * resources.displayMetrics.density
    private val longPressMs = 320L

    // Accent strip
    private var popupKey: View? = null
    private var popupItems: List<String> = emptyList()
    private var popupSelected = 0
    private val popupRect = RectF()
    private var popupCellW = 0f
    private val popupPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val popupStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }
    private val popupTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.DEFAULT
    }
    private val showPopupRunnable = Runnable { showPopup() }

    init {
        setWillNotDraw(false)
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean = true

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                // Rolling: finish every finger that is still down before starting the new one.
                // Collect first: typing a key can rebuild the keys (e.g. "123"), which clears pointers.
                val finished = mutableListOf<Pair<Int, View>>()
                for (i in pointers.size() - 1 downTo 0) {
                    val key = pointers.valueAt(i)
                    if (actionOf(key)?.repeats != true) {
                        finished += pointers.keyAt(i) to key
                        pointers.removeAt(i)
                    }
                }
                finished.asReversed().forEach { (id, key) -> actionOf(key)?.let { finish(id, key, it, rolling = true) } }
                endGesture()
                val idx = ev.actionIndex
                val key = findKey(ev.getX(idx), ev.getY(idx)) ?: return true
                val action = actionOf(key) ?: return true
                pointers.put(ev.getPointerId(idx), key)
                press(key, action)
                gesturePointer = ev.getPointerId(idx)
                downX = ev.getX(idx)
                downY = ev.getY(idx)
                downTime = ev.eventTime
                moved = false
                slideAnchorX = downX
                if (action.alternates != null || action.onHold != null) {
                    // Near the screen edges the phone may deliver touches late (it waits for a Back
                    // swipe), so count the hold from when the finger really landed.
                    val late = (SystemClock.uptimeMillis() - ev.eventTime).coerceIn(0L, longPressMs)
                    postDelayed(showPopupRunnable, longPressMs - late)
                }
                listener?.onKeyDown(key, action)
            }
            MotionEvent.ACTION_MOVE -> {
                for (i in 0 until ev.pointerCount) {
                    val id = ev.getPointerId(i)
                    val current = pointers.get(id) ?: continue
                    val action = actionOf(current) ?: continue
                    val x = ev.getX(i)
                    val y = ev.getY(i)
                    if (id == gesturePointer) {
                        if (holdFired) continue // held long enough ("123"): a small drift must not cancel it
                        if (popupKey != null) { // picking an accent
                            selectPopupAt(x)
                            continue
                        }
                        if (swiping) { // space: a quick flick, typed as a tap when the finger lifts
                            swipeX = x
                            continue
                        }
                        val onSlide = action.onSlide
                        if (onSlide != null) { // space: slide sideways to move the cursor
                            if (!sliding && Math.abs(x - downX) > touchSlop * 1.5f) {
                                if (action.slideNeedsHold && ev.eventTime - downTime < slideHoldMs) {
                                    swiping = true
                                    swipeX = x
                                    preview.hide()
                                    continue
                                }
                                sliding = true
                                slideAnchorX = downX
                            }
                            if (sliding) {
                                val steps = ((x - slideAnchorX) / slideStep).toInt()
                                if (steps != 0) {
                                    slideAnchorX += steps * slideStep
                                    onSlide(steps)
                                }
                                continue
                            }
                        }
                        if (Math.abs(x - downX) > touchSlop || Math.abs(y - downY) > touchSlop) {
                            removeCallbacks(showPopupRunnable) // moved: not a hold
                            moved = true
                        }
                    }
                    if (action.repeats) continue // keep deleting while held
                    val under = findKey(x, y) ?: continue
                    val underAction = actionOf(under)
                    if (under !== current && underAction != null) {
                        unpressNow(current)
                        press(under, underAction)
                        pointers.put(id, under)
                        if (id == gesturePointer) {
                            removeCallbacks(showPopupRunnable)
                            moved = true
                        }
                    }
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                val id = ev.getPointerId(ev.actionIndex)
                val key = pointers.get(id)
                if (key != null) {
                    // A full hold whose touch arrived too late to open the strip: still a hold.
                    if (id == gesturePointer && popupKey == null && !moved && !holdFired && !sliding && !swiping &&
                        ev.eventTime - downTime >= longPressMs
                    ) {
                        removeCallbacks(showPopupRunnable)
                        showPopup()
                    }
                    pointers.remove(id)
                    actionOf(key)?.let { finish(id, key, it) }
                }
                if (id == gesturePointer) endGesture()
            }
            MotionEvent.ACTION_CANCEL -> cancelAll()
        }
        return true
    }

    /** Drop every active touch without typing anything (keyboard hidden, keys rebuilt...). */
    fun cancelAll() {
        val active = (0 until pointers.size()).map { pointers.valueAt(it) }
        pointers.clear()
        endGesture()
        active.forEach { key -> actionOf(key)?.let { release(key, it, commit = false) } }
        unpress.forEach { (key, r) ->
            removeCallbacks(r)
            key.isPressed = false
        }
        unpress.clear()
        pressedAt.clear()
        removeCallbacks(hidePreviewRunnable)
        preview.hide()
    }

    override fun removeAllViews() {
        cancelAll()
        super.removeAllViews()
    }

    /**
     * A finger is done with [key]: type the picked accent, or nothing after a cursor slide,
     * or the key itself. Must run before [endGesture] (it reads the popup / slide state).
     */
    private fun finish(pointerId: Int, key: View, action: KeyAction, rolling: Boolean = false) {
        val isGesture = pointerId == gesturePointer
        when {
            isGesture && popupKey === key -> {
                val pick = popupItems.getOrNull(popupSelected)
                release(key, action, commit = false)
                if (pick != null) action.onAlternate?.invoke(pick)
            }
            isGesture && holdFired -> {
                release(key, action, commit = false)
                // Another finger landed while holding: that tap wins, and the hold is dropped
                // (its action rebuilds the keys, which would swallow the new tap).
                // Otherwise posted: the hold action must not rebuild the keys mid-touch.
                if (!rolling) action.onHold?.let { post(it) }
            }
            isGesture && sliding -> release(key, action, commit = false)
            isGesture && swiping -> release(key, action, commit = true) // a quick flick: just a tap
            else -> release(key, action, commit = true)
        }
    }

    private fun endGesture() {
        removeCallbacks(showPopupRunnable)
        gesturePointer = -1
        sliding = false
        swiping = false
        holdFired = false
        if (popupKey != null) {
            popupKey = null
            popupItems = emptyList()
            invalidate()
        }
    }

    private fun showPopup() {
        val key = pointers.get(gesturePointer) ?: return
        if (actionOf(key)?.onHold != null) {
            holdFired = true
            preview.hide()
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            return
        }
        val items = actionOf(key)?.alternates?.invoke().orEmpty()
        if (items.isEmpty()) return
        key.getHitRect(rect)
        offsetToThis(key, rect)
        popupCellW = rect.width().toFloat().coerceAtLeast(40f * resources.displayMetrics.density * 0.8f)
            .coerceAtMost(width.toFloat() / items.size) // wide keys (number pad): keep the strip on screen
        val cellH = rect.height().toFloat()
        val w = popupCellW * items.size
        var left = rect.centerX() - popupCellW / 2f // first accent sits right above the key
        if (left + w > width) left = width - w
        if (left < 0f) left = 0f
        var top = rect.top - cellH - 4f * resources.displayMetrics.density
        if (top < 0f) top = 0f // top row: overlap the key rather than go off the keyboard
        popupRect.set(left, top, left + w, top + cellH)
        popupItems = items
        popupSelected = 0
        popupKey = key
        preview.hide() // the accent strip takes over
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        invalidate()
    }

    private fun selectPopupAt(x: Float) {
        val idx = ((x - popupRect.left) / popupCellW).toInt().coerceIn(0, popupItems.lastIndex)
        if (idx != popupSelected) {
            popupSelected = idx
            invalidate()
        }
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        if (popupKey == null || popupItems.isEmpty()) return
        val d = resources.displayMetrics.density
        popupPaint.color = Color.argb(90, 0, 0, 0)
        canvas.drawRoundRect(
            popupRect.left, popupRect.top + 2 * d, popupRect.right, popupRect.bottom + 4 * d, 10 * d, 10 * d, popupPaint,
        )
        popupPaint.color = popupFill
        canvas.drawRoundRect(popupRect, 10 * d, 10 * d, popupPaint)
        popupStrokePaint.color = popupStroke
        popupStrokePaint.strokeWidth = 1.2f * d
        canvas.drawRoundRect(popupRect, 10 * d, 10 * d, popupStrokePaint)
        popupTextPaint.textSize = 22f * resources.displayMetrics.scaledDensity
        val baseline = popupRect.centerY() - (popupTextPaint.descent() + popupTextPaint.ascent()) / 2f
        popupItems.forEachIndexed { i, item ->
            val l = popupRect.left + i * popupCellW
            if (i == popupSelected) {
                popupPaint.color = popupSelectedFill
                canvas.drawRoundRect(l + 3 * d, popupRect.top + 3 * d, l + popupCellW - 3 * d, popupRect.bottom - 3 * d, 8 * d, 8 * d, popupPaint)
            }
            popupTextPaint.color = if (i == popupSelected) popupSelectedText else popupText
            canvas.drawText(item, l + popupCellW / 2f, baseline, popupTextPaint)
        }
    }

    private fun release(key: View, action: KeyAction, commit: Boolean) {
        unpressLater(key)
        listener?.onKeyUp(key, action, commit)
    }

    private fun press(key: View, action: KeyAction) {
        unpress.remove(key)?.let { removeCallbacks(it) }
        key.isPressed = true
        pressedAt[key] = SystemClock.uptimeMillis()
        if (previewEnabled && action.preview) showPreview(key)
    }

    private fun unpressNow(key: View) {
        unpress.remove(key)?.let { removeCallbacks(it) }
        pressedAt.remove(key)
        key.isPressed = false
        if (preview.key === key) preview.hide()
    }

    /** Lifts [key], but not before it has looked pressed for [MIN_PRESSED_MS]. */
    private fun unpressLater(key: View) {
        val held = SystemClock.uptimeMillis() - (pressedAt.remove(key) ?: 0L)
        val wait = MIN_PRESSED_MS - held
        if (wait <= 0) {
            key.isPressed = false
        } else {
            val r = Runnable {
                unpress.remove(key)
                key.isPressed = false
            }
            unpress[key] = r
            postDelayed(r, wait)
        }
        if (preview.key === key) {
            removeCallbacks(hidePreviewRunnable)
            postDelayed(hidePreviewRunnable, maxOf(wait, PREVIEW_LINGER_MS))
        }
    }

    private fun showPreview(key: View) {
        val host = previewHost ?: return
        val label = (key as? TextView)?.text?.toString()
        if (label.isNullOrEmpty() || label.length > 2) return
        removeCallbacks(hidePreviewRunnable)
        host.getLocationInWindow(hostLoc)
        key.getLocationInWindow(keyLoc)
        val x = (keyLoc[0] - hostLoc[0]).toFloat()
        val y = (keyLoc[1] - hostLoc[1]).toFloat()
        val d = resources.displayMetrics.density
        val w = key.width + 8f * d
        val h = key.height * 1.15f + 4f * d
        var left = x + key.width / 2f - w / 2f
        left = left.coerceIn(0f, (host.width - w).coerceAtLeast(0f))
        val top = (y - h - 2f * d).coerceAtLeast(0f)
        preview.show(key, label, RectF(left, top, left + w, top + h), host)
    }

    /** The letter bubble. Lives in the host's overlay so it may draw above this layout. */
    private inner class KeyPreview : Drawable() {
        var key: View? = null
        private var label = ""
        private val box = RectF()
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            typeface = Typeface.DEFAULT
        }

        fun show(key: View, label: String, at: RectF, host: View) {
            this.key = key
            this.label = label
            box.set(at)
            setBounds(0, 0, host.width, host.height)
            invalidateSelf()
        }

        fun hide() {
            if (key == null) return
            key = null
            invalidateSelf()
        }

        override fun draw(canvas: Canvas) {
            if (key == null) return
            val d = resources.displayMetrics.density
            val r = 10f * d
            fill.color = Color.argb(70, 0, 0, 0)
            canvas.drawRoundRect(box.left, box.top + 2 * d, box.right, box.bottom + 3 * d, r, r, fill)
            fill.color = popupFill
            canvas.drawRoundRect(box, r, r, fill)
            stroke.color = popupStroke
            stroke.strokeWidth = 1.2f * d
            canvas.drawRoundRect(box, r, r, stroke)
            text.color = popupText
            text.textSize = previewTextSize
            val baseline = box.centerY() - (text.descent() + text.ascent()) / 2f
            canvas.drawText(label, box.centerX(), baseline, text)
        }

        override fun setAlpha(alpha: Int) {}
        override fun setColorFilter(colorFilter: ColorFilter?) {}
        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }

    /** The key containing (x, y), or else the closest one - so gaps between keys still type. */
    private fun findKey(x: Float, y: Float): View? {
        var best: View? = null
        var bestDist = Float.MAX_VALUE
        forEachKey { key ->
            key.getHitRect(rect)
            offsetToThis(key, rect)
            val dx = when {
                x < rect.left -> rect.left - x
                x > rect.right -> x - rect.right
                else -> 0f
            }
            val dy = when {
                y < rect.top -> rect.top - y
                y > rect.bottom -> y - rect.bottom
                else -> 0f
            }
            val d = dx * dx + dy * dy
            if (d < bestDist) {
                bestDist = d
                best = key
            }
        }
        return best
    }

    private fun forEachKey(fn: (View) -> Unit) = walk(this, fn)

    private fun walk(group: ViewGroup, fn: (View) -> Unit) {
        for (i in 0 until group.childCount) {
            val child = group.getChildAt(i)
            if (child.visibility != View.VISIBLE) continue
            if (actionOf(child) != null) fn(child)
            else if (child is ViewGroup) walk(child, fn)
        }
    }

    /** Converts a child's hit rect (relative to its parent) into this layout's coordinates. */
    private fun offsetToThis(view: View, r: Rect) {
        var parent = view.parent
        while (parent is View && parent !== this) {
            r.offset(parent.left - parent.scrollX, parent.top - parent.scrollY)
            parent = parent.parent
        }
    }

    companion object {
        /** A tap shorter than this still shows the pressed colour this long. */
        const val MIN_PRESSED_MS = 80L
        const val PREVIEW_LINGER_MS = 70L

        fun setAction(view: View, action: KeyAction) = view.setTag(R.id.key_action, action)
        fun actionOf(view: View): KeyAction? = view.getTag(R.id.key_action) as? KeyAction
    }
}
