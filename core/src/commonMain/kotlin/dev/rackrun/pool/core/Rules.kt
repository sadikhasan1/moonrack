package dev.rackrun.pool.core

private val R: Float get() = Table.R

enum class Group { SOLIDS, STRIPES }
enum class Mode { VS_AI, TWO_PLAYER, PRACTICE }

/** Which game is racked: 8-ball with groups, 9-ball in rotation, or snooker on its own table. */
enum class Game { EIGHT, NINE, SNOOKER }

/** The result of one shot, for the screen to announce. */
class Outcome(
    val foul: String?,
    val turnChanged: Boolean,
    val assigned: Group?,
    val winner: Int,
    val eightRespotted: Boolean = false,
    val rerack: Boolean = false,
)

/**
 * Standard 8-ball: open table after the break, groups set by the first legal pot, ball in hand on fouls.
 * With [game] = [Game.NINE] it plays 9-ball instead: the lowest ball on the table must be hit first, any
 * ball potted off a legal hit keeps the turn, and the 9 potted legally wins, even on the break.
 */
class EightBall(val mode: Mode, val callPocket: Boolean, val game: Game = Game.EIGHT, callAll: Boolean = false) {
    /** 8-ball with every shot called: only a ball in the named pocket keeps the turn or decides the groups. */
    val callAll = callAll && callPocket && game == Game.EIGHT

    val nine = game == Game.NINE
    val snooker = game == Game.SNOOKER

    /** The ball that wins the frame. */
    val money = if (nine) 9 else 8

    /** The highest ball in the rack. */
    val top = if (nine) 9 else if (snooker) 21 else 15

    /** In practice: put snooker colours back on their spots while reds remain (the Full table drill). */
    var respotColours = false

    /** Snooker: the points each player has, and the break the one at the table is on. */
    val scores = IntArray(2)
    var breakPts = 0

    /** Snooker: the balls of each player's latest break, in order, and what it came to: kept until they score again. */
    val visit = arrayOf(ArrayList<Int>(), ArrayList<Int>())
    val visitPts = IntArray(2)

    private fun noVisit(who: Int) { visit[who].clear(); visitPts[who] = 0 }

    /** Both visits written out for a game kept for later, and read back. */
    fun saveVisits(): String = "V" + (0..1).joinToString("|") { "${visitPts[it]}:${visit[it].joinToString(",")}" }

    fun loadVisits(s: String) {
        val p = s.removePrefix("V").split("|")
        if (!s.startsWith("V") || p.size != 2) return
        for (k in 0..1) {
            noVisit(k)
            visitPts[k] = p[k].substringBefore(':').toIntOrNull() ?: 0
            visit[k] += p[k].substringAfter(':').split(",").mapNotNull { it.toIntOrNull() }.filter { it in 1..21 }
        }
    }

    /** Snooker: a red has just gone down, so any colour is on. */
    var colourOn = false

    /** Snooker: the last foul left the player at the table snookered, so any ball may be played as the ball on. */
    var freeBall = false

    /** Snooker, straight after a foul: the one at the table may have the offender play the next shot. */
    var canPlayAgain = false

    /** ...and, after a foul and a miss, may have the balls put back for it as well. */
    var canPutBack = false

    /** Snooker: whether a miss is called at all. */
    var missRule = false

    /** Misses in a row from the same position, with the balls put back each time. */
    var misses = 0

    /** The table before the shot that was called a miss, and the state it was played in. */
    private var missTable: World? = null
    private var missColour = false
    private var missFree = false
    private var missBreak = false
    private var missFull = false

    /** Warned: two misses already from this position with a ball on there to be hit full, and a third loses the frame. */
    val lastChance: Boolean get() = misses >= 2 && missFull

    var current = 0
    val groups = arrayOfNulls<Group>(2)
    var breakShot = true
    var ballInHand = true

    /** Ball in hand is limited to behind the head string (the break, or a scratch on the break). */
    var kitchen = true
    var winner = -1
    var calledPocket = -1

    fun groupOf(id: Int): Group? = when (id) {
        in 1..7 -> Group.SOLIDS
        in 9..15 -> Group.STRIPES
        else -> null
    }

