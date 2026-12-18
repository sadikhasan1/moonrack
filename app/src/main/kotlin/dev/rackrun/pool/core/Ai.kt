package dev.rackrun.pool.core

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

private val R: Float get() = Table.R

/** A shot the computer has decided on. [speedFrac] is a fraction of the cue's top speed; side/top are tip offsets. */
class AiShot(
    val angle: Float,
    val speedFrac: Float,
    val side: Float,
    val top: Float,
    val place: Boolean,
    val cueX: Float,
    val cueY: Float,
    val pocket: Int,
    /** Cue elevation in radians: raised with side for a curve shot. */
    val elev: Float = 0f,
    /** True when this is a hard shot that the player did not quite get right: see [Ai.think]. */
    val slipped: Boolean = false,
    /** How good the player thinks the shot is: about 2 and up for a pot, below 0 for a safety, -3 and down for a likely foul. */
    val worth: Float = 0f,
)

/**
 * The computer player. It lists every direct pot (ghost-ball aiming with clear paths), and on the
 * higher levels plays the best ones out on a copy of the table to reject scratches and to pick the
 * speed and spin that leave the cue ball well placed. Aim error is then added by level.
 */
object Ai {
    private class Cand(
        val ball: Int, val pocket: Int, val cx: Float, val cy: Float,
        val angle: Float, val score: Float, val d1: Float, val d2: Float, val cos: Float,
    )

    fun think(world: World, game: EightBall, cue: CueConfig, level: Int, rng: Random): AiShot =
        think(world, game, cue, AiProfile.generic(level), rng)

    /**
     * What a snooker player asks for after the other one's foul, having worked out [s] as their best
     * shot: 0 to play it, or one of the choices of [EightBall.choose]. A pot is taken. With nothing to
     * go for, a miss is put back, and a poor lie is handed back to the one who left it.
     */
    fun ask(game: EightBall, s: AiShot, prof: AiProfile): Int = when {
        !game.canPlayAgain || s.worth >= 1f -> 0
        game.canPutBack && game.misses < 4 && prof.depth > 0 -> EightBall.PUT_BACK
        s.worth < POOR_LIE -> EightBall.PLAY_AGAIN
        else -> 0
    }

    /** Below this even the best safety gives the other player a chance, or a foul is likely. */
    private const val POOR_LIE = -1.5f

    /**
     * With [slips], a bank, combination or curve shot carries a small chance of not coming off: the
     * ball just misses, or the cue ball is hit a little too hard, too soft or with the wrong spin.
     * Plain pots, safeties and the break are never touched.
     *
     * With [touch], the pace and the spin of every shot but the break come out a little off what was
     * planned, as a person's do, so the cue ball finishes near the intended spot and not on it.
     */
    fun think(world: World, game: EightBall, cue: CueConfig, prof: AiProfile, rng: Random, slips: Boolean = true, touch: Boolean = true): AiShot {
        val level = prof.depth
        val base = world.copy()
        val cb = base.balls[0]
        if (game.breakShot) return if (game.snooker) snookerBreak(base, game, cue, prof, rng) else breakShot(base, prof, rng)
        val snooker = game.snooker
        chasing.set(goingForMaximum(base, game, prof))
        val aimErr = prof.noiseDeg * if (snooker) SNOOKER_AIM else 1f

        val legal = (1 until BALLS).filter { !base.balls[it].potted && game.isLegalTarget(base, it) }
        val cands = ArrayList<Cand>()
        if (game.ballInHand) {
            cb.potted = true // keep the cue ball out of the way while trying positions
            for (bi in legal) for (pi in 0 until 6) {
                val b = base.balls[bi]
                val p = Table.pockets[pi]
                var ox = p.aimX - b.x
                var oy = p.aimY - b.y
                val d2 = sqrt(ox * ox + oy * oy)
                if (d2 < 1e-4f) continue
                ox /= d2
                oy /= d2
                val gx = b.x - ox * 2f * R
                val gy = b.y - oy * 2f * R
                for (dist in floatArrayOf(0.35f, 0.55f, 0.2f, 0.8f, 1.1f, 1.4f, 1.8f)) {
                    val px = gx - ox * dist
                    val py = gy - oy * dist
                    if (!game.canPlace(base, px, py)) continue
                    val n = cands.size
                    collect(base, px, py, listOf(bi), cands, pi)
                    if (cands.size > n) break
                }
            }
            if (cands.isEmpty()) {
                // Nothing straight-in can be reached (typically behind the head string after a foul on
                // the break): try a grid of places and take whatever pots are on from each.
                for (ix in 1..6) for (iy in 1..5) {
                    val px = (if (game.kitchen) Table.HEAD_X else Table.W) * ix / 7f
                    val py = Table.H * iy / 6f
                    if (game.canPlace(base, px, py)) collect(base, px, py, legal, cands, -1)
                }
            }
            cb.potted = false
        } else {
            collect(base, cb.x, cb.y, legal, cands, -1)
        }
        cands.sortByDescending { it.score }

        var pick: AiShot? = null
        // what kind of shot the pick is: 0 plain, 1 bank, 2 combination, 3 curve
        var kind = 0
        var bestVal = -100f
        var potCand: Cand? = null
        var potSpeed = 0f
        var potTop = 0f
        // True once some shot has been found that pots a ball when played out.
        var potFound = false
        // the strongest players think a snooker shot through; null when there is nothing plain to play
        val deep = if (snooker && level == 2) lookAhead(base, game, cue, prof, legal, cands, aimErr * 0.017453292f) else null
        if (deep != null) {
            pick = deep.s
            kind = deep.kind
            bestVal = deep.worth
        } else if (level == 0) {
            if (cands.isNotEmpty()) {
                val c = cands[rng.nextInt(min(3, cands.size))]
                val p = (estimate(c, cue) * prof.powerMul * (0.85f + rng.nextFloat() * 0.4f)).coerceIn(0.15f, 1f)
                pick = shot(c, c.angle, p, 0f, game.ballInHand)
                bestVal = 1f
            } else bestVal = -2f
        } else {
            // 1. Direct pots, played out at a few speeds and spins.
            // snooker is a game of touch on a big table: nobody rams a pot in at one and a third times the pace
            val powers = if (level == 1) (if (snooker) floatArrayOf(0.85f, 1.05f, 1.3f) else floatArrayOf(1f)) else if (snooker) floatArrayOf(0.75f, 0.9f, 1.05f, 1.3f) else floatArrayOf(0.85f, 1.05f, 1.35f)
            val spins = if (level == 1) floatArrayOf(0f) else floatArrayOf(0f, 0.75f, -0.75f)
            // a heavy arm shows a little in snooker, never as a pot rammed in
            val arm = if (snooker) 1f + (prof.powerMul - 1f) * 0.25f else prof.powerMul
            val tryList = ArrayList(cands.take(if (level == 1) 4 else 5))
            // With a colour on every one of them gets a look, the most valuable first: the black, pink and
            // blue into either of their two best pockets.
            if (snooker && game.colourOn) {
                tryList.clear()
                for (id in 21 downTo 16) tryList += cands.filter { it.ball == id }.take(if (id >= 19) 2 else 1)
            }
            val gone = HashSet<Cand>()
            for (c in tryList) for (pm in powers) for (sp in spins) {
                // the firmest pace in snooker is only for a pot that does not reach at a gentler one
                if (snooker && pm > 1.1f && c in gone) continue
                val p = (estimate(c, cue, snooker) * pm * arm).coerceIn(0.1f, 1f)
                val top = sp * cue.maxOffset()
                val speed = p * cue.maxSpeed()
                val ang = refine(base, c, speed, top)
                val sim = simulate(base, c.cx, c.cy, ang, speed, top)
                var v = evaluate(base, sim, game, c.ball, c.pocket) + c.score * 0.05f
                // whether the ball goes, whatever it is worth: a colour that spoils a 147 is still a pot
                val drops = sim.balls[c.ball].potted && !sim.balls[0].potted
                if (v >= 2f || drops) potFound = true
                if (drops) gone += c
                // A pot that a slightly off hit would miss is marked down, more so by a cautious player.
                if (snooker) {
                    // In snooker the shot is weighed by the chance that this player makes it: a black that
                    // goes three times in four is worth more than a certain yellow.
                    if (drops && v > bestVal) {
                        val chance = potChance(base, c, ang, speed, top, aimErr * 0.017453292f)
                        // on a colour the player is in a break, and goes for it; on a red a poor chance is left alone
                        v = v * chance - (1f - chance) * if (game.colourOn) 1f + prof.caution else 2f + prof.caution * 2f
                    }
                } else if (v >= 2f && level == 2 && !robust(base, c, ang, speed, top, max(0.0045f, prof.noiseDeg * 0.026f))) v -= 1.2f + prof.caution * 2f
                if (v > bestVal) {
                    bestVal = v
                    pick = shot(c, ang, p, top, game.ballInHand)
                    kind = 0
                    potCand = c
                    potSpeed = speed
                    potTop = top
                }
            }
            // 2. Bank shots and combinations. Players with flair go looking for them; the rest
            //    take one only when nothing simpler is on.
            // In snooker a double or a plant is taken when no plain pot is on, not for show.
            if (!game.ballInHand && !cb.potted && (!snooker || !potFound)) {
                val specials = ArrayList<Special>()
                banks(base, cb.x, cb.y, legal, cue, specials)
                // in 9-ball the ball on may be played into any other, the 9 above all
                combos(base, cb.x, cb.y, legal, cue, specials, if (game.nine) (1..9).filter { !base.balls[it].potted } else legal)
                specials.sortByDescending { it.score }
                val flairBonus = if (snooker) (prof.flair - 0.5f) * 0.3f - 0.4f else (prof.flair - 0.5f) * 1.0f
                val comboMan = prof.has(AiProfile.PERK_COMBO)
                // A combination specialist always gets a look at the best combinations, whatever else is listed.
                val tries = ArrayList(specials.take(2 + (prof.flair * 4f).toInt()))
                if (comboMan) for (sp in specials) if (sp.first != sp.target && sp !in tries && tries.size < 9) tries.add(sp)
                for (sp in tries) {
                    val combo = sp.first != sp.target
                    // ...and a hard hitter fires them in: try it at pace first, then at the ordinary speed.
                    val hard = combo && comboMan && prof.has(AiProfile.PERK_POWER)
                    val r = (if (hard) trySpecial(base, game, cue, sp, 1.45f) else null) ?: trySpecial(base, game, cue, sp, 1f) ?: continue
                    potFound = true
                    val bonus = if (combo && comboMan && !snooker) max(flairBonus, 0.45f) else flairBonus
                    if (r.second + bonus > bestVal) {
                        bestVal = r.second + bonus
                        pick = r.first
                        kind = if (combo) 2 else 1
                        potCand = null
                    }
                }
            }
            // 2b. Curve shots: a ball that would go but for another one on the cue ball's line to it.
            //     The specialist looks for one every time; anyone else only when no other pot is on.
            //     Not in snooker, where nobody pots with a swerve.
            if (!snooker && level == 2 && !game.ballInHand && !cb.potted && (prof.has(AiProfile.PERK_CURVE) || !potFound)) {
                val r = curve(base, game, cue, legal)
                if (r != null) {
                    potFound = true
                    val v = r.second + if (prof.has(AiProfile.PERK_CURVE)) 0.25f else -0.2f
                    if (v > bestVal) {
                        bestVal = v
                        pick = r.first
                        kind = 3
                        potCand = null
                    }
                }
            }
            // 3. No worthwhile pot: look for the legal hit that leaves the other player least to shoot at.
            //    A player with a pot on always goes for it: turning down a makeable ball to roll the cue
            //    ball somewhere safe looks like missing on purpose. Only the safety specialists do that,
            //    and only when the pot is a poor one.
            //    In snooker playing safe is half the game: a poor pot is turned down for a safety.
            if (bestVal < 1f && (snooker || !potFound || prof.has(AiProfile.PERK_SAFE) && bestVal < -0.5f)) {
                if (game.ballInHand && cb.potted) game.placeCueDefault(base)
                val n = 64
                val off = rng.nextFloat()
                // a snooker safety is played softly: thin off the ball on and back up the table
                val paces = if (snooker) floatArrayOf(0.14f, 0.22f, 0.32f, 0.44f) else floatArrayOf(0.22f, 0.36f, 0.6f)
                // In snooker a ball that can be hit directly is hit directly: coming off a cushion first is
                // only for getting out of a snooker, so all round the clock is tried only when none can.
                val miss = aimErr * 2f * 0.017453292f
                val direct = if (snooker && game.touching(base).none { it in legal }) directLines(base, cb.x, cb.y, legal, miss) else emptyList() // resting against one, the cue ball is only played away from it
                fun attempt(ang: Float, p: Float): Float {
                    val sim = simulate(base, cb.x, cb.y, ang, p * cue.maxSpeed(), 0f)
                    var v = evaluate(base, sim, game, -1, -1)
                    if (snooker) {
                        // a ball that drops off a safety is a fluke: nobody plays for it
                        if (v >= 1f) return -100f
                        v -= exposed(sim, game)
                    }
                    if (v > bestVal) {
                        bestVal = v
                        pick = AiShot(ang, p, 0f, 0f, game.ballInHand, cb.x, cb.y, firstEightPocket(sim))
                        kind = 0
                        potCand = null
                    }
                    return v
                }
                if (direct.isNotEmpty()) {
                    // every line at a middling pace, then the most promising ones softer and firmer
                    val rated = direct.map { it to attempt(it, 0.32f) }.sortedByDescending { it.second }
                    for ((ang, _) in rated.take(8)) for (p in paces) if (p != 0.32f) attempt(ang, p)
                } else for (k in 0 until n) for (p in paces) attempt((k + off) * 6.2831855f / n, p)
            }
            // A strong player aims for the middle of the pocket, not just somewhere that goes in.
            val pc = potCand
            if (pc != null && level == 2) pick = centre(base, pc, pick!!, potSpeed, potTop)
        }
        if (pick == null || bestVal <= -3f && level > 0) {
            pick = nearestBall(base, game, legal)
            kind = 0
        }

        var s = pick!!
        // The error is capped at two standard deviations, so a miss is a near miss and never a wild one.
        // on for a maximum the nerves tell: each red and black down adds to the error, so most attempts
        // break down somewhere along the way, as they do in the real game
        val nerves = if (chasing.get()) 1f + (1..15).count { base.balls[it].potted } * 0.12f else 1f
        val noise = gaussian(rng).coerceIn(-2f, 2f) * aimErr * nerves * 0.017453292f
        var slipped = false
        if (slips && kind > 0 && rng.nextFloat() < SLIP[kind]) {
            val t = slip(base, cue, s, rng)
            if (t != null) {
                s = t
                slipped = true
            }
        }
        if (touch && !slipped) s = touched(base, cue, prof, s, s.angle + noise, rng)
        return AiShot(s.angle + noise, s.speedFrac, s.side, s.top, s.place, s.cueX, s.cueY, s.pocket, s.elev, slipped, bestVal)
    }

