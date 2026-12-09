package dev.rackrun.pool.core

import kotlin.math.sqrt

/** Table geometry in metres. Origin is the top-left corner of the playing surface, x right, y down. */
object Table {
    const val W = 2.24f
    const val H = 1.12f
    const val R = 0.03f
    const val HEAD_X = W * 0.25f
    const val FOOT_X = W * 0.75f

    /** A cushion nose or pocket jaw. Balls bounce off segments; segment ends act as rounded points. */
    class Seg(val ax: Float, val ay: Float, val bx: Float, val by: Float, val cushion: Boolean)

    /**
     * A ball is potted when its centre comes within [r] of the pocket centre, which sits behind the
     * jaws: a ball has to get past them, and one that catches a jaw can rattle and stay out.
     * [hx], [hy], [hr] are the hole as drawn.
     */
    class Pocket(
        val x: Float, val y: Float, val r: Float, val aimX: Float, val aimY: Float, val side: Boolean,
        val hx: Float, val hy: Float, val hr: Float,
    )

    /** Distance from the table corner to where each cushion starts (corner mouth = 2.05 ball widths). */
    val CORNER_CUT = 2.05f * 2f * R / sqrt(2f)

    /** Half the width of a side pocket mouth. */
    const val SIDE_HALF = 2.2f * R

    val segs: List<Seg>
    val pockets: List<Pocket>

    init {
        val c = CORNER_CUT
        val m = SIDE_HALF
        val jc = 2.4f * R
        val js = 2.0f * R
        // One quarter of the table; the rest is mirrored from it.
        val base = listOf(
            Seg(c, 0f, W / 2 - m, 0f, true),
            Seg(c, 0f, c - 0.76f * jc, -0.65f * jc, false),
            Seg(W / 2 - m, 0f, W / 2 - m + 0.3f * js, -0.954f * js, false),
            Seg(0f, c, 0f, H / 2, true),
            Seg(0f, c, -0.65f * jc, c - 0.76f * jc, false),
        )
        val all = ArrayList<Seg>()
        for (s in base) for (fx in 0..1) for (fy in 0..1) {
            val ax = if (fx == 1) W - s.ax else s.ax
            val bx = if (fx == 1) W - s.bx else s.bx
            val ay = if (fy == 1) H - s.ay else s.ay
            val by = if (fy == 1) H - s.by else s.by
            all += Seg(ax, ay, bx, by, s.cushion)
        }
        segs = all

        val k = 1.25f * R
        val rc = 1.75f * R
        val rs = 1.5f * R
        val ks = 1.6f * R
        val a = 0.7f * R
        // the drawn holes
        val hk = 0.9f * R
        val hc = 2.0f * R
        val hs = 1.9f * R
        val hks = 1.2f * R
        pockets = listOf(
            Pocket(-k, -k, rc, a, a, false, -hk, -hk, hc),
            Pocket(W / 2, -ks, rs, W / 2, 0f, true, W / 2, -hks, hs),
            Pocket(W + k, -k, rc, W - a, a, false, W + hk, -hk, hc),
            Pocket(-k, H + k, rc, a, H - a, false, -hk, H + hk, hc),
            Pocket(W / 2, H + ks, rs, W / 2, H, true, W / 2, H + hks, hs),
            Pocket(W + k, H + k, rc, W - a, H - a, false, W + hk, H + hk, hc),
        )
    }
}
