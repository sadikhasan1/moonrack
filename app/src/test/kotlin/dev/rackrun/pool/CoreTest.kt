package dev.rackrun.pool

import dev.rackrun.pool.core.*
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.random.Random

class CoreTest {
    private val R = Table.R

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
        val jump = shot(0.7f)
        println("jump shot first hit: ${jump.log.firstHit}, cue ball ends at x=${jump.balls[0].x}")
        assertEquals(3, jump.log.firstHit)
        assertTrue(!jump.balls[0].potted)
        // an ordinary firm hit, not only a full-power one, clears a blocker that is close in front
        for ((gap, speed, elev) in listOf(Triple(0.2f, 3.5f, 0.7f), Triple(0.15f, 3.5f, 0.8f), Triple(0.25f, 4.5f, 0.5f), Triple(0.4f, 5f, 0.6f))) {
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
}
