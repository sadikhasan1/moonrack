package dev.rackrun.pool

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.Typeface
import dev.rackrun.pool.core.BALLS
import dev.rackrun.pool.core.Ball
import dev.rackrun.pool.core.CueConfig
import dev.rackrun.pool.core.Table
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

object Pal {
    const val BG = 0xFF0B1512.toInt()
    const val PANEL = 0xE6182420.toInt()
    const val PANEL_HI = 0xFF24362F.toInt()
    const val LINE = 0xFF34493F.toInt()
    const val GOLD = 0xFFE9B949.toInt()
    const val TEXT = 0xFFF1EEE4.toInt()
    const val DIM = 0xFF9BA8A0.toInt()
    const val RED = 0xFFE5533F.toInt()
    const val IVORY = 0xFFF5F0E2.toInt()

    val ball = intArrayOf(
        IVORY, 0xFFF2C21B.toInt(), 0xFF1E56C8.toInt(), 0xFFD92B26.toInt(), 0xFF5B2E91.toInt(),
        0xFFEE7A1C.toInt(), 0xFF1E8F4A.toInt(), 0xFF7A1F1F.toInt(), 0xFF151518.toInt(),
    )

    /** Snooker's red and its colours, yellow to black. */
    val snookerBall = intArrayOf(
        0xFFC41E1A.toInt(), 0xFFF2C21B.toInt(), 0xFF1E8F4A.toInt(), 0xFF7A4A26.toInt(),
        0xFF1E56C8.toInt(), 0xFFF07FA6.toInt(), 0xFF151518.toInt(),
    )

    fun ballColor(id: Int, reds: Boolean = Table.snooker): Int = when {
        reds && id in 1..15 -> snookerBall[0]
        id >= 16 -> snookerBall[(id - 15).coerceAtMost(6)]
        id <= 8 -> ball[id]
        else -> ball[id - 8]
    }

    val feltNames = arrayOf("Green", "Blue", "Red", "Purple", "Slate", "Teal")
    val felt = intArrayOf(
        0xFF1C7A50.toInt(), 0xFF1F5FA8.toInt(), 0xFF9A2C34.toInt(),
        0xFF5A3A96.toInt(), 0xFF4A5661.toInt(), 0xFF167C7C.toInt(),
    )

    /** Snooker's cloth: the brighter, yellower green of a match table, used when the cloth is set to green. */
    const val SNOOKER_GREEN = 0xFF1E8C3A.toInt()

    /** The cloth colour for setting [k] on the table now in use. */
    fun cloth(k: Int): Int = if (k == 0 && Table.snooker) SNOOKER_GREEN else felt[k.coerceIn(0, felt.size - 1)]

    fun shade(c: Int, k: Float): Int {
        val r = (Color.red(c) * k).toInt().coerceIn(0, 255)
        val g = (Color.green(c) * k).toInt().coerceIn(0, 255)
        val b = (Color.blue(c) * k).toInt().coerceIn(0, 255)
        return Color.argb(Color.alpha(c), r, g, b)
    }

    fun alpha(c: Int, a: Int): Int = (c and 0x00FFFFFF) or (a shl 24)

    val bold: Typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)
    val regular: Typeface = Typeface.create("sans-serif", Typeface.NORMAL)
}

/**
 * Draws the balls as lit, textured spheres. Each ball's number, stripe and spots are looked up
 * through its orientation matrix per pixel, so rolling and spin are visible.
 */
class BallSkin(val size: Int, private val look: Int = TABLE) {
    private val n = size * size

