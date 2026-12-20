package android.graphics

import kotlin.math.PI

// Stand-ins for the parts of android.graphics the game's screens use, drawn on the browser's
// canvas. They follow Android's behaviour where the game depends on it: colours are ARGB ints,
// a paint's alpha is its colour's, angles are in degrees, save() returns the count to restore to.

private val cssCache = HashMap<Int, String>()

internal fun css(c: Int): String = cssCache.getOrPut(c) {
    val a = (c ushr 24) and 255
    "rgba(${(c shr 16) and 255},${(c shr 8) and 255},${c and 255},${a / 255.0})"
}

private val scratch: Ctx2D by lazy { jsCtx(jsNewCanvas(4, 4)) }

object Color {
    const val BLACK = -0x1000000
    const val WHITE = -0x1
    const val TRANSPARENT = 0
    const val RED = -0x10000
    const val GREEN = -0xff0100
    const val BLUE = -0xffff01
    const val GRAY = -0x777778
    const val DKGRAY = -0xbbbbbc
    const val LTGRAY = -0x333334
    const val YELLOW = -0x100
    fun red(c: Int) = (c shr 16) and 255
    fun green(c: Int) = (c shr 8) and 255
    fun blue(c: Int) = c and 255
    fun alpha(c: Int) = (c ushr 24) and 255
    fun argb(a: Int, r: Int, g: Int, b: Int) = (a shl 24) or (r shl 16) or (g shl 8) or b
    fun rgb(r: Int, g: Int, b: Int) = argb(255, r, g, b)
    fun colorToHSV(c: Int, hsv: FloatArray) {
        val r = red(c) / 255f; val g = green(c) / 255f; val b = blue(c) / 255f
        val mx = maxOf(r, g, b); val mn = minOf(r, g, b); val d = mx - mn
        var h = when {
            d == 0f -> 0f
            mx == r -> 60f * (((g - b) / d) % 6f)
            mx == g -> 60f * ((b - r) / d + 2f)
            else -> 60f * ((r - g) / d + 4f)
        }
        if (h < 0f) h += 360f
        hsv[0] = h; hsv[1] = if (mx == 0f) 0f else d / mx; hsv[2] = mx
    }
    fun HSVToColor(hsv: FloatArray): Int = HSVToColor(255, hsv)
    fun HSVToColor(a: Int, hsv: FloatArray): Int {
        val h = ((hsv[0] % 360f) + 360f) % 360f; val s = hsv[1].coerceIn(0f, 1f); val v = hsv[2].coerceIn(0f, 1f)
        val cc = v * s; val x = cc * (1f - kotlin.math.abs((h / 60f) % 2f - 1f)); val m = v - cc
        val (r, g, b) = when {
            h < 60f -> Triple(cc, x, 0f); h < 120f -> Triple(x, cc, 0f); h < 180f -> Triple(0f, cc, x)
            h < 240f -> Triple(0f, x, cc); h < 300f -> Triple(x, 0f, cc); else -> Triple(cc, 0f, x)
        }
        return argb(a, ((r + m) * 255f + 0.5f).toInt(), ((g + m) * 255f + 0.5f).toInt(), ((b + m) * 255f + 0.5f).toInt())
    }
    fun parseColor(s: String): Int {
        val h = s.removePrefix("#")
        val v = h.toLong(16).toInt()
        return if (h.length <= 6) v or BLACK else v
    }
}

class Typeface private constructor(internal val family: String, internal val style: Int) {
    internal val bold get() = style and BOLD != 0
    companion object {
        const val NORMAL = 0
        const val BOLD = 1
        const val ITALIC = 2
        const val BOLD_ITALIC = 3
        val DEFAULT = Typeface("sans-serif", NORMAL)
        val DEFAULT_BOLD = Typeface("sans-serif", BOLD)
        val SANS_SERIF = DEFAULT
        val MONOSPACE = Typeface("monospace", NORMAL)
        fun create(family: String?, style: Int) = Typeface(family ?: "sans-serif", style)
        fun create(base: Typeface?, style: Int) = Typeface(base?.family ?: "sans-serif", style)
        fun create(base: Typeface?, weight: Int, italic: Boolean) = Typeface(base?.family ?: "sans-serif", if (weight >= 600) BOLD else NORMAL)
    }

