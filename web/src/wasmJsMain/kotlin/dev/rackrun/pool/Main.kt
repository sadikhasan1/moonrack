package dev.rackrun.pool

import android.app.Activity
import android.graphics.Canvas
import android.graphics.Ctx2D
import android.view.MotionEvent
import android.view.View

private fun jsSetup(
    resize: (Int, Int, Int, Int) -> Unit,
    pointer: (Int, Int, Double, Double, Boolean) -> Unit,
    aim: (Double, Double) -> Unit,
    wheel: (Double) -> Unit,
    shoot: () -> Unit,
    frame: () -> Unit,
    back: () -> Unit,
    hide: () -> Unit,
    cursor: (Double, Double) -> Int,
) { js("window.moonSetup(resize, pointer, aim, wheel, shoot, frame, back, hide, cursor)") }

private fun jsMainCtx(): Ctx2D = js("window.moonCtx()")
private fun jsAndroid(): Boolean = js("/Android/i.test(navigator.userAgent)")
private fun jsApple(): Boolean = js("/iPhone|iPad|iPod/.test(navigator.userAgent) || (navigator.platform === 'MacIntel' && navigator.maxTouchPoints > 1)")
private fun jsNow(): Double = js("performance.now()")

/** The web page's game: one GameView on one canvas, as the app's MainActivity has it. */
fun main() {
    val act = Activity()
    val view = GameView(act)
    view.inBrowser = true
    view.noApp = jsApple()
    if (jsAndroid()) view.apkLink = "https://github.com/sadikhasan1/moonrack/releases/latest/download/Moonrack.apk"
    view.applyRotation()
    var canvas: Canvas? = null
    val ids = ArrayList<Int>()
    val xs = HashMap<Int, Double>()
    val ys = HashMap<Int, Double>()

    fun event(kind: Int, index: Int) {
        val n = ids.size
        val e = MotionEvent(kind, index, IntArray(n) { ids[it] }, FloatArray(n) { xs.getValue(ids[it]).toFloat() },
            FloatArray(n) { ys.getValue(ids[it]).toFloat() }, jsNow().toLong())
        view.onTouchEvent(e)
        View.anyInvalidate()
    }

    jsSetup(
        resize = { w, h, l, r ->
            canvas = Canvas(jsMainCtx(), w, h)
            view.resize(w, h, l, r)
        },
        // 0 down, 1 move, 2 up, 3 cancel; [id] is the page's small number for the finger
        pointer = { kind, id, x, y, mouse ->
            if (kind == 0) view.mouse = mouse
            when (kind) {
                0 -> {
                    ids += id; xs[id] = x; ys[id] = y
                    event(if (ids.size == 1) MotionEvent.ACTION_DOWN else MotionEvent.ACTION_POINTER_DOWN, ids.size - 1)
                }
                1 -> if (id in ids) { xs[id] = x; ys[id] = y; event(MotionEvent.ACTION_MOVE, ids.indexOf(id)) }
                2 -> if (id in ids) {
                    xs[id] = x; ys[id] = y
                    event(if (ids.size == 1) MotionEvent.ACTION_UP else MotionEvent.ACTION_POINTER_UP, ids.indexOf(id))
                    ids.remove(id); xs.remove(id); ys.remove(id)
                }
                else -> if (ids.isNotEmpty()) { event(MotionEvent.ACTION_CANCEL, 0); ids.clear(); xs.clear(); ys.clear() }
            }
        },
        aim = { x, y -> view.mouseAim(x.toFloat(), y.toFloat()) },
        wheel = { n -> view.mouseWheel(n.toFloat()) },
        shoot = { view.mouseShoot() },
        frame = {
            val c = canvas
            if (c != null && View.dirty) {
                View.dirty = false
                view.onDraw(c)
            }
        },
        back = { view.onBack() },
        hide = { view.onHostPause() },
        cursor = { x, y -> view.mouseCursor(x.toFloat(), y.toFloat()) },
    )
}
