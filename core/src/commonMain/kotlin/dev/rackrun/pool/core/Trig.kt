package dev.rackrun.pool.core

/**
 * Sine and cosine worked out step by step, as fdlibm does them (which is what Java's StrictMath
 * uses), so a shot comes out to the same bits on a phone and in a browser. Arguments are reduced
 * exactly for |x| up to about 2^19 * pi/2, far more than any angle in the game; anything larger
 * falls back to kotlin.math.
 */
internal object Trig {
    private fun hi(x: Double): Int = (x.toRawBits() ushr 32).toInt()
    private fun withHi(h: Int): Double = Double.fromBits(h.toLong() shl 32)

    private const val S1 = -1.66666666666666324348e-01
    private const val S2 = 8.33333333332248946124e-03
    private const val S3 = -1.98412698298579493134e-04
    private const val S4 = 2.75573137070700676789e-06
    private const val S5 = -2.50507602534068634195e-08
    private const val S6 = 1.58969099521155010221e-10

    private const val C1 = 4.16666666666666019037e-02
    private const val C2 = -1.38888888888741095749e-03
    private const val C3 = 2.48015872894767294178e-05
    private const val C4 = -2.75573143513906633035e-07
    private const val C5 = 2.08757232129817482790e-09
    private const val C6 = -1.13596475577881948265e-11

    private fun kSin(x: Double, y: Double, iy: Int): Double {
        val ix = hi(x) and 0x7fffffff
        if (ix < 0x3e400000) return x
        val z = x * x
        val v = z * x
        val r = S2 + z * (S3 + z * (S4 + z * (S5 + z * S6)))
        return if (iy == 0) x + v * (S1 + z * r) else x - ((z * (0.5 * y - v * r) - y) - v * S1)
    }

    private fun kCos(x: Double, y: Double): Double {
        val ix = hi(x) and 0x7fffffff
        if (ix < 0x3e400000) return 1.0
        val z = x * x
        val r = z * (C1 + z * (C2 + z * (C3 + z * (C4 + z * (C5 + z * C6)))))
        if (ix < 0x3FD33333) return 1.0 - (0.5 * z - (z * r - x * y))
        val qx = if (ix > 0x3fe90000) 0.28125 else withHi(ix - 0x00200000)
        val hz = 0.5 * z - qx
        val a = 1.0 - qx
        return a - (hz - (z * r - x * y))
    }

    private const val INVPIO2 = 6.36619772367581382433e-01
    private const val PIO2_1 = 1.57079632673412561417e+00
    private const val PIO2_1T = 6.07710050650619224932e-11
    private const val PIO2_2 = 6.07710050630396597660e-11
    private const val PIO2_2T = 2.02226624879595063154e-21
    private const val PIO2_3 = 2.02226624871116645580e-21
    private const val PIO2_3T = 8.47842766036889956997e-32

    private val NPIO2_HW = intArrayOf(
        0x3FF921FB, 0x400921FB, 0x4012D97C, 0x401921FB, 0x401F6A7A, 0x4022D97C, 0x4025FDBB, 0x402921FB,
        0x402C463A, 0x402F6A7A, 0x4031475C, 0x4032D97C, 0x40346B9C, 0x4035FDBB, 0x40378FDB, 0x403921FB,
        0x403AB41B, 0x403C463A, 0x403DD85A, 0x403F6A7A, 0x40407E4C, 0x4041475C, 0x4042106C, 0x4042D97C,
        0x4043A28C, 0x40446B9C, 0x404534AC, 0x4045FDBB, 0x4046C6CB, 0x40478FDB, 0x404858EB, 0x404921FB,
    )

    /** x reduced by a whole number n of pi/2: puts the remainder, in two parts, in [y], and returns n. */
    private fun remPio2(x: Double, y: DoubleArray): Int {
        val hx = hi(x)
        val ix = hx and 0x7fffffff
        if (ix < 0x4002d97c) {
            if (hx > 0) {
                var z = x - PIO2_1
                if (ix != 0x3ff921fb) {
                    y[0] = z - PIO2_1T; y[1] = (z - y[0]) - PIO2_1T
                } else {
                    z -= PIO2_2; y[0] = z - PIO2_2T; y[1] = (z - y[0]) - PIO2_2T
                }
                return 1
            } else {
                var z = x + PIO2_1
                if (ix != 0x3ff921fb) {
                    y[0] = z + PIO2_1T; y[1] = (z - y[0]) + PIO2_1T
                } else {
                    z += PIO2_2; y[0] = z + PIO2_2T; y[1] = (z - y[0]) + PIO2_2T
                }
                return -1
            }
        }
        val t0 = kotlin.math.abs(x)
        val n = (t0 * INVPIO2 + 0.5).toInt()
        val fn = n.toDouble()
        var r = t0 - fn * PIO2_1
        var w = fn * PIO2_1T
        if (n < 32 && ix != NPIO2_HW[n - 1]) {
            y[0] = r - w
        } else {
            val j = ix shr 20
            y[0] = r - w
            var i = j - ((hi(y[0]) shr 20) and 0x7ff)
            if (i > 16) {
                var t = r
                w = fn * PIO2_2
                r = t - w
                w = fn * PIO2_2T - ((t - r) - w)
                y[0] = r - w
                i = j - ((hi(y[0]) shr 20) and 0x7ff)
                if (i > 49) {
                    t = r
                    w = fn * PIO2_3
                    r = t - w
                    w = fn * PIO2_3T - ((t - r) - w)
                    y[0] = r - w
                }
            }
        }
        y[1] = (r - y[0]) - w
        if (hx < 0) {
            y[0] = -y[0]; y[1] = -y[1]
            return -n
        }
        return n
    }

    fun sin(x: Double): Double {
        val ix = hi(x) and 0x7fffffff
        if (ix <= 0x3fe921fb) return kSin(x, 0.0, 0)
        if (ix >= 0x7ff00000) return x - x
        if (ix > 0x413921fb) return kotlin.math.sin(x)
        val y = DoubleArray(2)
        return when (remPio2(x, y) and 3) {
            0 -> kSin(y[0], y[1], 1)
            1 -> kCos(y[0], y[1])
            2 -> -kSin(y[0], y[1], 1)
            else -> -kCos(y[0], y[1])
        }
    }

    fun cos(x: Double): Double {
        val ix = hi(x) and 0x7fffffff
        if (ix <= 0x3fe921fb) return kCos(x, 0.0)
        if (ix >= 0x7ff00000) return x - x
        if (ix > 0x413921fb) return kotlin.math.cos(x)
        val y = DoubleArray(2)
        return when (remPio2(x, y) and 3) {
            0 -> kCos(y[0], y[1])
            1 -> -kSin(y[0], y[1], 1)
            2 -> -kCos(y[0], y[1])
            else -> kSin(y[0], y[1], 1)
        }
    }
}
