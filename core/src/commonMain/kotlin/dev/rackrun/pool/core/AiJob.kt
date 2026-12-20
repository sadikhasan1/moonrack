package dev.rackrun.pool.core

import kotlin.random.Random

/**
 * A computer player's turn written out as text, so it can be thought over somewhere else: in the
 * browser, a worker of its own, so the page goes on moving while it thinks. [run] gives back the
 * shot, written by [shotLine]; [shot] reads it.
 */
object AiJob {
    private fun b(x: Boolean) = if (x) "1" else "0"

    /** The player as the job carries them: a built-in one by their place in the roster, a made one in full. */
    fun builtIn(index: Int): String = "B$index"
    fun made(spec: PlayerSpec): String = "C" + spec.encode()

    /** [cue] is the cue the player holds when it is not their own (see [AiProfile.cue]). */
    fun encode(world: World, g: EightBall, player: String, slips: Boolean, seed: Long, cue: CueConfig? = null): String {
        val head = listOf(
            "J1", g.mode.ordinal, g.game.ordinal, if (g.callAll) 2 else if (g.callPocket) 1 else 0, Net.f(Phys.cloth), seed, b(slips),
            g.scores[0], g.scores[1], g.breakPts, b(g.colourOn), g.current,
            g.groups[0]?.ordinal ?: -1, g.groups[1]?.ordinal ?: -1,
            b(g.breakShot), b(g.ballInHand), b(g.kitchen), g.calledPocket,
        ).joinToString("\t")
        return head + "\t" + Net.state(world) + "\t" + g.saveFoul() + "\t" + g.saveVisits() + "\n" + player + (cue?.let { "\n" + it.encode() } ?: "")
    }

    private const val HEAD = 18

    /** Thinks the turn [job] over, as the computer player would have where it was written. */
    fun run(job: String): String {
        val lines = job.split("\n")
        val p = lines[0].split("\t")
        require(p[0] == "J1" && p.size > HEAD + 5 + BALLS)
        val game = Game.values()[p[2].toInt()]
        Table.use(game == Game.SNOOKER)
        Phys.cloth = Net.pf(p[4])
        val g = EightBall(Mode.values()[p[1].toInt()], p[3] != "0", game, p[3] == "2")
        g.scores[0] = p[7].toInt(); g.scores[1] = p[8].toInt()
        g.breakPts = p[9].toInt()
        g.colourOn = p[10] == "1"
        g.current = p[11].toInt()
        for (k in 0..1) g.groups[k] = p[12 + k].toInt().let { if (it < 0) null else Group.values()[it] }
        g.breakShot = p[14] == "1"
        g.ballInHand = p[15] == "1"
        g.kitchen = p[16] == "1"
        g.calledPocket = p[17].toInt()
        val w = World(false)
        Net.applyState(w, p.drop(HEAD).take(5 + BALLS))
        g.loadFoul(p.drop(HEAD + 5 + BALLS).filter { !it.startsWith("V") })
        g.loadVisits(p.last())
        w.log.reset()
        val who = lines[1]
        val prof = when (who[0]) {
            'B' -> AiProfile.ROSTER[who.substring(1).toInt().coerceIn(0, AiProfile.BUILT_IN - 1)]
            else -> (PlayerSpec.decode(who.substring(1)) ?: error("player")).build()
        }
        val cue = lines.getOrNull(2)?.let { CueConfig.decode(it) } ?: prof.cue
        val s = Ai.think(w, g, cue, prof, Random(p[5].toLong()), p[6] == "1")
        return shotLine(s)
    }

    fun shotLine(s: AiShot): String = listOf(
        "S1", Net.f(s.angle), Net.f(s.speedFrac), Net.f(s.side), Net.f(s.top), b(s.place), Net.f(s.cueX), Net.f(s.cueY),
        s.pocket, Net.f(s.elev), b(s.slipped), Net.f(s.worth),
    ).joinToString("\t")

    fun shot(line: String): AiShot {
        val p = line.split("\t")
        require(p[0] == "S1" && p.size == 12)
        return AiShot(
            Net.pf(p[1]), Net.pf(p[2]), Net.pf(p[3]), Net.pf(p[4]), p[5] == "1", Net.pf(p[6]), Net.pf(p[7]),
            p[8].toInt(), Net.pf(p[9]), p[10] == "1", Net.pf(p[11]),
        )
    }
}
