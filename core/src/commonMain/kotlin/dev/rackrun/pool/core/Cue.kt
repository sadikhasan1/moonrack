package dev.rackrun.pool.core

/** A cue: four stats from 1 to 10 (force, aim, spin, time) that change how it plays, plus its looks. Colours are ARGB. */
class CueConfig(
    var name: String,
    var power: Int,
    var guide: Int,
    var spin: Int,
    var time: Int,
    var shaft: Int,
    var butt: Int,
    var wrap: Int,
    var accent: Int,
    var pattern: Int,
) {
    /** Cue ball speed at full power, m/s. */
    fun maxSpeed(): Float = 4.2f + 0.38f * power

    /** Furthest the tip may strike from the ball's centre, as a fraction of the radius. */
    fun maxOffset(): Float = 0.25f + 0.03f * spin

    /**
     * Length of the aiming guide past the object ball, metres: a short hint of direction, not the whole
     * path. On the snooker table, with its small balls and tight pockets, it runs twice as far.
     */
    fun guideLen(): Float = Table.R * (1.5f + 0.55f * guide) * (if (Table.snooker) 2f else 1f)

    /** Extra seconds this cue adds to the shot clock. */
    fun bonusTime(): Float = (time - 1) * 1.5f

    fun stat(i: Int): Int = when (i) {
        0 -> power
        1 -> guide
        2 -> spin
        else -> time
    }

    fun setStat(i: Int, v: Int) {
        when (i) {
            0 -> power = v
            1 -> guide = v
            2 -> spin = v
            else -> time = v
        }
    }

    fun total(): Int = power + guide + spin + time

    /** Brings the cue down to [BUDGET] points, a point at a time from its highest stat. */
    fun fitBudget(): CueConfig {
        while (total() > BUDGET) {
            var hi = 0
            for (s in 1..3) if (stat(s) > stat(hi)) hi = s
            setStat(hi, stat(hi) - 1)
        }
        return this
    }

    fun copyFrom(o: CueConfig) {
        name = o.name; power = o.power; guide = o.guide; spin = o.spin; time = o.time
        shaft = o.shaft; butt = o.butt; wrap = o.wrap; accent = o.accent; pattern = o.pattern
    }

    fun encode(): String =
        listOf(name.replace("|", " "), power, guide, spin, time, shaft, butt, wrap, accent, pattern).joinToString("|")

    companion object {
        const val BUDGET = 26
        val STAT_NAMES = arrayOf("Force", "Aim", "Spin", "Time")
        val STAT_HINTS = arrayOf(
            "Top speed of the cue ball",
            "Length of the aiming line",
            "How far off-centre you can strike",
            "Extra seconds on the shot clock",
        )
        val PATTERN_NAMES = arrayOf("Plain", "Points", "Rings", "Diamonds", "Stripes")

        val SHAFTS = intArrayOf(
            0xFFE9CC8E.toInt(), 0xFFD6A85C.toInt(), 0xFFF0E6CC.toInt(),
            0xFF8C5C34.toInt(), 0xFF3A4048.toInt(), 0xFF2A2321.toInt(),
        )
        val COLORS = intArrayOf(
            0xFF1B1B20.toInt(), 0xFFF2EEE2.toInt(), 0xFF7A1F24.toInt(), 0xFFD9352B.toInt(),
            0xFFE8892B.toInt(), 0xFFE2B93B.toInt(), 0xFF2F8F4E.toInt(), 0xFF1FA6A0.toInt(),
            0xFF2463C9.toInt(), 0xFF5B3FA8.toInt(), 0xFFC2418F.toInt(), 0xFF6B4A2E.toInt(),
        )

        fun presets(): List<CueConfig> = listOf(
            CueConfig("Classic Maple", 6, 7, 6, 7, SHAFTS[0], COLORS[11], COLORS[0], COLORS[5], 1),
            CueConfig("Midnight Breaker", 10, 5, 4, 7, SHAFTS[4], COLORS[0], COLORS[8], COLORS[7], 2),
            CueConfig("Ember Spin", 6, 5, 10, 5, SHAFTS[1], COLORS[2], COLORS[0], COLORS[4], 4),
            CueConfig("Glacier Sight", 5, 10, 5, 6, SHAFTS[2], COLORS[8], COLORS[1], COLORS[7], 3),
            CueConfig("Viper", 8, 6, 8, 4, SHAFTS[5], COLORS[6], COLORS[0], COLORS[5], 4),
            CueConfig("Royal Steady", 5, 6, 5, 10, SHAFTS[3], COLORS[9], COLORS[5], COLORS[1], 1),
        )

        /**
         * A cue of a look of its own: shaft, butt, wrap, inlay and pattern drawn at random. With
         * [stats], its four stats are dealt at random too, to the usual budget; without, it is evenly made.
         */
        fun random(r: kotlin.random.Random, name: String, stats: Boolean = false): CueConfig {
            val c = COLORS.indices.shuffled(r)
            val q = CueConfig(name, 7, 6, 7, 6, SHAFTS[r.nextInt(SHAFTS.size)], COLORS[c[0]], COLORS[c[1]], COLORS[c[2]], r.nextInt(PATTERN_NAMES.size))
            if (stats) {
                val v = intArrayOf(3, 3, 3, 3)
                var left = BUDGET - 12
                while (left > 0) {
                    val i = r.nextInt(4)
                    if (v[i] < 10) { v[i]++; left-- }
                }
                for (i in 0..3) q.setStat(i, v[i])
            }
            return q
        }

        private val NAME_A = arrayOf(
            "Copper", "Silver", "Midnight", "Amber", "Cobalt", "Crimson", "Ivory", "Onyx", "Golden", "Jade",
            "Silent", "Lucky", "Wild", "Velvet", "Iron", "Frost", "Desert", "Storm", "Lunar", "Scarlet",
        )
        private val NAME_B = arrayOf(
            "Comet", "Fox", "Arrow", "Falcon", "Cobra", "Hawk", "Ember", "Tide", "Wolf", "Spire",
            "Raven", "Lynx", "Bolt", "Drift", "Crown", "Shadow", "Flare", "Echo", "Saber", "Wren",
        )

        /** A cue's name made up of two words, as the ready-made cues have. */
        fun randomName(r: kotlin.random.Random): String = NAME_A[r.nextInt(NAME_A.size)] + " " + NAME_B[r.nextInt(NAME_B.size)]

        /** The computer's cue. */
        fun house(): CueConfig =
            CueConfig("House Cue", 7, 6, 7, 6, SHAFTS[0], COLORS[3], COLORS[0], COLORS[1], 2)

        fun decode(s: String?): CueConfig? {
            val p = s?.split("|") ?: return null
            if (p.size != 10) return null
            return try {
                CueConfig(
                    p[0], p[1].toInt().coerceIn(1, 10), p[2].toInt().coerceIn(1, 10),
                    p[3].toInt().coerceIn(1, 10), p[4].toInt().coerceIn(1, 10),
                    p[5].toInt(), p[6].toInt(), p[7].toInt(), p[8].toInt(), p[9].toInt().coerceIn(0, 4),
                )
            } catch (e: NumberFormatException) {
                null
            }
        }
    }
}
