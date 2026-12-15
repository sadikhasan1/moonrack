package dev.rackrun.pool.core

import kotlin.math.abs

/**
 * Small pixel portraits for the built-in players, drawn from a few broad traits: skin tone, hair
 * colour and style, facial hair, glasses. They are meant to suggest a type of person, not to be a
 * likeness of anyone. A player without an entry here (one the user made) has no portrait.
 */
object Face {
    /** Side of a portrait in pixels. */
    const val N = 32

    /**
     * Five characters per player: skin 0-3 (pale to brown); hair colour k black, d dark brown,
     * b brown, l blond, r red, g grey, w white; hair style 0-8 (see [pixels]); facial hair
     * 0 none, 1 stubble, 2 moustache, 3 goatee, 4 beard; glasses 0 or 1; and optionally the
     * face shape 0-4 (oval, square, round, long, pointed), oval when left out.
     */
    val TRAITS: Map<String, String> = mapOf(
        "Milo Brandt" to "1b4000", "Tessa Okafor" to "3k7002", "Rafa Quintero" to "2k1401",
        "Viktor Hale" to "0l1001", "Kenji Arakawa" to "1k2013", "Isolde Marchetti" to "1r6004",
        "Ebron Rayas" to "2g3202", "Shawn Van Bonnick" to "1b1101", "Yosha Fullar" to "0d4003",
        "Fedir Garsk" to "0b200", "Franco Sandez Ruis" to "1k110", "Doran Applegan" to "1b0101",
        "Carl Stockman" to "1g5013", "Jason Shore" to "1d110", "Ko Ping-lei" to "1k200",
        "Marco Bianno" to "2k100", "Franco Bustimonde" to "2k5203", "Denis Orcullan" to "2k2002",
        "Alec Pegalayon" to "2k1302", "Alvin Oschmann" to "0b110", "Wu Jia-quan" to "1k100",
        "Nils Feyman" to "1b0003", "Rolf Sauquin" to "0g0000", "Mirko Immanin" to "0d210",
        "Jonny Arden" to "1d100", "Torben Hoffman" to "0l100", "Eklan Kaqi" to "1k1401",
        "Tylor Woodland" to "1b1401", "Cheng Jun-lei" to "1k400", "Billy Mascone" to "0w8002",
        "Mick Seigal" to "1b220", "Stefan Mizerek" to "1k1202", "Elyson Fischer" to "0l5004",
        "Jenetta Lia" to "1k6004", "Karin Carl" to "0r600", "Kellie Fishman" to "0l7000",
        "Chen Simei" to "1k7002", "Yasmine Oschmann" to "0l600", "Ronan O'Solliman" to "1g1103",
        "Steffan Hendrie" to "0b100", "Steven Dawkes" to "0r2003", "Jan Hoggens" to "0b3000",
        "Marc Selwin" to "1d1003", "Jude Tramm" to "0b4004", "Neal Robinson" to "0l2003",
        "Mack Willens" to "1g1001", "Deng Junwen" to "1k1002", "Jimmie Whyle" to "1g300",
        "Aleck Hoggens" to "0d5004", "Sean Murray" to "0r1002", "Kieran Willson" to "1d200",
        "Lucas Brocht" to "0b500", "Zhou Xinlang" to "1k5004", "Marc Ellan" to "0d1101",
        "Stewart Bingley" to "0d3002", "Alan Carver" to "1d210", "Gary Hawkes" to "0b3001",
        "Pol Huntley" to "0l500", "Rianna Ivens" to "0l600", "Ng Wan-lee" to "1k6012",
    )