    /** The lowest-numbered ball still on the table (9-ball's ball on), or -1 if none is left. */
    fun lowest(world: World): Int {
        for (i in 1..top) if (!world.balls[i].potted) return i
        return -1
    }

    fun remaining(world: World, g: Group): Int {
        var n = 0
        for (i in 1..15) if (groupOf(i) == g && !world.balls[i].potted) n++
        return n
    }

    fun onEight(world: World, player: Int = current): Boolean {
        if (nine || snooker) return false
        val g = groups[player] ?: return false
        return remaining(world, g) == 0
    }

    /** Whether the current player may hit ball [id] first. */
    fun isLegalTarget(world: World, id: Int): Boolean = when {
        id == 0 -> false
        mode == Mode.PRACTICE -> true
        nine -> id == lowest(world)
        snooker -> id in on(world)
        breakShot -> true
        groups[current] == null -> id != 8
        onEight(world) -> id == 8
        else -> groupOf(id) == groups[current]
    }

    fun needsCall(world: World): Boolean =
        callPocket && game == Game.EIGHT && mode != Mode.PRACTICE && !breakShot && (callAll || onEight(world))

    fun canPlace(world: World, x: Float, y: Float): Boolean {
        if (x < R || x > Table.W - R || y < R || y > Table.H - R) return false
        if (kitchen && x > Table.HEAD_X) return false
        // snooker's ball in hand is in the D
        if (kitchen && snooker && (x - Table.HEAD_X) * (x - Table.HEAD_X) + (y - Table.H / 2) * (y - Table.H / 2) > Table.D_R * Table.D_R) return false
        val min = 2f * R * 1.001f
        for (i in 1 until BALLS) {
            val b = world.balls[i]
            if (b.potted) continue
            val dx = b.x - x
            val dy = b.y - y
            if (dx * dx + dy * dy < min * min) return false
        }
        return true
    }

    /** ([x], [y]) brought onto the part of the table a ball in hand may go: off the cushions, behind the line or in the D. */
    fun keepPlace(x: Float, y: Float): FloatArray {
        var tx = x.coerceIn(R, Table.W - R)
        var ty = y.coerceIn(R, Table.H - R)
        if (kitchen) {
            if (tx > Table.HEAD_X) tx = Table.HEAD_X
            if (snooker) {
                val dx = tx - Table.HEAD_X
                val dy = ty - Table.H / 2
                val d = kotlin.math.sqrt(dx * dx + dy * dy)
                if (d > Table.D_R) { tx = Table.HEAD_X + dx / d * Table.D_R; ty = Table.H / 2 + dy / d * Table.D_R }
            }
        }
        return floatArrayOf(tx, ty)
    }

    /**
     * Where a ball in hand goes when it is moved from ([fx], [fy]) towards ([x], [y]): that spot when it is free;
     * else pushed out of the balls it would overlap and kept off the cushions, so it slides round a ball or along
     * a cushion; else the nearest free spot close by. Null when there is none, and the ball stays where it is.
     */
    fun resolvePlace(world: World, fx: Float, fy: Float, x: Float, y: Float): FloatArray? {
        if (canPlace(world, x, y)) return floatArrayOf(x, y)
        var tx = x
        var ty = y
        fun keepIn() {
            val k = keepPlace(tx, ty)
            tx = k[0]
            ty = k[1]
        }
        keepIn()
        // the spot asked for, on the table: the cushions only stop it, they are never a reason not to move
        val kx = tx
        val ky = ty
        val min = 2f * R * 1.002f
        repeat(4) {
            for (i in 1 until BALLS) {
                val b = world.balls[i]
                if (b.potted) continue
                var dx = tx - b.x
                var dy = ty - b.y
                var d = kotlin.math.sqrt(dx * dx + dy * dy)
                if (d >= min) continue
                // pushed straight out, away from where it came from when it sits right on the ball
                if (d < 1e-6f) { dx = fx - b.x; dy = fy - b.y; d = kotlin.math.sqrt(dx * dx + dy * dy); if (d < 1e-6f) { dx = 1f; dy = 0f; d = 1f } }
                tx = b.x + dx / d * min
                ty = b.y + dy / d * min
            }
            keepIn()
        }
        if (!canPlace(world, tx, ty)) {
            // squeezed between balls: the nearest free spot in rings round the one asked for
            var best: FloatArray? = null
            var bestD = Float.MAX_VALUE
            for (ring in 1..8) {
                val rad = R * ring / 4f
                for (k in 0 until 16) {
                    val a = k * (2.0 * kotlin.math.PI / 16).toFloat()
                    val px = kx + rad * kotlin.math.cos(a)
                    val py = ky + rad * kotlin.math.sin(a)
                    if (!canPlace(world, px, py)) continue
                    val d = (px - fx) * (px - fx) + (py - fy) * (py - fy)
                    if (d < bestD) { bestD = d; best = floatArrayOf(px, py) }
                }
                if (best != null) break
            }
            val bb = best ?: return null
            tx = bb[0]; ty = bb[1]
        }
        // never through a cluster: a spot far from the one asked for is no move at all
        val off = (tx - kx) * (tx - kx) + (ty - ky) * (ty - ky)
        if (off > (2.2f * R) * (2.2f * R)) return null
        return floatArrayOf(tx, ty)
    }