    /**
     * The shot [s] with a human touch: the pace a few percent out and the tip not quite where it was
     * meant to land, less so for the sharper players. It changes where the cue ball ends up, never
     * whether the shot comes off: the result is played out along [angle], the line the shot will
     * really be hit on, and if a ball no longer drops, the cue ball is lost or a different ball is
     * struck first, the error is halved, and then given up.
     */
    private fun touched(base: World, cue: CueConfig, prof: AiProfile, s: AiShot, angle: Float, rng: Random): AiShot {
        val k = ((prof.noiseDeg - 0.1f) / 0.65f).coerceIn(0f, 1f)
        val sv = 0.02f + 0.04f * k
        val ss = 0.05f + 0.07f * k
        val mo = cue.maxOffset()
        val gv = gaussian(rng).coerceIn(-2f, 2f)
        val g1 = gaussian(rng).coerceIn(-2f, 2f)
        val g2 = gaussian(rng).coerceIn(-2f, 2f)
        val cx = if (s.place) s.cueX else base.balls[0].x
        val cy = if (s.place) s.cueY else base.balls[0].y
        val clean = simulate(base, cx, cy, angle, s.speedFrac * cue.maxSpeed(), s.top, s.side, s.elev)
        for (scale in floatArrayOf(1f, 0.5f)) {
            val p = (s.speedFrac * (1f + gv * sv * scale)).coerceIn(min(0.1f, s.speedFrac), max(1f, s.speedFrac))
            var side = s.side + (abs(s.side) * ss + 0.012f * mo) * g1 * scale
            var top = s.top + (abs(s.top) * ss + 0.012f * mo) * g2 * scale
            val d = sqrt(side * side + top * top)
            if (d > mo) {
                side *= mo / d
                top *= mo / d
            }
            val sim = simulate(base, cx, cy, angle, p * cue.maxSpeed(), top, side, s.elev)
            if (sim.log.firstHit != clean.log.firstHit) continue
            if (sim.balls[0].potted && !clean.balls[0].potted) continue
            if ((1 until BALLS).any { clean.balls[it].potted && !sim.balls[it].potted }) continue
            // nothing extra may drop either: an 8-ball or one of the other player's going in is not a matter of touch
            if ((1 until BALLS).any { sim.balls[it].potted && !clean.balls[it].potted }) continue
            return AiShot(s.angle, p, side, top, s.place, s.cueX, s.cueY, s.pocket, s.elev)
        }
        return s
    }

    /** The chance that a hard shot does not come off, by kind: plain pot, bank, combination, curve. */
    private val SLIP = floatArrayOf(0f, 0.08f, 0.10f, 0.12f)

