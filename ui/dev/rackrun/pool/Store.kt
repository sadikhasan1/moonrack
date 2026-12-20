package dev.rackrun.pool

import android.content.Context
import dev.rackrun.pool.core.AiProfile
import dev.rackrun.pool.core.CueConfig
import dev.rackrun.pool.core.Face
import dev.rackrun.pool.core.PlayerSpec

/** Everything the player can change, kept in SharedPreferences. */
class Store(ctx: Context) {
    private val sp = ctx.getSharedPreferences("rackrun", Context.MODE_PRIVATE)

    var felt = sp.getInt("felt", 0)

    /** How the cloth plays, -1 (grips: more spin, slower) to 1 (slick: less spin, faster). */
    var cloth = sp.getFloat("cloth", 0f).coerceIn(-1f, 1f)
    /** Opponent list layout: 0 names only, 1 small cards with stat numbers, 2 full cards. */
    var oppView = sp.getInt("oppView", 0).coerceIn(0, 2)
    var timer = sp.getInt("timer", 30)
    /** The aiming line: 0 off, 1 short, 2 medium (the length it always had), 3 long. */
    var guide = sp.getInt("guide", 2)
    /** Calling the pocket in 8-ball, as last chosen for a new game: 0 never, 1 for the 8, 2 for every shot. */
    var call = sp.getInt("call", if (sp.getBoolean("callPocket", false)) 1 else 0).coerceIn(0, 2)

    /** Snooker: whether a foul and a miss is called, and the balls can be put back for it. */
    var missRule = sp.getBoolean("missRule", false)

    /** The tournament in progress on this phone, as [dev.rackrun.pool.core.Tournament.encode] wrote it. */
    var tour: String? = sp.getString("tour", null)

    /** The game for every mode: 0 8-ball, 1 9-ball, 2 snooker. */
    var kind = sp.getInt("kind", if (sp.getBoolean("nine", false)) 1 else 0)

    /** The games left before the end, one for each of 8-ball, 9-ball and snooker: see GameView's snapshot. */
    private val kept = arrayOfNulls<String>(3).also { k ->
        for (i in 0..2) k[i] = sp.getString("resume$i", null)
        // there used to be one for all three: it goes to the game it was of (its fourth field)
        sp.getString("resume", null)?.let { old -> old.split("\t").getOrNull(3)?.toIntOrNull()?.let { if (it in 0..2 && k[it] == null) k[it] = old } }
    }

    /** The unfinished game of the kind now chosen, to be continued from the home screen. */
    var resume: String?
        get() = kept[kind.coerceIn(0, 2)]
        set(v) { kept[kind.coerceIn(0, 2)] = v }
    /** Whether the screen turns over when the phone is held the other way up. */
    var autoRotate = sp.getBoolean("autoRotate", false)
    /** With that off, which of the two landscape ways up the screen stays: true for the reverse one. */
    var flipped = sp.getBoolean("flipped", false)
    var sound = sp.getBoolean("sound", true)
    var crowd = sp.getBoolean("crowd", true)
    /** Match length: 0 single frame, 1 best of 3, 2 best of 5, 3 best of 7, 4 first to win two frames in a row. */
    var format = sp.getInt("format", 0).coerceIn(0, 4)
    /** Who breaks: bit 1 set = the first break is decided by a lag (otherwise a coin toss); bit 0 set = the winner of a frame breaks the next (otherwise the break alternates). */
    var breakRule = sp.getInt("breakRule", 0).coerceIn(0, 3)
    /** The chosen computer opponent, and the record and optional custom name for each. */
    /** The players the user made. They sit in the roster after the built-in ones, in this order. */
    val custom = ArrayList<PlayerSpec>().also { list ->
        // the roster outlives this object, so start from the built-in players each time
        while (AiProfile.ROSTER.size > AiProfile.BUILT_IN) AiProfile.ROSTER.removeAt(AiProfile.ROSTER.size - 1)
        for (i in 0 until AiProfile.MAX_CUSTOM) {
            val s = PlayerSpec.decode(sp.getString("cp$i", null)) ?: break
            list.add(s)
            AiProfile.ROSTER.add(s.build())
        }
    }
    /** Room for every built-in player and as many made ones as are allowed. */
    private val oppCount = AiProfile.BUILT_IN + AiProfile.MAX_CUSTOM
    private val last: Int get() = AiProfile.ROSTER.size - 1
    var opp = sp.getInt("opp", 1).coerceIn(0, last)
    val oppWins = IntArray(oppCount) { sp.getInt("ow$it", 0) }
    val oppLosses = IntArray(oppCount) { sp.getInt("ol$it", 0) }
    /** When each opponent was last played, in epoch milliseconds; 0 for never. */
    val oppLast = LongArray(oppCount) { sp.getLong("op$it", 0L) }
    /** Opponent list order: 0 rating, 1 name, 2 most played, 3 last played. */
    var oppSort = sp.getInt("oppSort", 0).coerceIn(0, 3)
    val oppNames = Array(oppCount) { sp.getString("on$it", null) }
    var p1 = sp.getString("p1", "Player 1") ?: "Player 1"
    /** The name others see online and nearby: one is made up at first, the player can change it. */
    var netName = sp.getString("netName", null) ?: NetNames.random()
    /** The player has chosen [netName] themself; only then can it be used for player 1 too. */
    var netNameSet = sp.getBoolean("netNameSet", false)
    /** Player 1 goes by [netName] as well. */
    var netAsP1 = sp.getBoolean("netAsP1", false)
    init {
        // the made-up name is kept at once, so it stays the same from the first game on
        if (!sp.contains("netName")) sp.edit().putString("netName", netName).apply()
    }
    /** The two computer players of a watched match. */
    var watchA = sp.getInt("watchA", AiProfile.ROSTER.indexOfFirst { it.key == "Ebron Rayas" }).coerceIn(0, last)
    var watchB = sp.getInt("watchB", AiProfile.ROSTER.indexOfFirst { it.key == "Ronan O'Solliman" }).coerceIn(0, last)
    var p2 = sp.getString("p2", "Player 2") ?: "Player 2"
    /** How players 1 and 2 look: portrait traits (see [Face.TRAITS]) and the colour behind them. */
    val faces = arrayOf(Face.valid(sp.getString("face0", null), "1b200"), Face.valid(sp.getString("face1", null), "2k110"))
    val faceBg = intArrayOf(sp.getInt("faceBg0", CueConfig.COLORS[8]), sp.getInt("faceBg1", CueConfig.COLORS[3]))
    val wins: Int get() = oppWins.sum()
    val losses: Int get() = oppLosses.sum()
    /**
     * The player's own cue, first in [cues]: evenly made, of a look drawn at random on this device
     * the first time, and kept. [mineBase] is that look, for Reset.
     */
    val mineBase: CueConfig = (CueConfig.decode(sp.getString("cueMineBase", null)) ?: kotlin.random.Random(System.nanoTime()).let { CueConfig.random(it, CueConfig.randomName(it)) })
        // it was once called My Cue on every device: it gets a name of its own too
        .also { if (it.name == "My Cue") it.name = CueConfig.randomName(kotlin.random.Random(System.nanoTime())) }
    val cues: List<CueConfig> = listOf(CueConfig.decode(sp.getString("cueMine", null)) ?: CueConfig.decode(mineBase.encode())!!) +
        CueConfig.presets().mapIndexed { i, preset -> CueConfig.decode(sp.getString("cue$i", null)) ?: preset }
    /** For players 1 and 2: their cue plays with every stat at 10 in games on this device, never online. */
    val maxOffline = booleanArrayOf(sp.getBoolean("maxOff0", false), sp.getBoolean("maxOff1", false))
    /** The cues of players 1 and 2, as places in [cues]. A choice kept from before [cues] began with the player's own moves up one. */
    var cueIdx = (if (sp.contains("cueMine") || !sp.contains("cueIdx")) sp.getInt("cueIdx", 0) else sp.getInt("cueIdx", 0) + 1).coerceIn(0, cues.size - 1)
    var cueIdx2 = sp.getInt("cueIdx2", 1).coerceIn(0, cues.size - 1)
    init {
        if (cues[0].name == "My Cue") cues[0].name = mineBase.name
        if (sp.getString("cueMineBase", null)?.startsWith("My Cue|") == true) sp.edit().putString("cueMineBase", mineBase.encode()).putString("cueMine", cues[0].encode()).apply()
        // every cue keeps to the points limit (there was once a choice to go past it)
        for (q in cues) q.fitBudget()
        if (!sp.contains("cueMine")) sp.edit().putString("cueMineBase", mineBase.encode()).putString("cueMine", cues[0].encode()).putInt("cueIdx", cueIdx).apply()
    }

