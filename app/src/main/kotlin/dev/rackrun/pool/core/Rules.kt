package dev.rackrun.pool.core

private const val R = Table.R

enum class Group { SOLIDS, STRIPES }
enum class Mode { VS_AI, TWO_PLAYER, PRACTICE }

/** The result of one shot, for the screen to announce. */
class Outcome(
    val foul: String?,
    val turnChanged: Boolean,
    val assigned: Group?,
    val winner: Int,
    val eightRespotted: Boolean = false,
    val rerack: Boolean = false,
)

/** Standard 8-ball: open table after the break, groups set by the first legal pot, ball in hand on fouls. */
class EightBall(val mode: Mode, val callPocket: Boolean) {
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

    fun remaining(world: World, g: Group): Int {
        var n = 0
        for (i in 1..15) if (groupOf(i) == g && !world.balls[i].potted) n++
        return n
    }

    fun onEight(world: World, player: Int = current): Boolean {
        val g = groups[player] ?: return false
        return remaining(world, g) == 0
    }

    /** Whether the current player may hit ball [id] first. */
    fun isLegalTarget(world: World, id: Int): Boolean = when {
        id == 0 -> false
        mode == Mode.PRACTICE || breakShot -> true
        groups[current] == null -> id != 8
        onEight(world) -> id == 8
        else -> groupOf(id) == groups[current]
    }

    fun needsCall(world: World): Boolean =
        callPocket && mode != Mode.PRACTICE && !breakShot && onEight(world)

    fun canPlace(world: World, x: Float, y: Float): Boolean {
        if (x < R || x > Table.W - R || y < R || y > Table.H - R) return false
        if (kitchen && x > Table.HEAD_X) return false
        val min = 2f * R * 1.001f
        for (i in 1..15) {
            val b = world.balls[i]
            if (b.potted) continue
            val dx = b.x - x
            val dy = b.y - y
            if (dx * dx + dy * dy < min * min) return false
        }
        return true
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
                val x = Table.HEAD_X - 0.04f + kotlin.math.cos(a) * ring * R * 0.7f
                val y = Table.H / 2 + kotlin.math.sin(a) * ring * R * 0.7f
                if (canPlace(world, x, y)) {
                    c.x = x
                    c.y = y
                    return
                }
            }
            ring++
        }
    }

    private fun respotEight(world: World) {
        val b = world.balls[8]
        b.stop()
        b.potted = false
        b.pocket = -1
        var x = Table.FOOT_X
        val y = Table.H / 2
        while (x < Table.W - R) {
            var free = true
            for (o in world.balls) {
                if (o.id == 8 || o.potted) continue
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
    fun timeoutFoul(): Outcome {
        current = 1 - current
        ballInHand = true
        if (!breakShot) kitchen = false
        calledPocket = -1
        return Outcome("Out of time", true, null, -1)
    }

    /** Applies the rules to the shot recorded in [World.log]. Call once the balls have stopped. */
    fun resolve(world: World): Outcome {
        val log = world.log
        val cuePotted = world.balls[0].potted
        val pottedObj = log.potted.filter { it != 0 }

        if (mode == Mode.PRACTICE) {
            breakShot = false
            ballInHand = true
            kitchen = false
            val left = (1..15).count { !world.balls[it].potted }
            return Outcome(if (cuePotted) "Scratch" else null, false, null, -1, rerack = left == 0)
        }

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
            if (eightPotted) respotEight(world)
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
        if (g == null && pottedObj.isNotEmpty()) {
            val mine = groupOf(pottedObj[0])!!
            groups[me] = mine
            groups[opp] = if (mine == Group.SOLIDS) Group.STRIPES else Group.SOLIDS
            return Outcome(null, false, mine, -1)
        }
        if (g != null && ownPotted > 0) return Outcome(null, false, null, -1)
        current = opp
        return Outcome(null, true, null, -1)
    }
}