    /** The CSS font family: Android's Roboto faces, which the web page loads. */
    internal val css: String = when (family) {
        "sans-serif-condensed" -> "'Roboto Condensed', 'Arial Narrow', sans-serif"
        "monospace" -> "'Roboto Mono', monospace"
        else -> "Roboto, Arial, sans-serif"
    }
}

open class Shader {
    enum class TileMode { CLAMP, REPEAT, MIRROR, DECAL }
    private var made: JsGrad? = null
    private var madeFor: Ctx2D? = null
    internal open fun make(x: Ctx2D): JsGrad? = null
    internal fun gradient(x: Ctx2D): JsGrad? {
        if (madeFor !== x) { made = make(x); madeFor = x }
        return made
    }
}

private fun stops(g: JsGrad, colors: IntArray, positions: FloatArray?) {
    val n = colors.size
    for (i in 0 until n) jsStop(g, (positions?.get(i) ?: if (n == 1) 0f else i / (n - 1f)).toDouble(), css(colors[i]))
}

class LinearGradient(
    private val x0: Float, private val y0: Float, private val x1: Float, private val y1: Float,
    private val colors: IntArray, private val positions: FloatArray?, tile: TileMode,
) : Shader() {
    constructor(x0: Float, y0: Float, x1: Float, y1: Float, c0: Int, c1: Int, tile: TileMode) :
        this(x0, y0, x1, y1, intArrayOf(c0, c1), null, tile)
    override fun make(x: Ctx2D): JsGrad = jsLinear(x, x0.toDouble(), y0.toDouble(), x1.toDouble(), y1.toDouble()).also { stops(it, colors, positions) }
}

class RadialGradient(
    private val cx: Float, private val cy: Float, private val r: Float,
    private val colors: IntArray, private val positions: FloatArray?, tile: TileMode,
) : Shader() {
    constructor(cx: Float, cy: Float, r: Float, c0: Int, c1: Int, tile: TileMode) : this(cx, cy, r, intArrayOf(c0, c1), null, tile)
    override fun make(x: Ctx2D): JsGrad = jsRadial(x, cx.toDouble(), cy.toDouble(), r.toDouble()).also { stops(it, colors, positions) }
}

open class Xfermode
object PorterDuff {
    enum class Mode { CLEAR, SRC, DST, SRC_OVER, DST_OVER, SRC_IN, DST_IN, SRC_OUT, DST_OUT, SRC_ATOP, DST_ATOP, XOR, MULTIPLY, SCREEN, ADD }
}
class PorterDuffXfermode(mode: PorterDuff.Mode) : Xfermode() {
    internal val op = when (mode) {
        PorterDuff.Mode.DST_IN -> "destination-in"
        PorterDuff.Mode.DST_OUT -> "destination-out"
        PorterDuff.Mode.SRC_IN -> "source-in"
        PorterDuff.Mode.SRC_ATOP -> "source-atop"
        PorterDuff.Mode.DST_OVER -> "destination-over"
        PorterDuff.Mode.CLEAR -> "destination-out"
        PorterDuff.Mode.MULTIPLY -> "multiply"
        PorterDuff.Mode.SCREEN -> "screen"
        PorterDuff.Mode.XOR -> "xor"
        PorterDuff.Mode.ADD -> "lighter"
        else -> "source-over"
    }
}

open class PathEffect
class DashPathEffect(internal val intervals: FloatArray, internal val phase: Float) : PathEffect()

class Paint(flags: Int = 0) {
    enum class Style { FILL, STROKE, FILL_AND_STROKE }
    enum class Align { LEFT, CENTER, RIGHT }
    enum class Cap { BUTT, ROUND, SQUARE }
    enum class Join { MITER, ROUND, BEVEL }
    class FontMetrics {
        var ascent = 0f
        var descent = 0f
        var top = 0f
        var bottom = 0f
        var leading = 0f
    }
    companion object {
        const val ANTI_ALIAS_FLAG = 1
        const val FILTER_BITMAP_FLAG = 2
        const val DITHER_FLAG = 4
        const val FAKE_BOLD_TEXT_FLAG = 32
    }

    constructor(p: Paint) : this() { set(p) }

