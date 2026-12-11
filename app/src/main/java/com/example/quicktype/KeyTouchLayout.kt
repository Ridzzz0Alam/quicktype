package com.example.quicktype

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Rect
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
 * - Press feedback (sound/haptic) happens on finger-down, the moment you touch.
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

    /** pointer id -> key currently under that finger */
    private val pointers = SparseArray<View>()
    private val rect = Rect()

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean = true

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                // Rolling: finish every finger that is still down before starting the new one.
                // Collect first: typing a key can rebuild the keys (e.g. "123"), which clears pointers.
                val finished = mutableListOf<View>()
                for (i in pointers.size() - 1 downTo 0) {
                    val key = pointers.valueAt(i)
                    if (actionOf(key)?.repeats != true) {
                        finished += key
                        pointers.removeAt(i)
                    }
                }
                finished.asReversed().forEach { key -> actionOf(key)?.let { release(key, it, commit = true) } }
                val idx = ev.actionIndex
                val key = findKey(ev.getX(idx), ev.getY(idx)) ?: return true
                val action = actionOf(key) ?: return true
                pointers.put(ev.getPointerId(idx), key)
                key.isPressed = true
                listener?.onKeyDown(key, action)
            }
            MotionEvent.ACTION_MOVE -> {
                for (i in 0 until ev.pointerCount) {
                    val id = ev.getPointerId(i)
                    val current = pointers.get(id) ?: continue
                    if (actionOf(current)?.repeats == true) continue // keep deleting while held
                    val under = findKey(ev.getX(i), ev.getY(i)) ?: continue
                    if (under !== current && actionOf(under) != null) {
                        current.isPressed = false
                        under.isPressed = true
                        pointers.put(id, under)
                    }
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                val id = ev.getPointerId(ev.actionIndex)
                val key = pointers.get(id)
                if (key != null) {
                    pointers.remove(id)
                    actionOf(key)?.let { release(key, it, commit = true) }
                }
            }
            MotionEvent.ACTION_CANCEL -> cancelAll()
        }
        return true
    }

    /** Drop every active touch without typing anything (keyboard hidden, keys rebuilt...). */
    fun cancelAll() {
        val active = (0 until pointers.size()).map { pointers.valueAt(it) }
        pointers.clear()
        active.forEach { key -> actionOf(key)?.let { release(key, it, commit = false) } }
    }

    override fun removeAllViews() {
        cancelAll()
        super.removeAllViews()
    }

    private fun release(key: View, action: KeyAction, commit: Boolean) {
        key.isPressed = false
        listener?.onKeyUp(key, action, commit)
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
        fun setAction(view: View, action: KeyAction) = view.setTag(R.id.key_action, action)
        fun actionOf(view: View): KeyAction? = view.getTag(R.id.key_action) as? KeyAction
    }
}