    val SKIN = intArrayOf(0xFFF3D3BD.toInt(), 0xFFE6BB98.toInt(), 0xFFC8935F.toInt(), 0xFF96653F.toInt())
    const val HAIR_KEYS = "kdblrgw"
    val HAIR = intArrayOf(
        0xFF1E1B1F.toInt(), 0xFF3B2A20.toInt(), 0xFF70502F.toInt(), 0xFFDDB95C.toInt(),
        0xFFB4572B.toInt(), 0xFF8F9197.toInt(), 0xFFE6E3DC.toInt(),
    )
    private const val DARK = 0xFF1B1B20.toInt()
    private const val WHITE = 0xFFF2EEE2.toInt()

    val STYLE_NAMES = arrayOf("Bald", "Short", "Fringe", "Thin", "Brushed up", "Over ears", "Long", "Tied back", "Slick")
    val BEARD_NAMES = arrayOf("None", "Stubble", "Moustache", "Goatee", "Beard")
    private val VALID = Regex("[0-3][kdblrgw][0-8][0-4][01][0-4]?")

    /** [t] if it is a readable set of traits, otherwise [fallback]. */
    fun valid(t: String?, fallback: String): String = if (t != null && VALID.matches(t)) t else fallback

    /** A person's portrait from the [traits] they chose, to go over backdrop [bg]. */
    fun human(traits: String, bg: Int): IntArray = pixels(valid(traits, "1b100"), if (lum(bg) < 110) WHITE else DARK, false, 0)

    /** A player's portrait traits: the ones chosen for a player the user made, or the built-in ones. */
    private fun traitsOf(o: AiProfile): String? = o.face ?: if (o.custom) null else TRAITS[o.key]

    fun has(o: AiProfile): Boolean = traitsOf(o) != null

    fun hairColor(o: AiProfile): Int = HAIR[HAIR_KEYS.indexOf((traitsOf(o) ?: "1b")[1]).coerceAtLeast(0)]

    /** Any face at all, for a new player to start from. */
    fun random(r: kotlin.random.Random = kotlin.random.Random.Default): String =
        "${r.nextInt(4)}${HAIR_KEYS[r.nextInt(HAIR_KEYS.length)]}${r.nextInt(9)}${if (r.nextInt(3) == 0) r.nextInt(5) else 0}${if (r.nextInt(4) == 0) 1 else 0}${r.nextInt(5)}"

    /** The colour behind the portrait: the player's own, nudged when the hair would vanish into it. */
    fun backdrop(o: AiProfile): Int {
        val t = traitsOf(o) ?: return o.color
        val bald = t[2] == '0'
        return if (!bald && near(o.color, hairColor(o))) mix(o.color, if (lum(o.color) < 110) WHITE else DARK, 0.38f) else o.color
    }

    /** The portrait as [N] by [N] ARGB pixels, row by row, clear where the backdrop shows; null without traits. */
    fun pixels(o: AiProfile): IntArray? {
        val t = traitsOf(o) ?: return null
        val snooker = o.origin.contains("Snooker")
        val bg = backdrop(o)
        var shirt = o.cue.butt
        if (near(shirt, bg) || near(shirt, SKIN[t[0] - '0'])) shirt = if (lum(bg) < 110) WHITE else DARK
        return pixels(t, shirt, snooker, o.color)
    }