    fun save() {
        val e = sp.edit()
        e.putInt("felt", felt).putFloat("cloth", cloth).putInt("oppView", oppView).putInt("oppSort", oppSort).putInt("timer", timer).putInt("guide", guide).putInt("call", call).putBoolean("missRule", missRule).putInt("kind", kind).putString("tour", tour).remove("resume")
        for (i in 0..2) e.putString("resume$i", kept[i])
        e.putBoolean("sound", sound).putBoolean("autoRotate", autoRotate).putBoolean("flipped", flipped).putBoolean("crowd", crowd).putInt("format", format).putInt("breakRule", breakRule).putInt("opp", opp).putInt("watchA", watchA).putInt("watchB", watchB)
            .putString("p1", p1).putString("p2", p2)
            .putString("netName", netName).putBoolean("netNameSet", netNameSet).putBoolean("netAsP1", netAsP1)
            .putString("face0", faces[0]).putString("face1", faces[1]).putInt("faceBg0", faceBg[0]).putInt("faceBg1", faceBg[1])
            .putInt("cueIdx", cueIdx).putInt("cueIdx2", cueIdx2).putString("cueMine", cues[0].encode())
        for (i in 1 until cues.size) e.putString("cue${i - 1}", cues[i].encode())
        e.putBoolean("maxOff0", maxOffline[0]).putBoolean("maxOff1", maxOffline[1])
        for (i in 0 until oppCount) e.putLong("op$i", oppLast[i]).putInt("ow$i", oppWins[i]).putInt("ol$i", oppLosses[i]).putString("on$i", oppNames[i])
        for (i in 0 until AiProfile.MAX_CUSTOM) if (i < custom.size) e.putString("cp$i", custom[i].encode()) else e.remove("cp$i")
        e.apply()
    }

    /** Adds a made player and returns its place in the roster, or -1 when there is no room. */
    fun addPlayer(s: PlayerSpec): Int {
        if (custom.size >= AiProfile.MAX_CUSTOM) return -1
        custom.add(s)
        AiProfile.ROSTER.add(s.build())
        save()
        return last
    }

    /** A drill's best timed clearance in seconds, or 0 if it has not been done against the clock. */
    fun drillBest(key: String): Float = sp.getFloat("drill_$key", 0f)

    fun setDrillBest(key: String, t: Float) = sp.edit().putFloat("drill_$key", t).apply()

    /** How many times a drill has been cleared. */
    fun drillClears(key: String): Int = sp.getInt("drillN_$key", 0)

    fun drillCleared(key: String) = sp.edit().putInt("drillN_$key", drillClears(key) + 1).apply()
}
