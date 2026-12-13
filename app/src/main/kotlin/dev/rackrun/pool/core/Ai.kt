package dev.rackrun.pool.core

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

private const val R = Table.R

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
        if (game.breakShot) return breakShot(base, prof, rng)

        val legal = (1..15).filter { !base.balls[it].potted && game.isLegalTarget(base, it) }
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
        if (level == 0) {
            if (cands.isNotEmpty()) {
                val c = cands[rng.nextInt(min(3, cands.size))]
                val p = (estimate(c, cue) * prof.powerMul * (0.85f + rng.nextFloat() * 0.4f)).coerceIn(0.15f, 1f)
                pick = shot(c, c.angle, p, 0f, game.ballInHand)
            }
        } else {
            // 1. Direct pots, played out at a few speeds and spins.
            val powers = if (level == 1) floatArrayOf(1f) else floatArrayOf(0.85f, 1.05f, 1.35f)
            val spins = if (level == 1) floatArrayOf(0f) else floatArrayOf(0f, 0.75f, -0.75f)
            for (c in cands.take(if (level == 1) 4 else 5)) for (pm in powers) for (sp in spins) {
                val p = (estimate(c, cue) * pm * prof.powerMul).coerceIn(0.14f, 1f)
                val top = sp * cue.maxOffset()
                val speed = p * cue.maxSpeed()
                val ang = refine(base, c, speed, top)
                val sim = simulate(base, c.cx, c.cy, ang, speed, top)
                var v = evaluate(base, sim, game, c.ball, c.pocket) + c.score * 0.05f
                if (v >= 2f) potFound = true
                // A pot that a slightly off hit would miss is marked down, more so by a cautious player.
                if (v >= 2f && level == 2 && !robust(base, c, ang, speed, top, max(0.0045f, prof.noiseDeg * 0.026f))) v -= 1.2f + prof.caution * 2f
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
            if (!game.ballInHand && !cb.potted) {
                val specials = ArrayList<Special>()
                banks(base, cb.x, cb.y, legal, cue, specials)
                combos(base, cb.x, cb.y, legal, cue, specials)
                specials.sortByDescending { it.score }
                val flairBonus = (prof.flair - 0.5f) * 1.0f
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
                    val bonus = if (combo && comboMan) max(flairBonus, 0.45f) else flairBonus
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
            if (level == 2 && !game.ballInHand && !cb.potted && (prof.has(AiProfile.PERK_CURVE) || !potFound)) {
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
            if (bestVal < 1f && (!potFound || prof.has(AiProfile.PERK_SAFE) && bestVal < -0.5f)) {
                if (game.ballInHand && cb.potted) game.placeCueDefault(base)
                val n = 64
                val off = rng.nextFloat()
                for (k in 0 until n) for (p in floatArrayOf(0.22f, 0.36f, 0.6f)) {
                    val ang = (k + off) * 6.2831855f / n
                    val sim = simulate(base, cb.x, cb.y, ang, p * cue.maxSpeed(), 0f)
                    val v = evaluate(base, sim, game, -1, -1)
                    if (v > bestVal) {
                        bestVal = v
                        pick = AiShot(ang, p, 0f, 0f, game.ballInHand, cb.x, cb.y, firstEightPocket(sim))
                        kind = 0
                        potCand = null
                    }
                }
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
        val noise = gaussian(rng).coerceIn(-2f, 2f) * prof.noiseDeg * 0.017453292f
        var slipped = false
        if (slips && kind > 0 && rng.nextFloat() < SLIP[kind]) {
            val t = slip(base, cue, s, rng)
            if (t != null) {
                s = t
                slipped = true
            }
        }
        if (touch && !slipped) s = touched(base, cue, prof, s, s.angle + noise, rng)
        return AiShot(s.angle + noise, s.speedFrac, s.side, s.top, s.place, s.cueX, s.cueY, s.pocket, s.elev, slipped)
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
            if ((1..15).any { clean.balls[it].potted && !sim.balls[it].potted }) continue
            // nothing extra may drop either: an 8-ball or one of the other player's going in is not a matter of touch
            if ((1..15).any { sim.balls[it].potted && !clean.balls[it].potted }) continue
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
        val made = (1..15).filter { !base.balls[it].potted && clean.balls[it].potted }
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
            val sim = simulate(base, cx, cy, s.angle + k * step, speed, top)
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
    private fun combos(w: World, cueX: Float, cueY: Float, targets: List<Int>, cue: CueConfig, out: ArrayList<Special>) {
        for (ai in targets) for (ti in targets) for (pi in 0 until 6) {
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

    private fun shot(c: Cand, angle: Float, p: Float, top: Float, place: Boolean) =
        AiShot(angle, p, 0f, top, place, c.cx, c.cy, c.pocket)

    /**
     * Corrects the ghost-ball aim for throw: plays the hit, compares the direction the object ball
     * really leaves in with the line to the pocket, and re-aims by the difference.
     */
    private fun refine(base: World, c: Cand, speed: Float, top: Float): Float {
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
            sim.strike(ang, speed, 0f, top)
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

    /** Last resort: roll at the nearest legal ball. */
    private fun nearestBall(base: World, game: EightBall, legal: List<Int>): AiShot {
        val cb = base.balls[0]
        if (game.ballInHand && cb.potted) game.placeCueDefault(base)
        var near = -1
        var nd = Float.MAX_VALUE
        for (i in legal) {
            val b = base.balls[i]
            val d = (b.x - cb.x) * (b.x - cb.x) + (b.y - cb.y) * (b.y - cb.y)
            if (d < nd) {
                nd = d
                near = i
            }
        }
        if (near < 0) return AiShot(0f, 0.4f, 0f, 0f, game.ballInHand, cb.x, cb.y, -1)
        val b = base.balls[near]
        return AiShot(atan2(b.y - cb.y, b.x - cb.x), 0.5f, 0f, 0f, game.ballInHand, cb.x, cb.y, 0)
    }

    private fun firstEightPocket(sim: World): Int = if (sim.balls[8].potted) sim.balls[8].pocket else 0

    /** Adds every direct pot of the [targets] from a cue ball at (cueX, cueY). */
    private fun collect(w: World, cueX: Float, cueY: Float, targets: List<Int>, out: ArrayList<Cand>, onlyPocket: Int) {
        for (bi in targets) for (pi in 0 until 6) {
            if (onlyPocket >= 0 && pi != onlyPocket) continue
            val b = w.balls[bi]
            val p = Table.pockets[pi]
            var ox = p.aimX - b.x
            var oy = p.aimY - b.y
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
            if (!clear(w, b.x, b.y, p.aimX, p.aimY, bi)) continue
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
        for (i in 1 until 16) {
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
    private fun estimate(c: Cand, cue: CueConfig): Float {
        val a = Phys.muRoll * Phys.G
        val vOb = sqrt(2f * a * c.d2) * 1.25f + 0.9f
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
        val onEight = game.onEight(base)
        val eightIn = 8 in log.potted
        if (eightIn && !onEight) return -10f
        if (sim.balls[0].potted) return if (eightIn) -10f else -5f
        if (log.firstHit < 0 || !game.isLegalTarget(base, log.firstHit)) return if (eightIn) -10f else -4f
        if (eightIn) return if (!game.callPocket || pocket < 0 || sim.balls[8].pocket == pocket) 10f else -10f
        val own = log.potted.filter { it != 0 && game.isLegalTarget(base, it) }
        if (own.isEmpty()) {
            if (!log.railAfterContact && log.potted.isEmpty()) return -3f
            // A legal miss is a safety: the less the other player is left to shoot at, the better.
            val og = game.groups[1 - game.current]
            var theirs = (1..15).filter { !sim.balls[it].potted && (if (og == null) it != 8 else game.groupOf(it) == og) }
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
        val left = (1..15).filter { !sim.balls[it].potted && game.groupOf(it) == g }
        val next = ArrayList<Cand>()
        collect(sim, sim.balls[0].x, sim.balls[0].y, left.ifEmpty { listOf(8) }, next, -1)
        var bestNext = 0f
        for (n in next) if (n.score > bestNext) bestNext = n.score
        return v + min(1.5f, bestNext * 0.4f)
    }

    private fun gaussian(rng: Random): Float {
        val u = rng.nextFloat().coerceAtLeast(1e-6f)
        val v = rng.nextFloat()
        return sqrt(-2f * ln(u)) * cos(6.2831855f * v)
    }
}