    /** Puts the cue ball back on the table at the head spot, or the nearest free place to it. */
    fun placeCueDefault(world: World) {
        val c = world.balls[0]
        c.stop()
        c.potted = false
        c.pocket = -1
        var ring = 0
        while (ring < 60) {
            val steps = if (ring == 0) 1 else ring * 8
            for (k in 0 until steps) {
                val a = k * 6.2831855f / steps
                // snooker starts the cue ball in the D, beside the brown
                val x = (if (snooker) Table.HEAD_X - 0.3f * Table.D_R else Table.HEAD_X - 0.04f) + kotlin.math.cos(a) * ring * R * 0.7f
                val y = (if (snooker) Table.H / 2 + 0.45f * Table.D_R else Table.H / 2) + kotlin.math.sin(a) * ring * R * 0.7f
                if (canPlace(world, x, y)) {
                    c.x = x
                    c.y = y
                    return
                }
            }
            ring++
        }
    }

    /** Puts ball [id] back on the foot spot, or behind it on the long string if that is taken. */
    private fun respot(world: World, id: Int) {
        val b = world.balls[id]
        b.stop()
        b.potted = false
        b.pocket = -1
        var x = Table.FOOT_X
        val y = Table.H / 2
        while (x < Table.W - R) {
            var free = true
            for (o in world.balls) {
                if (o.id == id || o.potted) continue
                val dx = o.x - x
                val dy = o.y - y
                if (dx * dx + dy * dy < 4.01f * R * R) free = false
            }
            if (free) break
            x += R * 0.25f
        }
        b.x = x
        b.y = y
        b.dirty = true
    }

    /** The shot clock ran out: the other player gets ball in hand. */
    fun timeoutFoul(world: World): Outcome {
        if (snooker) return foul(world, if (colourOn) 4 else maxOf(4, onValue(world)), "Out of time", ballInHand, null)
        current = 1 - current
        ballInHand = true
        if (!breakShot) kitchen = false
        calledPocket = -1
        return Outcome("Out of time", true, null, -1)
    }