    /**
     * The shot [s] not quite as planned, in one of three ways: the aim a shade off, just enough for
     * the ball to stay out; the pace too firm or too gentle; or the spin over- or underdone. Null if
     * the planned shot pots nothing, since then there is nothing to get wrong.
     */
    private fun slip(base: World, cue: CueConfig, s: AiShot, rng: Random): AiShot? {
        val cx = if (s.place) s.cueX else base.balls[0].x
        val cy = if (s.place) s.cueY else base.balls[0].y
        val speed = s.speedFrac * cue.maxSpeed()
        val clean = simulate(base, cx, cy, s.angle, speed, s.top, s.side, s.elev)
        val made = (1 until BALLS).filter { !base.balls[it].potted && clean.balls[it].potted }
        if (made.isEmpty()) return null
        var way = rng.nextInt(3)
        if (way == 2 && s.side == 0f && s.top == 0f) way = 0
        when (way) {
            1 -> {
                val f = if (rng.nextBoolean()) 0.82f + rng.nextFloat() * 0.08f else 1.12f + rng.nextFloat() * 0.1f
                val p = (s.speedFrac * f).coerceIn(0.1f, max(1f, s.speedFrac))
                return AiShot(s.angle, p, s.side, s.top, s.place, s.cueX, s.cueY, s.pocket, s.elev)
            }
            2 -> {
                val f = if (rng.nextBoolean()) 0.4f + rng.nextFloat() * 0.2f else 1.4f + rng.nextFloat() * 0.2f
                var side = s.side * f
                var top = s.top * f
                val d = sqrt(side * side + top * top)
                if (d > cue.maxOffset()) {
                    side *= cue.maxOffset() / d
                    top *= cue.maxOffset() / d
                }
                return AiShot(s.angle, s.speedFrac, side, top, s.place, s.cueX, s.cueY, s.pocket, s.elev)
            }
        }
        // the aim: the smallest step off line, to either side, at which the ball no longer drops
        val step = 0.15f * 0.017453292f
        val first = if (rng.nextBoolean()) 1f else -1f
        for (k in 1..4) for (sign in floatArrayOf(first, -first)) {
            val a = s.angle + sign * k * step
            val sim = simulate(base, cx, cy, a, speed, s.top, s.side, s.elev)
            if (made.none { sim.balls[it].potted }) return AiShot(a, s.speedFrac, s.side, s.top, s.place, s.cueX, s.cueY, s.pocket, s.elev)
        }
        return AiShot(s.angle + first * 4 * step, s.speedFrac, s.side, s.top, s.place, s.cueX, s.cueY, s.pocket, s.elev)
    }

    /** A bank or combination: ball [first] must leave in direction [wantDir] for [target] to drop in [pocket]. */
    private class Special(
        val first: Int, val wantDir: Float, val span: Float, val speedFrac: Float,
        val target: Int, val pocket: Int, val score: Float,
    )

    /** Moves the aim to the middle of the range of directions that pot the ball. */
    private fun centre(base: World, c: Cand, s: AiShot, speed: Float, top: Float): AiShot =
        centre(base, c.cx, c.cy, c.ball, c.pocket, s, speed, top, 0) ?: s

    /**
     * Widens out from the aim in small steps to find the run of directions that still pot [ball] in
     * [pocket], and returns the shot aimed at its middle; null if the run is under [minSteps] wide.
     */
    private fun centre(base: World, cx: Float, cy: Float, ball: Int, pocket: Int, s: AiShot, speed: Float, top: Float, minSteps: Int): AiShot? {
        val step = 0.0012f
        fun pots(k: Int): Boolean {
            val sim = simulate(base, cx, cy, s.angle + k * step, speed, top, s.side)
            return sim.balls[ball].potted && sim.balls[ball].pocket == pocket && !sim.balls[0].potted
        }
        var lo = 0
        var hi = 0
        while (lo > -8 && pots(lo - 1)) lo--
        while (hi < 8 && pots(hi + 1)) hi++
        if (hi - lo < minSteps) return null
        if (lo + hi == 0) return s
        return AiShot(s.angle + (lo + hi) * 0.5f * step, s.speedFrac, s.side, s.top, s.place, s.cueX, s.cueY, s.pocket)
    }

    /** True if the pot still goes when the hit is [tol] radians off either way. */
    private fun robust(base: World, c: Cand, ang: Float, speed: Float, top: Float, tol: Float): Boolean {
        for (d in floatArrayOf(-tol, tol)) {
            val sim = simulate(base, c.cx, c.cy, ang + d, speed, top)
            if (!sim.balls[c.ball].potted || sim.balls[0].potted) return false
        }
        return true
    }

    /** The chance, 0 to 1, that the pot is made with an aiming error of [sigma] radians: tried a little and well off, either side. */
    private fun potChance(base: World, c: Cand, ang: Float, speed: Float, top: Float, sigma: Float): Float {
        fun goes(d: Float): Boolean {
            val sim = simulate(base, c.cx, c.cy, ang + d, speed, top)
            return sim.balls[c.ball].potted && !sim.balls[0].potted
        }
        var chance = 0.3f
        for (side in floatArrayOf(-1f, 1f)) if (goes(0.7f * sigma * side)) {
            chance += 0.22f
            if (goes(1.5f * sigma * side)) chance += 0.13f
        }
        return chance
    }

    /** One-cushion banks: aim the object ball at the pocket's mirror image in a rail. */
    private fun banks(w: World, cueX: Float, cueY: Float, targets: List<Int>, cue: CueConfig, out: ArrayList<Special>) {
        val cc = Table.CORNER_CUT + R
        for (bi in targets) for (pi in 0 until 6) for (rail in 0..3) {
            val b = w.balls[bi]
            val p = Table.pockets[pi]
            val onRail = when (rail) {
                0 -> pi <= 2
                1 -> pi >= 3
                2 -> pi == 0 || pi == 3
                else -> pi == 2 || pi == 5
            }
            if (onRail) continue
            var mx = p.aimX
            var my = p.aimY
            when (rail) {
                0 -> my = 2f * R - my
                1 -> my = 2f * (Table.H - R) - my
                2 -> mx = 2f * R - mx
                else -> mx = 2f * (Table.W - R) - mx
            }
            val t = when (rail) {
                0 -> (R - b.y) / (my - b.y)
                1 -> (Table.H - R - b.y) / (my - b.y)
                2 -> (R - b.x) / (mx - b.x)
                else -> (Table.W - R - b.x) / (mx - b.x)
            }
            if (!(t > 0.02f && t < 0.98f)) continue
            val kx = b.x + (mx - b.x) * t
            val ky = b.y + (my - b.y) * t
            if (rail <= 1) {
                if (kx < cc || kx > Table.W - cc || abs(kx - Table.W / 2) < Table.SIDE_HALF + R) continue
            } else if (ky < cc || ky > Table.H - cc) continue
            var ox = mx - b.x
            var oy = my - b.y
            val total = sqrt(ox * ox + oy * oy)
            ox /= total
            oy /= total
            val gx = b.x - ox * 2f * R
            val gy = b.y - oy * 2f * R
            if (gx < R || gx > Table.W - R || gy < R || gy > Table.H - R) continue
            var dx = gx - cueX
            var dy = gy - cueY
            val d1 = sqrt(dx * dx + dy * dy)
            if (d1 < 1e-4f) continue
            dx /= d1
            dy /= d1
            val cs = dx * ox + dy * oy
            if (cs < 0.45f) continue
            if (!clear(w, cueX, cueY, gx, gy, bi) || !clear(w, b.x, b.y, kx, ky, bi) || !clear(w, kx, ky, p.aimX, p.aimY, bi)) continue
            val c = Cand(bi, pi, cueX, cueY, 0f, 0f, d1, total * 1.5f, cs)
            val speed = (estimate(c, cue) * 1.15f).coerceIn(0.2f, 1f)
            out += Special(bi, atan2(oy, ox), 0.14f, speed, bi, pi, cs * cs / (0.25f + d1 * total) * 0.5f)
        }
    }

    /** Two-ball combinations: drive one ball into another that sits in front of a pocket. */
    private fun combos(w: World, cueX: Float, cueY: Float, targets: List<Int>, cue: CueConfig, out: ArrayList<Special>, into: List<Int> = targets) {
        for (ai in targets) for (ti in into) for (pi in 0 until 6) {
            if (ai == ti) continue
            val a = w.balls[ai]
            val tb = w.balls[ti]
            val p = Table.pockets[pi]
            var px = p.aimX - tb.x
            var py = p.aimY - tb.y
            val d3 = sqrt(px * px + py * py)
            if (d3 < 1e-4f) continue
            px /= d3
            py /= d3
            if (p.side && abs(py) < 0.5f) continue
            val tx = tb.x - px * 2f * R
            val ty = tb.y - py * 2f * R
            var ax = tx - a.x
            var ay = ty - a.y
            val d2 = sqrt(ax * ax + ay * ay)
            if (d2 < 0.02f || d2 > 0.9f) continue
            ax /= d2
            ay /= d2
            val cosT = ax * px + ay * py
            if (cosT < 0.6f) continue
            val gx = a.x - ax * 2f * R
            val gy = a.y - ay * 2f * R
            if (gx < R || gx > Table.W - R || gy < R || gy > Table.H - R) continue
            var dx = gx - cueX
            var dy = gy - cueY
            val d1 = sqrt(dx * dx + dy * dy)
            if (d1 < 1e-4f) continue
            dx /= d1
            dy /= d1
            val cosA = dx * ax + dy * ay
            if (cosA < 0.6f) continue
            if (!clear(w, cueX, cueY, gx, gy, ai) || !clear(w, a.x, a.y, tx, ty, ai) || !clear(w, tb.x, tb.y, p.aimX, p.aimY, ti)) continue
            val c = Cand(ai, pi, cueX, cueY, 0f, 0f, d1, (d2 + d3) * 1.3f, cosA * cosT)
            val speed = (estimate(c, cue) * 1.1f).coerceIn(0.2f, 1f)
            val score = cosA * cosA * cosT * cosT / (0.25f + d1 * (d2 + d3)) / (1f + d2 * 3f) * 0.6f
            out += Special(ai, atan2(ay, ax), 0.07f, speed, ti, pi, score)
        }
    }