    var color: Int = Color.BLACK
    var alpha: Int
        get() = (color ushr 24) and 255
        set(v) { color = (color and 0xFFFFFF) or (v.coerceIn(0, 255) shl 24) }
    var style = Style.FILL
    var strokeWidth = 0f
    var strokeCap = Cap.BUTT
    var strokeJoin = Join.MITER
    var strokeMiter = 4f
    var textSize = 12f
    var typeface: Typeface? = null
    var textAlign = Align.LEFT
    var textScaleX = 1f
    var letterSpacing = 0f
    var shader: Shader? = null
    var pathEffect: PathEffect? = null
    var xfermode: Xfermode? = null
    var isAntiAlias = flags and ANTI_ALIAS_FLAG != 0
    var isFilterBitmap = flags and FILTER_BITMAP_FLAG != 0
    var isDither = false
    var isFakeBoldText = flags and FAKE_BOLD_TEXT_FLAG != 0

    fun set(p: Paint) {
        color = p.color; style = p.style; strokeWidth = p.strokeWidth; strokeCap = p.strokeCap; strokeJoin = p.strokeJoin
        textSize = p.textSize; typeface = p.typeface; textAlign = p.textAlign; textScaleX = p.textScaleX; shader = p.shader
        pathEffect = p.pathEffect; xfermode = p.xfermode; isAntiAlias = p.isAntiAlias; isFilterBitmap = p.isFilterBitmap; isFakeBoldText = p.isFakeBoldText
    }
    fun setARGB(a: Int, r: Int, g: Int, b: Int) { color = Color.argb(a, r, g, b) }
    fun reset() { set(Paint()) }

    internal fun font(): String {
        val tf = typeface ?: Typeface.DEFAULT
        return "${if (tf.bold || isFakeBoldText) "bold" else "normal"} ${textSize}px ${tf.css}"
    }

    fun measureText(s: String): Float = (jsMeasure(scratch, s, font()) * textScaleX).toFloat()
    fun measureText(s: String, start: Int, end: Int): Float = measureText(s.substring(start, end))

    // Roboto's line metrics, as Android reports them: the same font, so the same numbers.
    fun ascent(): Float = -0.927734f * textSize
    fun descent(): Float = 0.244141f * textSize
    val fontMetrics: FontMetrics
        get() = FontMetrics().also {
            it.ascent = ascent(); it.descent = descent()
            it.top = -1.056641f * textSize; it.bottom = 0.270996f * textSize
        }
    fun getFontMetrics(fm: FontMetrics): Float {
        fm.ascent = ascent(); fm.descent = descent(); fm.top = -1.056641f * textSize; fm.bottom = 0.270996f * textSize
        return fm.descent - fm.ascent
    }
    fun getTextBounds(s: String, start: Int, end: Int, r: Rect) {
        val w = measureText(s.substring(start, end))
        r.set(0, (-0.711f * textSize).toInt(), w.toInt(), 0)
    }
}

class Rect(var left: Int = 0, var top: Int = 0, var right: Int = 0, var bottom: Int = 0) {
    fun set(l: Int, t: Int, r: Int, b: Int) { left = l; top = t; right = r; bottom = b }
    fun width() = right - left
    fun height() = bottom - top
}

class RectF(var left: Float = 0f, var top: Float = 0f, var right: Float = 0f, var bottom: Float = 0f) {
    constructor(r: RectF) : this(r.left, r.top, r.right, r.bottom)
    fun set(l: Float, t: Float, r: Float, b: Float) { left = l; top = t; right = r; bottom = b }
    fun set(r: RectF) = set(r.left, r.top, r.right, r.bottom)
    fun width() = right - left
    fun height() = bottom - top
    fun centerX() = (left + right) / 2f
    fun centerY() = (top + bottom) / 2f
    fun contains(x: Float, y: Float) = x >= left && x < right && y >= top && y < bottom
    fun inset(dx: Float, dy: Float) { left += dx; top += dy; right -= dx; bottom -= dy }
    fun offset(dx: Float, dy: Float) { left += dx; right += dx; top += dy; bottom += dy }
    fun setEmpty() = set(0f, 0f, 0f, 0f)
    val isEmpty get() = left >= right || top >= bottom
}

