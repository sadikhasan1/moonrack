package dev.rackrun.pool.core

import kotlin.random.Random

/**
 * A practice position: balls set out on the table for the player to clear. Places are fractions of
 * the table's length and width, so a drill sits the same way on the pool and the snooker table.
 *
 * With [inOrder] the balls must be hit first lowest number first (9-ball's rotation, or snooker's
 * colours from yellow to black); otherwise any ball will do. An empty [balls] list means a full
 * rack of the drill's game.
 */
class Drill(
    val key: String,
    val name: String,
    val game: Game,
    val goal: String,
    /** Seconds a good clearance takes: beating it in a timed run earns three stars. */
    val par: Float,
    val cueX: Float,
    val cueY: Float,
    val inOrder: Boolean,
    vararg val balls: Triple<Int, Float, Float>,
) {
    val fullRack get() = balls.isEmpty()

    /** Sets the drill out on [w], with the table already set up for its game. */
    fun place(w: World, rng: Random) {
        if (fullRack) {
            w.rack(rng, game)
            return
        }
        for (b in w.balls) if (b.id != 0) putAway(b)
        for ((id, fx, fy) in balls) {
            val b = w.balls[id]
            b.stop()
            b.potted = false
            b.pocket = -1
            b.potTime = 0f
            b.x = fx * Table.W
            b.y = fy * Table.H
            b.dirty = true
        }
        val c = w.balls[0]
        c.stop()
        c.potted = false
        c.pocket = -1
        c.x = cueX * Table.W
        c.y = cueY * Table.H
        c.dirty = true
        w.log.reset()
        w.sounds.clear()
    }

    /** The ball that has to be hit first next, or -1 when any will do. */
    fun next(w: World): Int {
        if (!inOrder) return -1
        for (i in 1 until BALLS) if (!w.balls[i].potted) return i
        return -1
    }

    /** Stars for a timed clearance taking [t] seconds, fouls counted in: 3 within par, 2 within half as long again, else 1. */
    fun stars(t: Float): Int = if (t <= par) 3 else if (t <= par * 1.5f) 2 else 1
}

object Drills {
    private fun b(id: Int, x: Float, y: Float) = Triple(id, x, y)