    /**
     * Plays a bank or combination out across a fan of directions, because a real rebound is not a
     * perfect mirror. Returns the middle of the widest run of directions that pot the ball.
     */
    private fun trySpecial(base: World, game: EightBall, cue: CueConfig, sp: Special, speedMul: Float): Pair<AiShot, Float>? {
        val sf = (sp.speedFrac * speedMul).coerceAtMost(1f)
        val n = 17
        val vals = FloatArray(n)
        val angs = FloatArray(n)
        val pockets = IntArray(n)
        val b = base.balls[sp.first]
        val cb = base.balls[0]
        for (k in 0 until n) {
            val d = sp.wantDir + (k - n / 2) / (n / 2f) * sp.span
            angs[k] = atan2(b.y - sin(d) * 2f * R - cb.y, b.x - cos(d) * 2f * R - cb.x)
            val sim = simulate(base, cb.x, cb.y, angs[k], sf * cue.maxSpeed(), 0f)
            pockets[k] = sim.balls[sp.target].pocket
            vals[k] = if (sim.balls[sp.target].potted) evaluate(base, sim, game, sp.target, pockets[k]) else -1f
        }
        var bestStart = -1
        var bestLen = 0
        var k = 0
        while (k < n) {
            if (vals[k] >= 2f) {
                var e = k
                while (e + 1 < n && vals[e + 1] >= 2f) e++
                if (e - k + 1 > bestLen) {
                    bestLen = e - k + 1
                    bestStart = k
                }
                k = e + 1
            } else k++
        }
        if (bestStart < 0) return null
        val mid = bestStart + bestLen / 2
        if (vals[mid] < 2f || bestLen < 2) return null
        // Banks and combinations magnify any error, so only take one with a real margin either side.
        val rough = AiShot(angs[mid], sf, 0f, 0f, false, cb.x, cb.y, pockets[mid])
        val fine = centre(base, cb.x, cb.y, sp.target, pockets[mid], rough, sf * cue.maxSpeed(), 0f, 5) ?: return null
        return fine to vals[mid] + bestLen * 0.04f
    }

    /**
     * The best curve shot on: for the few most promising balls whose way to a pocket is open but
     * which are hidden from the cue ball, tries a raised cue with side at several speeds and aims to
     * either side of the straight line, and keeps an aim from the middle of a run that pots.
     */
    private fun curve(base: World, game: EightBall, cue: CueConfig, legal: List<Int>): Pair<AiShot, Float>? {
        val cb = base.balls[0]
        class Hidden(val ball: Int, val pocket: Int, val ang: Float, val score: Float)
        val hid = ArrayList<Hidden>()
        for (bi in legal) for (pi in 0 until 6) {
            val b = base.balls[bi]
            val p = Table.pockets[pi]
            var ox = p.aimX - b.x
            var oy = p.aimY - b.y
            val d2 = sqrt(ox * ox + oy * oy)
            if (d2 < 1e-4f) continue
            ox /= d2
            oy /= d2
            if (!clear(base, b.x, b.y, p.aimX, p.aimY, bi)) continue
            val gx = b.x - ox * 2f * R
            val gy = b.y - oy * 2f * R
            val d1 = sqrt((gx - cb.x) * (gx - cb.x) + (gy - cb.y) * (gy - cb.y))
            // the bend needs some room to happen in
            if (d1 < 0.4f) continue
            val cut = ((gx - cb.x) * ox + (gy - cb.y) * oy) / d1
            if (cut < 0.55f) continue
            if (clear(base, cb.x, cb.y, gx, gy, bi)) continue
            hid += Hidden(bi, pi, atan2(gy - cb.y, gx - cb.x), cut / (d1 + d2))
        }
        hid.sortByDescending { it.score }
        val n = 20
        var best: Pair<AiShot, Float>? = null
        val vals = FloatArray(n)
        for (h in hid.take(2)) for (elev in floatArrayOf(0.25f, 0.37f)) for (sideSign in intArrayOf(-1, 1)) for (sf in floatArrayOf(0.25f, 0.35f, 0.47f, 0.62f)) for (dir in intArrayOf(-1, 1)) {
            val side = sideSign * cue.maxOffset() * 0.9f
            for (k in 0 until n) {
                val sim = simulate(base, cb.x, cb.y, h.ang + dir * (k + 1) * 0.01f, sf * cue.maxSpeed(), 0f, side, elev)
                val t = sim.balls[h.ball]
                vals[k] = if (t.potted && t.pocket == h.pocket && sim.log.firstHit == h.ball) evaluate(base, sim, game, h.ball, h.pocket) else -1f
            }
            var k = 0
            while (k < n) {
                if (vals[k] < 2f) {
                    k++
                    continue
                }
                var e = k
                while (e + 1 < n && vals[e + 1] >= 2f) e++
                val coarse = vals[(k + e) / 2] + 0.1f
                if (best == null || coarse > best!!.second) {
                    // Look closely across the aims that went: the shot is on only if a fair spread of
                    // them pot, and it is played down the middle of that spread.
                    val lo = h.ang + dir * k * 0.01f
                    val m = (e - k + 2) * 5 + 1
                    var runStart = -1
                    var runLen = 0
                    var cur = -1
                    var midVal = 0f
                    val fine = FloatArray(m)
                    for (j in 0 until m) {
                        val sim = simulate(base, cb.x, cb.y, lo + dir * j * 0.002f, sf * cue.maxSpeed(), 0f, side, elev)
                        val t = sim.balls[h.ball]
                        fine[j] = if (t.potted && t.pocket == h.pocket && sim.log.firstHit == h.ball) evaluate(base, sim, game, h.ball, h.pocket) else -1f
                        if (fine[j] >= 2f) {
                            if (cur < 0) cur = j
                            if (j - cur + 1 > runLen) {
                                runLen = j - cur + 1
                                runStart = cur
                            }
                        } else cur = -1
                    }
                    if (runLen >= 4) {
                        val mid = runStart + runLen / 2
                        midVal = fine[mid] + min(0.3f, runLen * 0.02f)
                        if (best == null || midVal > best!!.second) {
                            best = AiShot(lo + dir * mid * 0.002f, sf, side, 0f, false, cb.x, cb.y, h.pocket, elev) to midVal
                        }
                    }
                }
                k = e + 1
            }
        }
        return best
    }

    // ---- snooker, thought through ----

    /** A shot being weighed by [lookAhead]: [ev] is what it is worth in points, [worth] as in [AiShot]. */
    private class Plan(val s: AiShot, val ball: Int, val pocket: Int, val kind: Int, var ev: Float, val cand: Cand?, var worth: Float = 0f)