class Path {
    enum class Direction { CW, CCW }
    enum class FillType { WINDING, EVEN_ODD, INVERSE_WINDING, INVERSE_EVEN_ODD }
    internal var js: JsPath = jsNewPath()
    var fillType = FillType.WINDING
    private var empty = true
    val isEmpty get() = empty
    fun reset() { js = jsNewPath(); empty = true; fillType = FillType.WINDING }
    fun rewind() { js = jsNewPath(); empty = true }
    fun moveTo(x: Float, y: Float) { jsMoveTo(js, x.toDouble(), y.toDouble()); empty = false }
    fun lineTo(x: Float, y: Float) { jsLineTo(js, x.toDouble(), y.toDouble()); empty = false }
    fun quadTo(x1: Float, y1: Float, x2: Float, y2: Float) { jsQuadTo(js, x1.toDouble(), y1.toDouble(), x2.toDouble(), y2.toDouble()); empty = false }
    fun cubicTo(x1: Float, y1: Float, x2: Float, y2: Float, x3: Float, y3: Float) {
        jsCubicTo(js, x1.toDouble(), y1.toDouble(), x2.toDouble(), y2.toDouble(), x3.toDouble(), y3.toDouble()); empty = false
    }
    fun close() = jsClose(js)
    fun addCircle(x: Float, y: Float, r: Float, dir: Direction) { jsAddCircle(js, x.toDouble(), y.toDouble(), r.toDouble(), dir == Direction.CCW); empty = false }
    fun addOval(o: RectF, dir: Direction) { jsAddOval(js, o.centerX().toDouble(), o.centerY().toDouble(), o.width() / 2.0, o.height() / 2.0, dir == Direction.CCW); empty = false }
    fun addOval(l: Float, t: Float, r: Float, b: Float, dir: Direction) = addOval(RectF(l, t, r, b), dir)
    fun addRect(l: Float, t: Float, r: Float, b: Float, dir: Direction) { jsAddRect(js, l.toDouble(), t.toDouble(), (r - l).toDouble(), (b - t).toDouble()); empty = false }
    fun addRect(o: RectF, dir: Direction) = addRect(o.left, o.top, o.right, o.bottom, dir)
    fun addRoundRect(o: RectF, rx: Float, ry: Float, dir: Direction) = addRoundRect(o.left, o.top, o.right, o.bottom, rx, ry, dir)
    fun addRoundRect(l: Float, t: Float, r: Float, b: Float, rx: Float, ry: Float, dir: Direction) {
        jsAddRoundRect(js, l.toDouble(), t.toDouble(), (r - l).toDouble(), (b - t).toDouble(), rx.toDouble(), ry.toDouble()); empty = false
    }
    fun arcTo(o: RectF, startDeg: Float, sweepDeg: Float, forceMoveTo: Boolean = false) {
        val a0 = startDeg * PI / 180.0
        jsArcTo(js, o.centerX().toDouble(), o.centerY().toDouble(), o.width() / 2.0, o.height() / 2.0, a0, a0 + sweepDeg * PI / 180.0, forceMoveTo || empty)
        empty = false
    }
    fun addArc(o: RectF, startDeg: Float, sweepDeg: Float) = arcTo(o, startDeg, sweepDeg, true)
    fun addPath(p: Path) { jsAddPath(js, p.js, 0.0, 0.0); empty = empty && p.empty }
    fun addPath(p: Path, dx: Float, dy: Float) { jsAddPath(js, p.js, dx.toDouble(), dy.toDouble()); empty = empty && p.empty }
}

class Bitmap internal constructor(private val w: Int, private val h: Int) {
    enum class Config { ARGB_8888, RGB_565, ALPHA_8, ARGB_4444 }
    internal val canvas: JsCanvas = jsNewCanvas(w, h)
    internal val ctx: Ctx2D = jsCtx(canvas)
    private var pixels: JsPixels? = null
    private var words: JsAny? = null
    val width get() = w
    val height get() = h
    var isRecycled = false
        private set

    companion object {
        fun createBitmap(w: Int, h: Int, cfg: Config): Bitmap = Bitmap(w, h)
        fun createBitmap(colors: IntArray, w: Int, h: Int, cfg: Config): Bitmap = Bitmap(w, h).also { it.setPixels(colors, 0, w, 0, 0, w, h) }
    }

