package android.graphics

import android.content.res.Resources
import android.graphics.drawable.WebPicture

/** The few matrix operations the game uses on a bitmap shader: a scale, then a move. */
class Matrix {
    internal var a = 1.0; internal var b = 0.0; internal var c = 0.0; internal var d = 1.0; internal var e = 0.0; internal var f = 0.0
    fun reset() { a = 1.0; b = 0.0; c = 0.0; d = 1.0; e = 0.0; f = 0.0 }
    fun setScale(sx: Float, sy: Float) { reset(); a = sx.toDouble(); d = sy.toDouble() }
    fun setTranslate(dx: Float, dy: Float) { reset(); e = dx.toDouble(); f = dy.toDouble() }
    fun postTranslate(dx: Float, dy: Float): Boolean { e += dx; f += dy; return true }
    fun postScale(sx: Float, sy: Float): Boolean { a *= sx; b *= sy; c *= sx; d *= sy; e *= sx; f *= sy; return true }
}

internal fun jsPattern(x: Ctx2D, img: JsAny, a: Double, b: Double, c: Double, d: Double, e: Double, f: Double): JsGrad =
    js("{ const p = x.createPattern(img, 'no-repeat'); p.setTransform(new DOMMatrix([a, b, c, d, e, f])); return p; }")

class BitmapShader(private val bmp: Bitmap, tx: TileMode, ty: TileMode) : Shader() {
    private var m = Matrix()
    fun setLocalMatrix(m: Matrix) { this.m = m }
    override fun make(x: Ctx2D): JsGrad = jsPattern(x, bmp.canvas, m.a, m.b, m.c, m.d, m.e, m.f)
}

object BitmapFactory {
    private val loading = HashMap<Int, WebPicture>()

    /** The picture once its file has loaded; null until then (the screen asks again on the next frame). */
    fun decodeResource(res: Resources, id: Int): Bitmap? {
        val pic = loading.getOrPut(id) { WebPicture(res.picture(id)) }
        return pic.bitmap()
    }
}