    /**
     * How the strongest players choose a snooker shot. Every pot that is on is played out at several
     * paces and spins; the likeliest lines again with side and finer spins. The best of those, and the
     * best safeties when no pot stands out, are then each played several times over with the small
     * errors this player makes, and what is left every time is weighed: the next pot if the ball went,
     * the other player's chance if it did not. The shot worth most on average is taken.
     */
    private fun lookAhead(base: World, game: EightBall, cue: CueConfig, prof: AiProfile, legal: List<Int>, cands: List<Cand>, sigma: Float): Plan? {
        val arm = 1f + (prof.powerMul - 1f) * 0.25f
        val mo = cue.maxOffset()
        val lose = 5f + prof.caution * 5f
        val plans = ArrayList<Plan>()
        // a slow phone looks at fewer shots, and never thinks its way through the shot clock
        val t0 = System.nanoTime()
        fun late(seconds: Float) = System.nanoTime() - t0 > seconds * 1e9f
        fun tryPot(c: Cand, pm: Float, tf: Float, sf: Float): Plan? {
            if (late(3f)) return null
            val p = (pace(c, cue) * pm * arm).coerceIn(0.1f, 1f)
            val speed = p * cue.maxSpeed()
            val ang = refine(base, c, speed, tf * mo, sf * mo)
            val sim = simulate(base, c.cx, c.cy, ang, speed, tf * mo, sf * mo)
            if (!sim.balls[c.ball].potted || sim.balls[c.ball].pocket != c.pocket || sim.balls[0].potted) return null
            val chance = makes(base, c, sigma)
            // a plain, unhurried shot is preferred when there is nothing in it
            val fuss = 0.15f * abs(tf) + 0.4f * abs(sf) + 0.8f * (pm - PACES[0])
            val ev = chance * outcome(base, sim, game, sigma, lose, false) - (1f - chance) * lose - fuss
            return Plan(AiShot(ang, p, sf * mo, tf * mo, game.ballInHand, c.cx, c.cy, c.pocket), c.ball, c.pocket, 0, ev, c)
        }
        val likely = cands.sortedByDescending { c ->
            val m = makes(base, c, sigma)
            m * ((if (c.ball >= 16 && !game.freeBall) c.ball - 14f else 1f) + RUN) - (1f - m) * lose
        }.take(7)
        val jobs = ArrayList<() -> Plan?>()
        for (c in likely) for (pm in PACES) for (tf in floatArrayOf(0f, 0.7f, -0.7f)) jobs += { tryPot(c, pm, tf, 0f) }
        plans += together(jobs).filterNotNull()
        jobs.clear()
        // the lines that promise most, looked at more closely
        val lines = plans.sortedByDescending { it.ev }.mapNotNull { it.cand }.distinct().take(3)
        for (c in lines) for (pm in PACES) {
            jobs += { tryPot(c, pm, 0.35f, 0f) }
            jobs += { tryPot(c, pm, -0.35f, 0f) }
            for (sf in floatArrayOf(-0.45f, 0.45f)) for (tf in floatArrayOf(0f, 0.45f, -0.45f)) jobs += { tryPot(c, pm, tf, sf) }
        }
        plans += together(jobs).filterNotNull()
        val finals = plans.sortedByDescending { it.ev }.take(8).mapIndexed { k, pl -> {
            val c = pl.cand!!
            if (k > 0 && late(4.5f)) null else {
            val s = centre(base, c.cx, c.cy, c.ball, c.pocket, pl.s, pl.s.speedFrac * cue.maxSpeed(), pl.s.top, 0) ?: pl.s
            Plan(s, c.ball, c.pocket, 0, average(base, game, cue, prof, s, sigma, lose, false), c, 2f)
            }
        } }
        var best: Plan? = together(finals).filterNotNull().maxByOrNull { it.ev }
        if (best != null && best.ev > 1.5f) return best
        // no pot that stands out: the safeties, judged the same way
        if (game.ballInHand && base.balls[0].potted) return best
        val cb = base.balls[0]
        if (game.touching(base).any { it in legal }) return best
        val safe = ArrayList<Plan>()
        fun trySafe(ang: Float, p: Float): Plan {
            val sim = simulate(base, cb.x, cb.y, ang, p * cue.maxSpeed(), 0f)
            val s = AiShot(ang, p, 0f, 0f, game.ballInHand, cb.x, cb.y, 0)
            return Plan(s, -1, -1, 0, outcome(base, sim, game, sigma, lose, true), null, evaluate(base, sim, game, -1, -1))
        }
        jobs.clear()
        for (ang in directLines(base, cb.x, cb.y, legal, sigma * 2f)) for (p in SAFE_PACES) jobs += { trySafe(ang, p) }
        safe += together(jobs).filterNotNull()
        if (safe.isEmpty()) {
            // Snookered: a way round off the cushions is looked for in every direction, then closely either
            // side of the ones that came off, so that the middle of a wide one is found.
            val step = 6.2831855f / 120
            for (k in 0 until 120) for (p in ESCAPE_PACES) jobs += { if (late(3.5f)) null else trySafe(k * step, p) }
            safe += together(jobs).filterNotNull()
            jobs.clear()
            for (pl in safe.sortedByDescending { it.ev }.take(8)) for (d in floatArrayOf(-0.5f, -0.25f, 0.25f, 0.5f)) jobs += { if (late(4.5f)) null else trySafe(pl.s.angle + d * step, pl.s.speedFrac) }
            safe += together(jobs).filterNotNull()
        }
        jobs.clear()
        safe.sortedByDescending { it.ev }.take(14).forEachIndexed { k, pl ->
            jobs += {
                if (k > 0 && late(6f)) null else {
                    pl.ev = average(base, game, cue, prof, pl.s, sigma, lose, true)
                    pl.worth = min(pl.worth, 0.9f)
                    pl
                }
            }
        }
        for (pl in together(jobs)) if (pl != null && (best == null || pl.ev > best.ev)) best = pl
        return best
    }

    /** Threads for [lookAhead], leaving some of the phone's cores to the screen. */
    private val minds = min(4, Runtime.getRuntime().availableProcessors() - 2)
    private val pool by lazy {
        java.util.concurrent.Executors.newFixedThreadPool(minds) { r -> Thread(r, "think").also { it.isDaemon = true } }
    }

    /** Does the [jobs] side by side and returns what they gave, in their order, so the choice is the same as if they were done one by one. */
    private fun together(jobs: List<() -> Plan?>): List<Plan?> {
        if (minds < 2 || jobs.size < 2) return jobs.map { it() }
        val max = chasing.get()
        return pool.invokeAll(jobs.map { job -> java.util.concurrent.Callable { chasing.set(max); job() } }).map { it.get() }
    }

    private val PACES = floatArrayOf(1.05f, 1.2f, 1.42f)

    /** The pace that rolls a ball in, as a share of the cue's top speed: it loses two sevenths of its speed before it rolls. */
    private fun pace(c: Cand, cue: CueConfig): Float {
        val a = Phys.muRoll * Phys.G
        val ball = sqrt(2f * a * c.d2 + 0.16f) * 1.4f
        val hit = ball / c.cos / ((1f + Phys.E_BALL) * 0.5f)
        return sqrt(hit * hit + 2f * a * c.d1 * 2.2f) / cue.maxSpeed()
    }
    private val ESCAPE_PACES = floatArrayOf(0.25f, 0.4f, 0.6f)
    private val SAFE_PACES = floatArrayOf(0.14f, 0.2f, 0.27f, 0.35f, 0.45f)

    /** What a break is worth beyond the ball being played, in points, to a player who runs them. */
    private const val RUN = 9f

    /** Where eight equal shares of a player's errors fall, in standard deviations: for the aim, the pace and the spin. */
    private val OFF_AIM = floatArrayOf(-1.53f, -0.89f, -0.49f, -0.16f, 0.16f, 0.49f, 0.89f, 1.53f)
    private val OFF_PACE = floatArrayOf(0.49f, -1.2f, 1.2f, -0.16f, 0.89f, -0.49f, 0.16f, -0.89f)
    private val OFF_SPIN = floatArrayOf(-0.5f, 0.5f, 0.9f, -0.9f, 0.2f, 1.1f, -1.1f, -0.2f)

    /** What the shot [s] is worth when it is played as this player really plays it: the mean over a spread of small errors. */
    private fun average(base: World, game: EightBall, cue: CueConfig, prof: AiProfile, s: AiShot, sigma: Float, lose: Float, safety: Boolean): Float {
        // the same touch as in [touched]
        val k = ((prof.noiseDeg - 0.1f) / 0.65f).coerceIn(0f, 1f)
        val sv = 0.02f + 0.04f * k
        val ss = 0.05f + 0.07f * k
        var sum = 0f
        for (i in OFF_AIM.indices) {
            val top = s.top + (abs(s.top) * ss + 0.012f * cue.maxOffset()) * OFF_SPIN[i]
            val sim = simulate(base, s.cueX, s.cueY, s.angle + OFF_AIM[i] * sigma, s.speedFrac * (1f + OFF_PACE[i] * sv) * cue.maxSpeed(), top, s.side)
            sum += outcome(base, sim, game, sigma, lose, safety)
        }
        return sum / OFF_AIM.size
    }

    /** What a played-out shot leaves the shooter with, in points: what it scored or cost, and who is on what next. */
    private fun outcome(base: World, sim: World, game: EightBall, sigma: Float, lose: Float, safety: Boolean): Float {
        val j = game.judge(base, sim)
        if (j[1] > 0) return -j[1] - if (sim.balls[0].potted) 5f else max(0f, chances(sim, game.onNext(sim), sigma, lose, false))
        if (j[0] == 0) return -chances(sim, game.onNext(sim), sigma, lose, false)
        // a ball that drops off a safety is a fluke: nobody plays for it
        if (safety) return 0f
        val max = chasing.get()
        val spoiled = max && game.colourOn && sim.log.potted.any { it in 16..20 }
        val redDown = !game.colourOn && game.redsLeft(base) > 0
        val on = if (redDown) (if (max) listOf(21) else (16..21).filter { !sim.balls[it].potted }) else game.onNext(sim)
        return j[0] + chances(sim, on, sigma, lose, redDown) - if (spoiled) 12f else 0f
    }