    fun recycle() { isRecycled = true }
    fun eraseColor(c: Int) {
        jsClear(ctx, w, h)
        if (c != 0) jsFillAll(ctx, css(c), w, h)
    }

    /** Puts ARGB [colors] into the picture, as Android's setPixels does (not premultiplied). */
    fun setPixels(colors: IntArray, offset: Int, stride: Int, x: Int, y: Int, pw: Int, ph: Int) {
        val whole = x == 0 && y == 0 && pw == w && ph == h
        val d = if (whole) pixels ?: jsPixels(ctx, w, h).also { pixels = it; words = jsPixelWords(it) } else jsPixels(ctx, pw, ph)
        val a = if (whole) words!! else jsPixelWords(d)
        var k = 0
        for (row in 0 until ph) {
            var i = offset + row * stride
            for (col in 0 until pw) {
                val c = colors[i++]
                // canvas words are RGBA bytes in memory: as a little-endian int, ABGR
                jsSetWord(a, k++, (c and -0xff0100) or ((c shr 16) and 0xFF) or ((c and 0xFF) shl 16))
            }
        }
        jsPut(ctx, d, x, y)
    }

    fun getPixels(out: IntArray, offset: Int, stride: Int, x: Int, y: Int, pw: Int, ph: Int) {
        val d = jsGetPixels(ctx, x, y, pw, ph)
        val a = jsPixelWords(d)
        var k = 0
        for (row in 0 until ph) {
            var i = offset + row * stride
            for (col in 0 until pw) {
                val c = jsGetWord(a, k++)
                out[i++] = (c and -0xff0100) or ((c shr 16) and 0xFF) or ((c and 0xFF) shl 16)
            }
        }
    }

    fun getPixel(x: Int, y: Int): Int = IntArray(1).also { getPixels(it, 0, 1, x, y, 1, 1) }[0]
    fun setPixel(x: Int, y: Int, c: Int) = setPixels(intArrayOf(c), 0, 1, x, y, 1, 1)
}

/** A picture from a file of the web page, drawn once it has loaded. */
class WebImage internal constructor(internal val img: JsAny)

class Canvas internal constructor(ctx: Ctx2D, private val w: Int, private val h: Int) {
    constructor(b: Bitmap) : this(b.ctx, b.width, b.height)

    /** The context drawn on now: a layer's while one is open. */
    internal var ctx: Ctx2D = ctx
        private set

    private class Layer(val under: Ctx2D, val canvas: JsCanvas, val ctx: Ctx2D, val alpha: Int)
    private val stack = ArrayList<Layer?>()
    private val spare = ArrayList<Pair<JsCanvas, Ctx2D>>()

    val width get() = w
    val height get() = h
    val saveCount get() = stack.size + 1

    fun save(): Int { val n = saveCount; jsSave(ctx); stack.add(null); return n }

    fun saveLayerAlpha(l: Float, t: Float, r: Float, b: Float, alpha: Int): Int {
        val n = saveCount
        val (lc, lx) = if (spare.isNotEmpty()) spare.removeAt(spare.size - 1) else jsNewCanvas(w, h).let { it to jsCtx(it) }
        jsClear(lx, w, h)
        jsCopyTransform(ctx, lx)
        // as on Android, nothing drawn into the layer shows outside its bounds
        jsSave(lx)
        jsClipRect(lx, l.toDouble(), t.toDouble(), (r - l).toDouble(), (b - t).toDouble())
        stack.add(Layer(ctx, lc, lx, alpha.coerceIn(0, 255)))
        ctx = lx
        return n
    }
    fun saveLayerAlpha(r: RectF?, alpha: Int): Int = if (r != null) saveLayerAlpha(r.left, r.top, r.right, r.bottom, alpha) else saveLayerAlpha(0f, 0f, w.toFloat(), h.toFloat(), alpha)
    fun saveLayer(l: Float, t: Float, r: Float, b: Float, p: Paint?): Int = saveLayerAlpha(l, t, r, b, p?.alpha ?: 255)
    fun saveLayer(r: RectF?, p: Paint?): Int = saveLayerAlpha(r, p?.alpha ?: 255)

