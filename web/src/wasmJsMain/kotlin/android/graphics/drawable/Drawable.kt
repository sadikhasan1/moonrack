package android.graphics.drawable

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.JsPath
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.jsPathDraw
import android.graphics.jsPaint
import android.graphics.jsSave
import android.graphics.jsRestore
import android.graphics.jsTranslate
import android.graphics.jsScale
import android.graphics.css

class VectorPath(val data: String, val color: Int)
class VectorArt(val w: Float, val h: Float, val paths: List<VectorPath>)

private fun jsSvgPath(d: String): JsPath = js("new Path2D(d)")

abstract class Drawable {
    protected val bounds = Rect()
    var alpha = 255
    fun setBounds(l: Int, t: Int, r: Int, b: Int) = bounds.set(l, t, r, b)
    abstract fun draw(c: Canvas)
}

/** One of the app's vector drawables, drawn from its path data. */
class VectorDrawable(private val art: VectorArt) : Drawable() {
    private val paths = art.paths.map { jsSvgPath(it.data) to it.color }
    override fun draw(c: Canvas) {
        val x = c.ctx
        jsSave(x)
        jsTranslate(x, bounds.left.toDouble(), bounds.top.toDouble())
        jsScale(x, bounds.width() / art.w.toDouble(), bounds.height() / art.h.toDouble())
        for ((p, col) in paths) {
            val k = (col ushr 24) * alpha / 255
            jsPaint(x, css((col and 0xFFFFFF) or (k shl 24)), null, 1.0, 1.0, "butt", "miter")
            jsPathDraw(x, p, false, true, false)
        }
        jsRestore(x)
    }
}

external interface JsImage : kotlin.js.JsAny

private fun jsLoadImage(url: String, done: () -> Unit): JsImage = js("{ const i = new Image(); i.onload = () => done(); i.src = url; return i; }")
private fun jsImageW(i: JsImage): Int = js("i.naturalWidth | 0")
private fun jsImageH(i: JsImage): Int = js("i.naturalHeight | 0")
private fun jsDrawWhole(c: android.graphics.Ctx2D, i: JsImage) { js("c.drawImage(i, 0, 0)") }

/** A picture file of the page, turned into a [Bitmap] once loaded. */
class WebPicture(url: String) {
    private var ready = false
    private var bmp: Bitmap? = null
    private val img: JsImage = jsLoadImage(url) { ready = true; android.view.View.anyInvalidate() }
    fun bitmap(): Bitmap? {
        if (!ready) return null
        return bmp ?: Bitmap.createBitmap(jsImageW(img), jsImageH(img), Bitmap.Config.ARGB_8888).also {
            jsDrawWhole(it.ctx, img)
            bmp = it
        }
    }
}