    /**
     * Applies the rules to the shot recorded in [World.log]. Call once the balls have stopped.
     * [start] is the table as the shot was struck: snooker needs it for a touching ball and a miss.
     */
    fun resolve(world: World, start: World? = null): Outcome {
        val log = world.log
        val cuePotted = world.balls[0].potted
        val pottedObj = log.potted.filter { it != 0 }

        if (mode == Mode.PRACTICE) {
            breakShot = false
            ballInHand = true
            kitchen = false
            // a full snooker table played as in a frame: a colour potted while reds are still up goes back on its spot
            if (snooker && respotColours && redsLeft(world) > 0) for (b in pottedObj.filter { it >= 16 }.sortedDescending()) respotColour(world, b)
            val left = (1..top).count { !world.balls[it].potted }
            return Outcome(if (cuePotted) "Scratch" else null, false, null, -1, rerack = left == 0)
        }

        if (nine) return resolveNine(world, cuePotted, pottedObj)
        if (snooker) return resolveSnooker(world, start)

        val me = current
        val opp = 1 - me
        val g = groups[me]
        val ownPotted = if (g == null) 0 else pottedObj.count { groupOf(it) == g }
        val wasOnEight = g != null && remaining(world, g) + ownPotted == 0
        val eightPotted = 8 in pottedObj
        val first = log.firstHit
        val called = calledPocket
        calledPocket = -1

        var foul: String? = null
        if (cuePotted) foul = "Scratch"
        else if (first < 0) foul = "No ball hit"
        else if (!breakShot) {
            val legalFirst = when {
                g == null -> first != 8
                wasOnEight -> first == 8
                else -> groupOf(first) == g
            }
            if (!legalFirst) foul = "Wrong ball first"
            else if (pottedObj.isEmpty() && !log.railAfterContact) foul = "No rail after contact"
        }

        if (breakShot) {
            breakShot = false
            kitchen = false
            if (eightPotted) respot(world, 8)
            val keep = foul == null && pottedObj.any { it != 8 }
            if (foul != null) {
                ballInHand = true
                kitchen = cuePotted
            }
            if (!keep) current = opp
            return Outcome(foul, !keep, null, -1, eightRespotted = eightPotted)
        }

        if (eightPotted) {
            val pocketOk = !callPocket || world.balls[8].pocket == called
            winner = if (wasOnEight && foul == null && pocketOk) me else opp
            val why = when {
                winner == me -> null
                foul != null -> foul
                !wasOnEight -> "8-ball potted early"
                else -> "8-ball in the wrong pocket"
            }
            return Outcome(why, false, null, winner)
        }

        if (foul != null) {
            current = opp
            ballInHand = true
            kitchen = false
            return Outcome(foul, true, null, -1)
        }
        // with every shot called, a ball that drops anywhere else stays down but earns nothing
        val counted = if (callAll) pottedObj.filter { world.balls[it].pocket == called } else pottedObj
        if (g == null && counted.isNotEmpty()) {
            val mine = groupOf(counted[0])!!
            groups[me] = mine
            groups[opp] = if (mine == Group.SOLIDS) Group.STRIPES else Group.SOLIDS
            return Outcome(null, false, mine, -1)
        }
        if (g != null && counted.any { groupOf(it) == g }) return Outcome(null, false, null, -1)
        current = opp
        return Outcome(null, true, null, -1)
    }

    /** 9-ball: the ball on is the lowest one that was on the table before the shot. */
    private fun resolveNine(world: World, cuePotted: Boolean, pottedObj: List<Int>): Outcome {
        val log = world.log
        val me = current
        val opp = 1 - me
        var on = -1
        for (i in 1..top) if (!world.balls[i].potted || i in pottedObj) { on = i; break }
        val ninePotted = 9 in pottedObj
        val first = log.firstHit
        val wasBreak = breakShot
        breakShot = false
        kitchen = false
        calledPocket = -1

        var foul: String? = null
        if (cuePotted) foul = "Scratch"
        else if (first < 0) foul = "No ball hit"
        else if (first != on) foul = "The $on was not hit first"
        else if (!wasBreak && pottedObj.isEmpty() && !log.railAfterContact) foul = "No rail after contact"

        if (ninePotted && foul == null) {
            winner = me
            return Outcome(null, false, null, me)
        }
        if (ninePotted) respot(world, 9)
        if (foul != null) {
            current = opp
            ballInHand = true
            return Outcome(foul, true, null, -1, eightRespotted = ninePotted)
        }
        ballInHand = false
        if (pottedObj.isNotEmpty()) return Outcome(null, false, null, -1)
        current = opp
        return Outcome(null, true, null, -1)
    }

    // ---- snooker ----

    /** What a ball is worth: 1 for a red, 2 (yellow) to 7 (black) for the colours. */
    fun value(id: Int): Int = if (id in 1..15) 1 else if (id in 16..21) id - 14 else 0