    /** The side of a number's picture, in dots: about as many as it covers on a large still ball. */
    private val G = if (look == TABLE) 40 else (size * 0.5f).toInt().coerceIn(24, 110)
    private val nx = FloatArray(n)
    private val ny = FloatArray(n)
    private val nz = FloatArray(n)
    private val diff = FloatArray(n)
    private val spec = IntArray(n)
    private val alpha = IntArray(n)
    private val buf = IntArray(n)
    private val bmps = arrayOfNulls<Bitmap>(BALLS)
    private val glyphs = Array(BALLS) { IntArray(G * G) }
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)

    init {
        val r = size / 2f - 1f
        val c = size / 2f
        val ll = sqrt(0.35f * 0.35f + 0.45f * 0.45f + 0.82f * 0.82f)
        val lx = -0.35f / ll
        val ly = -0.45f / ll
        val lz = 0.82f / ll
        val hl = sqrt(lx * lx + ly * ly + (lz + 1f) * (lz + 1f))
        for (py in 0 until size) for (px in 0 until size) {
            val i = py * size + px
            val dx = (px + 0.5f - c) / r
            val dy = (py + 0.5f - c) / r
            val d = sqrt(dx * dx + dy * dy)
            val a = ((1f - d) * r + 0.5f).coerceIn(0f, 1f)
            alpha[i] = (a * 255f).toInt()
            if (alpha[i] == 0) continue
            val k = if (d > 0.999f) 0.999f / d else 1f
            val x = dx * k
            val y = dy * k
            val z = sqrt(max(0f, 1f - x * x - y * y))
            nx[i] = x; ny[i] = y; nz[i] = z
            val ndl = max(0f, x * lx + y * ly + z * lz)
            diff[i] = (0.36f + 0.7f * ndl) * (0.72f + 0.28f * z)
            val ndh = max(0f, (x * lx + y * ly + z * (lz + 1f)) / hl)
            spec[i] = (ndh.pow(60f) * 215f).toInt()
        }
        val gp = Paint(Paint.ANTI_ALIAS_FLAG)
        gp.color = Color.BLACK
        gp.typeface = Pal.bold
        gp.textAlign = Paint.Align.CENTER
        val gb = Bitmap.createBitmap(G, G, Bitmap.Config.ARGB_8888)
        val gc = Canvas(gb)
        for (id in 1..15) {
            gb.eraseColor(0)
            gp.textSize = if (id < 10) G * 0.92f else G * 0.74f
            gp.textScaleX = if (id < 10) 1f else 0.86f
            val fm = gp.fontMetrics
            gc.drawText(id.toString(), G / 2f, G / 2f - (fm.ascent + fm.descent) / 2f, gp)
            gb.getPixels(glyphs[id], 0, G, 0, 0, G, G)
            for (k in 0 until G * G) glyphs[id][k] = glyphs[id][k] ushr 24
        }
        gb.recycle()
    }

    fun draw(c: Canvas, b: Ball, cx: Float, cy: Float, scale: Float = 1f) {
        var bmp = bmps[b.id]
        if (bmp == null) {
            bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            bmps[b.id] = bmp
            b.dirty = true
        }
        if (b.dirty) {
            render(b)
            bmp!!.setPixels(buf, 0, size, 0, 0, size, size)
            b.dirty = false
        }
        if (scale == 1f) {
            c.drawBitmap(bmp!!, cx - size / 2f, cy - size / 2f, paint)
        } else {
            c.save()
            c.translate(cx, cy)
            c.scale(scale, scale)
            c.drawBitmap(bmp!!, -size / 2f, -size / 2f, paint)
            c.restore()
        }
    }

    private fun render(b: Ball) {
        val m = b.m
        val id = b.id
        val reds = if (look == TABLE) Table.snooker else look == PLAIN
        val base = Pal.ballColor(id, reds)
        val br = Color.red(base)
        val bg = Color.green(base)
        val bb = Color.blue(base)
        // snooker balls are plain: no number and no stripe
        val plain = reds || id >= 16
        val stripe = id > 8 && !plain
        val glyph = glyphs[id]
        for (i in 0 until n) {
            val a = alpha[i]
            if (a == 0) {
                buf[i] = 0
                continue
            }
            val x = nx[i]
            val y = ny[i]
            val z = nz[i]
            val lx = m[0] * x + m[3] * y + m[6] * z
            val ly = m[1] * x + m[4] * y + m[7] * z
            val lz = m[2] * x + m[5] * y + m[8] * z
            var r = 245
            var g = 240
            var bl = 226
            if (id == 0) {
                if (max(abs(lx), max(abs(ly), abs(lz))) > 0.972f) {
                    r = 205; g = 40; bl = 40
                }
            } else if (plain) {
                r = br; g = bg; bl = bb
            } else {
                val az = abs(lz)
                if (az > CAP) {
                    val u = (if (lz > 0f) lx else -lx) / GLYPH_R
                    val v = ly / GLYPH_R
                    if (u > -1f && u < 1f && v > -1f && v < 1f) {
                        val ga = glyph[((v + 1f) * 0.5f * G).toInt().coerceAtMost(G - 1) * G + ((u + 1f) * 0.5f * G).toInt().coerceAtMost(G - 1)]
                        val k = 255 - ga
                        r = r * k / 255; g = g * k / 255; bl = bl * k / 255
                    }
                } else if (!stripe || abs(ly) < BAND) {
                    r = br; g = bg; bl = bb
                }
            }
            val df = diff[i]
            val sp = spec[i]
            r = min(255, (r * df).toInt() + sp)
            g = min(255, (g * df).toInt() + sp)
            bl = min(255, (bl * df).toInt() + sp)
            buf[i] = (a shl 24) or (r shl 16) or (g shl 8) or bl
        }
    }

    companion object {
        /** How the balls look: as on the table now in use, or always numbered, or always snooker's. */
        const val TABLE = 0
        const val NUMBERED = 1
        const val PLAIN = 2

        private const val CAP = 0.85f

        /**
         * Half the width of a stripe. Wide enough that a striped ball seen end-on is not taken for the cue ball,
         * and no wider: its white end must stay clearly larger than a number's circle, or it passes for a solid.
         */
        private const val BAND = 0.58f
        private const val GLYPH_R = 0.39f

        /** A small flat ball for the score panels. With [number] it carries its number, facing the reader. */
        fun flat(c: Canvas, p: Paint, id: Int, x: Float, y: Float, r: Float, a: Int = 255, number: Boolean = false) {
            p.shader = null
            p.style = Paint.Style.FILL
            val col = Pal.ballColor(id)
            if (Table.snooker || id >= 16) {
                p.color = Pal.alpha(col, a)
                c.drawCircle(x, y, r, p)
            } else if (id > 8) {
                p.color = Pal.alpha(Pal.IVORY, a)
                c.drawCircle(x, y, r, p)
                c.save()
                c.clipRect(x - r, y - r * 0.54f, x + r, y + r * 0.54f)
                p.color = Pal.alpha(col, a)
                c.drawCircle(x, y, r, p)
                c.restore()
            } else {
                p.color = Pal.alpha(col, a)
                c.drawCircle(x, y, r, p)
                if (id == 8 && !number) {
                    p.color = Pal.alpha(Pal.IVORY, a)
                    c.drawCircle(x, y, r * 0.42f, p)
                }
            }
            if (number) {
                p.color = Pal.alpha(Pal.IVORY, a)
                c.drawCircle(x, y, r * 0.6f, p)
                p.typeface = Pal.bold
                p.textSize = r * 1.12f
                p.textAlign = Paint.Align.CENTER
                p.color = Pal.alpha(0xFF151518.toInt(), a)
                c.drawText(id.toString(), x, y - (p.ascent() + p.descent()) / 2f, p)
                // the shine is moved out to the rim, clear of the number
                p.color = Pal.alpha(Color.WHITE, a * 110 / 255)
                c.drawCircle(x - r * 0.42f, y - r * 0.6f, r * 0.17f, p)
                return
            }
            p.color = Pal.alpha(Color.WHITE, a * 70 / 255)
            c.drawCircle(x - r * 0.3f, y - r * 0.35f, r * 0.28f, p)
        }
    }
}

