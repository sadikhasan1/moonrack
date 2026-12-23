package dev.rackrun.pool

import dev.rackrun.pool.core.*
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.max
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.random.Random

class CoreTest {
    private val R: Float get() = Table.R

    private fun empty(): World {
        val w = World(false)
        for (b in w.balls) b.potted = true
        return w
    }

    private fun put(w: World, id: Int, x: Float, y: Float) {
        val b = w.balls[id]; b.stop(); b.potted = false; b.x = x; b.y = y
    }

    private fun run(w: World): Float {
        var t = 0f
        while (t < 60f) { w.step(Phys.TICK); t += Phys.TICK; if (!w.moving()) break }
        assertFalse("balls never stopped", w.moving())
        return t
    }

    /** A computer player's turn written out for the browser's worker plays the same shot as one thought over in place. */
    @Test fun aiJobPlaysTheSameShot() {
        for (game in Game.values()) {
            Table.use(game == Game.SNOOKER)
            for (seed in 1L..3L) {
                val w = World(false)
                w.rack(Random(seed), game)
                val g = EightBall(Mode.VS_AI, game == Game.EIGHT, game)
                // a few shots in, so the rules have something to remember
                repeat(2) {
                    val s = Ai.think(w.copy(), g, AiProfile.ROSTER[3].cue, AiProfile.ROSTER[3], Random(seed + 10))
                    if (s.place && g.canPlace(w, s.cueX, s.cueY)) { w.balls[0].x = s.cueX; w.balls[0].y = s.cueY }
                    w.log.reset()
                    w.strike(s.angle, s.speedFrac * AiProfile.ROSTER[3].cue.maxSpeed(), s.side, s.top, s.elev)
                    run(w)
                    g.calledPocket = s.pocket
                    g.resolve(w)
                }
                val prof = AiProfile.ROSTER[5]
                val here = Ai.think(w.copy(), g, prof.cue, prof, Random(seed), true)
                val there = AiJob.shot(AiJob.run(AiJob.encode(w, g, AiJob.builtIn(5), true, seed)))
                Table.use(game == Game.SNOOKER)
                assertEquals(AiJob.shotLine(here), AiJob.shotLine(there))
                // a player holding a cue not their own thinks with that cue there too
                val held = CueConfig.random(Random(seed), "Test", stats = true)
                val hereHeld = Ai.think(w.copy(), g, held, prof, Random(seed), true)
                val thereHeld = AiJob.shot(AiJob.run(AiJob.encode(w, g, AiJob.builtIn(5), true, seed, held)))
                Table.use(game == Game.SNOOKER)
                assertEquals(AiJob.shotLine(hereHeld), AiJob.shotLine(thereHeld))
            }
        }
        Table.use(false)
    }

    /** A random cue keeps to the points budget, each stat from 3 to 10, and its looks come from the palette. */
    @Test fun randomCuesStayInBudget() {
        for (k in 0 until 200) {
            val q = CueConfig.random(Random(k.toLong()), "R", stats = true)
            assertEquals(CueConfig.BUDGET, q.total())
            for (i in 0..3) assertTrue(q.stat(i) in 3..10)
            assertTrue(q.butt in CueConfig.COLORS && q.wrap in CueConfig.COLORS && q.accent in CueConfig.COLORS && q.shaft in CueConfig.SHAFTS)
            assertEquals(CueConfig.BUDGET, CueConfig.random(Random(k.toLong()), "Mine").total())
        }
    }

    /** A ball in hand follows the spot the finger asks for over other balls, so it can be put in a gap ringed by them. */
    @Test fun ballInHandGoesIntoAGap() {
        val w = empty()
        val g = EightBall(Mode.TWO_PLAYER, true, Game.EIGHT, true)
        g.kitchen = false
        val cx = Table.W * 0.6f
        val cy = Table.H * 0.5f
        // six balls round an empty middle, too close together for the cue ball to pass between them
        for (k in 0..5) put(w, k + 1, cx + 2.6f * R * kotlin.math.cos(k * PI.toFloat() / 3 + 0.3f), cy + 2.6f * R * kotlin.math.sin(k * PI.toFloat() / 3 + 0.3f))
        put(w, 0, cx + 7f * R, cy)
        val c = w.balls[0]
        var wx = c.x
        var wy = c.y
        repeat(40) {
            val k = g.keepPlace(wx - 0.18f * R, wy)
            wx = k[0]; wy = k[1]
            val at = g.resolvePlace(w, c.x, c.y, wx, wy)
            if (at != null) { c.x = at[0]; c.y = at[1] }
            assertTrue("left on a bad spot", g.canPlace(w, c.x, c.y))
        }
        // the finger stopped just past the middle: the ball got in over the ring and sits in the gap
        assertTrue("not in the gap", hypot(c.x - cx, c.y - cy) < 0.7f * R)
    }

    @Test fun straightShotPotsInCorner() {
        val w = empty()
        put(w, 0, 1.0f, 0.5f); put(w, 3, 1.5f, 0.75f)
        // aim through the ball at the bottom-right corner pocket
        val p = Table.pockets[5]
        val o = w.balls[3]
        val d = hypot(p.aimX - o.x, p.aimY - o.y)
        val gx = o.x - (p.aimX - o.x) / d * 2 * R; val gy = o.y - (p.aimY - o.y) / d * 2 * R
        w.strike(atan2(gy - 0.5f, gx - 1.0f), 2.5f, 0f, 0f)
        run(w)
        assertTrue(w.balls[3].potted); assertEquals(5, w.balls[3].pocket)
        assertEquals(3, w.log.firstHit)
    }

    /** Shoots an object ball into the top side pocket and returns where the cue ball ends up (y), or -1 / 2 if it goes in the top / bottom side pocket. */
    private fun cueYAfter(top: Float): Float {
        val w = empty()
        put(w, 0, 1.12f, 0.9f); put(w, 1, 1.12f, 0.5f)
        w.strike((-Math.PI / 2).toFloat(), 2.5f, 0f, top)
        run(w)
        assertTrue(w.balls[1].potted)
        val c = w.balls[0]
        return if (!c.potted) c.y else if (c.pocket == 1) -1f else 2f  // followed into the top pocket, or drew back into the bottom one
    }

    /** The middle of an end cushion is flat: a ball hitting it on a slant comes off at the mirrored angle, not back along its path. */
    @Test fun endCushionMiddleIsFlat() {
        for (snooker in listOf(false, true)) {
            Table.use(snooker)
            for (right in listOf(true, false)) for (up in listOf(true, false)) for (off in listOf(0f, 0.3f * R, -0.3f * R)) {
                val w = empty()
                val hx = if (right) Table.W - R else R
                val hy = Table.H / 2 + off
                val sx = if (right) -1f else 1f
                val sy = if (up) 1f else -1f
                put(w, 0, hx + sx * 0.4f, hy + sy * 0.2f)
                w.strike(atan2(-sy * 0.2f, -sx * 0.4f), 1.5f, 0f, 0f)
                var n = 0; while (w.log.cushionHits == 0 && n++ < 5000) w.step(Phys.TICK)
                repeat(30) { w.step(Phys.TICK) }
                val b = w.balls[0]
                val msg = "snooker=$snooker right=$right up=$up off=$off v=(${b.vx}, ${b.vy})"
                assertEquals(msg, 1, w.log.cushionHits)
                assertTrue(msg, b.vx * sx > 0f)
                assertTrue(msg, b.vy * -sy > 0.3f * abs(b.vx))
            }
        }
        Table.use(false)
    }

    /** The cue ball's speed along the shot a quarter of a second after a full screw shot meets a ball 0.5 m ahead: below zero, it is coming back. */
    private fun screwFrom(x: Float, behind: Int = -1, elev: Float = 0f): Float {
        val w = empty()
        val y = 0.56f
        put(w, 0, x, y); put(w, 3, x + 0.5f, y)
        if (behind >= 0) put(w, behind, x - 2 * R - 0.002f, y)
        w.strike(0f, 2.5f, 0f, -0.5f, elev)
        var n = 0
        while (w.log.firstHit < 0 && n++ < 10000) w.step(Phys.TICK)
        repeat(60) { w.step(Phys.TICK) }
        return w.balls[0].vx
    }

    /** With a cushion or a ball right behind the cue ball, a level cue cannot get down to screw it. */
    @Test fun noScrewOffTheCushion() {
        val open = screwFrom(0.6f)
        val frozen = screwFrom(R + 0.001f)
        val blocked = screwFrom(0.6f, behind = 5)
        val raised = screwFrom(R + 0.001f, elev = 0.4f)
        println("cue ball speed after the hit: open $open, off the cushion $frozen, with a ball behind $blocked, cue raised $raised")
        assertTrue("the screw comes back in the open: $open", open < -0.3f)
        assertTrue("no screw off the cushion: $frozen", frozen > -0.05f)
        assertTrue("no screw with a ball behind: $blocked", blocked > -0.05f)
        assertTrue("a raised cue can still screw: $raised", raised < -0.1f)
        // and the room behind is seen for what it is
        val w = empty(); put(w, 0, R + 0.001f, 0.56f)
        assertEquals(BEHIND_CUSHION, w.cueBehind(0f))
        assertEquals(0, w.cueBehind(PI.toFloat()))
    }

    @Test fun followStunDraw() {
        val contact = 0.5f + 2 * R
        val stun = cueYAfter(-0.11f)   // a touch of draw arrives sliding without spin
        val follow = cueYAfter(0.5f)
        val draw = cueYAfter(-0.5f)
        println("stun=$stun follow=$follow draw=$draw contact=$contact")
        assertTrue("follow goes forward", follow < contact - 0.25f)
        assertTrue("draw comes back", draw > contact + 0.25f)
        assertTrue("stun stays near contact", abs(stun - contact) < 0.15f)
    }

    @Test fun rollingCutIsNearThirtyDegrees() {
        // half-ball hit with a naturally rolling cue ball deflects ~30-35 degrees
        val w = empty()
        put(w, 0, 0.4f, 0.56f); put(w, 1, 1.2f, 0.56f + R)
        w.strike(0f, 1.6f, 0f, 0.4f)
        var t = 0f
        while (w.log.firstHit < 0 && t < 20f) { w.step(Phys.TICK); t += Phys.TICK }
        repeat(240) { w.step(Phys.TICK) }
        val c = w.balls[0]
        val ang = Math.toDegrees(atan2(abs(c.vy), c.vx).toDouble())
        println("rolling half-ball deflection = $ang")
        assertTrue(ang > 22 && ang < 42)
    }

    @Test fun sidespinChangesReboundAngle() {
        fun rebound(side: Float): Float {
            val w = empty(); put(w, 0, 0.7f, 0.8f)
            w.strike((-Math.PI / 2).toFloat(), 2.5f, side, 0f)
            var n = 0; while (w.log.cushionHits == 0 && n++ < 5000) w.step(Phys.TICK)
            return w.balls[0].vx
        }
        val right = rebound(0.5f); val left = rebound(-0.5f); val none = rebound(0f)
        println("rebound vx right=$right none=$none left=$left")
        assertTrue(right > 0.15f); assertTrue(left < -0.15f); assertEquals(0f, none, 0.01f)
    }

    @Test fun breakSpeedsAndSettling() {
        val w = World(false); w.rack(Random(1))
        w.strike(0f, 8f, 0f, 0.1f)
        val t = run(w)
        println("break settled in $t s, potted=${w.log.potted}")
        assertTrue(t < 30f)
    }

