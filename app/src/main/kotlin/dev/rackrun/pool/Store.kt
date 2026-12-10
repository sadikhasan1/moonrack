package dev.rackrun.pool

import android.content.Context
import dev.rackrun.pool.core.AiProfile
import dev.rackrun.pool.core.CueConfig

/** Everything the player can change, kept in SharedPreferences. */
class Store(ctx: Context) {
    private val sp = ctx.getSharedPreferences("rackrun", Context.MODE_PRIVATE)

    var felt = sp.getInt("felt", 0)

    /** How the cloth plays, -1 (grips: more spin, slower) to 1 (slick: less spin, faster). */
    var cloth = sp.getFloat("cloth", 0f).coerceIn(-1f, 1f)
    /** Opponent list layout: 0 names only, 1 small cards with stat numbers, 2 full cards. */
    var oppView = sp.getInt("oppView", 0).coerceIn(0, 2)
    var timer = sp.getInt("timer", 30)
    var callPocket = sp.getBoolean("callPocket", false)
    var sound = sp.getBoolean("sound", true)
    var crowd = sp.getBoolean("crowd", true)
    /** Match length: 0 single frame, 1 best of 3, 2 best of 5, 3 best of 7, 4 first to win two frames in a row. */
    var format = sp.getInt("format", 0).coerceIn(0, 4)
    /** Who breaks: bit 1 set = the first break is decided by a lag (otherwise a coin toss); bit 0 set = the winner of a frame breaks the next (otherwise the break alternates). */
    var breakRule = sp.getInt("breakRule", 0).coerceIn(0, 3)
    var freeBuild = sp.getBoolean("freeBuild", false)
    /** The chosen computer opponent, and the record and optional custom name for each. */
    private val oppCount = AiProfile.ROSTER.size
    var opp = sp.getInt("opp", 1).coerceIn(0, oppCount - 1)
    val oppWins = IntArray(oppCount) { sp.getInt("ow$it", 0) }
    val oppLosses = IntArray(oppCount) { sp.getInt("ol$it", 0) }
    /** When each opponent was last played, in epoch milliseconds; 0 for never. */
    val oppLast = LongArray(oppCount) { sp.getLong("op$it", 0L) }
    /** Opponent list order: 0 rating, 1 name, 2 most played, 3 last played. */
    var oppSort = sp.getInt("oppSort", 0).coerceIn(0, 3)
    val oppNames = Array(oppCount) { sp.getString("on$it", null) }
    var p1 = sp.getString("p1", "Player 1") ?: "Player 1"
    /** The two computer players of a watched match. */
    var watchA = sp.getInt("watchA", AiProfile.ROSTER.indexOfFirst { it.key == "Ebron Rayas" }).coerceIn(0, oppCount - 1)
    var watchB = sp.getInt("watchB", AiProfile.ROSTER.indexOfFirst { it.key == "Ronan O'Solliman" }).coerceIn(0, oppCount - 1)
    var p2 = sp.getString("p2", "Player 2") ?: "Player 2"
    val wins: Int get() = oppWins.sum()
    val losses: Int get() = oppLosses.sum()
    var cueIdx = sp.getInt("cueIdx", 0)
    val cues: List<CueConfig> = CueConfig.presets().mapIndexed { i, preset ->
        CueConfig.decode(sp.getString("cue$i", null)) ?: preset
    }

    fun save() {
        val e = sp.edit()
        e.putInt("felt", felt).putFloat("cloth", cloth).putInt("oppView", oppView).putInt("oppSort", oppSort).putInt("timer", timer).putBoolean("callPocket", callPocket)
            .putBoolean("sound", sound).putBoolean("crowd", crowd).putInt("format", format).putInt("breakRule", breakRule).putBoolean("freeBuild", freeBuild).putInt("opp", opp).putInt("watchA", watchA).putInt("watchB", watchB)
            .putString("p1", p1).putString("p2", p2)
            .putInt("cueIdx", cueIdx)
        for (i in cues.indices) e.putString("cue$i", cues[i].encode())
        for (i in 0 until oppCount) e.putLong("op$i", oppLast[i]).putInt("ow$i", oppWins[i]).putInt("ol$i", oppLosses[i]).putString("on$i", oppNames[i])
        e.apply()
    }
}