    fun restore() {
        if (stack.isEmpty()) return
        val l = stack.removeAt(stack.size - 1)
        if (l == null) { jsRestore(ctx); return }
        jsRestore(l.ctx)
        jsDrawLayer(l.under, l.canvas, l.alpha / 255.0)
        ctx = l.under
        spare.add(l.canvas to l.ctx)
    }
    fun restoreToCount(n: Int) { while (saveCount > n && stack.isNotEmpty()) restore() }

    fun translate(dx: Float, dy: Float) = jsTranslate(ctx, dx.toDouble(), dy.toDouble())
    fun scale(sx: Float, sy: Float) = jsScale(ctx, sx.toDouble(), sy.toDouble())
    fun scale(sx: Float, sy: Float, px: Float, py: Float) { translate(px, py); scale(sx, sy); translate(-px, -py) }
    fun rotate(deg: Float) = jsRotate(ctx, deg * PI / 180.0)
    fun rotate(deg: Float, px: Float, py: Float) { translate(px, py); rotate(deg); translate(-px, -py) }

    fun clipRect(l: Float, t: Float, r: Float, b: Float): Boolean { jsClipRect(ctx, l.toDouble(), t.toDouble(), (r - l).toDouble(), (b - t).toDouble()); return true }
    fun clipRect(r: RectF): Boolean = clipRect(r.left, r.top, r.right, r.bottom)
    fun clipRect(l: Int, t: Int, r: Int, b: Int): Boolean = clipRect(l.toFloat(), t.toFloat(), r.toFloat(), b.toFloat())
    fun clipPath(p: Path): Boolean { jsClipPath(ctx, p.js, p.fillType == Path.FillType.EVEN_ODD); return true }

    private fun use(p: Paint): Int {
        val g = p.shader?.gradient(ctx)
        val cap = when (p.strokeCap) { Paint.Cap.BUTT -> "butt"; Paint.Cap.ROUND -> "round"; Paint.Cap.SQUARE -> "square" }
        val join = when (p.strokeJoin) { Paint.Join.MITER -> "miter"; Paint.Join.ROUND -> "round"; Paint.Join.BEVEL -> "bevel" }
        jsPaint(ctx, css(p.color), g, p.alpha / 255.0, (if (p.strokeWidth <= 0f) 1f else p.strokeWidth).toDouble(), cap, join)
        val d = p.pathEffect as? DashPathEffect
        if (d != null) jsDash(ctx, d.intervals[0].toDouble(), d.intervals.getOrElse(1) { d.intervals[0] }.toDouble(), d.phase.toDouble())
        (p.xfermode as? PorterDuffXfermode)?.let { jsComposite(ctx, it.op) }
        return when (p.style) { Paint.Style.FILL -> 1; Paint.Style.STROKE -> 2; Paint.Style.FILL_AND_STROKE -> 3 }
    }
    private fun done(p: Paint) {
        if (p.pathEffect != null) jsDash(ctx, 0.0, 0.0, 0.0)
        if (p.xfermode != null) jsComposite(ctx, "source-over")
    }