    fun redsLeft(world: World): Int = (1..15).count { !world.balls[it].potted }

    /** The lowest colour on the table, for the clearance at the end. */
    fun lowestColour(world: World): Int {
        for (i in 16..21) if (!world.balls[i].potted) return i
        return -1
    }

    /** The balls on now, a free ball aside. */
    private fun onBalls(world: World): List<Int> = when {
        colourOn -> (16..21).filter { !world.balls[it].potted }
        redsLeft(world) > 0 -> (1..15).filter { !world.balls[it].potted }
        else -> listOfNotNull(lowestColour(world).takeIf { it > 0 })
    }

    /** The balls that may be hit first now: with a free ball, every one. */
    fun on(world: World): List<Int> = if (freeBall) (1..21).filter { !world.balls[it].potted } else onBalls(world)

    /** What the ball on is worth, when it is not a colour of the player's choice. */
    private fun onValue(world: World): Int = onBalls(world).maxOfOrNull { value(it) } ?: 0

    /** What the next player at the table will be on, once this shot is over and [after] is the table. */
    fun onNext(after: World): List<Int> = when {
        redsLeft(after) > 0 -> (1..15).filter { !after.balls[it].potted }
        else -> listOfNotNull(lowestColour(after).takeIf { it > 0 })
    }

    /** For the screen: what is on, in words. */
    fun onText(world: World): String = when {
        freeBall -> "a free ball"
        colourOn -> "a colour"
        redsLeft(world) > 0 -> "a red"
        else -> when (lowestColour(world)) {
            16 -> "the yellow"; 17 -> "the green"; 18 -> "the brown"; 19 -> "the blue"; 20 -> "the pink"; 21 -> "the black"
            else -> ""
        }
    }

    /** Points still on the table for the player at it: reds with blacks, then the colours. */
    fun remainingPts(world: World): Int {
        val reds = redsLeft(world)
        val colours = (16..21).filter { !world.balls[it].potted }.sumOf { value(it) }
        return reds * 8 + (if (colourOn) 7 else 0) + colours
    }

    // ---- where the cue ball can go ----

    /** True if nothing but balls in [free] and [id] itself is in the way of the cue ball from (x, y) along the unit line (dx, dy) for [len]. */
    private fun lineOpen(w: World, x: Float, y: Float, dx: Float, dy: Float, len: Float, id: Int, free: List<Int>): Boolean {
        val lim = 2f * R * 0.9995f
        for (k in 1 until BALLS) {
            val o = w.balls[k]
            if (k == id || o.potted || k in free) continue
            val t = ((o.x - x) * dx + (o.y - y) * dy).coerceIn(0f, len)
            val ex = o.x - x - dx * t
            val ey = o.y - y - dy * t
            if (ex * ex + ey * ey < lim * lim) return false
        }
        return true
    }

    /**
     * Whether the cue ball at (x, y) can reach ball [id] in a straight line at the contact [f], from -1
     * (the finest edge on one side) through 0 (full ball) to 1. Balls in [free] do not count as in the way.
     */
    private fun canReach(w: World, x: Float, y: Float, id: Int, f: Float, free: List<Int>): Boolean {
        val b = w.balls[id]
        val ux = b.x - x
        val uy = b.y - y
        val d = kotlin.math.sqrt(ux * ux + uy * uy)
        if (d <= 2f * R + TOUCH) return true
        val sn = f * 2f * R / d
        val cs = kotlin.math.sqrt(1f - sn * sn)
        val dx = (ux * cs - uy * sn) / d
        val dy = (uy * cs + ux * sn) / d
        return lineOpen(w, x, y, dx, dy, d * cs - 2f * R * kotlin.math.sqrt(1f - f * f), id, free)
    }

    /** Snookered: no ball in [targets] can be hit on both its extreme edges, for a ball that is not on being in the way. */
    private fun snookeredAt(w: World, x: Float, y: Float, targets: List<Int>): Boolean =
        targets.isNotEmpty() && targets.none { canReach(w, x, y, it, -1f, targets) && canReach(w, x, y, it, 1f, targets) }

