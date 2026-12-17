package dev.rackrun.pool.core

import kotlin.random.Random

/**
 * A knockout among friends: up to eight players, people or computer players, in a bracket of 2,
 * 4 or 8 with byes for the empty places. The phone that runs it keeps the bracket; each match can
 * be played on that phone, on a friend's phone that joined, or worked out at once between two
 * computer players, so several can be going on at the same time.
 */
class Tournament(val entrants: List<Entrant>, val kind: Int, val format: Int, seed: Int, val call: Int = 0) {
    /** [ai] is the computer player's place in the roster, or -1 for a person. */
    class Entrant(val name: String, val ai: Int)

    class Match(val id: Int, val round: Int, val slot: Int) {
        var a = -1
        var b = -1
        var winner = -1
        var fa = 0
        var fb = 0
        /** Where it is being played: "" nowhere yet, "here", "sim", or a friend's phone's name. */
        var where = ""
        val ready: Boolean get() = a >= 0 && b >= 0 && winner < 0
    }

    val size: Int = when {
        entrants.size <= 2 -> 2
        entrants.size <= 4 -> 4
        else -> 8
    }
    val rounds: Int = Integer.numberOfTrailingZeros(size)
    val matches = ArrayList<Match>()

    init {
        require(entrants.size in 2..8)
        var id = 0
        for (r in 0 until rounds) for (s in 0 until (size shr (r + 1))) matches += Match(id++, r, s)
        // the draw: everyone gets a first-round place on the left of a match before anyone gets
        // one on the right, so a bye never meets a bye
        // one, and the second places go to the halves in turn, so the byes are spread as well
        val order = entrants.indices.shuffled(Random(seed))
        val firsts = matches.filter { it.round == 0 }
        val bits = Integer.numberOfTrailingZeros(firsts.size)
        for ((k, e) in order.withIndex()) {
            if (k < firsts.size) firsts[k].a = e
            else {
                val j = k - firsts.size
                firsts[if (bits == 0) 0 else Integer.reverse(j) ushr (32 - bits)].b = e
            }
        }
        settleByes()
    }

    fun match(round: Int, slot: Int): Match = matches.first { it.round == round && it.slot == slot }

    /** A first-round match with only one player is won by that player without playing. */
    private fun settleByes() {
        for (m in matches) if (m.round == 0 && m.winner < 0 && m.a >= 0 && m.b < 0) {
            m.winner = m.a
            m.where = "bye"
            advance(m)
        }
    }

    private fun advance(m: Match) {
        if (m.round + 1 >= rounds) return
        val n = match(m.round + 1, m.slot / 2)
        if (m.slot % 2 == 0) n.a = m.winner else n.b = m.winner
    }

    fun report(id: Int, aWon: Boolean, fa: Int, fb: Int) {
        val m = matches.getOrNull(id) ?: return
        if (!m.ready) return
        m.winner = if (aWon) m.a else m.b
        m.fa = fa
        m.fb = fb
        m.where = ""
        advance(m)
    }

    val champion: Int get() = matches.last().winner

    fun roundName(r: Int): String = when (rounds - r) {
        1 -> "Final"
        2 -> "Semi-finals"
        else -> "Quarter-finals"
    }

    fun name(e: Int): String = entrants.getOrNull(e)?.name ?: ""

    /** The bracket as one line of text, to keep it when the app is closed. */
    fun encode(): String {
        // [call] is the last field: a tournament kept by an older version has none
        val sb = StringBuilder("T1;$kind;$format;$size")
        sb.append(';').append(entrants.joinToString("|") { Net.clean(it.name).replace("|", "/").replace(";", ",").replace("~", "-") + "~" + it.ai })
        sb.append(';').append(matches.joinToString("|") { "${it.a},${it.b},${it.winner},${it.fa},${it.fb},${if (it.where == "bye") "bye" else ""}" })
        sb.append(';').append(call)
        return sb.toString()
    }