    @Test fun randomShotsStayValid() {
        val rng = Random(7)
        val w = World(false); w.rack(rng)
        val game = EightBall(Mode.PRACTICE, false)
        var maxT = 0f
        repeat(300) {
            if (w.balls[0].potted) game.placeCueDefault(w)
            if ((1..15).all { w.balls[it].potted }) w.rack(rng)
            w.log.reset()
            w.strike(rng.nextFloat() * 6.28f, 0.5f + rng.nextFloat() * 7.5f, rng.nextFloat() - 0.5f, rng.nextFloat() - 0.5f)
            val t = run(w); if (t > maxT) maxT = t
            for (b in w.balls) {
                if (b.potted) continue
                assertFalse(b.x.isNaN() || b.y.isNaN())
                assertTrue("ball ${b.id} out at ${b.x},${b.y}", b.x > -2.3f * R && b.x < Table.W + 2.3f * R && b.y > -2.3f * R && b.y < Table.H + 2.3f * R)
                for (o in w.balls) if (o.id > b.id && !o.potted)
                    assertTrue("overlap ${b.id}/${o.id}", hypot(o.x - b.x, o.y - b.y) > 2 * R * 0.995f)
            }
        }
        println("longest shot $maxT s")
    }

    @Test fun traceMatchesTheRealShot() {
        val w = empty(); put(w, 0, 0.5f, 0.4f); put(w, 5, 1.3f, 0.62f)
        val tr = Trace()
        val ang = atan2(0.62f - 0.4f, 1.3f - 0.5f) + 0.025f
        w.trace(ang, 3f, 0.3f, 0.2f, 0f, 0.3f, tr)
        assertEquals(5, tr.hitBall); assertTrue(tr.n >= 2); assertTrue(tr.an >= 2)
        assertEquals(2 * R, hypot(tr.gx - 1.3f, tr.gy - 0.62f), 0.0005f)
        assertEquals(0.5f, w.balls[0].x, 0f)   // the real table is untouched
        w.strike(ang, 3f, 0.3f, 0.2f)
        var n = 0; while (w.log.firstHit < 0 && n++ < 5000) w.step(Phys.TICK)
        val o = w.balls[5]; val sp = hypot(o.vx, o.vy)
        assertEquals(tr.nx, o.vx / sp, 0.002f); assertEquals(tr.ny, o.vy / sp, 0.002f)
    }

    @Test fun elevationWithSideCurvesTheCueBall() {
        fun endY(side: Float, elev: Float): Float {
            val w = empty(); put(w, 0, 0.3f, 0.56f)
            w.strike(0f, 3.5f, side, 0f, elev)
            repeat(100) { w.step(Phys.TICK) }   // stop well short of the far cushion
            return w.balls[0].y - 0.56f
        }
        // the cue is raised, but kept below the angle at which a hit this firm would jump the ball
        val e = Phys.JUMP_ELEV - 0.02f
        val flat = endY(0.5f, 0f); val right = endY(0.5f, e); val left = endY(-0.5f, e)
        println("curve: flat=$flat right=$right left=$left")
        assertEquals(0f, flat, 0.001f)
        assertTrue("right english curves right (down the screen when shooting +x)", right > 0.03f)
        assertEquals(-right, left, 0.005f)
    }

    @Test fun theCurveTightensUpToTheJump() {
        // how far off the straight line the ball has bent 0.6 m up the table
        fun bend(deg: Double, speed: Float): Float {
            val w = empty(); put(w, 0, 0.3f, 0.56f)
            w.strike(0f, speed, 0.4f, 0f, Math.toRadians(deg).toFloat())
            repeat(1200) { if (w.balls[0].x < 0.9f) w.step(Phys.TICK) }
            return w.balls[0].y - 0.56f
        }
        for (v in listOf(1.5f, 2.5f, 3.5f)) {
            val b = listOf(10.0, 20.0, 30.0, 39.5).map { bend(it, v) }
            println("bend at $v m/s: " + b.joinToString { "%.3f".format(it) })
            for (k in 1 until b.size) assertTrue(b[k] > b[k - 1] * 1.3f)
        }
    }

    @Test fun aBallOverTheHoleDropsAndOneOnTheLipStays() {
        for (snooker in listOf(false, true)) try {
            Table.use(snooker)
            for ((i, pk) in Table.pockets.withIndex()) {
                // from the middle of the hole towards the table
                val dx = Table.W / 2 - pk.hx
                val dy = Table.H / 2 - pk.hy
                val d = hypot(dx, dy)
                for ((share, drops) in listOf(0.85f to true, 1.05f to false)) {
                    val w = World(false)
                    for (b in w.balls) b.potted = true
                    val b = w.balls[19 - 4]
                    b.potted = false; b.pocket = -1
                    b.x = pk.hx + dx / d * pk.hr * share; b.y = pk.hy + dy / d * pk.hr * share
                    b.vx = 0.01f
                    run(w)
                    assertEquals("pocket $i, $share of the hole, snooker $snooker", drops, b.potted)
                }
            }
        } finally { Table.use(false) }
    }

    @Test fun throwAndSpinTransfer() {
        // straight-in hit with right english: the object ball is thrown left and picks up opposite spin
        val w = empty(); put(w, 0, 0.5f, 0.56f); put(w, 1, 0.9f, 0.56f)
        w.strike(0f, 2f, 0.5f, 0f)
        var n = 0; while (w.log.firstHit < 0 && n++ < 5000) w.step(Phys.TICK)
        val o = w.balls[1]
        val deg = Math.toDegrees(atan2(o.vy, o.vx).toDouble())
        println("spin-induced throw = $deg deg, object spin = ${o.s}, cue spin = ${w.balls[0].s}")
        assertTrue(deg < -1.0 && deg > -6.0)
        assertTrue(o.s > 0.05f)

        // a cut shot with no english is thrown forward a little off the line of centres
        val w2 = empty(); put(w2, 0, 0.5f, 0.56f); put(w2, 1, 0.9f, 0.56f + R)
        w2.strike(0f, 2f, 0f, 0f)
        n = 0; while (w2.log.firstHit < 0 && n++ < 5000) w2.step(Phys.TICK)
        val o2 = w2.balls[1]
        val line = atan2(o2.y - w2.log.hitY, o2.x - w2.log.hitX)
        val thrown = Math.toDegrees((atan2(o2.vy, o2.vx) - line).toDouble())
        println("cut-induced throw = $thrown deg")
        assertTrue(thrown < -0.5 && thrown > -5.0)
    }

    @Test fun rules() {
        // scratch on a normal shot: foul, ball in hand anywhere
        var g = EightBall(Mode.TWO_PLAYER, false); g.breakShot = false; g.ballInHand = false
        var w = World(false); w.rack(Random(2))
        w.log.reset(); w.log.firstHit = 3; w.log.potted += 0; w.balls[0].potted = true
        var o = g.resolve(w)
        assertEquals("Scratch", o.foul); assertEquals(1, g.current); assertTrue(g.ballInHand); assertFalse(g.kitchen)

        // first legal pot assigns groups and keeps the turn
        g = EightBall(Mode.TWO_PLAYER, false); g.breakShot = false
        w = World(false); w.rack(Random(2)); w.log.reset(); w.log.firstHit = 11; w.log.potted += 11; w.balls[11].potted = true
        o = g.resolve(w)
        assertNull(o.foul); assertEquals(Group.STRIPES, g.groups[0]); assertEquals(Group.SOLIDS, g.groups[1]); assertEquals(0, g.current)
        assertTrue(g.isLegalTarget(w, 12)); assertFalse(g.isLegalTarget(w, 2)); assertFalse(g.isLegalTarget(w, 8))

        // wrong ball first
        w.log.reset(); w.log.firstHit = 2; w.log.railAfterContact = true
        o = g.resolve(w); assertEquals("Wrong ball first", o.foul); assertEquals(1, g.current)

        // no rail after contact
        w.log.reset(); w.log.firstHit = 2
        o = g.resolve(w); assertEquals("No rail after contact", o.foul); assertEquals(0, g.current)

        // early 8 loses
        w.log.reset(); w.log.firstHit = 12; w.log.potted += 8; w.balls[8].potted = true
        o = g.resolve(w); assertEquals(1, o.winner)

        // legal 8 wins
        g = EightBall(Mode.TWO_PLAYER, true); g.breakShot = false; g.groups[0] = Group.SOLIDS; g.groups[1] = Group.STRIPES
        w = World(false); w.rack(Random(2)); for (i in 1..7) w.balls[i].potted = true
        assertTrue(g.needsCall(w)); assertTrue(g.isLegalTarget(w, 8))
        g.calledPocket = 2
        w.log.reset(); w.log.firstHit = 8; w.log.potted += 8; w.balls[8].potted = true; w.balls[8].pocket = 2
        o = g.resolve(w); assertEquals(0, o.winner)

        // 8 on the break is re-spotted
        g = EightBall(Mode.TWO_PLAYER, false)
        w = World(false); w.rack(Random(2)); w.log.reset(); w.log.firstHit = 1; w.log.potted += 8; w.balls[8].potted = true
        o = g.resolve(w); assertTrue(o.eightRespotted); assertFalse(w.balls[8].potted); assertEquals(-1, o.winner)
    }

    @Test fun everyShotCalled() {
        fun game() = EightBall(Mode.TWO_PLAYER, true, Game.EIGHT, true)
        fun shot(g: EightBall, called: Int, vararg down: Pair<Int, Int>): Pair<World, Outcome> {
            val w = World(false); w.rack(Random(2)); w.log.reset()
            w.log.firstHit = down[0].first
            for ((id, pk) in down) { w.log.potted += id; w.balls[id].potted = true; w.balls[id].pocket = pk }
            g.calledPocket = called; g.ballInHand = false
            return w to g.resolve(w)
        }
        // nothing is called on the break, everything after it is
        var g = game(); val fresh = World(false).also { it.rack(Random(2)) }
        assertFalse(g.needsCall(fresh)); g.breakShot = false; assertTrue(g.needsCall(fresh))
        // the ball in the called pocket decides the groups, even when another drops first
        var o = shot(g, 3, 12 to 1, 2 to 3).second
        assertEquals(Group.SOLIDS, o.assigned); assertEquals(0, g.current); assertEquals(-1, g.calledPocket)
        // open table, wrong pocket: no groups, no foul, the turn passes
        g = game(); g.breakShot = false
        o = shot(g, 4, 2 to 3).second
        assertNull(o.foul); assertNull(o.assigned); assertTrue(o.turnChanged); assertEquals(1, g.current); assertFalse(g.ballInHand)
        // groups set: the called pocket keeps the turn, another one or the other group's ball does not
        for ((id, pk, keeps) in listOf(Triple(2, 3, true), Triple(2, 4, false))) {
            g = game(); g.breakShot = false; g.groups[0] = Group.SOLIDS; g.groups[1] = Group.STRIPES
            o = shot(g, 3, id to pk).second
            assertNull(o.foul); assertEquals(keeps, !o.turnChanged)
        }
        g = game(); g.breakShot = false; g.groups[0] = Group.SOLIDS; g.groups[1] = Group.STRIPES
        o = shot(g, 3, 2 to 1, 12 to 3).second; assertTrue(o.turnChanged)
        // only 8-ball is played this way
        assertFalse(EightBall(Mode.TWO_PLAYER, true, Game.NINE, true).callAll)
        // a tournament keeps its rule; one saved before there was one plays without calls
        val es = List(3) { Tournament.Entrant("P$it", -1) }
        val saved = Tournament(es, 0, 1, 5, 2).encode()
        assertEquals(2, Tournament.decode(saved)!!.call)
        assertEquals(0, Tournament.decode(saved.substringBeforeLast(';'))!!.call)
        // the computer calls what it plays: frames finish, and its pots mostly count
        var pots = 0; var counted = 0
        for (seed in 1..4) {
            val rng = Random(seed); val w = World(false); w.rack(rng)
            val h = EightBall(Mode.VS_AI, true, Game.EIGHT, true); val cue = CueConfig.house(); var n = 0
            while (h.winner < 0 && n++ < 400) {
                if (w.balls[0].potted) h.placeCueDefault(w)
                val s = Ai.think(w, h, cue, 2, rng)
                if (s.place) { w.balls[0].x = s.cueX; w.balls[0].y = s.cueY }
                val calls = h.needsCall(w)
                if (calls) h.calledPocket = s.pocket
                h.ballInHand = false; w.log.reset(); w.strike(s.angle, s.speedFrac * cue.maxSpeed(), s.side, s.top, s.elev); run(w)
                val r = h.resolve(w)
                if (calls && r.foul == null && w.log.potted.any { it != 0 }) { pots++; if (!r.turnChanged) counted++ }
            }
            assertTrue("frame did not finish", h.winner >= 0)
        }
        println("called pots $counted of $pots")
        assertTrue("$counted of $pots", counted > pots * 0.8)
    }