    /** What the table is worth to a player about to shoot at one of [on]: their best pot, a second one to fall back on, or a safety. */
    private fun chances(w: World, on: List<Int>, sigma: Float, lose: Float, colour: Boolean): Float {
        val cb = w.balls[0]
        if (on.isEmpty()) return 0f
        val list = ArrayList<Cand>()
        collect(w, cb.x, cb.y, on, list, -1)
        var a = -100f
        var b = -100f
        for (c in list) {
            val m = makes(w, c, sigma)
            val v = m * ((if (colour || c.ball >= 16) c.ball - 14f else 1f) + RUN) - (1f - m) * lose
            if (v > a) { b = a; a = v } else if (v > b) b = v
        }
        // no pot worth going for: a safety, or worse if there is nothing on in sight
        val rest = if (on.any { clear(w, cb.x, cb.y, w.balls[it].x, w.balls[it].y, it) }) -0.5f else -3.5f
        return if (a <= rest) rest else a + 0.15f * max(0f, b)
    }

    /** The chance that a pot is made with an aiming error of [sigma] radians, from its distances and its angle. */
    private fun makes(w: World, c: Cand, sigma: Float): Float {
        val p = Table.pockets[c.pocket]
        val b = w.balls[c.ball]
        // a middle pocket closes up as the ball comes at it from along the cushion
        val room = R * if (p.side) max(0.15f, 1.8f * abs(p.aimY - b.y) / max(1e-3f, c.d2) - 0.65f) else 1f
        // the error grows over the way to the ball, and again, many times over, from there to the pocket
        val off = sigma * c.d1 / (2f * R * c.cos) * c.d2
        if (off < 1e-5f) return 0.99f
        val x = room / (off * 1.4142f)
        return min(0.99f, kotlin.math.tanh(1.2f * x))
    }

    private fun shot(c: Cand, angle: Float, p: Float, top: Float, place: Boolean) =
        AiShot(angle, p, 0f, top, place, c.cx, c.cy, c.pocket)

    /**
     * Corrects the ghost-ball aim for throw: plays the hit, compares the direction the object ball
     * really leaves in with the line to the pocket, and re-aims by the difference.
     */
    private fun refine(base: World, c: Cand, speed: Float, top: Float, side: Float = 0f): Float {
        val b = base.balls[c.ball]
        val p = Table.pockets[c.pocket]
        val want = atan2(p.aimY - b.y, p.aimX - b.x)
        var aimDir = want
        var ang = c.angle
        repeat(2) {
            val sim = base.copy()
            val cue = sim.balls[0]
            cue.potted = false
            cue.x = c.cx
            cue.y = c.cy
            sim.strike(ang, speed, side, top)
            var t = 0
            while (sim.log.firstHit < 0 && t++ < 900 && cue.active && !cue.potted) sim.step(Phys.TICK)
            if (sim.log.firstHit != c.ball) return ang
            var err = want - atan2(sim.log.hitNy, sim.log.hitNx)
            while (err > 3.1415927f) err -= 6.2831855f
            while (err < -3.1415927f) err += 6.2831855f
            aimDir += err
            ang = atan2(b.y - sin(aimDir) * 2f * R - c.cy, b.x - cos(aimDir) * 2f * R - c.cx)
        }
        return ang
    }

    private fun breakShot(base: World, prof: AiProfile, rng: Random): AiShot {
        val level = prof.depth
        val cx = Table.HEAD_X - 0.12f
        val cy = Table.H / 2 + (rng.nextFloat() - 0.5f) * 0.3f
        var apex = base.balls[1]
        for (b in base.balls) if (b.id != 0 && !b.potted && b.x < apex.x) apex = b
        val ang = atan2(apex.y - cy, apex.x - cx) + gaussian(rng) * 0.004f * (3 - level)
        return AiShot(ang, prof.breakPower, 0f, 0.15f, true, cx, cy, -1)
    }

    /**
     * The snooker break as it is really played: from one side of the D, a thin clip off a corner red
     * of the pack's back row at a modest pace, so that only a few reds come away and the cue ball
     * runs off the cushions back up the table to baulk. The clips are played out and the one that
     * leaves the other player least, with the cue ball nearest baulk, is taken.
     */
    private fun snookerBreak(base: World, game: EightBall, cue: CueConfig, prof: AiProfile, rng: Random): AiShot {
        val cy = Table.H / 2
        // the back row of the pack is the reds furthest up the table; its two ends are the corners
        val reds = (1..15).filter { !base.balls[it].potted }
        if (reds.isEmpty()) return breakShot(base, prof, rng)
        val backX = reds.maxOf { base.balls[it].x }
        val row = reds.filter { base.balls[it].x > backX - R }
        val corners = listOf(row.minBy { base.balls[it].y }, row.maxBy { base.balls[it].y })
        val cx = Table.HEAD_X - 0.01f
        // the player's own error on the clip, for judging how a break holds up when it is slightly off
        // the break is the shot a player has practised most: a top player's is grooved
        val sigma = breakSigma(prof)
        val tried = ArrayList<Pair<AiShot, Float>>()
        // As the professionals break off: from between the brown and the yellow, close to the brown. The cue
        // ball takes the outside edge of the last red on that side, off the top cushion and round both side
        // cushions, back down to baulk.
        val yellow = base.balls[16]
        val yellowSide = if (yellow.potted || yellow.y >= cy) 1f else -1f
        for (side in floatArrayOf(yellowSide)) for (spot in floatArrayOf(0.15f, 0.25f, 0.35f, 0.45f)) for (f in floatArrayOf(0.76f, 0.82f, 0.88f, 0.94f)) {
            val y0 = cy + side * Table.D_R * spot
            if (!game.canPlace(base, cx, y0)) continue
            val cueY = y0
            val t = if (side < 0) corners[0] else corners[1]
            val sign = side
            val b = base.balls[t]
            val dx = b.x - cx
            val dy = b.y - cueY
            val d = sqrt(dx * dx + dy * dy)
            // a line passing f x (2R) from the red's centre: the cue ball takes the thinnest of edges off it
            val ang = atan2(dy, dx) + sign * asinSafe(f * 2f * R / d)
            for (pace in floatArrayOf(0.4f, 0.46f, 0.52f, 0.58f, 0.64f, 0.7f)) for (sp in floatArrayOf(0.3f, 0.55f, 0.8f)) {
                // running side, to swing the cue ball round off the far cushions
                val sideSpin = -sign * sp * cue.maxOffset()
                val sim = simulate(base, cx, cueY, ang, pace * cue.maxSpeed(), BREAK_TOP, sideSpin)
                if (sim.log.firstHit !in 1..15) continue
                tried += AiShot(ang, pace, sideSpin, BREAK_TOP, true, cx, cueY, -1) to breakValue(base, sim, game)
            }
        }
        // Where the cue ball stops on the way back is a matter of pace: the best lines are tried again a
        // little softer and firmer, to find the weight that leaves it behind a baulk colour.
        for ((sh, _) in tried.sortedByDescending { it.second }.take(8)) for (dp in floatArrayOf(-0.02f, -0.01f, 0.01f, 0.02f)) {
            val pace = (sh.speedFrac + dp).coerceIn(0.38f, 0.7f)
            val sim = simulate(base, sh.cueX, sh.cueY, sh.angle, pace * cue.maxSpeed(), BREAK_TOP, sh.side)
            if (sim.log.firstHit !in 1..15) continue
            tried += AiShot(sh.angle, pace, sh.side, BREAK_TOP, true, sh.cueX, sh.cueY, -1) to breakValue(base, sim, game)
        }
        // The best few are played again slightly off, as the player's arm will really deliver them, and
        // the one that leaves the least on average is taken: a break that only works when perfect is no good.
        var best: AiShot? = null
        var bestV = -100f
        for ((sh, v0) in tried.sortedByDescending { it.second }.take(12)) {
            var sum = v0
            for (k in BREAK_OFF) {
                val sim = simulate(base, sh.cueX, sh.cueY, sh.angle + k * sigma, sh.speedFrac * cue.maxSpeed(), BREAK_TOP, sh.side)
                sum += if (sim.log.firstHit !in 1..15) -5f else breakValue(base, sim, game)
            }
            val mean = sum / (BREAK_OFF.size + 1)
            if (mean > bestV) { bestV = mean; best = sh }
        }
        val s = best ?: return AiShot(atan2(base.balls[corners[0]].y - cy, base.balls[corners[0]].x - cx), 0.45f, 0f, 0f, true, cx, cy, -1)
        // a thin clip over three metres: the smallest error changes where the cue ball comes to rest,
        // so the snooker is often only half on, or missed
        val err = gaussian(rng).coerceIn(-2f, 2f) * sigma
        return AiShot(s.angle + err, s.speedFrac, s.side, s.top, true, s.cueX, s.cueY, -1)
    }

    /** The break-off is struck just below the middle of the cue ball. */
    private const val BREAK_TOP = -0.1f

    /** For measuring only: replaces the break-off error when set. */
    internal var breakSigmaForTest: Float? = null

    /**
     * The error on the break-off, in radians. A snooker off the break hangs on the thinnest of contacts,
     * and the best players have grooved it: their error shrinks with their everyday aim, to under a third for the very best.
     */
    private fun breakSigma(prof: AiProfile): Float {
        breakSigmaForTest?.let { return it }
        val grooved = (prof.noiseDeg / 0.29f).coerceIn(0.25f, 1f)
        return 0.0008f * (3 - prof.depth) * grooved
    }