/** Draws a cue from its tip. The cue runs from the tip along [angle] (radians); [thick] widens it without lengthening it. */
object CueArt {
    private val path = Path()
    private val body = Path()
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private var shadeFor = 0f
    private var shade: Shader? = null

    fun draw(c: Canvas, q: CueConfig, tipX: Float, tipY: Float, angle: Float, len: Float, alpha: Int = 255, thick: Float = 1f) {
        val rt = len * 0.0056f * thick
        val rb = len * 0.0125f * thick
        fun rad(f: Float) = rt + (rb - rt) * f
        fun part(f0: Float, f1: Float, color: Int) {
            path.rewind()
            path.moveTo(len * f0, -rad(f0))
            path.lineTo(len * f1, -rad(f1))
            path.lineTo(len * f1, rad(f1))
            path.lineTo(len * f0, rad(f0))
            path.close()
            p.color = color
            c.drawPath(path, p)
        }
        c.save()
        c.translate(tipX, tipY)
        c.rotate(Math.toDegrees(angle.toDouble()).toFloat())
        if (alpha < 255) c.saveLayerAlpha(-rb, -rb * 1.5f, len + rb, rb * 1.5f, alpha)
        p.shader = null
        p.style = Paint.Style.FILL

        part(0f, 0.008f, 0xFF3A6EA8.toInt())
        part(0.008f, 0.03f, Pal.IVORY)
        part(0.03f, 0.5f, q.shaft)
        part(0.5f, 0.512f, q.accent)
        part(0.512f, 0.522f, 0xFFB9BDC4.toInt())
        part(0.522f, 0.72f, q.butt)
        part(0.72f, 0.728f, q.accent)
        part(0.728f, 0.915f, q.wrap)
        part(0.915f, 0.923f, q.accent)
        part(0.923f, 0.985f, q.butt)
        part(0.955f, 0.965f, q.accent)
        part(0.985f, 1f, 0xFF18181B.toInt())

        // forearm decoration
        body.rewind()
        body.moveTo(len * 0.522f, -rad(0.522f))
        body.lineTo(len * 0.72f, -rad(0.72f))
        body.lineTo(len * 0.72f, rad(0.72f))
        body.lineTo(len * 0.522f, rad(0.522f))
        body.close()
        c.save()
        c.clipPath(body)
        p.color = q.accent
        val x0 = len * 0.522f
        val x1 = len * 0.72f
        val rr = rad(0.62f)
        when (q.pattern) {
            1 -> for (k in -1..1) {
                path.rewind()
                path.moveTo(x1, k * rr * 0.95f - rr * 0.42f)
                path.lineTo(x0 + (x1 - x0) * (if (k == 0) 0.08f else 0.3f), k * rr * 0.95f)
                path.lineTo(x1, k * rr * 0.95f + rr * 0.42f)
                path.close()
                c.drawPath(path, p)
            }
            2 -> for (k in 0..3) {
                val x = x0 + (x1 - x0) * (0.14f + k * 0.24f)
                c.drawRect(x, -rb, x + len * 0.006f, rb, p)
                c.drawRect(x + len * 0.01f, -rb, x + len * 0.013f, rb, p)
            }
            3 -> for (k in 0..4) {
                val x = x0 + (x1 - x0) * (0.12f + k * 0.19f)
                val w = (x1 - x0) * 0.075f
                path.rewind()
                path.moveTo(x - w, 0f); path.lineTo(x, -rr * 0.7f); path.lineTo(x + w, 0f); path.lineTo(x, rr * 0.7f)
                path.close()
                c.drawPath(path, p)
            }
            4 -> {
                var x = x0 - rb * 2f
                val step = (x1 - x0) / 7f
                while (x < x1) {
                    path.rewind()
                    path.moveTo(x, rb); path.lineTo(x + rb * 2.2f, -rb)
                    path.lineTo(x + rb * 2.2f + step * 0.42f, -rb); path.lineTo(x + step * 0.42f, rb)
                    path.close()
                    c.drawPath(path, p)
                    x += step
                }
            }
        }
        c.restore()

        // wrap texture
        p.color = 0x30000000
        p.strokeWidth = max(1f, len * 0.0012f)
        var x = len * 0.732f
        while (x < len * 0.913f) {
            c.drawLine(x, -rb, x + rb * 0.5f, rb, p)
            x += len * 0.0042f
        }

        // round shading over the whole cue
        if (shadeFor != rb) {
            shadeFor = rb
            shade = LinearGradient(
                0f, -rb, 0f, rb,
                intArrayOf(0xB0000000.toInt(), 0x00000000, 0x66FFFFFF, 0x00000000, 0xB0000000.toInt()),
                floatArrayOf(0f, 0.28f, 0.4f, 0.6f, 1f), Shader.TileMode.CLAMP,
            )
        }
        path.rewind()
        path.moveTo(0f, -rt); path.lineTo(len, -rb); path.lineTo(len, rb); path.lineTo(0f, rt)
        path.close()
        p.shader = shade
        c.drawPath(path, p)
        p.shader = null
        if (alpha < 255) c.restore()
        c.restore()
    }
}

