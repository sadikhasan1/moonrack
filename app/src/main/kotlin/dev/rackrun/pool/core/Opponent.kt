package dev.rackrun.pool.core

import kotlin.math.roundToInt

/**
 * A computer opponent: how deeply it plans, how straight it shoots, how hard it hits, how long
 * it takes over a shot, and the cue it plays with.
 *
 * The roster starts with six fictional house players and continues with opponents named after
 * real pool and snooker professionals. Those are for a private, personal build only: the ratings,
 * pace, power, flair and caution are gameplay settings chosen to suggest each player's reputation,
 * not measurements of the real players.
 */
class AiProfile(
    name: String,
    title: String,
    val blurb: String,
    /** 0 picks an easy-looking pot; 1 checks its shot first; 2 also plans speed and spin for position. */
    val depth: Int,
    /** Aim error, one standard deviation in degrees. */
    val noiseDeg: Float,
    val powerMul: Float,
    val breakPower: Float,
    /** Seconds spent over each shot, between these two. */
    val thinkMin: Float,
    val thinkMax: Float,
    val color: Int,
    val cue: CueConfig,
    /** 0 to 1: appetite for bank shots and combinations. */
    val flair: Float = 0.3f,
    /** 0 to 1: how readily a risky pot is turned down for a safety. */
    val caution: Float = 0.3f,
    /** Specialities given by hand, on top of the ones the numbers above imply. See [perks]. */
    val extraPerks: Int = 0,
) {
    /** The name this player has in the source: fixed, and what a local names file refers to. */
    val key: String = name
    var name: String = name
        private set
    var title: String = title
        private set

    /** Country and discipline, the part of [title] that a rename keeps. */
    var origin: String = ""

    /** Gives the player another name and nickname, for a build with its own names file. */
    fun rename(newName: String, nick: String) {
        name = newName
        title = listOf(nick, origin).filter { it.isNotEmpty() }.joinToString("  ·  ")
        cue.name = newName.substringAfterLast(' ') + " Cue"
    }

    /**
     * What this player is known for, as a set of PERK_ bits. Each one changes how the computer
     * plays, not just how the card looks.
     */
    val perks: Int get() {
        var m = extraPerks
        if (flair >= 0.65f) m = m or PERK_BANK
        if (flair >= 0.9f) m = m or PERK_COMBO
        if (powerMul >= 1.2f) m = m or PERK_POWER
        if (caution >= 0.7f) m = m or PERK_SAFE
        if (noiseDeg <= 0.14f) m = m or PERK_SHARP
        if ((thinkMin + thinkMax) * 0.5f < 3f) m = m or PERK_QUICK
        return m
    }

    fun has(perk: Int) = perks and perk != 0

    /** Overall rating out of 99, from how straight the player shoots and how far ahead they plan. */
    val overall: Int get() = (60f + (0.75f - noiseDeg) / 0.017f).roundToInt().coerceIn(40, 99)
    val accuracy: Int get() = (10f - noiseDeg * 6.8f).roundToInt().coerceIn(1, 10)
    val pace: Int get() = (10.5f - (thinkMin + thinkMax) * 0.75f).roundToInt().coerceIn(1, 10)
    val initials: String get() = name.split(" ").filter { it.isNotEmpty() }.take(2).joinToString("") { it.take(1).uppercase() }

    companion object {
        /** Goes looking for bank shots. */
        const val PERK_BANK = 1
        /** Plays combinations, and with [PERK_POWER] hits them hard. */
        const val PERK_COMBO = 2
        /** Hits hard. */
        const val PERK_POWER = 4
        /** Turns down a risky pot for a safety. */
        const val PERK_SAFE = 8
        /** Shoots very straight. */
        const val PERK_SHARP = 16
        /** Plays fast. */
        const val PERK_QUICK = 32
        /** Bends the cue ball round a ball in the way, with a raised cue and side. */
        const val PERK_CURVE = 64
        val PERK_NAMES = arrayOf("Banks", "Combos", "Power", "Safety", "Precision", "Quick", "Curve")

        private val S = CueConfig.SHAFTS
        private val C = CueConfig.COLORS

        /**
         * Applies a names file to the roster: lines of "Name in the source = New name | New nickname",
         * with # for comments. Returns how many players it renamed. Safe to call more than once.
         */
        fun applyNames(text: String): Int {
            var n = 0
            for (raw in text.lines()) {
                val line = raw.trim()
                if (line.isEmpty() || line.startsWith("#")) continue
                val eq = line.indexOf(" = ")
                if (eq < 0) continue
                val who = ROSTER.firstOrNull { it.key == line.substring(0, eq).trim() } ?: continue
                val rest = line.substring(eq + 3).split("|")
                who.rename(rest[0].trim(), rest.getOrElse(1) { "" }.trim())
                n++
            }
            return n
        }

        val ROSTER: List<AiProfile> = listOf(
            AiProfile(
                "Milo Brandt", "The Newcomer", "Still learning the angles. Misses often and leaves you chances.",
                0, 1.3f, 1f, 0.82f, 3f, 6f, C[6],
                CueConfig("Starter Cue", 5, 5, 4, 5, S[0], C[11], C[0], C[1], 0),
            ),
            AiProfile(
                "Tessa Okafor", "Steady Hand", "Soft, careful and patient. Rarely fouls, rarely rushes.",
                1, 0.55f, 0.88f, 0.9f, 5f, 9f, C[7],
                CueConfig("Linen Classic", 5, 8, 5, 8, S[2], C[8], C[1], C[7], 3), 0.1f, 0.9f,
            ),
            AiProfile(
                "Rafa Quintero", "The Cannon", "Hits everything hard and breaks like thunder. Position is an afterthought.",
                1, 0.6f, 1.4f, 1f, 2f, 4f, C[3],
                CueConfig("Breaker", 10, 5, 5, 5, S[4], C[3], C[0], C[5], 2), 0.4f, 0f,
            ),
            AiProfile(
                "Viktor Hale", "Quickdraw", "Sees the shot and fires. Fast, accurate, hard to rattle.",
                2, 0.3f, 1.08f, 1f, 0.9f, 2f, C[4],
                CueConfig("Flashpoint", 8, 6, 7, 4, S[1], C[2], C[0], C[4], 4),
            ),
            AiProfile(
                "Kenji Arakawa", "The Professor", "Plans two shots ahead and moves the cue ball with spin.",
                2, 0.2f, 0.95f, 0.95f, 4.5f, 8f, C[9],
                CueConfig("Slide Rule", 6, 8, 9, 6, S[3], C[9], C[5], C[1], 1), 0.4f, 0.6f,
            ),
            AiProfile(
                "Isolde Marchetti", "The Architect", "The house champion. Give her an open table and she may not give it back.",
                2, 0.09f, 1f, 1f, 3f, 6f, C[5],
                CueConfig("Keystone", 8, 9, 9, 7, S[5], C[0], C[2], C[5], 1), 0.7f, 0.4f,
            ),
        ) + listOf(
            pro("Ebron Rayas", "The Conjurer", "Philippines", "Pool", 99, 5f, 6, 1.0f, 0.3f, PERK_CURVE),
            pro("Shawn Van Bonnick", "The Prairie Kid", "USA", "Pool", 97, 6f, 10, 0.4f, 0.4f),
            pro("Yosha Fullar", "The Finisher", "Germany", "Pool", 97, 2.5f, 8, 0.4f, 0.1f),
            pro("Fedir Garsk", "The Phantom", "USA", "Pool", 96, 4.5f, 8, 0.4f, 0.5f),
            pro("Franco Sandez Ruis", "El Bolido", "Spain", "Pool", 95, 3f, 8, 0.3f, 0.3f),
            pro("Doran Applegan", "Gunpowder", "England", "Pool", 94, 4f, 9, 0.4f, 0.3f, PERK_COMBO),
            pro("Carl Stockman", "The Oyster", "USA", "Pool", 94, 2.5f, 9, 0.6f, 0.1f, PERK_COMBO),
            pro("Jason Shore", "Hawk Eye", "Scotland", "Pool", 94, 2.5f, 8, 0.5f, 0.1f),
            pro("Ko Ping-lei", "", "Chinese Taipei", "Pool", 94, 4.5f, 7, 0.4f, 0.5f),
            pro("Marco Bianno", "The Night Panther", "Philippines", "Pool", 93, 4f, 8, 0.5f, 0.3f),
            pro("Franco Bustimonde", "Bango", "Philippines", "Pool", 93, 3.5f, 10, 0.65f, 0.2f, PERK_COMBO or PERK_CURVE),
            pro("Denis Orcullan", "Ironclad", "Philippines", "Pool", 93, 4f, 8, 0.65f, 0.3f, PERK_CURVE),
            pro("Alec Pegalayon", "The Cub", "Canada", "Pool", 92, 3f, 7, 0.7f, 0.3f, PERK_COMBO or PERK_CURVE),
            pro("Alvin Oschmann", "", "Austria", "Pool", 92, 5f, 7, 0.2f, 0.7f),
            pro("Wu Jia-quan", "", "China", "Pool", 92, 4f, 7, 0.3f, 0.3f),
            pro("Nils Feyman", "The Machine", "Netherlands", "Pool", 92, 7f, 7, 0.2f, 0.8f),
            pro("Rolf Sauquin", "The Baron", "Germany", "Pool", 91, 7.5f, 6, 0.2f, 0.85f),
            pro("Mirko Immanin", "The Glacier", "Finland", "Pool", 91, 5f, 8, 0.3f, 0.5f),
            pro("Jonny Arden", "The Stinger", "USA", "Pool", 91, 5f, 8, 0.3f, 0.3f),
            pro("Torben Hoffman", "The Marksman", "Germany", "Pool", 90, 5.5f, 7, 0.2f, 0.7f),
            pro("Eklan Kaqi", "", "Albania", "Pool", 91, 4f, 8, 0.3f, 0.3f),
            pro("Tylor Woodland", "", "USA", "Pool", 90, 3.5f, 8, 0.3f, 0.3f),
            pro("Cheng Jun-lei", "", "Chinese Taipei", "Pool", 90, 4.5f, 8, 0.3f, 0.3f),
            pro("Billy Mascone", "Mr. Straight Pool", "USA", "Pool", 98, 2.5f, 6, 0.4f, 0.4f),
            pro("Mick Seigal", "Captain Cut", "USA", "Pool", 93, 4.5f, 7, 0.4f, 0.6f),
            pro("Stefan Mizerek", "The Big Man", "USA", "Pool", 92, 4.5f, 7, 0.3f, 0.3f),
            pro("Elyson Fischer", "The Countess", "England", "Pool", 93, 5.5f, 6, 0.2f, 0.7f),
            pro("Jenetta Lia", "The Night Spider", "USA", "Pool", 89, 4.5f, 7, 0.3f, 0.3f),
            pro("Karin Carl", "The Emerald", "Northern Ireland", "Pool", 90, 5f, 6, 0.2f, 0.7f),
            pro("Kellie Fishman", "QuickDraw", "England", "Pool", 91, 3f, 7, 0.3f, 0.3f),
            pro("Chen Simei", "", "China", "Pool", 91, 4.5f, 7, 0.3f, 0.3f),
            pro("Yasmine Oschmann", "", "Austria", "Pool", 89, 5f, 7, 0.3f, 0.3f),
            pro("Ronan O'Solliman", "The Comet", "England", "Snooker", 99, 1.8f, 8, 0.3f, 0.8f),
            pro("Steffan Hendrie", "", "Scotland", "Snooker", 97, 4f, 8, 0.3f, 0.1f),
            pro("Steven Dawkes", "The Ingot", "England", "Snooker", 95, 7f, 6, 0.1f, 0.9f),
            pro("Jan Hoggens", "The Sorcerer of the North", "Scotland", "Snooker", 96, 5.5f, 7, 0.4f, 0.7f),
            pro("Marc Selwin", "The Joker", "England", "Snooker", 96, 8f, 6, 0.1f, 1.0f),
            pro("Jude Tramm", "The Wild Card", "England", "Snooker", 97, 3f, 9, 0.75f, 0.2f, PERK_CURVE),
            pro("Neal Robinson", "The Southern Storm", "Australia", "Snooker", 96, 4.5f, 9, 0.3f, 0.5f),
            pro("Mack Willens", "The Valley Potter", "Wales", "Snooker", 95, 3.5f, 7, 0.55f, 0.3f),
            pro("Deng Junwen", "Rise of the Dragon", "China", "Snooker", 95, 4.5f, 7, 0.3f, 0.6f),
            pro("Jimmie Whyle", "The Gale", "England", "Snooker", 91, 2.2f, 8, 0.7f, 0.0f, PERK_CURVE),
            pro("Aleck Hoggens", "The Tempest", "Northern Ireland", "Snooker", 92, 2f, 9, 0.8f, 0.0f, PERK_CURVE),
            pro("Sean Murray", "The Illusionist", "England", "Snooker", 93, 4f, 9, 0.6f, 0.2f),
            pro("Kieran Willson", "The Soldier", "England", "Snooker", 94, 5.5f, 7, 0.2f, 0.7f),
            pro("Lucas Brocht", "The Flemish Flash", "Belgium", "Snooker", 93, 2.5f, 9, 0.7f, 0.0f),
            pro("Zhou Xinlang", "The Whirl", "China", "Snooker", 94, 2.5f, 8, 0.6f, 0.1f),
            pro("Marc Ellan", "The Revolver", "Northern Ireland", "Snooker", 93, 4.5f, 8, 0.3f, 0.3f),
            pro("Stewart Bingley", "Full House", "England", "Snooker", 91, 4f, 7, 0.3f, 0.3f),
            pro("Alan Carver", "The Skipper", "England", "Snooker", 91, 5f, 7, 0.3f, 0.3f),
            pro("Gary Hawkes", "The Falcon", "England", "Snooker", 91, 5f, 7, 0.3f, 0.3f),
            pro("Pol Huntley", "The Golden Boy", "England", "Snooker", 92, 3.5f, 8, 0.3f, 0.3f),
            pro("Rianna Ivens", "", "England", "Snooker", 88, 4.5f, 6, 0.3f, 0.3f),
            pro("Ng Wan-lee", "", "Hong Kong", "Snooker", 88, 5f, 6, 0.3f, 0.3f),
        )

        /**
         * An opponent named after a professional. [rating] (60 to 99) sets how straight it shoots
         * and how far ahead it plans, [pace] is its average seconds per shot, [power] its hitting strength.
         */
        private fun pro(name: String, nick: String, country: String, discipline: String, rating: Int, pace: Float, power: Int, flair: Float, caution: Float, extra: Int = 0): AiProfile {
            val h = name.hashCode()
            fun pick(div: Int, n: Int) = Math.floorMod(h / div, n)
            val skill = (rating / 11).coerceIn(5, 9)
            val cue = CueConfig(
                name.substringAfterLast(' ') + " Cue", power, skill, (rating - 86).coerceIn(5, 10), 6,
                S[pick(1, S.size)], C[pick(7, C.size)], C[pick(91, C.size)], C[pick(1183, C.size)], pick(15379, 5),
            )
            val title = listOf(nick, country, discipline).filter { it.isNotEmpty() }.joinToString("  ·  ")
            val speed = when {
                pace < 3f -> "Shoots quickly"
                pace > 6f -> "Takes their time"
                else -> "Plays at a measured pace"
            }
            val hit = when {
                power >= 9 -> "hits hard"
                power <= 6 -> "favours a soft touch"
                else -> "varies the speed"
            }
            val style = when {
                extra and PERK_CURVE != 0 -> " Bends the cue ball round anything in the way."
                extra and PERK_COMBO != 0 && power >= 9 -> " Fires in combinations at pace."
                extra and PERK_COMBO != 0 -> " Looks for combinations."
                flair >= 0.6f && caution >= 0.6f -> " Creative, but careful."
                flair >= 0.6f -> " Looks for banks and combinations."
                caution >= 0.6f -> " Takes the sure pot, otherwise plays safe."
                caution <= 0.15f -> " Goes for everything."
                else -> ""
            }
            return AiProfile(
                name, title, "$speed and $hit.$style Rated $rating.",
                if (rating >= 90) 2 else 1, (0.75f - (rating - 60) * 0.017f).coerceAtLeast(0.07f),
                0.85f + power * 0.04f, 1f, pace * 0.6f, pace * 1.4f, C[pick(13, C.size)], cue, flair, caution, extra,
            ).also { it.origin = listOf(country, discipline).filter { x -> x.isNotEmpty() }.joinToString("  ·  ") }
        }

        /** A plain opponent of the given strength, 0 to 2. */
        fun generic(level: Int): AiProfile = AiProfile(
            "Computer", "", "", level, floatArrayOf(1.3f, 0.5f, 0.14f)[level], 1f,
            if (level == 0) 0.85f else 1f, 1f, 2f, C[8], CueConfig.house(),
        )
    }
}