    /** Whether the player now at the table is snookered; with the cue ball in hand, from everywhere in the D. */
    private fun snookered(w: World): Boolean {
        val targets = onBalls(w)
        if (!ballInHand) return snookeredAt(w, w.balls[0].x, w.balls[0].y, targets)
        for (i in 0..6) for (k in -6..6) {
            val x = Table.HEAD_X - Table.D_R * i / 6f
            val y = Table.H / 2 + Table.D_R * k / 6f
            if (canPlace(w, x, y) && !snookeredAt(w, x, y, targets)) return false
        }
        return true
    }

    /** The balls the cue ball is resting against. */
    fun touching(w: World): List<Int> {
        val c = w.balls[0]
        if (c.potted) return emptyList()
        return (1 until BALLS).filter {
            val b = w.balls[it]
            val dx = b.x - c.x
            val dy = b.y - c.y
            !b.potted && dx * dx + dy * dy < (2f * R + TOUCH) * (2f * R + TOUCH)
        }
    }

    /**
     * How the shot from [before] to [after] went: points scored by the shooter, and the foul's
     * penalty (0 for a fair shot). Changes nothing; [resolveSnooker] and the computer both use it.
     */
    fun judge(before: World, after: World): IntArray {
        val log = after.log
        val potted = log.potted.filter { it != 0 }
        val base = onBalls(before)
        val legal = on(before)
        val first = log.firstHit
        // A ball the cue ball rests against is taken as hit by playing away from it; playing into it is a push.
        val resting = if (ballInHand) emptyList() else touching(before)
        val touch = resting.firstOrNull { it in legal }
        val struck = if (first in legal) first else touch ?: -1
        // the ball nominated with a free ball stands in for the ball on
        val free = freeBall && struck > 0 && struck !in base
        val reds = !colourOn && redsLeft(before) > 0
        var foul = after.balls[0].potted || struck < 0 || log.jumped || (log.pushed && first in resting)
        if (!foul) foul = if (colourOn) potted.any { it != struck } else potted.any { it !in base && !(free && it == struck) }
        // the free ball may not be left as the snooker, unless only the pink and black remain
        if (!foul && free && potted.isEmpty() && lowestColour(after) < 20) {
            val c = after.balls[0]
            val next = onNext(after)
            if (snookeredAt(after, c.x, c.y, next) && !snookeredAt(after, c.x, c.y, next + struck)) foul = true
        }
        if (foul) {
            var pen = 4
            if (!colourOn) pen = maxOf(pen, onValue(before))
            if (first > 0 && !(free && first == struck)) pen = maxOf(pen, value(first))
            for (b in potted) if (!(free && b == struck)) pen = maxOf(pen, value(b))
            return intArrayOf(0, pen)
        }
        val pts = when {
            potted.isEmpty() -> 0
            colourOn -> value(struck)
            // each red, and a free ball as one
            reds -> potted.size
            // the ball on, the free ball or both: its value once
            else -> onValue(before)
        }
        return intArrayOf(pts, 0)
    }

    private fun resolveSnooker(world: World, start: World?): Outcome {
        val log = world.log
        val me = current
        // the shot was played, so whatever could have been asked for after the last foul was turned down
        if (canPlayAgain) misses = 0
        val potted = log.potted.filter { it != 0 }
        val before = start?.copy() ?: world.copy()
        // the table as it was: the balls that went in this shot back up
        for (b in potted) before.balls[b].potted = false
        before.balls[0].potted = false
        val legal = on(before)
        val (pts, pen) = judge(before, world).let { it[0] to it[1] }
        val reds = redsLeft(before) > 0
        val clearance = !reds && !colourOn
        val base = onBalls(before)
        val wasColourOn = colourOn
        val wasFree = freeBall
        val wasBreak = breakShot
        breakShot = false
        calledPocket = -1

        if (pen > 0) {
            for (b in potted.filter { it >= 16 && !(clearance && it == 21 && base == listOf(21)) }.sortedDescending()) respotColour(world, b)
            val missed = missRule && start != null && log.firstHit !in legal && touching(before).none { it in legal }
            val o = foul(world, pen, if (log.jumped) "Jump shot" else if (log.pushed && log.firstHit in touching(before)) "Push shot" else "Foul", world.balls[0].potted, before)
            if (o.winner >= 0 || !missed) { misses = 0; return o }
            return miss(before, legal, pen, wasColourOn, wasFree, wasBreak, o)
        }
        // colours come back up, except one potted as the ball on in the clearance
        for (b in potted.filter { it >= 16 && !(clearance && it in base) }.sortedDescending()) respotColour(world, b)
        ballInHand = false
        kitchen = false
        freeBall = false
        canPlayAgain = false
        canPutBack = false
        misses = 0
        if (pts > 0) {
            scores[me] += pts
            if (breakPts == 0) noVisit(me)
            breakPts += pts
            visit[me] += potted
            visitPts[me] = breakPts
            // a red down, or a free ball in place of one
            colourOn = !wasColourOn && reds
            if (clearance && world.balls[21].potted) return endFrame(world, null)
            return Outcome(null, false, null, -1)
        }
        breakPts = 0
        colourOn = false
        current = 1 - me
        return Outcome(null, true, null, -1)
    }