/** Renders the table (wood, cushions, cloth, pockets) once into a bitmap. */
object TableArt {
    val RAIL: Float get() = 2.7f * Table.R

    /**
     * The edge of the cloth, in pixels at scale [sc], as on a real table: each cushion's nose runs
     * straight to its pocket, turns at a slightly rounded point, and the facing goes straight on
     * into the hole at the jaw's angle (about 140 degrees at a corner, 105 at the side). The facings
     * are the jaws the balls meet, in [Table.segs].
     */
    private fun clothOutline(sc: Float): Path {
        val cx = Table.W / 2
        val cy = Table.H / 2
        val jaws = Table.segs.filter { !it.cushion }
        fun pocketOf(s: Table.Seg) = Table.pockets.minBy { (it.hx - s.bx) * (it.hx - s.bx) + (it.hy - s.by) * (it.hy - s.by) }
        // the jaws in order round the table, by where each leaves its cushion
        val order = jaws.sortedBy { kotlin.math.atan2(it.ay - cy, it.ax - cx) }
        val n = order.size
        // where a facing goes into its hole: no cloth is drawn past the rim
        fun rim(s: Table.Seg): FloatArray {
            val pk = pocketOf(s)
            val dx = s.bx - s.ax
            val dy = s.by - s.ay
            val fx = s.ax - pk.hx
            val fy = s.ay - pk.hy
            val rr = pk.hr * 0.97f
            val qa = dx * dx + dy * dy
            val qb = 2 * (fx * dx + fy * dy)
            val qc = fx * fx + fy * fy - rr * rr
            val d = qb * qb - 4 * qa * qc
            val t = if (d < 0) 1f else ((-qb - sqrt(d)) / (2 * qa)).coerceIn(0f, 1f)
            return floatArrayOf(s.ax + dx * t, s.ay + dy * t)
        }
        // the rounded point: [k] back along the cushion from the knuckle, and [k] down the facing
        val k = 0.3f * Table.R
        fun unit(x: Float, y: Float): FloatArray { val l = sqrt(x * x + y * y); return floatArrayOf(x / l, y / l) }
        val path = Path()
        var started = false
        for (i in 0 until n) {
            val s = order[i]
            val next = order[(i + 1) % n]
            if (pocketOf(s) !== pocketOf(next)) continue
            val before = order[(i - 1 + n) % n]
            val after = order[(i + 2) % n]
            // into the pocket: along the cushion, round the point, down the facing
            val c1 = unit(s.ax - before.ax, s.ay - before.ay)
            val j1 = unit(s.bx - s.ax, s.by - s.ay)
            val a = rim(s)
            val x0 = (s.ax - c1[0] * k) * sc
            val y0 = (s.ay - c1[1] * k) * sc
            if (!started) { path.moveTo(x0, y0); started = true } else path.lineTo(x0, y0)
            path.quadTo(s.ax * sc, s.ay * sc, (s.ax + j1[0] * k) * sc, (s.ay + j1[1] * k) * sc)
            path.lineTo(a[0] * sc, a[1] * sc)
            // across the hole, up the other facing, round its point, and on along the next cushion
            val c2 = unit(next.ax - after.ax, next.ay - after.ay)
            val j2 = unit(next.bx - next.ax, next.by - next.ay)
            val b = rim(next)
            path.lineTo(b[0] * sc, b[1] * sc)
            path.lineTo((next.ax + j2[0] * k) * sc, (next.ay + j2[1] * k) * sc)
            path.quadTo(next.ax * sc, next.ay * sc, (next.ax - c2[0] * k) * sc, (next.ay - c2[1] * k) * sc)
        }
        path.close()
        return path
    }

