package android.view

import android.content.Context
import android.content.res.Resources
import android.graphics.Canvas

private fun jsLater(ms: Int, f: () -> Unit) { js("setTimeout(f, ms)") }

/**
 * The screen the game draws on. The web page's main loop sets its size, hands it touches and
 * draws it whenever it asks to be drawn again.
 */
open class View(val context: Context) {
    var width = 0
        internal set
    var height = 0
        internal set
    val resources: Resources get() = context.resources
    val display: Display? get() = Display
    var rootWindowInsets: WindowInsets? = null
        private set
    var keepScreenOn = false
    var isHapticFeedbackEnabled = true

    fun invalidate() { dirty = true }
    fun postInvalidateOnAnimation() { dirty = true }
    fun post(r: () -> Unit): Boolean { jsLater(0) { r(); dirty = true }; return true }
    fun postDelayed(r: () -> Unit, ms: Long): Boolean { jsLater(ms.toInt()) { r(); dirty = true }; return true }
    fun performHapticFeedback(kind: Int): Boolean = false

    open fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {}
    open fun onDraw(c: Canvas) {}
    open fun onTouchEvent(e: MotionEvent): Boolean = false
    open fun onApplyWindowInsets(insets: WindowInsets): WindowInsets = insets

    /** Called by the page: a new size, in device pixels. */
    fun resize(w: Int, h: Int, left: Int = 0, right: Int = 0) {
        val ow = width; val oh = height
        width = w; height = h
        // the phone's camera and rounded corners, as the page's safe area gives them
        val ins = WindowInsets(DisplayCutout(left, right, 0, 0))
        rootWindowInsets = ins
        onApplyWindowInsets(ins)
        onSizeChanged(w, h, ow, oh)
        dirty = true
    }

    companion object {
        /** Whether anything has asked to be drawn again since the last frame. */
        var dirty = true
        fun anyInvalidate() { dirty = true }
        const val SYSTEM_UI_FLAG_FULLSCREEN = 4
    }
}

/** A touch, as the page builds it from pointer events: every finger down, and which one changed. */
class MotionEvent(
    private val act: Int,
    private val index: Int,
    private val ids: IntArray,
    private val xs: FloatArray,
    private val ys: FloatArray,
    val eventTime: Long,
) {
    val actionMasked get() = act
    val action get() = act or (index shl 8)
    val actionIndex get() = index
    val pointerCount get() = ids.size
    val x get() = xs[0]
    val y get() = ys[0]
    fun getX(i: Int) = xs[i]
    fun getY(i: Int) = ys[i]
    fun getPointerId(i: Int) = ids[i]
    fun findPointerIndex(id: Int) = ids.indexOf(id)

    companion object {
        const val ACTION_DOWN = 0
        const val ACTION_UP = 1
        const val ACTION_MOVE = 2
        const val ACTION_CANCEL = 3
        const val ACTION_POINTER_DOWN = 5
        const val ACTION_POINTER_UP = 6
        const val ACTION_MASK = 0xff
    }
}

object Surface {
    const val ROTATION_0 = 0
    const val ROTATION_90 = 1
    const val ROTATION_180 = 2
    const val ROTATION_270 = 3
}

object Display {
    val rotation: Int get() = Surface.ROTATION_90
}

class DisplayCutout(val safeInsetLeft: Int, val safeInsetRight: Int, val safeInsetTop: Int, val safeInsetBottom: Int)

class WindowInsets(val displayCutout: DisplayCutout? = null)