    fun drawCircle(cx: Float, cy: Float, r: Float, p: Paint) {
        val s = use(p); jsCircle(ctx, cx.toDouble(), cy.toDouble(), r.toDouble(), s and 1 != 0, s and 2 != 0); done(p)
    }
    fun drawRect(l: Float, t: Float, r: Float, b: Float, p: Paint) {
        // Android blends only the pixels under the shape; a canvas "destination-in" would also wipe
        // everything outside it, so the blend is clipped to the rectangle
        val blend = p.xfermode != null
        if (blend) { jsSave(ctx); jsClipRect(ctx, l.toDouble(), t.toDouble(), (r - l).toDouble(), (b - t).toDouble()) }
        val s = use(p); jsRect(ctx, l.toDouble(), t.toDouble(), (r - l).toDouble(), (b - t).toDouble(), s and 1 != 0, s and 2 != 0); done(p)
        if (blend) jsRestore(ctx)
    }
    fun drawRect(r: RectF, p: Paint) = drawRect(r.left, r.top, r.right, r.bottom, p)
    fun drawRoundRect(l: Float, t: Float, r: Float, b: Float, rx: Float, ry: Float, p: Paint) {
        val s = use(p)
        jsRoundRect(ctx, l.toDouble(), t.toDouble(), (r - l).toDouble(), (b - t).toDouble(), rx.toDouble(), ry.toDouble(), s and 1 != 0, s and 2 != 0)
        done(p)
    }
    fun drawRoundRect(r: RectF, rx: Float, ry: Float, p: Paint) = drawRoundRect(r.left, r.top, r.right, r.bottom, rx, ry, p)
    fun drawOval(l: Float, t: Float, r: Float, b: Float, p: Paint) {
        val s = use(p)
        jsOval(ctx, (l + r) / 2.0, (t + b) / 2.0, (r - l) / 2.0, (b - t) / 2.0, s and 1 != 0, s and 2 != 0)
        done(p)
    }
    fun drawOval(r: RectF, p: Paint) = drawOval(r.left, r.top, r.right, r.bottom, p)
    fun drawArc(l: Float, t: Float, r: Float, b: Float, startDeg: Float, sweepDeg: Float, useCenter: Boolean, p: Paint) {
        val s = use(p)
        val a0 = startDeg * PI / 180.0
        jsArc(ctx, (l + r) / 2.0, (t + b) / 2.0, (r - l) / 2.0, (b - t) / 2.0, a0, a0 + sweepDeg * PI / 180.0, useCenter, s and 1 != 0, s and 2 != 0)
        done(p)
    }
    fun drawArc(o: RectF, startDeg: Float, sweepDeg: Float, useCenter: Boolean, p: Paint) = drawArc(o.left, o.top, o.right, o.bottom, startDeg, sweepDeg, useCenter, p)
    fun drawLine(x0: Float, y0: Float, x1: Float, y1: Float, p: Paint) {
        use(p); jsLine(ctx, x0.toDouble(), y0.toDouble(), x1.toDouble(), y1.toDouble()); done(p)
    }
    fun drawPath(path: Path, p: Paint) {
        val s = use(p); jsPathDraw(ctx, path.js, path.fillType == Path.FillType.EVEN_ODD, s and 1 != 0, s and 2 != 0); done(p)
    }
    fun drawText(text: String, x: Float, y: Float, p: Paint) {
        val s = use(p)
        val align = when (p.textAlign) { Paint.Align.LEFT -> "left"; Paint.Align.CENTER -> "center"; Paint.Align.RIGHT -> "right" }
        jsText(ctx, text, x.toDouble(), y.toDouble(), p.font(), align, p.textScaleX.toDouble(), s and 1 != 0, s and 2 != 0)
    }
    fun drawColor(c: Int) = jsFillAll(ctx, css(c), w, h)

    fun drawBitmap(b: Bitmap, left: Float, top: Float, p: Paint?) {
        jsImage(ctx, b.canvas, 0.0, 0.0, b.width.toDouble(), b.height.toDouble(), left.toDouble(), top.toDouble(),
            b.width.toDouble(), b.height.toDouble(), (p?.alpha ?: 255) / 255.0, p?.isFilterBitmap ?: false)
    }
    fun drawBitmap(b: Bitmap, src: Rect?, dst: RectF, p: Paint?) {
        val sx = src?.left ?: 0; val sy = src?.top ?: 0
        val sw = src?.width() ?: b.width; val sh = src?.height() ?: b.height
        jsImage(ctx, b.canvas, sx.toDouble(), sy.toDouble(), sw.toDouble(), sh.toDouble(), dst.left.toDouble(), dst.top.toDouble(),
            dst.width().toDouble(), dst.height().toDouble(), (p?.alpha ?: 255) / 255.0, p?.isFilterBitmap ?: false)
    }
    fun drawBitmap(b: Bitmap, src: Rect?, dst: Rect, p: Paint?) =
        drawBitmap(b, src, RectF(dst.left.toFloat(), dst.top.toFloat(), dst.right.toFloat(), dst.bottom.toFloat()), p)

    internal fun drawImage(img: JsAny, iw: Int, ih: Int, dst: RectF, alpha: Int) {
        jsImage(ctx, img, 0.0, 0.0, iw.toDouble(), ih.toDouble(), dst.left.toDouble(), dst.top.toDouble(),
            dst.width().toDouble(), dst.height().toDouble(), alpha / 255.0, true)
    }
}