    /** How far off, in the player's own error, a break is tried again to see that it still works. */
    private val BREAK_OFF = floatArrayOf(-1.8f, -1.1f, -0.5f, 0.5f, 1.1f, 1.8f)

    private fun asinSafe(x: Float): Float = kotlin.math.asin(x.coerceIn(-1f, 1f).toDouble()).toFloat()

    /** The lines that strike a ball in [legal] with nothing in the way, from nearly full to thin, for the nearest five. [miss] is the player's largest aiming error. */
    private fun directLines(w: World, cx: Float, cy: Float, legal: List<Int>, miss: Float): List<Float> {
        val out = ArrayList<Float>()
        var balls = 0
        for (id in legal.sortedBy { hypot(w.balls[it].x - cx, w.balls[it].y - cy) }) {
            val b = w.balls[id]
            val d = hypot(b.x - cx, b.y - cy)
            if (d < 2f * R) continue
            val to = atan2(b.y - cy, b.x - cx)
            val before = out.size
            for (f in SAFE_CUT) {
                val off = asinSafe(f * 2f * R / d)
                // where the cue ball is when it meets the ball
                val run = d * cos(off) - 2f * R * sqrt(1f - f * f)
                val gx = cx + cos(to + off) * run
                val gy = cy + sin(to + off) * run
                // beside a ball on the cushion there is no room: the cue ball would meet the cushion first
                if (gx < R || gx > Table.W - R || gy < R || gy > Table.H - R) continue
                // too thin for this player to be sure of hitting from here
                if ((1f - abs(f)) * 2f * R < d * miss) continue
                if (clear(w, cx, cy, gx, gy, id)) out += to + off
            }
            if (out.size > before && ++balls == 5) break
        }
        return out
    }

    /** Players line up a snooker shot with more care: their aiming error there, as a share of the usual one. */
    private const val SNOOKER_AIM = 0.5f

    /** How far off centre a safety strikes the ball on, as a share of the widest contact. */
    private val SAFE_CUT = floatArrayOf(-0.92f, -0.8f, -0.6f, -0.3f, 0.3f, 0.6f, 0.8f, 0.92f)

    /** What a safety gives away: balls on in plain view, and the cue ball left close to one. 0 for a full snooker. */
    private fun exposed(sim: World, game: EightBall): Float {
        val cb = sim.balls[0]
        if (cb.potted) return 0f
        val on = game.onNext(sim)
        var seen = 0
        var near = 1.5f
        for (i in on) {
            val b = sim.balls[i]
            if (!clear(sim, cb.x, cb.y, b.x, b.y, i)) continue
            seen++
            near = min(near, hypot(b.x - cb.x, b.y - cb.y))
        }
        return if (seen == 0) 0f else 0.1f + 0.3f * seen / on.size + 0.4f * (1f - near / 1.5f)
    }

    /** Last resort: roll at the nearest legal ball. */
    private fun nearestBall(base: World, game: EightBall, legal: List<Int>): AiShot {
        val cb = base.balls[0]
        if (game.ballInHand && cb.potted) game.placeCueDefault(base)
        var near = -1
        var nd = Float.MAX_VALUE
        // in snooker, one that can be reached, if there is any, and at a gentle pace
        val open = if (game.snooker) legal.filter { clear(base, cb.x, cb.y, base.balls[it].x, base.balls[it].y, it) } else legal
        for (i in open.ifEmpty { legal }) {
            val b = base.balls[i]
            val d = (b.x - cb.x) * (b.x - cb.x) + (b.y - cb.y) * (b.y - cb.y)
            if (d < nd) {
                nd = d
                near = i
            }
        }
        if (near < 0) return AiShot(0f, 0.4f, 0f, 0f, game.ballInHand, cb.x, cb.y, -1)
        val b = base.balls[near]
        return AiShot(atan2(b.y - cb.y, b.x - cb.x), if (game.snooker) 0.28f else 0.5f, 0f, 0f, game.ballInHand, cb.x, cb.y, 0)
    }

    private fun firstEightPocket(sim: World): Int = if (sim.balls[8].potted) sim.balls[8].pocket else -1

    /** Adds every direct pot of the [targets] from a cue ball at (cueX, cueY). */
    private fun collect(w: World, cueX: Float, cueY: Float, targets: List<Int>, out: ArrayList<Cand>, onlyPocket: Int) {
        for (bi in targets) for (pi in 0 until 6) {
            if (onlyPocket >= 0 && pi != onlyPocket) continue
            val b = w.balls[bi]
            val p = Table.pockets[pi]
            // a ball already in the mouth of the pocket is aimed at the hole itself
            val hanging = Table.snooker && hypot(p.hx - b.x, p.hy - b.y) < p.hr + 1.5f * R
            var ox = (if (hanging) p.hx else p.aimX) - b.x
            var oy = (if (hanging) p.hy else p.aimY) - b.y
            val d2 = sqrt(ox * ox + oy * oy)
            if (d2 < 1e-4f) continue
            ox /= d2
            oy /= d2
            if (p.side && abs(oy) < 0.5f) continue
            val gx = b.x - ox * 2f * R
            val gy = b.y - oy * 2f * R
            if (gx < R || gx > Table.W - R || gy < R || gy > Table.H - R) continue
            var dx = gx - cueX
            var dy = gy - cueY
            val d1 = sqrt(dx * dx + dy * dy)
            if (d1 < 1e-4f) continue
            dx /= d1
            dy /= d1
            val cs = dx * ox + dy * oy
            if (cs < 0.3f) continue
            if (!clear(w, cueX, cueY, gx, gy, bi)) continue
            if (!hanging && !clear(w, b.x, b.y, p.aimX, p.aimY, bi)) continue
            val score = cs * cs / (0.25f + d1 * d2) * (if (p.side) abs(oy) else 1f)
            out += Cand(bi, pi, cueX, cueY, atan2(dy, dx), score, d1, d2, cs)
        }
    }

    /** True if a ball can travel the segment without touching any ball other than the cue ball and [ignore]. */
    private fun clear(w: World, x1: Float, y1: Float, x2: Float, y2: Float, ignore: Int): Boolean {
        val ex = x2 - x1
        val ey = y2 - y1
        val len2 = ex * ex + ey * ey
        val lim = 2f * R * 0.99f
        for (i in 1 until BALLS) {
            if (i == ignore) continue
            val b = w.balls[i]
            if (b.potted) continue
            val t = if (len2 < 1e-9f) 0f else (((b.x - x1) * ex + (b.y - y1) * ey) / len2).coerceIn(0f, 1f)
            val nx = b.x - (x1 + ex * t)
            val ny = b.y - (y1 + ey * t)
            if (nx * nx + ny * ny < lim * lim) return false
        }
        return true
    }

    /** Speed, as a fraction of the cue's maximum, that carries the object ball to the pocket with some pace to spare. */
    private fun estimate(c: Cand, cue: CueConfig, snooker: Boolean = false): Float {
        val a = Phys.muRoll * Phys.G
        // in snooker the ball is rolled in, just reaching the pocket with a little to spare
        val vOb = if (snooker) sqrt(2f * a * c.d2) * 1.12f + 0.3f else sqrt(2f * a * c.d2) * 1.25f + 0.9f
        val vCue = vOb / c.cos / ((1f + Phys.E_BALL) * 0.5f)
        val v = sqrt(vCue * vCue + 2f * a * c.d1 * 2.2f)
        return v / cue.maxSpeed()
    }

    private fun simulate(base: World, cx: Float, cy: Float, angle: Float, speed: Float, top: Float, side: Float = 0f, elev: Float = 0f): World {
        val sim = base.copy()
        val c = sim.balls[0]
        c.potted = false
        c.x = cx
        c.y = cy
        sim.strike(angle, speed, side, top, elev)
        var t = 0f
        while (t < 25f) {
            sim.step(Phys.TICK)
            t += Phys.TICK
            if (!sim.moving()) break
        }
        return sim
    }