    /**
     * Draws a head and shoulders turned a little to the right, in flat colours with one shadow
     * tone and a dark outline. Hair styles: 0 bald, 1 short, 2 short with a fringe, 3 thin on top,
     * 4 brushed up, 5 over the ears, 6 long, 7 tied back, 8 slicked back.
     */
    fun pixels(traits: String, shirt: Int, snooker: Boolean, tie: Int): IntArray {
        val col = IntArray(N * N)
        val reg = IntArray(N * N)   // what each pixel belongs to: 0 nothing, then the R_ values
        fun box(x0: Int, x1: Int, y0: Int, y1: Int, c: Int, r: Int) {
            for (y in y0.coerceAtLeast(0)..y1.coerceAtMost(N - 1)) for (x in x0.coerceAtLeast(0)..x1.coerceAtMost(N - 1)) {
                col[y * N + x] = c; reg[y * N + x] = r
            }
        }
        fun row(y: Int, x0: Int, x1: Int, c: Int, r: Int) = box(x0, x1, y, y, c, r)
        /** Recolours pixels that are already part of the drawing, keeping what they belong to. */
        fun ink(x0: Int, x1: Int, y0: Int, y1: Int, c: Int) {
            for (y in y0..y1) for (x in x0..x1) if (x in 0 until N && y in 0 until N && reg[y * N + x] != 0) col[y * N + x] = c
        }
        val skin = SKIN[(traits[0] - '0').coerceIn(0, 3)]
        val shade = mix(skin, 0xFF3A2A3A.toInt(), 0.3f)
        val hair = HAIR[HAIR_KEYS.indexOf(traits[1]).coerceAtLeast(0)]
        val style = traits[2] - '0'
        val beard = traits[3] - '0'
        val glasses = traits[4] == '1'
        val long = style in 5..7
        val cover = style == 5 || style == 6          // hair over the ear
        val bald = style == 0
        val top = if (bald || style == 3) skin else hair
        val topR = if (bald || style == 3) R_SKIN else R_HAIR
        val back = if (bald) shade else hair   // the back of a bare head is in shadow
        val backR = if (bald) R_SKIN else R_HAIR

        // hair that hangs behind everything else
        if (style == 6) { box(5, 11, 17, 27, hair, R_HAIR); box(26, 27, 9, 21, hair, R_HAIR) }
        if (style == 7) { box(3, 6, 8, 13, hair, R_HAIR); row(7, 4, 6, hair, R_HAIR); row(14, 4, 5, hair, R_HAIR) }

        // shoulders and what is worn
        val cloth = if (snooker) DARK_CLOTH else shirt
        row(26, 9, 23, cloth, R_CLOTH); row(27, 7, 25, cloth, R_CLOTH); row(28, 5, 27, cloth, R_CLOTH)
        box(3, 29, 29, 31, cloth, R_CLOTH)
        if (snooker) {
            row(26, 12, 21, WHITE, R_SHIRT); row(27, 12, 21, WHITE, R_SHIRT); row(28, 13, 20, WHITE, R_SHIRT)
            row(29, 14, 19, WHITE, R_SHIRT); row(30, 15, 18, WHITE, R_SHIRT); row(31, 16, 17, WHITE, R_SHIRT)
        } else {
            val collar = mix(shirt, if (lum(shirt) < 110) WHITE else DARK, 0.35f)
            row(26, 11, 22, collar, R_SHIRT); row(27, 12, 14, collar, R_SHIRT); row(27, 19, 21, collar, R_SHIRT)
        }

        // neck, in shadow under the jaw
        box(13, 19, 22, 26, shade, R_SKIN)
        if (!snooker) { row(27, 15, 18, shade, R_SKIN); row(28, 16, 17, shade, R_SKIN) }
        if (snooker) box(15, 18, 27, 27, if (near(tie, WHITE) || near(tie, DARK_CLOTH)) 0xFF8E2430.toInt() else tie, R_CLOTH)

        // the skull: dome and the back of the head
        row(3, 12, 21, top, topR); row(4, 10, 23, top, topR); row(5, 9, 24, top, topR); row(6, 8, 25, top, topR)
        box(7, 12, 7, 8, back, backR); box(7, 10, 9, 14, back, backR); box(8, 10, 15, 17, back, backR); box(9, 11, 18, 20, back, backR)
        if (style == 3) { row(6, 8, 10, hair, R_HAIR); row(5, 9, 10, hair, R_HAIR) }

        // the face: the same brow and cheeks for everyone, then a jaw of the chosen shape
        val shape = if (traits.length > 5) (traits[5] - '0').coerceIn(0, JAWS.size - 1) else 0
        val jaw = JAWS[shape]
        val inFace = BooleanArray(N * N)
        fun faceRow(y: Int, x0: Int, x1: Int, shadow: Int) {
            for (x in x0..x1) { col[y * N + x] = if (x <= x0 + shadow) shade else skin; reg[y * N + x] = R_SKIN; inFace[y * N + x] = true }
        }
        faceRow(7, 13, 24, -1); faceRow(8, 13, 24, -1)
        val wide = if (shape == 2) 26 else 25
        for (y in 9..16) faceRow(y, 11, if (y >= 11) wide else 25, if (y >= 16) 2 else 1)
        for (k in 0 until jaw.size / 2) {
            val y = 17 + k
            val last = k == jaw.size / 2 - 1
            faceRow(y, jaw[k * 2], jaw[k * 2 + 1], if (last) 99 else if (y == 17) 2 else 3)
        }
        /** Recolours part of the face only, so a beard never runs onto the neck or the collar. */
        fun onFace(x0: Int, x1: Int, y0: Int, y1: Int, c: Int) {
            for (y in y0..y1) for (x in x0..x1) if (x in 0 until N && y in 0 until N && inFace[y * N + x]) col[y * N + x] = c
        }

        // the ear, unless hair hangs over it
        if (!cover) {
            box(6, 10, 12, 17, shade, R_EAR)
            col[14 * N + 8] = OUT; col[15 * N + 8] = OUT; col[15 * N + 9] = OUT
        }

        // hair over the head
        if (!bald && style != 3 && style != 8) { box(13, 24, 7, 8, hair, R_HAIR); box(11, 12, 9, 11, hair, R_HAIR) }
        when (style) {
            2 -> { row(9, 11, 21, hair, R_HAIR); row(10, 11, 17, hair, R_HAIR) }
            3 -> box(11, 12, 9, 11, hair, R_HAIR)
            4 -> { row(2, 11, 23, hair, R_HAIR); row(1, 13, 22, hair, R_HAIR); for (x in intArrayOf(14, 15, 18, 19, 22)) row(0, x, x, hair, R_HAIR) }
            5 -> { box(5, 10, 9, 19, hair, R_HAIR); row(9, 11, 17, hair, R_HAIR); row(10, 11, 14, hair, R_HAIR) }
            6 -> { box(5, 10, 9, 19, hair, R_HAIR); row(9, 11, 16, hair, R_HAIR); row(10, 11, 13, hair, R_HAIR); box(11, 11, 12, 19, hair, R_HAIR) }
            7 -> { row(9, 11, 15, hair, R_HAIR) }
            8 -> { box(11, 12, 7, 10, hair, R_HAIR); row(7, 13, 16, hair, R_HAIR) }
        }

        // facial hair
        val fuzz = mix(skin, hair, 0.8f)
        when (beard) {
            1 -> { val s = mix(skin, hair, 0.2f); val d = mix(shade, hair, 0.25f); onFace(15, 26, 19, 26, s); onFace(11, 14, 17, 21, d); onFace(12, 17, 22, 26, d) }
            2 -> onFace(17, 23, 18, 19, fuzz)
            3 -> { onFace(17, 23, 18, 19, fuzz); onFace(17, 23, 21, 26, fuzz); onFace(17, 17, 20, 20, fuzz); onFace(23, 23, 20, 20, fuzz) }
            4 -> { onFace(11, 26, 17, 26, fuzz); onFace(11, 12, 12, 16, fuzz) }
        }

        // brows, eyes, nose and a thin closed mouth
        val brow = if (bald || lum(hair) > 120) mix(hair, OUT, if (bald) 1f else 0.45f) else OUT
        if (!glasses) { ink(14, 18, 12, 12, brow); ink(21, 25, 12, 12, brow) }
        ink(16, 17, 13, 14, OUT); ink(22, 23, 13, 14, OUT)
        ink(20, 20, 13, 14, OUT); ink(21, 21, 15, 15, OUT); ink(22, 22, 16, 16, OUT); ink(20, 22, 17, 17, OUT)
        if (beard != 2 && beard != 3 && beard != 4) ink(19, 20, 15, 16, shade)
        ink(18, 22, 20, 20, if (long) mix(OUT, 0xFFB5404E.toInt(), 0.55f) else OUT)
        if (glasses) {
            val lens = mix(skin, 0xFFDDF0FF.toInt(), 0.6f)
            for (ox in intArrayOf(14, 20)) {
                ink(ox + 1, ox + 4, 12, 15, lens); ink(ox + 2, ox + 3, 13, 14, OUT); ink(ox + 1, ox + 1, 13, 13, WHITE)
                ink(ox + 2, ox + 3, 11, 11, OUT); ink(ox + 1, ox + 1, 12, 12, OUT); ink(ox + 4, ox + 4, 12, 12, OUT)
                ink(ox, ox, 13, 14, OUT); ink(ox + 5, ox + 5, 13, 14, OUT)
                ink(ox + 1, ox + 1, 15, 15, OUT); ink(ox + 4, ox + 4, 15, 15, OUT); ink(ox + 2, ox + 3, 16, 16, OUT)
            }
            ink(9, 13, 13, 13, OUT)
        }

        // the outline: round the whole figure, and wherever two different parts meet
        val out = col.copyOf()
        for (y in 0 until N) for (x in 0 until N) {
            val r = reg[y * N + x]
            if (r == 0) continue
            for (d in 0..3) {
                val nx = x + (if (d == 0) 1 else if (d == 1) -1 else 0)
                val ny = y + (if (d == 2) 1 else if (d == 3) -1 else 0)
                if (nx !in 0 until N || ny !in 0 until N) continue
                val q = reg[ny * N + nx]
                if (q == 0) out[ny * N + nx] = OUT
                else if (q != r && r > q) out[y * N + x] = OUT
            }
        }
        return out
    }