    fun build(sc: Float, felt: Int): Bitmap {
        val m = RAIL * sc
        val w = Table.W * sc
        val h = Table.H * sc
        val bw = (w + 2 * m).toInt() + 2
        val bh = (h + 2 * m).toInt() + 2
        val bmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        val r = Table.R * sc
        val base = Pal.cloth(felt)

        // wooden frame
        p.shader = LinearGradient(
            0f, 0f, 0f, bh.toFloat(),
            intArrayOf(0xFF7A4B2A.toInt(), 0xFF4E2D18.toInt(), 0xFF6B4024.toInt()), null, Shader.TileMode.CLAMP,
        )
        c.drawRoundRect(0f, 0f, bw.toFloat(), bh.toFloat(), m * 0.85f, m * 0.85f, p)
        p.shader = null
        p.style = Paint.Style.STROKE
        p.strokeWidth = max(1.5f, r * 0.12f)
        p.color = 0x55FFD9A0
        c.drawRoundRect(r * 0.2f, r * 0.2f, bw - r * 0.2f, bh - r * 0.2f, m * 0.8f, m * 0.8f, p)
        p.style = Paint.Style.FILL

        c.translate(m, m)
        val cb = 1.25f * r
        p.color = Pal.shade(base, 0.72f)
        c.drawRect(-cb, -cb, w + cb, h + cb, p)
        p.style = Paint.Style.STROKE
        p.strokeWidth = max(1.5f, r * 0.1f)
        p.color = 0x70000000
        c.drawRect(-cb, -cb, w + cb, h + cb, p)
        p.style = Paint.Style.FILL

        // cloth
        val bed = clothOutline(sc)
        p.shader = RadialGradient(
            w / 2, h / 2, w * 0.62f,
            intArrayOf(Pal.shade(base, 1.16f), base, Pal.shade(base, 0.82f)), floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP,
        )
        c.drawPath(bed, p)
        p.shader = null

        // the cushion noses and the pocket facings
        p.style = Paint.Style.STROKE
        p.strokeCap = Paint.Cap.ROUND
        p.strokeJoin = Paint.Join.ROUND
        p.strokeWidth = max(1.5f, r * 0.14f)
        p.color = Pal.shade(base, 1.05f)
        c.drawPath(bed, p)
        p.style = Paint.Style.FILL

        // soft shadow the cushions cast on the cloth: over all of it, into the pockets' mouths too,
        // so no straight edge is left where the table's side would be
        c.save()
        c.clipPath(bed)
        for (i in 0..3) {
            p.shader = when (i) {
                0 -> LinearGradient(0f, 0f, 0f, r * 0.9f, 0x40000000, 0, Shader.TileMode.CLAMP)
                1 -> LinearGradient(0f, 0f, r * 0.9f, 0f, 0x40000000, 0, Shader.TileMode.CLAMP)
                2 -> LinearGradient(0f, h, 0f, h - r * 0.5f, 0x26000000, 0, Shader.TileMode.CLAMP)
                else -> LinearGradient(w, 0f, w - r * 0.5f, 0f, 0x26000000, 0, Shader.TileMode.CLAMP)
            }
            c.drawRect(-cb, -cb, w + cb, h + cb, p)
        }
        p.shader = null
        c.restore()

        if (Table.snooker) {
            // the baulk line, the D and the six spots
            p.style = Paint.Style.STROKE
            p.strokeWidth = max(1f, r * 0.08f)
            p.color = 0x40FFFFFF
            val bx = Table.HEAD_X * sc
            val dr = Table.D_R * sc
            c.drawLine(bx, 0f, bx, h, p)
            c.drawArc(bx - dr, h / 2 - dr, bx + dr, h / 2 + dr, 90f, 180f, false, p)
            p.style = Paint.Style.FILL
            p.color = 0x48FFFFFF
            for (k in 0..5) c.drawCircle(Table.spots[k * 2] * sc, Table.spots[k * 2 + 1] * sc, r * 0.16f, p)
        } else {
            // spots
            p.color = 0x38FFFFFF
            c.drawCircle(Table.HEAD_X * sc, h / 2, r * 0.14f, p)
            c.drawCircle(Table.FOOT_X * sc, h / 2, r * 0.14f, p)
            p.strokeWidth = max(1f, r * 0.05f)
            p.color = 0x1EFFFFFF
            c.drawLine(Table.HEAD_X * sc, 0f, Table.HEAD_X * sc, h, p)
        }

        // pockets: the hole, and a soft shadow at its edge where the cloth falls away
        // (opaque paint: a shader is drawn at the paint's own alpha, and the last colour was a faint one)
        p.color = 0xFF000000.toInt()
        for (pk in Table.pockets) {
            p.shader = RadialGradient(
                pk.hx * sc, pk.hy * sc, pk.hr * sc * 1.18f,
                intArrayOf(0xA0000000.toInt(), 0xA0000000.toInt(), 0x00000000), floatArrayOf(0f, 0.82f, 1f), Shader.TileMode.CLAMP,
            )
            c.drawCircle(pk.hx * sc, pk.hy * sc, pk.hr * sc * 1.18f, p)
            p.shader = RadialGradient(
                pk.hx * sc, pk.hy * sc, pk.hr * sc,
                intArrayOf(0xFF000000.toInt(), 0xFF050505.toInt(), 0xFF1A1A1C.toInt()), floatArrayOf(0f, 0.75f, 1f), Shader.TileMode.CLAMP,
            )
            c.drawCircle(pk.hx * sc, pk.hy * sc, pk.hr * sc, p)
            p.shader = null
        }

        // sights on the rails
        p.color = 0xD0F3E6C4.toInt()
        val off = cb + (m - cb) * 0.5f
        val dr = r * 0.2f
        for (k in 1..7) {
            if (k == 4) continue
            val x = w * k / 8f
            c.drawCircle(x, -off, dr, p)
            c.drawCircle(x, h + off, dr, p)
        }
        for (k in 1..3) {
            val y = h * k / 4f
            c.drawCircle(-off, y, dr, p)
            c.drawCircle(w + off, y, dr, p)
        }
        return bmp
    }
}