    /** A foul by the player at the table: the points and the turn go over, and what the other player may ask for is set. */
    private fun foul(world: World, pen: Int, why: String, inHand: Boolean, before: World?): Outcome {
        // with only the black left the first foul ends the frame
        val last = !colourOn && onBalls(before ?: world) == listOf(21)
        scores[1 - current] += pen
        breakPts = 0
        colourOn = false
        freeBall = false
        canPlayAgain = false
        canPutBack = false
        current = 1 - current
        ballInHand = inHand
        kitchen = inHand
        if (last) return endFrame(world, "$why on the black: $pen points")
        canPlayAgain = true
        freeBall = snookered(world)
        return Outcome("$why: $pen points", true, null, -1)
    }

    /** A foul where no ball on was hit: a miss is called if one could have been, unless the frame is past saving for either player. */
    private fun miss(before: World, legal: List<Int>, pen: Int, colour: Boolean, free: Boolean, wasBreak: Boolean, o: Outcome): Outcome {
        val c = before.balls[0]
        val onTable = redsLeft(before) * 8 + (if (colour) 7 else 0) + (16..21).filter { !before.balls[it].potted }.sumOf { value(it) }
        val gap = scores[0] - scores[1]
        val open = legal.any { id -> REACH.any { f -> canReach(before, c.x, c.y, id, f, legal) } }
        if (!open || kotlin.math.abs(gap) > onTable) { misses = 0; return o }
        val full = legal.any { canReach(before, c.x, c.y, it, 0f, legal) }
        // the third from the same place, with a ball on there to be hit full, loses the frame
        if (full && misses >= 2) {
            winner = current
            return Outcome("Three misses", false, null, winner)
        }
        canPutBack = true
        missTable = before
        missColour = colour
        missFree = free
        missBreak = wasBreak
        missFull = full
        return Outcome("Foul and a miss: $pen points", true, null, -1)
    }

    /**
     * What the player at the table asks for: [PLAY_AGAIN] has the offender play from where the balls
     * lie, [PUT_BACK] has them play the missed shot again, and [CONCEDE] gives the frame up.
     * False if that is not theirs to ask.
     */
    fun choose(world: World, what: Int): Boolean {
        when (what) {
            PLAY_AGAIN -> {
                if (!canPlayAgain) return false
                misses = 0
                freeBall = false
            }
            PUT_BACK -> {
                val t = missTable
                if (!canPutBack || t == null) return false
                for (i in 0 until BALLS) { world.balls[i].set(t.balls[i]); world.balls[i].stop(); world.balls[i].dirty = true }
                colourOn = missColour
                freeBall = missFree
                breakShot = missBreak
                ballInHand = false
                kitchen = false
                misses++
            }
            CONCEDE -> {
                if (!canConcede(world)) return false
                winner = 1 - current
            }
            else -> return false
        }
        canPlayAgain = false
        canPutBack = false
        if (what != CONCEDE) current = 1 - current
        return true
    }