    val ALL: List<Drill> = listOf(
        // ---- 8-ball ----
        Drill("e-first", "First steps", Game.EIGHT, "Three easy balls to warm up", 25f, 0.45f, 0.5f, false,
            b(1, 0.7f, 0.5f), b(2, 0.3f, 0.25f), b(3, 0.8f, 0.8f)),
        Drill("e-cut", "The cut", Game.EIGHT, "Thin cuts into the corners", 30f, 0.5f, 0.55f, false,
            b(4, 0.9f, 0.35f), b(5, 0.12f, 0.7f), b(6, 0.55f, 0.08f)),
        Drill("e-long", "Long pots", Game.EIGHT, "From one end of the table to the other", 35f, 0.18f, 0.5f, false,
            b(1, 0.9f, 0.12f), b(2, 0.92f, 0.85f), b(8, 0.6f, 0.5f)),
        Drill("e-rail", "Rail runners", Game.EIGHT, "Every ball is frozen on a cushion", 45f, 0.5f, 0.5f, false,
            b(9, 0.3f, 0.035f), b(10, 0.7f, 0.965f), b(11, 0.02f, 0.4f), b(12, 0.98f, 0.62f)),
        Drill("e-bank", "Bank it", Game.EIGHT, "The 3 is covered: bank it, or play round", 40f, 0.25f, 0.5f, false,
            b(3, 0.75f, 0.5f), b(13, 0.5f, 0.5f), b(14, 0.53f, 0.42f), b(15, 0.53f, 0.58f), b(7, 0.85f, 0.2f)),
        Drill("e-cluster", "Break the cluster", Game.EIGHT, "Open the pack up and clear it", 60f, 0.3f, 0.4f, false,
            b(1, 0.72f, 0.5f), b(2, 0.744f, 0.472f), b(3, 0.744f, 0.528f), b(4, 0.768f, 0.5f), b(5, 0.4f, 0.75f), b(6, 0.2f, 0.2f)),
        Drill("e-finish", "Three and the 8", Game.EIGHT, "Run out your last three, then the black", 50f, 0.4f, 0.7f, false,
            b(9, 0.15f, 0.3f), b(10, 0.6f, 0.2f), b(11, 0.85f, 0.75f), b(8, 0.5f, 0.5f)),
        Drill("e-rack", "Full rack", Game.EIGHT, "Break, then clear all fifteen", 240f, 0f, 0f, false),

        // ---- 9-ball ----
        Drill("n-three", "Three-ball run", Game.NINE, "The 1, the 2, then the 9", 30f, 0.3f, 0.5f, true,
            b(1, 0.6f, 0.3f), b(2, 0.85f, 0.7f), b(9, 0.4f, 0.8f)),
        Drill("n-combo", "Combo on the 9", Game.NINE, "Play the 1 into the 9", 15f, 0.55f, 0.6f, true,
            b(1, 0.8f, 0.25f), b(9, 0.88f, 0.14f)),
        Drill("n-five", "Five to go", Game.NINE, "The 5 to the 9 in order", 60f, 0.5f, 0.5f, true,
            b(5, 0.2f, 0.2f), b(6, 0.8f, 0.3f), b(7, 0.3f, 0.75f), b(8, 0.65f, 0.85f), b(9, 0.92f, 0.5f)),
        Drill("n-spread", "The spread", Game.NINE, "All nine, spread out, in order", 110f, 0.25f, 0.5f, true,
            b(1, 0.4f, 0.2f), b(2, 0.7f, 0.15f), b(3, 0.9f, 0.4f), b(4, 0.75f, 0.6f), b(5, 0.5f, 0.85f),
            b(6, 0.2f, 0.8f), b(7, 0.1f, 0.3f), b(8, 0.55f, 0.45f), b(9, 0.88f, 0.85f)),
        Drill("n-rack", "Full rack", Game.NINE, "Break and run the rack", 150f, 0f, 0f, true),

        // ---- snooker ----
        Drill("s-long", "Long red", Game.SNOOKER, "The red from the D to the top corner", 15f, 0.19f, 0.6f, false,
            b(1, 0.92f, 0.12f)),
        Drill("s-line", "The line-up", Game.SNOOKER, "Six reds down the middle of the table", 60f, 0.42f, 0.55f, false,
            b(1, 0.52f, 0.5f), b(2, 0.6f, 0.5f), b(3, 0.68f, 0.5f), b(4, 0.8f, 0.5f), b(5, 0.86f, 0.5f), b(6, 0.94f, 0.5f)),
        Drill("s-t", "The T", Game.SNOOKER, "Seven reds in a T by the black spot", 70f, 0.6f, 0.62f, false,
            b(1, 0.78f, 0.5f), b(2, 0.82f, 0.5f), b(3, 0.86f, 0.5f), b(4, 0.86f, 0.42f), b(5, 0.86f, 0.58f),
            b(6, 0.86f, 0.34f), b(7, 0.86f, 0.66f)),
        Drill("s-colours", "The colours", Game.SNOOKER, "Yellow to black, in order, from their spots", 90f, 0.15f, 0.45f, true,
            b(16, 0.2065f, 0.664f), b(17, 0.2065f, 0.336f), b(18, 0.2065f, 0.5f), b(19, 0.5f, 0.5f), b(20, 0.75f, 0.5f), b(21, 0.909f, 0.5f)),
        Drill("s-finish", "Pink and black", Game.SNOOKER, "Finish the frame", 25f, 0.62f, 0.3f, true,
            b(20, 0.75f, 0.5f), b(21, 0.909f, 0.5f)),
        Drill("s-rack", "Full table", Game.SNOOKER, "Everything, in any order", 600f, 0f, 0f, false),
    )

    fun of(game: Game): List<Drill> = ALL.filter { it.game == game }
}
