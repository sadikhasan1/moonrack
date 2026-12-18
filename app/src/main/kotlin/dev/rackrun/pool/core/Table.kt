package dev.rackrun.pool.core

import kotlin.math.sqrt

/** Table geometry in metres. Origin is the top-left corner of the playing surface, x right, y down. */
object Table {
    /** Playing surface and ball size. They change with [use]: a pool table, or a larger snooker table. */
    var W = 2.24f
        private set
    var H = 1.12f
        private set
    var R = 0.03f
        private set
    var HEAD_X = W * 0.25f
        private set
    var FOOT_X = W * 0.75f
        private set

    /** True while the snooker table is in use. */
    var snooker = false
        private set

    /** Snooker's D: the semicircle on the baulk line, of radius [D_R], centred on the brown spot. */
    var D_R = 0f
        private set

    /** Snooker's colour spots (yellow, green, brown, blue, pink, black), as x, y pairs. */
    val spots = FloatArray(12)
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

    /** Distance from the table corner to where each cushion starts (corner mouth = 2.05 ball widths on pool). */
    var CORNER_CUT = 0f
        private set

    /** Half the width of a side pocket mouth. */
    var SIDE_HALF = 0f
        private set

    var segs: List<Seg> = emptyList()
        private set
    var pockets: List<Pocket> = emptyList()
        private set

    init {
        use(false)
    }

    /**
     * Sets the table up for pool (2.24 by 1.12 m, 60 mm balls) or snooker (3.4 by 1.7 m, 52.5 mm
     * balls, tighter pockets, a baulk line and D, and the colours' spots).
     */
    fun use(snooker: Boolean) {
        if (this.snooker == snooker && segs.isNotEmpty()) return
        this.snooker = snooker
        if (snooker) {
            W = 3.4f; H = 1.7f; R = 0.02625f
            HEAD_X = W * 0.2065f
            FOOT_X = W * 0.75f
            D_R = H * 0.164f
            val cy = H / 2
            val sp = floatArrayOf(
                HEAD_X, cy + D_R, HEAD_X, cy - D_R, HEAD_X, cy,
                W / 2, cy, W * 0.75f, cy, W - 0.309f, cy,
            )
            sp.copyInto(spots)
        } else {
            W = 2.24f; H = 1.12f; R = 0.03f
            HEAD_X = W * 0.25f
            FOOT_X = W * 0.75f
            D_R = 0f
        }
        build()
    }

    private fun build() {
        // snooker pockets take a ball with less to spare
        val mouth = if (snooker) 1.78f else 2.05f
        CORNER_CUT = mouth * 2f * R / sqrt(2f)
        SIDE_HALF = (if (snooker) 1.95f else 2.2f) * R
        val c = CORNER_CUT
        val m = SIDE_HALF
        val jc = 2.4f * R
        val js = 2.0f * R
        // One quarter of the table; the rest is mirrored from it.
        val base = listOf(
            Seg(c, 0f, W / 2 - m, 0f, true),
            Seg(c, 0f, c - 0.76f * jc, -0.65f * jc, false),
            Seg(W / 2 - m, 0f, W / 2 - m + 0.3f * js, -0.954f * js, false),
            // The end cushion runs whole from corner to corner. Split at the middle, its two ends
            // would meet there as a rounded point, and a ball landing on it would bounce back.
            Seg(0f, c, 0f, H - c, true),
            Seg(0f, c, -0.65f * jc, c - 0.76f * jc, false),
        )
        val all = ArrayList<Seg>()
        for (s in base) for (fx in 0..1) for (fy in 0..1) {
            if (fy == 1 && s.ax == 0f && s.bx == 0f) continue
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