    private fun selfPlay(level: Int, seed: Int): Pair<Int, Int> {
        val rng = Random(seed)
        val w = World(false); w.rack(rng)
        val g = EightBall(Mode.VS_AI, true)
        val cue = CueConfig.house()
        var shots = 0; var fouls = 0
        while (g.winner < 0 && shots < 400) {
            if (w.balls[0].potted) g.placeCueDefault(w)
            val s = Ai.think(w, g, cue, level, rng)
            if (s.place) { assertTrue("bad placement", g.canPlace(w, s.cueX, s.cueY)); w.balls[0].x = s.cueX; w.balls[0].y = s.cueY }
            if (g.needsCall(w)) g.calledPocket = s.pocket
            g.ballInHand = false
            w.log.reset()
            w.strike(s.angle, s.speedFrac * cue.maxSpeed(), s.side, s.top, s.elev)
            run(w)
            val o = g.resolve(w)
            if (o.foul != null) fouls++
            shots++
        }
        assertTrue("game did not finish", g.winner >= 0)
        return shots to fouls
    }

    private fun byName(n: String) = AiProfile.ROSTER.first { it.key == n }

    @Test fun flairPlayerFindsABankWhenTheDirectPotIsBlocked() {
        // The 3 sits near the top rail with blockers on its direct lines; a bank off the bottom rail into the top side pocket is on.
        var banked = 0
        for (seed in 1..12) {
            val w = empty()
            put(w, 0, 0.6f, 0.75f); put(w, 3, 1.12f, 0.62f)
            // blockers between the 3 and the nearer pockets
            put(w, 9, 1.12f, 0.36f); put(w, 10, 1.34f, 0.5f); put(w, 11, 0.9f, 0.5f); put(w, 12, 1.4f, 0.8f); put(w, 13, 0.84f, 0.8f); put(w, 14, 1.12f, 0.88f)
            val g = EightBall(Mode.VS_AI, false); g.breakShot = false; g.ballInHand = false; g.kitchen = false
            g.groups[0] = Group.SOLIDS; g.groups[1] = Group.STRIPES
            val prof = byName("Ebron Rayas")
            val s = Ai.think(w, g, prof.cue, prof, Random(seed), slips = false, touch = false)
            w.log.reset(); w.strike(s.angle, s.speedFrac * prof.cue.maxSpeed(), s.side, s.top, s.elev); run(w)
            if (w.balls[3].potted && !w.balls[0].potted && w.log.cushionHits > 0) banked++
        }
        println("The flair player potted the blocked ball off a cushion or via another ball in $banked of 12 tries")
    }

    @Test fun curveSpecialistBendsTheCueBallRoundABlocker() {
        // The 1 is straight in to the far top corner but for a ball part of the way across the line to it.
        var tried = 0; var potted = 0
        for (k in 0 until 10) {
            val w = empty()
            put(w, 0, 1.5f, 0.925f); put(w, 1, 2.0f, 0.3f)
            val off = 0.012f + k * 0.004f
            put(w, 9, 1.75f + 0.78f * off, 0.61f + 0.625f * off)
            val g = EightBall(Mode.VS_AI, false); g.breakShot = false; g.ballInHand = false; g.kitchen = false
            g.groups[0] = Group.SOLIDS; g.groups[1] = Group.STRIPES
            val prof = byName("Ebron Rayas")
            val s = Ai.think(w, g, prof.cue, prof, Random(k + 1), slips = false, touch = false)
            if (s.elev > 0f) tried++
            w.log.reset(); w.strike(s.angle, s.speedFrac * prof.cue.maxSpeed(), s.side, s.top, s.elev); run(w)
            if (s.elev > 0f && w.balls[1].potted && !w.balls[0].potted && w.log.firstHit == 1) potted++
            println("  curvepos $k off=$off dAng=${s.angle - kotlin.math.atan2(0.3f - 0.925f, 2.0f - 1.5f)} elev=${s.elev} side=${s.side} sp=${s.speedFrac} first=${w.log.firstHit} potted=${w.log.potted} rails=${w.log.cushionHits}")
        }
        println("The curve specialist played a curve shot in $tried of 10 blocked positions and potted $potted")
        assertTrue("no curve shot found", tried > 0)
    }

    private fun letters(x: String) = x.lowercase().filter { it in 'a'..'z' }