    /** Scores a played-out shot from the shooter's side; fouls are negative, pots positive. */
    private fun evaluate(base: World, sim: World, game: EightBall, target: Int, pocket: Int): Float {
        val log = sim.log
        if (game.snooker) return evaluateSnooker(base, sim, game, target, pocket)
        val nine = game.nine
        // in 8-ball the 8 down early or on a foul loses; in 9-ball the 9 on a foul only comes back up
        val eightIn = !nine && 8 in log.potted
        val nineIn = nine && 9 in log.potted
        if (eightIn && !game.onEight(base)) return -10f
        if (sim.balls[0].potted) return if (eightIn) -10f else if (nineIn) -6f else -5f
        if (log.firstHit < 0 || !game.isLegalTarget(base, log.firstHit)) return if (eightIn) -10f else if (nineIn) -5f else -4f
        if (nineIn) return 10f
        if (eightIn) return if (!game.callPocket || pocket < 0 || sim.balls[8].pocket == pocket) 10f else -10f
        // in 9-ball anything that drops off a good hit is the shooter's own
        val own = log.potted.filter { it != 0 && (nine || game.isLegalTarget(base, it)) && (!game.callAll || sim.balls[it].pocket == pocket) }
        if (own.isEmpty()) {
            if (!log.railAfterContact && log.potted.isEmpty()) return -3f
            // A legal miss is a safety: the less the other player is left to shoot at, the better.
            val og = game.groups[1 - game.current]
            var theirs = if (nine) listOf(game.lowest(sim)).filter { it > 0 } else (1..15).filter { !sim.balls[it].potted && (if (og == null) it != 8 else game.groupOf(it) == og) }
            if (theirs.isEmpty()) theirs = listOf(8)
            val reply = ArrayList<Cand>()
            collect(sim, sim.balls[0].x, sim.balls[0].y, theirs, reply, -1)
            var bestReply = 0f
            for (r in reply) if (r.score > bestReply) bestReply = r.score
            return -0.5f - min(1f, bestReply * 0.3f) - (if (log.potted.isEmpty()) 0f else 0.3f)
        }
        var v = 2f
        if (target >= 0 && sim.balls[target].potted && sim.balls[target].pocket == pocket) v += 0.5f
        // Position: how good is the best next shot from where the cue ball stopped?
        val g = game.groups[game.current] ?: game.groupOf(own[0])
        val left = if (nine) listOf(game.lowest(sim)).filter { it > 0 } else (1..15).filter { !sim.balls[it].potted && game.groupOf(it) == g }
        val next = ArrayList<Cand>()
        collect(sim, sim.balls[0].x, sim.balls[0].y, left.ifEmpty { listOf(8) }, next, -1)
        var bestNext = 0f
        for (n in next) if (n.score > bestNext) bestNext = n.score
        return v + min(1.5f, bestNext * 0.4f)
    }

    /** Snooker: points scored count, a foul costs its penalty, and the cue ball should finish on the next ball. */
    private fun evaluateSnooker(base: World, sim: World, game: EightBall, target: Int, pocket: Int): Float {
        val (pts, pen) = game.judge(base, sim).let { it[0] to it[1] }
        if (pen > 0) return -3f - pen * 0.35f
        val cb = sim.balls[0]
        if (pts == 0) {
            // a safety: the less the other player can see of what they are on, the better
            val reply = ArrayList<Cand>()
            collect(sim, cb.x, cb.y, game.onNext(sim), reply, -1)
            var bestReply = 0f
            for (r in reply) if (r.score > bestReply) bestReply = r.score
            return -0.5f - min(1f, bestReply * 0.3f)
        }
        // the points count: a black is worth a good deal more than a yellow
        var v = 2f + pts * if (game.colourOn) 0.6f else 0.25f
        val max = chasing.get()
        // on for a 147, a colour other than the black ends it
        if (max && game.colourOn && sim.log.potted.any { it in 16..20 }) v -= 3f
        if (target >= 0 && sim.balls[target].potted && sim.balls[target].pocket == pocket) v += 0.3f
        // what is on next for the same player: a colour after a red, then a red (or the next colour)
        // a red, or a free ball in its place
        val redDown = !game.colourOn && game.redsLeft(base) > 0
        val nextOn = if (redDown) (16..21).filter { !sim.balls[it].potted } else game.onNext(sim)
        val next = ArrayList<Cand>()
        collect(sim, cb.x, cb.y, nextOn, next, -1)
        var bestNext = 0f
        for (n in next) {
            // after a red, position on the black is what a break is built on, then the pink
            val worth = if (redDown && n.ball >= 16) (if (max) MAX_WORTH else COLOUR_WORTH)[n.ball - 16] else 1f
            if (n.score * worth > bestNext) bestNext = n.score * worth
        }
        return v + min(2f, bestNext * 0.4f)
    }

    /**
     * Whether a 147 is on and the player is going for it: a top player whose visit opened the frame
     * and has taken the black with every red so far, with at least two reds and blacks behind them,
     * so that they are confident. While it holds only the black is taken after a red, and each red is
     * played for position on it; once the black is not on, the maximum is gone.
     */
    private fun goingForMaximum(base: World, game: EightBall, prof: AiProfile): Boolean {
        if (!game.snooker || prof.depth < 2 || prof.noiseDeg > 0.2f) return false
        val me = game.current.coerceIn(0, 1)
        if (game.scores[me] != game.breakPts || game.scores[1 - me] != 0) return false
        val redsDown = (1..15).count { base.balls[it].potted }
        if (redsDown >= 15 && !game.colourOn) return false
        // reds and blacks only: 8 a pair, the last red still waiting for its black when a colour is on
        val want = if (game.colourOn) redsDown * 8 - 7 else redsDown * 8
        return game.breakPts == want && redsDown >= 2 && !base.balls[21].potted
    }

    /** Set by [think] for the shot being worked out: the player is on for a maximum. */
    private val chasing = ThreadLocal.withInitial { false }

    /** What position on each colour is worth after a red, yellow to black. */
    private val COLOUR_WORTH = floatArrayOf(0.55f, 0.6f, 0.7f, 0.9f, 1.3f, 1.7f)

    /** ...and while a maximum is on: the black, or nothing much. */
    private val MAX_WORTH = floatArrayOf(0.2f, 0.2f, 0.2f, 0.3f, 0.5f, 2.6f)

    /**
     * What a snooker break leaves. A foul costs; otherwise the cue ball back on the baulk cushion is the
     * aim, with the pack kept tight and the other player left only a long red, or none at all; tucked in
     * behind a baulk colour is the bonus on top.
     */
    private fun breakValue(base: World, sim: World, game: EightBall): Float {
        val (pts, pen) = game.judge(base, sim).let { it[0] to it[1] }
        if (pen > 0) return -4f - pen * 0.35f
        val cb = sim.balls[0]
        val reply = ArrayList<Cand>()
        collect(sim, cb.x, cb.y, (1..15).filter { !sim.balls[it].potted }, reply, -1)
        var easiest = 0f
        for (r in reply) if (r.score > easiest) easiest = r.score
        // The baulk cushion is worth most: there the other player cannot get down on the cue ball to
        // screw or stun it. Past the baulk line it is out in the open.
        val home = (1f - cb.x / Table.HEAD_X).coerceIn(-1.5f, 1f) * 2f +
            (1f - (cb.x - R) / ON_CUSHION).coerceIn(0f, 1f) * 2.5f
        // a red or two always comes off the pack; more than that and the other player has a free choice
        var loose = 0
        for (i in 1..15) {
            val a = base.balls[i]
            val b = sim.balls[i]
            if (!a.potted && !b.potted && hypot(b.x - a.x, b.y - a.y) > 4f * R) loose++
        }
        // a red down on the break is a turn at the table, but the reply is what matters if it is missed
        return (if (pts > 0) 0.8f else 0f) + home - max(0, loose - 2) * 0.3f - min(3f, easiest) * 1.3f +
            snookered(sim) * (0.3f + 0.5f * (1f - (cb.x - R) / ON_CUSHION).coerceIn(0f, 1f))
    }

    /** How close to the baulk cushion counts as on it, for a break-off. */
    private const val ON_CUSHION = 0.2f

    /**
     * How well a break shot snookers the other player: the fewer reds the cue ball can see where it
     * stopped, the better, best of all tucked in behind the yellow, brown or green near baulk.
     */
    private fun snookered(sim: World): Float {
        val cb = sim.balls[0]
        if (cb.potted) return 0f
        val reds = (1..15).filter { !sim.balls[it].potted }
        if (reds.isEmpty()) return 0f
        // a red counts as seen if any part of it can be struck straight
        val seen = reds.count { id -> SNOOKER_EDGES.any { f -> edgeClear(sim, cb.x, cb.y, id, f) } }
        var v = if (seen == 0) 5f else (1f - seen.toFloat() / reds.size) * 1.2f
        // behind a baulk colour: close to it, on the baulk-cushion side
        for (id in 16..18) {
            val b = sim.balls[id]
            if (b.potted) continue
            val d = hypot(b.x - cb.x, b.y - cb.y)
            if (cb.x < b.x && d < 0.16f) { v += (if (seen == 0) 2f else 0.6f) * (1f - d / 0.16f); break }
        }
        return v
    }

    /** Where on a red, from one edge across to the other, a snooker is checked for a way through. */
    private val SNOOKER_EDGES = FloatArray(13) { -0.96f + it * 0.16f }

    /** True when the cue ball at ([cx], [cy]) can reach ball [id] at [f] of the way across it with nothing in the way. */
    private fun edgeClear(w: World, cx: Float, cy: Float, id: Int, f: Float): Boolean {
        val b = w.balls[id]
        val d = hypot(b.x - cx, b.y - cy)
        if (d < 2f * R) return true
        val to = atan2(b.y - cy, b.x - cx)
        val off = asinSafe(f * 2f * R / d)
        val run = d * cos(off) - 2f * R * sqrt(1f - f * f)
        return clear(w, cx, cy, cx + cos(to + off) * run, cy + sin(to + off) * run, id)
    }

    private fun gaussian(rng: Random): Float {
        val u = rng.nextFloat().coerceAtLeast(1e-6f)
        val v = rng.nextFloat()
        return sqrt(-2f * ln(u)) * cos(6.2831855f * v)
    }
}