    /** What a friend's phone shows of the bracket: one line per match played or to play. */
    fun lines(): List<String> = matches.filter { it.a >= 0 || it.b >= 0 }.filter { it.where != "bye" }.map { m ->
        val a = if (m.a >= 0) name(m.a) else "?"
        val b = if (m.b >= 0) name(m.b) else "?"
        roundName(m.round) + ": " + when {
            m.winner >= 0 -> "${name(m.winner)} beat ${if (m.winner == m.a) b else a} ${maxOf(m.fa, m.fb)}-${minOf(m.fa, m.fb)}"
            m.where.isNotEmpty() && m.where != "here" && m.where != "sim" -> "$a v $b, on ${m.where}'s phone"
            else -> "$a v $b"
        }
    }

    companion object {
        fun decode(s: String?): Tournament? {
            val p = s?.split(";") ?: return null
            if (p.size !in 6..7 || p[0] != "T1") return null
            return try {
                val es = p[4].split("|").map { val q = it.split("~"); Entrant(q[0], q[1].toInt()) }
                val t = Tournament(es, p[1].toInt(), p[2].toInt(), 0, p.getOrNull(6)?.toInt()?.coerceIn(0, 2) ?: 0)
                val ms = p[5].split("|")
                if (ms.size != t.matches.size) return null
                for ((k, m) in t.matches.withIndex()) {
                    val q = ms[k].split(",")
                    m.a = q[0].toInt(); m.b = q[1].toInt(); m.winner = q[2].toInt(); m.fa = q[3].toInt(); m.fb = q[4].toInt()
                    m.where = q.getOrNull(5) ?: ""
                }
                t
            } catch (e: Exception) {
                null
            }
        }

        /** Whether a match is won, by the format's rule: one frame, best of 3, 5 or 7, or two in a row. */
        fun decided(format: Int, frames: IntArray, streak: Int, last: Int): Boolean = when (format) {
            0 -> true
            4 -> streak >= 2
            else -> frames[last] > (2 * format + 1) / 2
        }

        /**
         * Two computer players play the match out, out of sight: the same thinking and the same
         * table as a game that is watched, only without the waiting. Returns the frames each won.
         */
        fun simulate(kind: Game, format: Int, a: AiProfile, b: AiProfile, rng: Random, call: Int = 0, stop: () -> Boolean = { false }): IntArray {
            val frames = IntArray(2)
            var breaker = rng.nextInt(2)
            var streakOf = -1
            var streak = 0
            val profs = arrayOf(a, b)
            while (!stop()) {
                val w = World(false)
                w.rack(rng, kind)
                val g = EightBall(Mode.VS_AI, call >= 1, kind, call == 2)
                g.current = breaker
                var shots = 0
                while (g.winner < 0 && shots < 400 && !stop()) {
                    val p = profs[g.current]
                    if (w.balls[0].potted) g.placeCueDefault(w)
                    if (g.hopeless(w) && g.choose(w, EightBall.CONCEDE)) break
                    val s = Ai.think(w, g, p.cue, p, rng)
                    val ask = Ai.ask(g, s, p)
                    if (ask != 0 && g.choose(w, ask)) continue
                    if (s.place && g.canPlace(w, s.cueX, s.cueY)) {
                        w.balls[0].x = s.cueX
                        w.balls[0].y = s.cueY
                    }
                    if (g.needsCall(w)) g.calledPocket = if (g.callAll && !g.onEight(w)) s.pocket else s.pocket.coerceIn(0, 5)
                    g.ballInHand = false
                    w.log.reset()
                    val start = w.copy()
                    w.strike(s.angle, s.speedFrac * p.cue.maxSpeed(), s.side, s.top, s.elev)
                    var t = 0f
                    while (t < 60f) {
                        w.step(Phys.TICK)
                        t += Phys.TICK
                        if (!w.moving()) break
                    }
                    g.resolve(w, start)
                    shots++
                }
                val win = if (g.winner >= 0) g.winner else if (g.scores[0] != g.scores[1]) (if (g.scores[0] > g.scores[1]) 0 else 1) else rng.nextInt(2)
                frames[win]++
                if (streakOf == win) streak++ else { streakOf = win; streak = 1 }
                if (decided(format, frames, streak, win)) break
                breaker = 1 - breaker
            }
            return frames
        }
    }
}