    /** Points the player at the table is short of even with every ball left: what they would need from fouls. */
    fun shortBy(world: World): Int = scores[1 - current] - scores[current] - remainingPts(world)

    /** A frame may be given up only once penalty points are needed to win it. */
    fun canConcede(world: World): Boolean = snooker && mode != Mode.PRACTICE && winner < 0 && shortBy(world) > 0

    /** So far behind that a computer player gives the frame up: more than three fouls needed, or only the black left. */
    fun hopeless(world: World): Boolean = canConcede(world) && breakPts == 0 && (shortBy(world) > 12 || !colourOn && onBalls(world) == listOf(21))

    /** What a saved game needs to remember of the last foul, after the table itself. */
    fun saveFoul(): String {
        val t = missTable
        val f = listOf(freeBall, canPlayAgain, missRule, missColour, missFree, missBreak, missFull).joinToString("") { if (it) "1" else "0" } + "\t" + misses
        return if (canPutBack && t != null) f + "\t" + Net.state(t) else f
    }

    /** Puts back what [saveFoul] wrote; a game saved before there was any of it carries on without. */
    fun loadFoul(p: List<String>) {
        if (p.size < 2 || p[0].length != 7) return
        val b = p[0].map { it == '1' }
        freeBall = b[0]; canPlayAgain = b[1]; missRule = b[2]; missColour = b[3]; missFree = b[4]; missBreak = b[5]; missFull = b[6]
        misses = p[1].toInt()
        val t = World(false)
        if (p.size > 2 && Net.applyState(t, p.drop(2))) { missTable = t; canPutBack = true }
    }

    /** The black has gone, or a foul was made on it: the higher score wins, and a tie re-spots the black. */
    private fun endFrame(world: World, why: String?): Outcome {
        freeBall = false
        canPlayAgain = false
        canPutBack = false
        if (scores[0] == scores[1]) {
            // Who plays first is drawn by lot: by the last bits of where the cue ball stopped, which are as
            // good as a coin and the same on both phones of a nearby game.
            val c = world.balls[0]
            current = (c.x.toRawBits() xor c.y.toRawBits()).countOneBits() and 1
            respotColour(world, 21)
            colourOn = false
            ballInHand = true
            kitchen = true
            breakPts = 0
            placeCueDefault(world)
            return Outcome(why ?: "Scores level", true, null, -1, eightRespotted = true)
        }
        winner = if (scores[0] > scores[1]) 0 else 1
        return Outcome(why, false, null, winner)
    }

    /** A colour back on its own spot; if that is taken, the highest free spot; failing that, as near behind its own as it fits. */
    fun respotColour(world: World, id: Int) {
        val b = world.balls[id]
        b.stop()
        b.potted = false
        b.pocket = -1
        b.dirty = true
        fun free(x: Float, y: Float): Boolean {
            for (o in world.balls) {
                if (o.id == id || o.potted) continue
                val dx = o.x - x
                val dy = o.y - y
                if (dx * dx + dy * dy < 4.02f * R * R) return false
            }
            return true
        }
        val k = id - 16
        val sx = Table.spots[k * 2]
        val sy = Table.spots[k * 2 + 1]
        if (free(sx, sy)) { b.x = sx; b.y = sy; return }
        for (j in 5 downTo 0) {
            val x = Table.spots[j * 2]
            val y = Table.spots[j * 2 + 1]
            if (free(x, y)) { b.x = x; b.y = y; return }
        }
        var x = sx
        while (x < Table.W - R) { if (free(x, sy)) { b.x = x; b.y = sy; return }; x += R * 0.2f }
        x = sx
        while (x > R) { if (free(x, sy)) { b.x = x; b.y = sy; return }; x -= R * 0.2f }
        b.x = sx; b.y = sy
    }

    companion object {
        const val PLAY_AGAIN = 1
        const val PUT_BACK = 2
        const val CONCEDE = 3

        /** Balls this close, in metres, are touching. */
        private const val TOUCH = 0.0003f

        /** The contacts tried to see whether any part of a ball can be hit. */
        private val REACH = floatArrayOf(0f, -0.35f, 0.35f, -0.7f, 0.7f, -0.95f, 0.95f)
    }
}