    /** For each face shape, the left and right edge of every row from the cheeks (row 17) down to the chin. */
    private val JAWS = arrayOf(
        intArrayOf(11, 25, 11, 25, 11, 25, 12, 25, 13, 25, 15, 24, 16, 24, 17, 23),                 // oval
        intArrayOf(11, 25, 11, 25, 11, 25, 11, 25, 11, 25, 11, 25, 12, 25, 13, 24),                 // square
        intArrayOf(11, 26, 11, 26, 11, 26, 12, 26, 13, 25, 15, 24, 17, 22),                         // round
        intArrayOf(11, 25, 11, 25, 11, 25, 11, 25, 12, 25, 13, 25, 14, 24, 15, 24, 17, 23),         // long
        intArrayOf(11, 25, 12, 25, 13, 25, 14, 24, 15, 24, 16, 23, 17, 22, 18, 21),                 // pointed
    )
    val SHAPE_NAMES = arrayOf("Oval", "Square", "Round", "Long", "Pointed")

    private const val R_SKIN = 1
    private const val R_SHIRT = 2
    private const val R_CLOTH = 3
    private const val R_EAR = 4
    private const val R_HAIR = 5
    private const val OUT = 0xFF160C1E.toInt()
    private const val DARK_CLOTH = 0xFF2A2630.toInt()

    private fun ch(c: Int, s: Int) = c shr s and 0xFF
    private fun lum(c: Int) = (ch(c, 16) * 3 + ch(c, 8) * 6 + ch(c, 0)) / 10
    private fun near(a: Int, b: Int) = abs(ch(a, 16) - ch(b, 16)) + abs(ch(a, 8) - ch(b, 8)) + abs(ch(a, 0) - ch(b, 0)) < 120
    private fun mix(a: Int, b: Int, k: Float): Int {
        fun m(s: Int) = (ch(a, s) + (ch(b, s) - ch(a, s)) * k).toInt().coerceIn(0, 255)
        return (0xFF shl 24) or (m(16) shl 16) or (m(8) shl 8) or m(0)
    }
}