    private fun editDistance(a: String, b: String): Int {
        var prev = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            val cur = IntArray(b.length + 1)
            cur[0] = i
            for (j in 1..b.length) cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
            prev = cur
        }
        return prev[b.length]
    }

    /**
     * Only where a local names file exists: every name in the source must be 60 to 70 percent like
     * the name the file gives it, no closer, and every rated professional must have a line.
     */
    @Test fun sourceNamesAreOnlyLooselyLikeTheLocalOnes() {
        val f = java.io.File("../local/assets/players.txt")
        if (!f.exists()) return
        var n = 0
        for (raw in f.readLines()) {
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("#")) continue
            val src = letters(line.substringBefore(" = "))
            val local = letters(line.substringAfter(" = ").substringBefore("|"))
            val sim = 1.0 - editDistance(src, local).toDouble() / maxOf(src.length, local.length)
            assertTrue("$line: ${"%.2f".format(sim)}", sim >= 0.5999 && sim <= 0.7001)
            assertTrue("no such player: $line", AiProfile.ROSTER.any { it.key == line.substringBefore(" = ").trim() })
            n++
        }
        assertEquals(AiProfile.ROSTER.count { it.origin.isNotEmpty() }, n)
        println("names file: $n players, all 60 to 70 percent like their source names")
    }

    /**
     * Hard shots sometimes go wrong, but rarely: over whole frames, a slip must cost the player a
     * pot on no more than about two shots in a hundred, and at most once in a frame.
     */
    @Test fun hardShotsSlipOnlyNowAndThen() {
        var shots = 0; var hard = 0; var slipped = 0; var lost = 0; var frames = 0
        for (name in listOf("Ebron Rayas", "Ronan O'Solliman", "Marc Selwin", "Aleck Hoggens")) {
            val prof = byName(name)
            for (seed in 1..6) {
                val rng = Random(seed * 31 + name.length)
                val w = World(false); w.rack(rng)
                val g = EightBall(Mode.VS_AI, false)
                val done = BooleanArray(2)
                frames++
                var n = 0
                while (g.winner < 0 && n++ < 300) {
                    if (w.balls[0].potted) g.placeCueDefault(w)
                    val wasBreak = g.breakShot
                    val who = g.current.coerceIn(0, 1)
                    val seedOf = rng.nextLong()
                    val before = w.copy()
                    val s = Ai.think(w, g, prof.cue, prof, Random(seedOf), !done[who])
                    if (s.slipped) {
                        assertFalse("a second slip in the same frame", done[who])
                        done[who] = true
                        slipped++
                        // the same shot without the slip: did it pot, where the slipped one does not?
                        val c = Ai.think(before, g, prof.cue, prof, Random(seedOf), false)
                        val a = before.copy(); val b = before.copy()
                        for ((x, t) in listOf(a to c, b to s)) {
                            if (t.place && g.canPlace(x, t.cueX, t.cueY)) { x.balls[0].x = t.cueX; x.balls[0].y = t.cueY }
                            x.log.reset(); x.strike(t.angle, t.speedFrac * prof.cue.maxSpeed(), t.side, t.top, t.elev); run(x)
                        }
                        val cleanPot = (1..15).count { a.balls[it].potted } > (1..15).count { before.balls[it].potted } && !a.balls[0].potted
                        val slipPot = (1..15).count { b.balls[it].potted } > (1..15).count { before.balls[it].potted } && !b.balls[0].potted
                        if (cleanPot && !slipPot) lost++
                    }
                    if (s.place && g.canPlace(w, s.cueX, s.cueY)) { w.balls[0].x = s.cueX; w.balls[0].y = s.cueY }
                    g.ballInHand = false
                    w.log.reset(); w.strike(s.angle, s.speedFrac * prof.cue.maxSpeed(), s.side, s.top, s.elev); run(w)
                    if (!wasBreak) { shots++; if (w.log.cushionHits > 0 && w.log.potted.any { it != 0 }) hard++ }
                    g.resolve(w)
                }
            }
        }
        println("slips: $frames frames, $shots shots, $slipped slipped, $lost pots lost to a slip = %.2f%% of all shots".format(lost * 100f / shots))
        assertTrue("a slip costs a pot too often: $lost of $shots shots", lost * 100f / shots <= 2f)
    }

    /**
     * The computer's pace and spin are a little off the plan, which moves where the cue ball stops
     * but must not cost the shot.
     */
    @Test fun touchMovesTheCueBallButKeepsThePot() {
        var shots = 0; var lost = 0; var moved = 0; var n = 0; var sum = 0f; var far = 0f
        for (name in listOf("Ebron Rayas", "Marc Selwin", "Milo Brandt")) {
            val prof = byName(name)
            for (seed in 1..4) {
                val rng = Random(seed * 17 + name.length)
                val w = World(false); w.rack(rng)
                val g = EightBall(Mode.VS_AI, false)
                var turns = 0
                while (g.winner < 0 && turns++ < 300) {
                    if (w.balls[0].potted) g.placeCueDefault(w)
                    val wasBreak = g.breakShot
                    val seedOf = rng.nextLong()
                    val t = Ai.think(w, g, prof.cue, prof, Random(seedOf), slips = false, touch = true)
                    if (!wasBreak) {
                        val c = Ai.think(w, g, prof.cue, prof, Random(seedOf), slips = false, touch = false)
                        val a = w.copy(); val b = w.copy()
                        for ((x, sh) in listOf(a to c, b to t)) {
                            if (sh.place && g.canPlace(x, sh.cueX, sh.cueY)) { x.balls[0].x = sh.cueX; x.balls[0].y = sh.cueY }
                            x.log.reset(); x.strike(sh.angle, sh.speedFrac * prof.cue.maxSpeed(), sh.side, sh.top, sh.elev); run(x)
                        }
                        shots++
                        if ((1..15).any { a.balls[it].potted && !b.balls[it].potted } || b.balls[0].potted && !a.balls[0].potted) lost++
                        if (!a.balls[0].potted && !b.balls[0].potted) {
                            val d = kotlin.math.hypot(a.balls[0].x - b.balls[0].x, a.balls[0].y - b.balls[0].y)
                            n++; sum += d; if (d > far) far = d; if (d > 0.005f) moved++
                        }
                    }
                    if (t.place && g.canPlace(w, t.cueX, t.cueY)) { w.balls[0].x = t.cueX; w.balls[0].y = t.cueY }
                    g.ballInHand = false
                    w.log.reset(); w.strike(t.angle, t.speedFrac * prof.cue.maxSpeed(), t.side, t.top, t.elev); run(w)
                    g.resolve(w)
                }
            }
        }
        println("touch: $shots shots, $lost lost to touch, cue ball moved on $moved, mean shift %.1f cm, largest %.1f cm".format(sum / n * 100f, far * 100f))
        assertEquals("touch cost a pot or the cue ball", 0, lost)
        assertTrue("touch changes nothing", moved > shots / 2)
        assertTrue("touch moves the cue ball too far on average", sum / n < 0.15f)
    }

    @Test fun aPlainPotNeverSlips() {
        val prof = byName("Ebron Rayas")
        for (seed in 1..40) {
            val w = empty()
            put(w, 0, 0.6f, 0.56f); put(w, 3, 1.5f, 0.56f)
            val g = EightBall(Mode.VS_AI, false); g.breakShot = false; g.ballInHand = false; g.kitchen = false
            g.groups[0] = Group.SOLIDS; g.groups[1] = Group.STRIPES
            val a = Ai.think(w, g, prof.cue, prof, Random(seed), true)
            val b = Ai.think(w, g, prof.cue, prof, Random(seed), false)
            assertFalse(a.slipped)
            assertTrue(a.angle == b.angle && a.speedFrac == b.speedFrac && a.side == b.side && a.top == b.top)
        }
    }

    private fun styleStats(name: String): String {
        val prof = byName(name)
        var pots = 0; var safeties = 0; var fouls = 0; var shots = 0; var specials = 0
        for (seed in 1..8) {
            val rng = Random(seed)
            val w = World(false); w.rack(rng)
            val g = EightBall(Mode.VS_AI, false)
            while (g.winner < 0 && shots < 2000) {
                if (w.balls[0].potted) g.placeCueDefault(w)
                val wasBreak = g.breakShot
                val s = Ai.think(w, g, prof.cue, prof, rng)
                if (s.place && g.canPlace(w, s.cueX, s.cueY)) { w.balls[0].x = s.cueX; w.balls[0].y = s.cueY }
                g.ballInHand = false
                w.log.reset(); w.strike(s.angle, s.speedFrac * prof.cue.maxSpeed(), s.side, s.top, s.elev); run(w)
                val hitsBeforePot = w.log.cushionHits
                val potted = w.log.potted.any { it != 0 }
                val o = g.resolve(w)
                if (!wasBreak) { shots++; if (o.foul != null) fouls++ else if (potted) pots++ else safeties++ }
            }
        }
        return "%-18s shots/game %5.1f  pots %3d%%  legal misses/safeties %3d%%  fouls %3d%%".format(name, shots / 8f, pots * 100 / shots, safeties * 100 / shots, fouls * 100 / shots)
    }

    @Test fun stylesDiffer() {
        for (n in listOf("Ebron Rayas", "Ronan O'Solliman", "Marc Selwin", "Aleck Hoggens", "Milo Brandt")) println(styleStats(n))
    }

    @Test fun ballInHandIsUsed() {
        // The top player against a beginner who fouls often: what does he do with ball in hand?
        val ef = byName("Ebron Rayas"); val milo = byName("Milo Brandt")
        var n = 0; var fouls = 0; var pots = 0; var unmoved = 0; var noCand = 0
        for (seed in 1..14) {
            val rng = Random(seed)
            val w = World(false); w.rack(rng)
            val g = EightBall(Mode.VS_AI, false)
            var guard = 0
            while (g.winner < 0 && guard++ < 300) {
                if (w.balls[0].potted) g.placeCueDefault(w)
                val prof = if (g.current == 0) ef else milo
                val bih = g.ballInHand && !g.breakShot && g.current == 0
                val ox = w.balls[0].x; val oy = w.balls[0].y
                val s = Ai.think(w, g, prof.cue, prof, rng)
                var placed = false
                if (s.place && g.canPlace(w, s.cueX, s.cueY)) { placed = s.cueX != ox || s.cueY != oy; w.balls[0].x = s.cueX; w.balls[0].y = s.cueY }
                g.ballInHand = false
                w.log.reset(); w.strike(s.angle, s.speedFrac * prof.cue.maxSpeed(), s.side, s.top, s.elev); run(w)
                val potted = w.log.potted.any { it != 0 }
                val o = g.resolve(w)
                if (bih) { n++; if (!placed) unmoved++; if (o.foul != null) { fouls++; println("BIH foul seed $seed: ${o.foul} placed=$placed kitchen") } else if (potted) pots++ }
            }
        }
        println("Top player, ball in hand: $n turns, moved the ball ${n - unmoved}, potted $pots, fouled $fouls")
    }

    @Test fun ballInHandBehindTheLineIsUsed() {
        val ef = byName("Ebron Rayas")
        var ok = 0; var fouls = 0
        for (seed in 1..12) {
            val rng = Random(seed)
            val w = World(false); w.rack(rng)
            // a break, then pretend it was a scratch: open table, ball in hand in the kitchen
            w.log.reset(); w.strike(0.02f * seed, 7f, 0f, 0f); run(w)
            if (w.balls[8].potted) continue
            val g = EightBall(Mode.VS_AI, false); g.breakShot = false; g.ballInHand = true; g.kitchen = true
            w.balls[0].potted = true
            g.placeCueDefault(w)
            val s = Ai.think(w, g, ef.cue, ef, rng)
            assertTrue(s.cueX <= Table.HEAD_X + 1e-3f)
            if (s.place && g.canPlace(w, s.cueX, s.cueY)) { w.balls[0].x = s.cueX; w.balls[0].y = s.cueY }
            g.ballInHand = false
            w.log.reset(); w.strike(s.angle, s.speedFrac * ef.cue.maxSpeed(), s.side, s.top, s.elev); run(w)
            val o = g.resolve(w)
            if (o.foul != null) fouls++ else ok++
        }
        println("Top player, ball in hand behind the line: legal $ok, fouls $fouls")
        assertTrue(fouls <= 1)
    }

    @Test fun jumpShotClearsABlocker() {
        // A blocker sits right in the line to the object ball.
        fun shot(elev: Float): World {
            val w = empty()
            put(w, 0, 0.5f, 0.56f); put(w, 9, 0.75f, 0.56f); put(w, 3, 1.5f, 0.56f)
            w.log.reset(); w.strike(0f, 6.5f, 0f, 0f, elev); run(w)
            return w
        }
        val flat = shot(0f)
        assertEquals(9, flat.log.firstHit)
        val jump = shot(0.75f)
        println("jump shot first hit: ${jump.log.firstHit}, cue ball ends at x=${jump.balls[0].x}")
        assertEquals(3, jump.log.firstHit)
        assertTrue(!jump.balls[0].potted)
        // an ordinary firm hit, not only a full-power one, clears a blocker that is close in front
        for ((gap, speed, elev) in listOf(Triple(0.2f, 3.5f, 0.72f), Triple(0.15f, 3.5f, 0.8f), Triple(0.25f, 4.5f, 0.72f), Triple(0.4f, 5f, 0.75f))) {
            val m = empty()
            put(m, 0, 0.5f, 0.56f); put(m, 9, 0.5f + gap, 0.56f); put(m, 3, 1.6f, 0.56f)
            m.log.reset(); m.strike(0f, speed, 0f, 0f, elev); run(m)
            println("jump over a ball $gap m away at $speed m/s, cue at $elev rad: first hit ${m.log.firstHit}, cue ball potted ${m.balls[0].potted}")
            assertEquals("blocker $gap m away, $speed m/s, $elev rad", 3, m.log.firstHit)
            assertTrue(!m.balls[0].potted)
        }
        // a gentle raised hit does not leave the cloth
        val w = empty(); put(w, 0, 0.5f, 0.56f); put(w, 9, 0.75f, 0.56f)
        w.strike(0f, 1.2f, 0f, 0f, 0.7f); run(w)
        // below 40 degrees not even the hardest hit leaves the cloth
        for (deg in listOf(25.0, 32.0, 39.5)) {
            val b = empty(); put(b, 0, 0.5f, 0.56f); put(b, 9, 0.75f, 0.56f)
            b.strike(0f, 8f, 0f, 0f, Math.toRadians(deg).toFloat()); assertEquals(0f, b.balls[0].vz, 0f); run(b)
            assertEquals(9, b.log.firstHit)
        }
        assertEquals(9, w.log.firstHit)
    }

    @Test fun aiFinishesGames() {
        for (level in 0..2) {
            var shots = 0; var fouls = 0; val t0 = System.nanoTime()
            for (seed in 1..6) { val (s, f) = selfPlay(level, seed); shots += s; fouls += f }
            println("level $level: avg shots/game ${shots / 6f}, fouls/game ${fouls / 6f}, think+sim ms/shot ${(System.nanoTime() - t0) / 1e6 / shots}")
        }
    }

    @Test
    fun aMadePlayerSavesAndLoadsExactly() {
        val a = PlayerSpec("Ada | Vale", "The Quiet One", 93, 8, 9, 7, 3, AiProfile.PERK_CURVE, 0x123456, 1, 2, 3, 4, 2)
        val b = PlayerSpec.decode(a.encode())!!
        assertEquals("Ada   Vale", b.name)
        assertEquals(a.encode(), b.encode())
        assertNull(PlayerSpec.decode(null))
        assertNull(PlayerSpec.decode("just a name"))
        assertNull(PlayerSpec.decode("A|B|x|1|1|1|1|0|0|0|0|0|0|0"))
        assertNull(PlayerSpec.decode(" ||80|5|5|5|5|0|0|0|0|0|0|0"))
        val wild = PlayerSpec.decode("A||500|-3|99|0|11|255|0|0|0|0|0|9")!!
        assertEquals(99, wild.rating); assertEquals(1, wild.pace); assertEquals(10, wild.power)
        assertEquals(1, wild.flair); assertEquals(10, wild.caution); assertEquals(4, wild.pattern)
        assertEquals(AiProfile.PERK_COMBO or AiProfile.PERK_CURVE, wild.perks)
    }

    @Test
    fun aMadePlayersPerksAreTheOnesTheComputerPlaysBy() {
        for (k in AiProfile.PERK_NAMES.indices) {
            val perk = 1 shl k
            val s = PlayerSpec.fresh()
            assertFalse(AiProfile.PERK_NAMES[k], s.has(perk))
            assertFalse(AiProfile.PERK_NAMES[k], s.build().has(perk))
            s.toggle(perk)
            assertTrue(AiProfile.PERK_NAMES[k], s.has(perk))
            assertTrue(AiProfile.PERK_NAMES[k], s.build().has(perk))
            s.toggle(perk)
            assertFalse(AiProfile.PERK_NAMES[k], s.has(perk))
            assertFalse(AiProfile.PERK_NAMES[k], s.build().has(perk))
        }
        // every stat value agrees between the editor and the built player
        for (v in 1..10) for (r in intArrayOf(40, 64, 65, 89, 90, 95, 96, 99)) {
            val s = PlayerSpec("T", "", r, v, v, v, v, 0, 0, 0, 0, 0, 0, 0)
            val o = s.build()
            assertTrue(o.custom)
            for (k in AiProfile.PERK_NAMES.indices) assertEquals("${AiProfile.PERK_NAMES[k]} at $v/$r", s.has(1 shl k), o.has(1 shl k))
            assertEquals(r, o.overall)
            assertEquals(v, o.pace)
            assertEquals(v, o.cue.power)
        }
        assertEquals(0, PlayerSpec("T", "", 64, 5, 5, 5, 5, 0, 0, 0, 0, 0, 0, 0).build().depth)
        assertEquals(1, PlayerSpec("T", "", 65, 5, 5, 5, 5, 0, 0, 0, 0, 0, 0, 0).build().depth)
        assertEquals(2, PlayerSpec("T", "", 90, 5, 5, 5, 5, 0, 0, 0, 0, 0, 0, 0).build().depth)
    }

    @Test
    fun aMadePlayerPlaysAtBothEndsOfTheScale() {
        for (spec in listOf(
            PlayerSpec("Low", "", 40, 1, 1, 1, 1, 0, 0, 0, 0, 0, 0, 0),
            PlayerSpec("High", "", 99, 10, 10, 10, 10, AiProfile.PERK_COMBO or AiProfile.PERK_CURVE, 0, 0, 0, 0, 0, 0),
        )) {
            val prof = spec.build()
            val w = World()
            w.rack(Random(5))
            for (onBreak in booleanArrayOf(true, false)) {
                val g = EightBall(Mode.VS_AI, false)
                if (!onBreak) { g.breakShot = false; g.ballInHand = false; g.kitchen = false }
                val s = Ai.think(w, g, prof.cue, prof, Random(9))
                assertTrue(spec.name, s.speedFrac > 0f && s.speedFrac <= 1f && !s.angle.isNaN())
            }
        }
    }

    @Test
    fun everyBuiltInPlayerHasAPortrait() {
        for (o in AiProfile.ROSTER.take(AiProfile.BUILT_IN)) {
            val t = Face.TRAITS[o.key]
            assertNotNull("no portrait for ${o.key}", t)
            assertTrue(o.key, Regex("[0-3][kdblrgw][0-8][0-4][01][0-4]?").matches(t!!))
            val px = Face.pixels(o)!!
            assertEquals(Face.N * Face.N, px.size)
            assertTrue(o.key, px.count { it != 0 } > 100)
        }
        assertEquals(AiProfile.BUILT_IN, Face.TRAITS.size)
        assertNull(Face.pixels(PlayerSpec("T", "", 80, 5, 5, 5, 5, 0, 0, 0, 0, 0, 0, 0).build()))
    }

    /** Not a check: with FACE_SHEET=<file> in the environment it writes every portrait to one PNG, for looking at. */
    @Test
    fun portraitSheet() {
        val path = System.getenv("FACE_SHEET") ?: return
        val k = 5
        val cols = 10
        val list = AiProfile.ROSTER.take(AiProfile.BUILT_IN)
        val cell = Face.N * k + 8
        val img = java.awt.image.BufferedImage(cols * cell, ((list.size + cols - 1) / cols) * cell, java.awt.image.BufferedImage.TYPE_INT_RGB)
        for ((i, o) in list.withIndex()) {
            val px = Face.pixels(o)!!
            val bg = Face.backdrop(o)
            for (y in 0 until Face.N * k) for (x in 0 until Face.N * k) {
                val c = px[(y / k) * Face.N + x / k]
                img.setRGB((i % cols) * cell + 4 + x, (i / cols) * cell + 4 + y, if (c == 0) bg else c)
            }
        }
        javax.imageio.ImageIO.write(img, "png", java.io.File(path))
    }

    @Test
    fun aMadePlayerKeepsItsFace() {
        val a = PlayerSpec("Ada", "", 80, 5, 5, 5, 5, 0, 0x123456, 1, 2, 3, 4, 2, "2k431" + "3")
        val b = PlayerSpec.decode(a.encode())!!
        assertEquals("2k4313", b.face)
        assertEquals(a.encode(), b.encode())
        assertNotNull(Face.pixels(b.build()))
        // saved before faces could be chosen: still loads, with initials
        val old = PlayerSpec.decode("Old||80|5|5|5|5|0|0|0|0|0|0|1")!!
        assertEquals("", old.face)
        assertNull(Face.pixels(old.build()))
        // a broken face is dropped rather than drawn
        assertEquals("", PlayerSpec.decode("X||80|5|5|5|5|0|0|0|0|0|0|1|zz")!!.face)
        // every new player starts with a face that can be drawn
        repeat(200) { assertNotNull(Face.pixels(PlayerSpec.fresh().build())) }
    }

    @Test fun nineBallRacksAsADiamond() {
        val w = World(false); w.rack(Random(3), Game.NINE)
        assertEquals(Table.FOOT_X, w.balls[1].x, 1e-5f); assertEquals(Table.H / 2, w.balls[1].y, 1e-5f)
        // the 9 in the middle of the diamond, level with the 1
        assertEquals(Table.H / 2, w.balls[9].y, 1e-5f); assertTrue(w.balls[9].x > w.balls[1].x)
        for (i in 1..9) assertFalse(w.balls[i].potted)
        for (i in 10..15) { assertTrue(w.balls[i].potted); assertEquals(-2, w.balls[i].pocket) }
        for (a in 1..9) for (b in a + 1..9) assertTrue(hypot(w.balls[a].x - w.balls[b].x, w.balls[a].y - w.balls[b].y) > 2 * R)
        // and the balls left out never come back into play
        val g = EightBall(Mode.PRACTICE, false, Game.NINE)
        repeat(40) { w.log.reset(); w.strike(Random(it).nextFloat() * 6.28f, 6f, 0f, 0f); run(w); if (w.balls[0].potted) g.placeCueDefault(w) }
        for (i in 10..15) assertTrue(w.balls[i].potted)
    }

    @Test fun orientationSurvivesAQuaternion() {
        val rng = Random(11)
        val a = Ball(1); val b = Ball(2); val q = FloatArray(4)
        repeat(500) {
            a.rotate((rng.nextFloat() - 0.5f) * 4f, (rng.nextFloat() - 0.5f) * 4f, (rng.nextFloat() - 0.5f) * 4f)
            a.quat(q)
            assertTrue(q[0] >= 0f)
            b.setQuat(q[0], q[1], q[2], q[3])
            for (i in 0..8) assertEquals("m[$i]", a.m[i], b.m[i], 2e-4f)
        }
        // a copy of the table keeps the way each ball lies
        val w = World(true); w.rack(Random(5))
        val c = w.copy()
        for (i in w.balls.indices) assertTrue(w.balls[i].m.contentEquals(c.balls[i].m))
    }

    @Test fun snookerFullTablePutsColoursBackWhileRedsAreUp() {
        Table.use(true)
        try {
            val w = World(false); w.rack(Random(3), Game.SNOOKER)
            fun pot(id: Int) { w.log.reset(); w.log.potted += id; w.balls[id].potted = true; w.balls[id].pocket = 2 }
            // the free table leaves a potted colour down
            val free = EightBall(Mode.PRACTICE, false, Game.SNOOKER)
            pot(21); free.resolve(w)
            assertTrue(w.balls[21].potted)
            w.rack(Random(3), Game.SNOOKER)
            val g = EightBall(Mode.PRACTICE, false, Game.SNOOKER).also { it.respotColours = true }
            // the black goes in with reds on the table: back on its spot
            pot(21); g.resolve(w)
            assertFalse(w.balls[21].potted)
            assertEquals(Table.spots[10], w.balls[21].x, 1e-4f)
            assertEquals(Table.spots[11], w.balls[21].y, 1e-4f)
            // a red stays down
            pot(1); g.resolve(w)
            assertTrue(w.balls[1].potted)
            // with the reds gone, a colour stays down too
            for (i in 2..15) { w.balls[i].potted = true; w.balls[i].pocket = 0 }
            pot(16); g.resolve(w)
            assertTrue(w.balls[16].potted)
        } finally {
            Table.use(false)
        }
    }

    /** A 9-ball table after the break with balls [on] still up and the shot given by [hit] and [down]. */
    private fun nineShot(on: List<Int>, hit: Int, down: List<Int>, scratch: Boolean = false, rail: Boolean = true): Pair<EightBall, World> {
        val g = EightBall(Mode.TWO_PLAYER, false, Game.NINE); g.breakShot = false; g.ballInHand = false
        val w = World(false); w.rack(Random(2), Game.NINE)
        for (i in 1..9) w.balls[i].potted = i !in on
        w.log.reset(); w.log.firstHit = hit; w.log.railAfterContact = rail
        for (d in down) { w.log.potted += d; w.balls[d].potted = true; w.balls[d].pocket = 0 }
        if (scratch) { w.log.potted += 0; w.balls[0].potted = true }
        return g to w
    }

    @Test fun nineBallRules() {
        // the lowest ball must be hit first, anywhere after: ball in hand anywhere for the other player
        var (g, w) = nineShot(listOf(3, 5, 9), 5, emptyList())
        assertTrue(g.isLegalTarget(w, 3)); assertFalse(g.isLegalTarget(w, 5))
        var o = g.resolve(w); assertNotNull(o.foul); assertEquals(1, g.current); assertTrue(g.ballInHand); assertFalse(g.kitchen)
        // any ball potted off a good hit keeps the turn
        nineShot(listOf(3, 5, 9), 3, listOf(5)).let { (g2, w2) -> o = g2.resolve(w2); assertNull(o.foul); assertEquals(0, g2.current); assertEquals(-1, o.winner) }
        // a combination on the 9 wins
        nineShot(listOf(3, 5, 9), 3, listOf(9)).let { (g2, w2) -> o = g2.resolve(w2); assertEquals(0, o.winner) }
        // the 9 in on a scratch comes back up, and the turn passes with ball in hand
        nineShot(listOf(3, 9), 3, listOf(9), scratch = true).let { (g2, w2) ->
            o = g2.resolve(w2); assertEquals(-1, o.winner); assertFalse(w2.balls[9].potted); assertTrue(o.eightRespotted); assertEquals(1, g2.current); assertTrue(g2.ballInHand)
        }
        // a miss passes the turn without a foul
        nineShot(listOf(3, 9), 3, emptyList()).let { (g2, w2) -> o = g2.resolve(w2); assertNull(o.foul); assertEquals(1, g2.current); assertFalse(g2.ballInHand) }
        // the 9 on the break wins it (the golden break)
        g = EightBall(Mode.TWO_PLAYER, false, Game.NINE)
        w = World(false); w.rack(Random(2), Game.NINE); w.log.reset(); w.log.firstHit = 1; w.log.potted += 9; w.balls[9].potted = true
        assertEquals(0, g.resolve(w).winner)
        // a scratch on the break: ball in hand anywhere, not behind the line
        g = EightBall(Mode.TWO_PLAYER, false, Game.NINE)
        w = World(false); w.rack(Random(2), Game.NINE); w.log.reset(); w.log.firstHit = 1; w.log.potted += 0; w.balls[0].potted = true
        o = g.resolve(w); assertNotNull(o.foul); assertTrue(g.ballInHand); assertFalse(g.kitchen)
        // the break must hit the 1
        g = EightBall(Mode.TWO_PLAYER, false, Game.NINE)
        w = World(false); w.rack(Random(2), Game.NINE); w.log.reset(); w.log.firstHit = 4
        assertNotNull(g.resolve(w).foul)
        assertFalse(EightBall(Mode.TWO_PLAYER, true, Game.NINE).needsCall(w))
    }

    @Test fun theComputerPlaysNineBall() {
        var won = 0
        for (seed in 1..6) {
            val rng = Random(seed)
            val w = World(false); w.rack(rng, Game.NINE)
            val g = EightBall(Mode.VS_AI, false, Game.NINE)
            val prof = AiProfile.ROSTER.take(AiProfile.BUILT_IN).minBy { it.noiseDeg }
            var shots = 0
            while (g.winner < 0 && shots < 300) {
                if (w.balls[0].potted) g.placeCueDefault(w)

                val s = Ai.think(w, g, prof.cue, prof, rng, slips = false, touch = false)
                if (s.place) { assertTrue(g.canPlace(w, s.cueX, s.cueY)); w.balls[0].x = s.cueX; w.balls[0].y = s.cueY }
                g.ballInHand = false
                w.log.reset()
                w.strike(s.angle, s.speedFrac * prof.cue.maxSpeed(), s.side, s.top, s.elev)
                run(w)
                g.resolve(w)
                shots++
            }
            assertTrue("rack $seed did not finish", g.winner >= 0)
            won++
            println("9-ball rack $seed: $shots shots")
        }
        assertEquals(6, won)
    }

    @Test fun theComputerAimsAtTheBallOn() {
        val w = empty(); put(w, 0, 0.6f, 0.6f); put(w, 2, 1.2f, 0.4f); put(w, 6, 1.0f, 0.62f); put(w, 9, 1.8f, 0.9f)
        val g = EightBall(Mode.VS_AI, false, Game.NINE); g.breakShot = false; g.ballInHand = false
        val prof = AiProfile.ROSTER.take(AiProfile.BUILT_IN).minBy { it.noiseDeg }
        var good = 0
        for (seed in 1..8) {
            val sim = w.copy(); sim.log.reset()
            val s = Ai.think(sim, g, prof.cue, prof, Random(seed), slips = false, touch = false)
            sim.strike(s.angle, s.speedFrac * prof.cue.maxSpeed(), s.side, s.top, s.elev); run(sim)
            if (sim.log.firstHit == 2) good++
        }
        assertTrue("hit the 2 first in only $good of 8", good >= 7)
    }

    private fun snookerTable(): World { Table.use(true); return World(false).also { it.rack(Random(4), Game.SNOOKER) } }

    @Test fun snookerRacksOnItsOwnTable() {
        try {
            val w = snookerTable()
            assertEquals(3.4f, Table.W, 0f)
            for (i in 1 until BALLS) assertFalse(w.balls[i].potted)
            for (a in 0 until BALLS) for (b in a + 1 until BALLS)
                assertTrue("$a/$b touch", hypot(w.balls[a].x - w.balls[b].x, w.balls[a].y - w.balls[b].y) > 2 * R)
            // the black on its spot, the reds behind the pink, the cue ball in the D
            assertEquals(Table.spots[10], w.balls[21].x, 1e-5f)
            for (r in 1..15) assertTrue(w.balls[r].x > w.balls[20].x)
            val g = EightBall(Mode.TWO_PLAYER, false, Game.SNOOKER)
            assertTrue(g.canPlace(w, w.balls[0].x, w.balls[0].y))
            assertFalse(g.canPlace(w, Table.HEAD_X + 0.05f, Table.H / 2))
            assertFalse(g.canPlace(w, Table.HEAD_X - 0.02f, Table.H / 2 + Table.D_R + 0.05f))
        } finally { Table.use(false) }
    }

    /** One snooker shot: [hit] first, [down] in, from a fresh rack unless [prep] changes it. */
    private fun snookerShot(g: EightBall, w: World, hit: Int, down: List<Int>, scratch: Boolean = false): Outcome {
        w.log.reset(); w.log.firstHit = hit
        for (d in down) { w.log.potted += d; w.balls[d].potted = true; w.balls[d].pocket = 1 }
        if (scratch) { w.log.potted += 0; w.balls[0].potted = true }
        return g.resolve(w)
    }

    /** The aim line runs all the way to the ghost ball, however long and slow the shot. */
    @Test fun theAimLineReachesTheGhostBallOnTheSnookerTable() {
        Table.use(true)
        try {
            for (speed in floatArrayOf(1.4f, 1.8f, 2.5f, 4f, 7f)) {
                val w = World(false).also { it.rack(Random(1), Game.SNOOKER) }
                for (i in 1 until BALLS) w.balls[i].potted = true
                w.balls[0].potted = false
                w.balls[0].x = 0.1f
                w.balls[0].y = Table.H / 2
                val b = w.balls[1]
                b.potted = false
                b.pocket = -1
                b.x = Table.W - 0.2f
                b.y = Table.H / 2
                val tr = Trace()
                w.trace(0f, speed, 0f, 0f, 0f, 0.1f, tr)
                for (i in 1 until tr.n) {
                    val gap = hypot(tr.pts[i * 2] - tr.pts[i * 2 - 2], tr.pts[i * 2 + 1] - tr.pts[i * 2 - 1])
                    assertTrue("a gap of $gap m in the line at $speed m/s", gap < 0.12f)
                }
                assertEquals("the line at $speed m/s", tr.gx, tr.pts[tr.n * 2 - 2], 1e-4f)
                assertEquals("the line at $speed m/s", tr.gy, tr.pts[tr.n * 2 - 1], 1e-4f)
                if (speed >= 2.5f) assertEquals(1, tr.hitBall)
            }
        } finally {
            Table.use(false)
        }
    }

    @Test fun snookerRules() {
        try {
            var w = snookerTable()
            val g = EightBall(Mode.TWO_PLAYER, false, Game.SNOOKER)
            assertTrue(g.isLegalTarget(w, 3)); assertFalse(g.isLegalTarget(w, 21))
            // a red, then the black: 8 points, and the black comes back up
            var o = snookerShot(g, w, 5, listOf(5)); assertNull(o.foul); assertEquals(1, g.scores[0]); assertTrue(g.colourOn)
            assertTrue(g.isLegalTarget(w, 21)); assertFalse(g.isLegalTarget(w, 6))
            o = snookerShot(g, w, 21, listOf(21)); assertNull(o.foul); assertEquals(8, g.scores[0]); assertEquals(8, g.breakPts)
            assertFalse(w.balls[21].potted); assertEquals(Table.spots[10], w.balls[21].x, 1e-5f); assertFalse(g.colourOn)
            // hitting a colour when on a red: foul, four points to the other player
            o = snookerShot(g, w, 17, emptyList()); assertNotNull(o.foul); assertEquals(4, g.scores[1]); assertEquals(1, g.current); assertEquals(0, g.breakPts)
            // potting the pink when on a red: six away
            o = snookerShot(g, w, 4, listOf(4, 20)); assertNotNull(o.foul); assertEquals(8 + 6, g.scores[0]); assertFalse(w.balls[20].potted)
            // in-off: ball in hand in the D
            o = snookerShot(g, w, 6, emptyList(), scratch = true); assertNotNull(o.foul); assertTrue(g.ballInHand); assertTrue(g.kitchen)
            // the clearance: no reds left, colours in order and they stay down
            w = snookerTable()
            val c = EightBall(Mode.TWO_PLAYER, false, Game.SNOOKER)
            for (r in 1..15) w.balls[r].potted = true
            c.breakShot = false
            assertEquals(listOf(16), c.on(w))
            o = snookerShot(c, w, 16, listOf(16)); assertNull(o.foul); assertTrue(w.balls[16].potted); assertEquals(listOf(17), c.on(w))
            for (k in 17..20) snookerShot(c, w, k, listOf(k))
            assertEquals(2 + 3 + 4 + 5 + 6, c.scores[0])
            o = snookerShot(c, w, 21, listOf(21)); assertEquals(0, o.winner)
            // level on the black: it is re-spotted
            w = snookerTable()
            val t = EightBall(Mode.TWO_PLAYER, false, Game.SNOOKER)
            for (k in 1..20) w.balls[k].potted = true
            t.breakShot = false; t.scores[0] = 20; t.scores[1] = 27
            o = snookerShot(t, w, 21, listOf(21)); assertEquals(-1, o.winner); assertTrue(o.eightRespotted); assertFalse(w.balls[21].potted)
            assertTrue(t.ballInHand); assertFalse(t.canPlayAgain)
            // and now the first foul ends it
            val on = t.current
            w.balls[0].potted = false
            o = snookerShot(t, w, -1, emptyList()); assertEquals(1 - on, o.winner); assertEquals(34, t.scores[1 - on])
            // a foul on the last black ends the frame even when the black stays up
            w = snookerTable()
            val f = EightBall(Mode.TWO_PLAYER, false, Game.SNOOKER)
            for (k in 1..20) w.balls[k].potted = true
            f.breakShot = false; f.scores[0] = 30; f.scores[1] = 28
            o = snookerShot(f, w, -1, emptyList()); assertEquals(1, o.winner)
            // ...unless it leaves the scores level
            f.winner = -1; f.current = 0; f.scores[0] = 35; f.scores[1] = 28; w.balls[0].potted = false
            o = snookerShot(f, w, -1, emptyList()); assertEquals(-1, o.winner); assertTrue(o.eightRespotted)
        } finally { Table.use(false) }
    }

    /** A snooker table with only the balls in [at] on it, the cue ball first, and a game in the middle of a frame. */
    private fun lay(vararg at: Triple<Int, Float, Float>): Pair<EightBall, World> {
        val w = World(false)
        for (b in w.balls) { b.potted = true; b.pocket = -1 }
        for ((i, x, y) in at) { w.balls[i].potted = false; w.balls[i].x = x; w.balls[i].y = y }
        val g = EightBall(Mode.TWO_PLAYER, false, Game.SNOOKER)
        g.breakShot = false; g.ballInHand = false; g.kitchen = false
        return g to w
    }

    /** Plays a shot for real and applies the rules. */
    private fun play(g: EightBall, w: World, angle: Float, speed: Float, elev: Float = 0f): Outcome {
        val start = w.copy()
        g.ballInHand = false
        w.log.reset(); w.strike(angle, speed, 0f, 0f, elev); run(w)
        return g.resolve(w, start)
    }

    @Test fun snookerFreeBall() {
        Table.use(true)
        try {
            val y = Table.H / 2
            // the player missed everything, and the blue hides the only red: the other one has a free ball
            var (g, w) = lay(Triple(0, 1f, y), Triple(1, 2f, y), Triple(19, 1.2f, y), Triple(21, 3f, 0.3f))
            var o = play(g, w, 2.2f, 0.4f)
            // moved a little, so put the cue ball back exactly behind the blue and judge from there
            assertEquals("Foul: 4 points", o.foul)
            g = EightBall(Mode.TWO_PLAYER, false, Game.SNOOKER); g.breakShot = false; g.ballInHand = false
            w = lay(Triple(0, 1f, y), Triple(1, 2f, y), Triple(19, 1.2f, y), Triple(21, 3f, 0.3f)).second
            o = snookerShot(g, w, -1, emptyList())
            assertTrue(g.freeBall); assertTrue(g.canPlayAgain); assertEquals("a free ball", g.onText(w)); assertTrue(g.isLegalTarget(w, 19))
            // the blue goes as a red: one point, back on its spot, and a colour is on
            o = snookerShot(g, w, 19, listOf(19)); assertNull(o.foul); assertEquals(1 + 4, g.scores[1]); assertTrue(g.colourOn); assertFalse(g.freeBall); assertFalse(w.balls[19].potted)
            // nothing in the way: no free ball
            w = lay(Triple(0, 1f, y), Triple(1, 2f, y), Triple(19, 1.2f, 0.2f)).second
            g = EightBall(Mode.TWO_PLAYER, false, Game.SNOOKER); g.breakShot = false; g.ballInHand = false
            snookerShot(g, w, -1, emptyList()); assertFalse(g.freeBall); assertTrue(g.canPlayAgain)
            // one edge of the red hidden is enough
            w = lay(Triple(0, 1f, y), Triple(1, 2f, y), Triple(19, 1.5f, y + 1.2f * Table.R)).second
            g = EightBall(Mode.TWO_PLAYER, false, Game.SNOOKER); g.breakShot = false; g.ballInHand = false
            snookerShot(g, w, -1, emptyList()); assertTrue(g.freeBall)
            // a free ball left as the snooker is a foul
            g.freeBall = true
            val before = lay(Triple(0, 1f, y), Triple(1, 2f, y), Triple(19, 1.2f, y)).second
            val after = before.copy(); after.log.reset(); after.log.firstHit = 19
            assertEquals(4, g.judge(before, after)[1])
            after.balls[19].y = 0.2f
            assertEquals(0, g.judge(before, after)[1])
        } finally { Table.use(false) }
    }

    @Test fun snookerTouchingBallAndJump() {
        Table.use(true)
        try {
            val y = Table.H / 2
            // resting against the red: played away from it is fair, though nothing else is hit
            val touch = 1f + 2f * Table.R
            var (g, w) = lay(Triple(0, 1f, y), Triple(1, touch, y), Triple(21, 3f, 0.3f))
            assertEquals(listOf(1), g.touching(w))
            var o = play(g, w, Math.PI.toFloat(), 0.8f); assertNull(o.foul); assertEquals(1, g.current); assertEquals(touch, w.balls[1].x, 1e-5f)
            // played into it: a push
            lay(Triple(0, 1f, y), Triple(1, touch, y), Triple(21, 3f, 0.3f)).let { g = it.first; w = it.second }
            o = play(g, w, 0f, 1.5f); assertEquals("Push shot: 4 points", o.foul)
            // jumped over the blue on to the red: a foul, worth four
            lay(Triple(0, 1f, y), Triple(19, 1.2f, y), Triple(1, 2f, y), Triple(21, 3f, 0.3f)).let { g = it.first; w = it.second }
            o = play(g, w, 0f, 3.5f, 0.75f); assertEquals(1, w.log.firstHit); assertEquals("Jump shot: 4 points", o.foul)
        } finally { Table.use(false) }
    }

    @Test fun snookerPlayAgainMissAndConcede() {
        Table.use(true)
        try {
            val y = Table.H / 2
            fun table() = lay(Triple(0, 1f, y), Triple(1, 2f, y), Triple(2, 2.4f, 0.4f), Triple(3, 2.4f, 1.2f), Triple(16, 0.7f, 0.5f), Triple(21, 3f, 0.3f))
            var (g, w) = table()
            // without the miss rule the shot can only be handed back as the balls lie
            var o = play(g, w, 1.5f, 1f)
            assertNotNull(o.foul); assertEquals(1, g.current); assertTrue(g.canPlayAgain); assertFalse(g.canPutBack)
            assertFalse(g.choose(w, EightBall.PUT_BACK))
            val x = w.balls[0].x
            assertTrue(g.choose(w, EightBall.PLAY_AGAIN)); assertEquals(0, g.current); assertEquals(x, w.balls[0].x, 0f); assertEquals(4, g.scores[1])
            // it cannot be asked twice
            assertFalse(g.choose(w, EightBall.PLAY_AGAIN))
            // with it: put back twice, and the third miss with a red there to be hit full loses the frame
            table().let { g = it.first; w = it.second }
            g.missRule = true
            for (k in 1..2) {
                o = play(g, w, 1.5f, 1f); assertEquals("Foul and a miss: 4 points", o.foul); assertTrue(g.canPutBack)
                if (k == 1) {
                    // a game left here and continued still has the choice
                    val r = EightBall(Mode.TWO_PLAYER, false, Game.SNOOKER); r.loadFoul(g.saveFoul().split("\t"))
                    assertTrue(r.canPutBack && r.canPlayAgain && r.missRule)
                    r.current = 1; r.breakShot = false
                    val c = w.copy(); assertTrue(r.choose(c, EightBall.PUT_BACK)); assertEquals(1f, c.balls[0].x, 0f); assertEquals(1, r.misses)
                }
                assertTrue(g.choose(w, EightBall.PUT_BACK)); assertEquals(1f, w.balls[0].x, 0f); assertEquals(y, w.balls[0].y, 0f); assertEquals(0, g.current)
                assertEquals(k == 2, g.lastChance)
            }
            o = play(g, w, 1.5f, 1f); assertEquals(1, o.winner); assertEquals("Three misses", o.foul)
            // a player who needs the other to foul is never called for a miss, and only they may concede
            table().let { g = it.first; w = it.second }
            g.missRule = true
            assertFalse(g.canConcede(w))
            g.scores[1] = 80
            assertTrue(g.canConcede(w)); assertTrue(g.hopeless(w))
            o = play(g, w, 1.5f, 1f); assertEquals("Foul: 4 points", o.foul); assertFalse(g.canPutBack)
            assertFalse(g.canConcede(w)); g.choose(w, EightBall.PLAY_AGAIN)
            assertTrue(g.choose(w, EightBall.CONCEDE)); assertEquals(1, g.winner)
        } finally { Table.use(false) }
    }

    @Test fun theComputerPlaysASnookerFrame() {
        try {
            val prof = AiProfile.ROSTER.take(AiProfile.BUILT_IN).minBy { it.noiseDeg }
            for (seed in 1..2) {
                val rng = Random(seed)
                val w = snookerTable()
                val g = EightBall(Mode.VS_AI, false, Game.SNOOKER)
                var shots = 0
                var fouls = 0
                while (g.winner < 0 && shots < 400) {
                    if (w.balls[0].potted) g.placeCueDefault(w)
                    val s = Ai.think(w, g, prof.cue, prof, rng, slips = false, touch = false)
                    if (s.place) { assertTrue(g.canPlace(w, s.cueX, s.cueY)); w.balls[0].x = s.cueX; w.balls[0].y = s.cueY }
                    g.ballInHand = false
                    w.log.reset()
                    w.strike(s.angle, s.speedFrac * prof.cue.maxSpeed(), s.side, s.top, s.elev)
                    run(w)
                    if (g.resolve(w).foul != null) fouls++
                    shots++
                }
                println("snooker frame $seed: $shots shots, $fouls fouls, ${g.scores[0]}-${g.scores[1]}")
                assertTrue("frame $seed did not finish", g.winner >= 0)
            }
        } finally { Table.use(false) }
    }

    @Test fun everyDrillSitsCleanlyOnItsTable() {
        try {
            assertEquals(Drills.ALL.size, Drills.ALL.map { it.key }.toSet().size)
            for (d in Drills.ALL) {
                Table.use(d.game == Game.SNOOKER)
                val w = World(false); d.place(w, Random(1))
                val on = (0 until BALLS).filter { !w.balls[it].potted }
                assertTrue(d.name, on.size > 1)
                for (a in on) {
                    val b = w.balls[a]
                    assertTrue("${d.name}: ball $a off the cloth", b.x >= Table.R * 0.99f && b.x <= Table.W - Table.R * 0.99f && b.y >= Table.R * 0.99f && b.y <= Table.H - Table.R * 0.99f)
                    for (o in on) if (o > a) assertTrue("${d.name}: $a and $o touch", hypot(b.x - w.balls[o].x, b.y - w.balls[o].y) > 2 * Table.R)
                }
                if (d.inOrder) assertEquals(on.filter { it > 0 }.min(), d.next(w))
                // and nothing moves until it is hit
                w.step(Phys.TICK); assertFalse(d.name, w.moving())
            }
        } finally { Table.use(false) }
    }

    @Test fun tableStateCrossesExactly() {
        val w = World(false); w.rack(Random(9), Game.EIGHT)
        w.log.reset(); w.strike(0.03f, 7f, 0.1f, -0.2f); run(w)
        val line = Net.state(w)
        val v = World(false)
        assertTrue(Net.applyState(v, line.split("\t")))
        for (k in 0 until BALLS) {
            assertEquals(w.balls[k].x.toRawBits(), v.balls[k].x.toRawBits())
            assertEquals(w.balls[k].potted, v.balls[k].potted)
            assertEquals(w.balls[k].pocket, v.balls[k].pocket)
        }
        assertEquals(w.log.firstHit, v.log.firstHit); assertEquals(w.log.potted, v.log.potted); assertEquals(w.log.railAfterContact, v.log.railAfterContact)
        val sh = Net.Shot(1.234567f, 0.7f, -0.01f, 0.02f, 0.1f, true, 0.5f, 0.6f, 3)
        val q = Net.shot(sh).split("\t")
        assertEquals(sh.angle.toRawBits(), Net.pf(q[1]).toRawBits())
        assertEquals("Ann", Net.hello(Net.Hello("Ann", "1b100", 5, CueConfig.house())).split("\t")[2])
    }

    @Test fun theSnookerBreakIsAThinClipOffTheReds() {
        Table.use(true)
        try {
            val bots = AiProfile.ROSTER.take(AiProfile.BUILT_IN)
            var fouls = 0
            var back = 0
            var n = 0
            val t0 = System.nanoTime()
            for (seed in 0 until 24) {
                val w = World(false).also { it.rack(Random(seed), Game.SNOOKER) }
                val g = EightBall(Mode.VS_AI, false, Game.SNOOKER)
                val prof = bots[seed % bots.size]
                val s = Ai.think(w, g, prof.cue, prof, Random(seed))
                assertTrue("the break is played from the D", g.canPlace(w, s.cueX, s.cueY))
                w.balls[0].x = s.cueX; w.balls[0].y = s.cueY
                w.log.reset(); w.strike(s.angle, s.speedFrac * prof.cue.maxSpeed(), s.side, s.top, s.elev); run(w)
                // never a colour first: the yellow, green and brown sit right beside the cue ball
                assertTrue("seed $seed: the break hit ball ${w.log.firstHit} first", w.log.firstHit in 1..15)
                assertTrue("seed $seed: a break at ${s.speedFrac} of full pace is a smash, not a clip", s.speedFrac <= 0.7f)
                if (g.judge(World(false).also { it.rack(Random(seed), Game.SNOOKER) }, w)[1] > 0) fouls++
                if (!w.balls[0].potted && w.balls[0].x < Table.W * 0.5f) back++
                n++
            }
            println("snooker breaks: $n, fouls $fouls, cue ball back in the baulk half $back, ${(System.nanoTime() - t0) / 1_000_000 / n} ms each")
            assertTrue("too many breaks fouled: $fouls of $n", fouls <= 2)
            assertTrue("the cue ball should mostly come back up the table: $back of $n", back >= n * 2 / 3)
        } finally { Table.use(false) }
    }

    /** The best snooker player breaks off as Ronnie O'Sullivan does: the last red, three cushions, and the cue ball back on the baulk cushion. */
    @Test fun theBestBreakOffEndsOnTheBaulkCushion() {
        Table.use(true)
        try {
            val prof = AiProfile.ROSTER.first { it.name == "Ronan O'Solliman" }
            var home = 0
            val n = 12
            for (seed in 0 until n) {
                val w = World(false).also { it.rack(Random(seed), Game.SNOOKER) }
                val base = w.copy()
                val g = EightBall(Mode.VS_AI, false, Game.SNOOKER)
                val s = Ai.think(w, g, prof.cue, prof, Random(seed))
                w.balls[0].x = s.cueX; w.balls[0].y = s.cueY
                w.log.reset(); w.strike(s.angle, s.speedFrac * prof.cue.maxSpeed(), s.side, s.top, s.elev); run(w)
                if (g.judge(base, w)[1] == 0 && w.balls[0].x < R + 0.2f) home++
            }
            println("Ronan's break-off came back to the baulk cushion in $home of $n")
            assertTrue("back on the baulk cushion only $home of $n times", home >= n * 2 / 3)
        } finally { Table.use(false) }
    }

    /** Two of the best at snooker: they should build breaks, not trade single pots. */
    @Test fun theBestSnookerPlayersBuildBreaks() {
        Table.use(true)
        try {
            val prof = AiProfile.ROSTER.filter { it.depth == 2 }.minBy { it.noiseDeg }
            var visits = 0
            var points = 0
            var slowest = 0L
            for (seed in 1..2) {
                val rng = Random(seed)
                val w = World(false).also { it.rack(rng, Game.SNOOKER) }
                val g = EightBall(Mode.VS_AI, false, Game.SNOOKER)
                var last = -1
                var shots = 0
                while (g.winner < 0 && shots < 70) {
                    if (g.current != last) visits++
                    last = g.current
                    if (w.balls[0].potted) g.placeCueDefault(w)
                    if (g.hopeless(w) && g.choose(w, EightBall.CONCEDE)) break
                    val t0 = System.nanoTime()
                    val s = Ai.think(w, g, prof.cue, prof, rng)
                    slowest = max(slowest, (System.nanoTime() - t0) / 1_000_000)
                    val ask = Ai.ask(g, s, prof)
                    if (ask != 0 && g.choose(w, ask)) continue
                    if (s.place && g.canPlace(w, s.cueX, s.cueY)) { w.balls[0].x = s.cueX; w.balls[0].y = s.cueY }
                    g.ballInHand = false
                    val start = w.copy()
                    w.log.reset(); w.strike(s.angle, s.speedFrac * prof.cue.maxSpeed(), s.side, s.top, s.elev); run(w)
                    g.resolve(w, start)
                    shots++
                }
                points += g.scores[0] + g.scores[1]
                // what the name cards show of each player's last visit, and that it survives being saved
                for (k in 0..1) {
                    assertEquals(g.visit[k].isEmpty(), g.visitPts[k] == 0)
                    assertTrue(g.visit[k].size <= g.visitPts[k])
                }
                val back = EightBall(Mode.VS_AI, false, Game.SNOOKER).also { it.loadVisits(g.saveVisits()) }
                for (k in 0..1) { assertEquals(g.visit[k], back.visit[k]); assertEquals(g.visitPts[k], back.visitPts[k]) }
            }
            println("snooker breaks built: $points points in $visits visits, slowest shot thought over for $slowest ms")
            assertTrue("$points points in $visits visits is not break building", points >= visits * 4)
        } finally { Table.use(false) }
    }

    @Test fun twoPhonesPlayAGameOverASocket() {
        for (kind in listOf(Game.EIGHT, Game.SNOOKER)) try {
            Table.use(kind == Game.SNOOKER)
            val server = java.net.ServerSocket(0)
            val inbox = arrayOf(java.util.concurrent.LinkedBlockingQueue<String>(), java.util.concurrent.LinkedBlockingQueue<String>())
            var hostSock: java.net.Socket? = null
            val t = Thread { hostSock = server.accept() }; t.start()
            val guestSock = java.net.Socket("127.0.0.1", server.localPort); t.join()
            val links = arrayOf(
                Link(hostSock!!.getInputStream(), hostSock!!.getOutputStream(), hostSock!!),
                Link(guestSock.getInputStream(), guestSock.getOutputStream(), guestSock),
            )
            for (k in 0..1) links[k].onLine = { inbox[k].put(it) }
            // both phones rack from the same seed
            val worlds = Array(2) { World(false).also { w -> w.rack(Random(77), kind) } }
            val games = Array(2) { EightBall(Mode.TWO_PLAYER, false, kind).also { it.missRule = true } }
            // in snooker players who foul now and then, so that what can be asked for after one is played through too
            val prof = AiProfile.ROSTER.take(AiProfile.BUILT_IN).sortedBy { it.noiseDeg }.let { if (kind == Game.SNOOKER) it.last() else it[0] }
            var asked = 0
            val rng = Random(5)
            var shots = 0
            while (games[0].winner < 0 && shots < 300) {
                val who = games[0].current
                val other = 1 - who
                val w = worlds[who]
                val g = games[who]
                if (w.balls[0].potted) { g.placeCueDefault(w); worlds[other].balls[0].set(w.balls[0]); games[other].placeCueDefault(worlds[other]) }
                val s = Ai.think(w, g, prof.cue, prof, rng, slips = false, touch = false)
                val pick = if (g.hopeless(w)) EightBall.CONCEDE else if (g.canPutBack && rng.nextBoolean()) EightBall.PUT_BACK else if (g.canPlayAgain && rng.nextInt(3) == 0) EightBall.PLAY_AGAIN else 0
                if (pick != 0) {
                    assertTrue(g.choose(w, pick)); assertTrue(games[other].choose(worlds[other], pick)); asked++
                    for (k in 0 until BALLS) assertEquals(w.balls[k].x.toRawBits(), worlds[other].balls[k].x.toRawBits())
                    assertEquals(games[0].current, games[1].current)
                    continue
                }
                if (s.place && g.canPlace(w, s.cueX, s.cueY)) { w.balls[0].x = s.cueX; w.balls[0].y = s.cueY }
                val start = w.copy()
                links[who].send(Net.shot(Net.Shot(s.angle, s.speedFrac, s.side, s.top, s.elev, g.ballInHand, w.balls[0].x, w.balls[0].y, s.pocket)))
                g.ballInHand = false
                w.log.reset(); w.strike(s.angle, s.speedFrac * prof.cue.maxSpeed(), s.side, s.top, s.elev); run(w)
                // as on the phone: the shooter sends its table and takes it back through the same message
                val mine = Net.state(w)
                links[who].send(mine)
                assertTrue(Net.applyState(w, mine.split("\t")))
                // the other phone plays the shot it was sent, then takes the shooter's table
                val shotLine = inbox[other].poll(5, java.util.concurrent.TimeUnit.SECONDS)!!.split("\t")
                assertEquals("SHOT", shotLine[0])
                val v = worlds[other]
                if (shotLine[6] == "1") { v.balls[0].x = Net.pf(shotLine[7]); v.balls[0].y = Net.pf(shotLine[8]) }
                games[other].ballInHand = false
                val start2 = v.copy()
                v.log.reset(); v.strike(Net.pf(shotLine[1]), Net.pf(shotLine[2]) * prof.cue.maxSpeed(), Net.pf(shotLine[3]), Net.pf(shotLine[4]), Net.pf(shotLine[5])); run(v)
                val st = inbox[other].poll(5, java.util.concurrent.TimeUnit.SECONDS)!!.split("\t")
                // the other phone's own run of the shot must already end where the shooter's did:
                // the snap after it is only a safety net, not what makes the two tables agree
                for (k in 0 until BALLS) {
                    assertEquals("$kind shot $shots: ball $k potted on its own run", w.balls[k].potted, v.balls[k].potted)
                    if (!w.balls[k].potted) {
                        assertEquals("$kind shot $shots: ball $k x on its own run", w.balls[k].x, v.balls[k].x, 0f)
                        assertEquals("$kind shot $shots: ball $k y on its own run", w.balls[k].y, v.balls[k].y, 0f)
                    }
                }
                assertTrue(Net.applyState(v, st))
                val o1 = games[who].resolve(w, start)
                val o2 = games[other].resolve(v, start2)
                assertEquals(games[0].freeBall, games[1].freeBall); assertEquals(games[0].canPutBack, games[1].canPutBack)
                assertEquals(o1.foul, o2.foul); assertEquals(o1.winner, o2.winner)
                assertEquals(games[0].current, games[1].current)
                assertArrayEquals(games[0].scores, games[1].scores)
                assertEquals(games[0].groups.toList(), games[1].groups.toList())
                for (k in 0 until BALLS) {
                    assertEquals("ball $k after shot $shots", w.balls[k].potted, v.balls[k].potted)
                    assertEquals(w.balls[k].x.toRawBits(), v.balls[k].x.toRawBits())
                }
                shots++
            }
            assertTrue("$kind game over the link did not finish", games[0].winner >= 0)
            assertEquals(games[0].winner, games[1].winner)
            if (kind == Game.SNOOKER) assertTrue("nothing was asked for after a foul", asked > 0)
            println("$kind over a socket: $shots shots, $asked asked for after fouls, winner ${games[0].winner}")
            for (l in links) l.close(); server.close()
        } finally { Table.use(false) }
    }

    @Test fun aTournamentRunsToAChampion() {
        for (n in 2..8) {
            val es = (0 until n).map { Tournament.Entrant("P$it", if (it % 2 == 0) -1 else it) }
            val t = Tournament(es, 0, 1, n * 31)
            assertEquals(if (n <= 2) 2 else if (n <= 4) 4 else 8, t.size)
            // nobody meets a bye in a played match, and everyone is in the draw once
            val firsts = t.matches.filter { it.round == 0 }
            assertEquals(n, firsts.sumOf { (if (it.a >= 0) 1 else 0) + (if (it.b >= 0) 1 else 0).toInt() })
            assertTrue(firsts.all { it.a >= 0 })
            // the byes are spread over the two halves of the draw
            if (t.size == 8 && n >= 6) assertTrue(firsts.take(2).any { it.b >= 0 } && firsts.drop(2).any { it.b >= 0 })
            var guard = 0
            while (t.champion < 0 && guard++ < 20) {
                val ready = t.matches.filter { it.ready }
                assertTrue("stuck with $n players", ready.isNotEmpty())
                // matches of a round go on at the same time, finished in any order
                for (m in ready.reversed()) t.report(m.id, m.a < m.b, 2, 1)
            }
            assertEquals(0, t.champion)
            val back = Tournament.decode(t.encode())!!
            assertEquals(t.champion, back.champion)
            assertEquals(t.entrants.map { it.name }, back.entrants.map { it.name })
            assertEquals(t.lines(), back.lines())
        }
        assertNull(Tournament.decode("nonsense"))
    }

    @Test fun twoComputerPlayersPlayAMatchOutOfSight() {
        val p = AiProfile.ROSTER.take(AiProfile.BUILT_IN)
        val f = Tournament.simulate(Game.EIGHT, 1, p[0], p[1], Random(4))
        assertEquals(2, maxOf(f[0], f[1]))
        assertTrue(minOf(f[0], f[1]) <= 1)
        println("best of 3, simulated: ${f[0]}-${f[1]}")
    }
}
