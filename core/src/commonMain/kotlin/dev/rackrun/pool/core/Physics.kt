package dev.rackrun.pool.core

import kotlin.jvm.JvmField
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

import kotlin.random.Random

// Trig, not kotlin.math: two devices playing over a link must work a shot out to the same bits,
// on every phone, Android version and browser, so sine and cosine are worked out here.
private fun cos(x: Float): Float = Trig.cos(x.toDouble()).toFloat()
private fun sin(x: Float): Float = Trig.sin(x.toDouble()).toFloat()

private val R: Float get() = Table.R

/**
 * Balls in every world: the cue ball, then 1 to 15, then snooker's six colours (16 yellow to 21
 * black). A game leaves the ones it does not use off the table, potted with pocket -2.
 */
const val BALLS = 22

/** What is right behind the cue ball, see [World.cueBehind]. */
const val BEHIND_CUSHION = 1
const val BEHIND_BALL = 2

/** Takes ball [b] out of the game: off the table and never counted as potted into a pocket. */
fun putAway(b: Ball) {
    b.stop()
    b.potted = true
    b.pocket = -2
    b.potTime = -100f
}
private val D2: Float get() = 4f * R * R

object Phys {
    const val TICK = 1f / 240f
    const val G = 9.81f
    const val MU_SLIDE = 0.2f
    const val MU_ROLL = 0.022f
    const val SPIN_DECEL = 0.4f
    const val E_BALL = 0.95f
    const val MU_CUSHION = 0.14f

    /** Friction between two balls: gives throw and passes sidespin from one ball to the next. */
    const val MU_BALL = 0.06f
    val MAX_MOVE: Float get() = 0.25f * R

    /**
     * How the cloth plays, from -1 to 1. Below zero it grips: the balls roll less far, and spin
     * bites harder on the cloth and the cushions and lasts longer. Above zero it is slick and
     * fast: the balls run on, and spin does less. Zero is the standard table.
     */
    @JvmField var cloth = 0f
    val muRoll: Float get() = MU_ROLL * (1f - 0.35f * cloth)
    val muSlide: Float get() = MU_SLIDE * (1f - 0.35f * cloth)
    val muCushion: Float get() = MU_CUSHION * (1f - 0.4f * cloth)
    val spinDecel: Float get() = SPIN_DECEL * (1f + 0.4f * cloth)
    /** Cue elevation (radians) from which a firm hit makes the cue ball jump, and how much of the downward blow comes back as lift. */
    const val JUMP_ELEV = 0.698f // 40 degrees
    const val JUMP_GAIN = 0.6f

    /** Below the jump a raised cue bites: past [SWERVE_ELEV] side bends the ball harder, up to [SWERVE_MAX] times as hard at the jump angle. */
    const val SWERVE_ELEV = 0.38f
    /** Room behind the cue ball, in ball radii, that a level cue needs to strike it low. */
    const val CUE_ROOM = 3f
    /** Cue elevation, in radians, that reaches down over a cushion or ball right behind the cue ball. */
    const val SCREW_ELEV = 0.35f // 20 degrees
    const val SWERVE_MAX = 1.8f
    const val JUMP_MIN = 0.45f
    /** The fastest the ball can leave the cloth: about 15 cm of height, so a hard jump does not sail off the table. */
    const val JUMP_MAX = 1.7f
    /** A ball this far off the cloth clears another ball or a cushion. */
    val CLEAR_BALL: Float get() = 1.3f * R
}

class Ball(val id: Int) {
    var x = 0f
    var y = 0f
    var vx = 0f
    var vy = 0f

    /** Surface speed from roll spin: the ball rolls without sliding when (wx, wy) == (vx, vy). */
    var wx = 0f
    var wy = 0f

    /** Sidespin as surface speed (R * omega_z). */
    var s = 0f
    var potted = false
    var pocket = -1
    var potTime = 0f

    /** Height of the ball above the cloth and its vertical speed, for a jump shot. */
    var z = 0f
    var vz = 0f

    /** Cushion contacts during the current shot, and where the last one was. */
    var railHits = 0

    /** Touches on a pocket jaw during the current shot. */
    var jawHits = 0
    var railX = 0f
    var railY = 0f

    /** Orientation matrix, row-major, for drawing only. */
    val m = floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f)
    var dirty = true
    private var rotations = 0

    val active: Boolean get() = vx != 0f || vy != 0f || wx != 0f || wy != 0f || z > 0f || vz != 0f

    fun set(o: Ball) {
        x = o.x; y = o.y; vx = o.vx; vy = o.vy; wx = o.wx; wy = o.wy; s = o.s
        potted = o.potted; pocket = o.pocket; potTime = o.potTime; z = o.z; vz = o.vz
        // and the way it lies, so a copy of the table looks the same
        if (!m.contentEquals(o.m)) { o.m.copyInto(m); dirty = true }
    }

    /** The orientation as a unit quaternion (w, x, y, z) in [q]. */
    fun quat(q: FloatArray) {
        val tr = m[0] + m[4] + m[8]
        if (tr > 0f) {
            val k = 0.5f / sqrt(tr + 1f)
            q[0] = 0.25f / k; q[1] = (m[7] - m[5]) * k; q[2] = (m[2] - m[6]) * k; q[3] = (m[3] - m[1]) * k
        } else if (m[0] > m[4] && m[0] > m[8]) {
            val k = 2f * sqrt(1f + m[0] - m[4] - m[8])
            q[0] = (m[7] - m[5]) / k; q[1] = 0.25f * k; q[2] = (m[1] + m[3]) / k; q[3] = (m[2] + m[6]) / k
        } else if (m[4] > m[8]) {
            val k = 2f * sqrt(1f + m[4] - m[0] - m[8])
            q[0] = (m[2] - m[6]) / k; q[1] = (m[1] + m[3]) / k; q[2] = 0.25f * k; q[3] = (m[5] + m[7]) / k
        } else {
            val k = 2f * sqrt(1f + m[8] - m[0] - m[4])
            q[0] = (m[3] - m[1]) / k; q[1] = (m[2] + m[6]) / k; q[2] = (m[5] + m[7]) / k; q[3] = 0.25f * k
        }
        // one sign for the same turn, so it is written down the same way each time
        if (q[0] < 0f) for (i in 0..3) q[i] = -q[i]
    }

    /** Sets the orientation from a quaternion (w, x, y, z), which need not be quite of unit length. */
    fun setQuat(w0: Float, x0: Float, y0: Float, z0: Float) {
        val n = sqrt(w0 * w0 + x0 * x0 + y0 * y0 + z0 * z0)
        if (n < 1e-6f) return
        val w = w0 / n; val x = x0 / n; val y = y0 / n; val z = z0 / n
        m[0] = 1f - 2f * (y * y + z * z); m[1] = 2f * (x * y - z * w); m[2] = 2f * (x * z + y * w)
        m[3] = 2f * (x * y + z * w); m[4] = 1f - 2f * (x * x + z * z); m[5] = 2f * (y * z - x * w)
        m[6] = 2f * (x * z - y * w); m[7] = 2f * (y * z + x * w); m[8] = 1f - 2f * (x * x + y * y)
        dirty = true
    }

    fun stop() {
        vx = 0f; vy = 0f; wx = 0f; wy = 0f; s = 0f
    }

    /** Rotates the orientation by the rotation vector (ax, ay, az), whose length is the angle. */
    fun rotate(ax: Float, ay: Float, az: Float) {
        val ang = sqrt(ax * ax + ay * ay + az * az)
        if (ang < 1e-7f) return
        val kx = ax / ang
        val ky = ay / ang
        val kz = az / ang
        val c = cos(ang)
        val sn = sin(ang)
        val t = 1f - c
        val r00 = c + kx * kx * t
        val r01 = kx * ky * t - kz * sn
        val r02 = kx * kz * t + ky * sn
        val r10 = ky * kx * t + kz * sn
        val r11 = c + ky * ky * t
        val r12 = ky * kz * t - kx * sn
        val r20 = kz * kx * t - ky * sn
        val r21 = kz * ky * t + kx * sn
        val r22 = c + kz * kz * t
        for (col in 0..2) {
            val a = m[col]
            val b = m[3 + col]
            val d = m[6 + col]
            m[col] = r00 * a + r01 * b + r02 * d
            m[3 + col] = r10 * a + r11 * b + r12 * d
            m[6 + col] = r20 * a + r21 * b + r22 * d
        }
        dirty = true
        if (++rotations % 200 == 0) orthonormalize()
    }

    private fun orthonormalize() {
        var n = sqrt(m[0] * m[0] + m[1] * m[1] + m[2] * m[2])
        m[0] /= n; m[1] /= n; m[2] /= n
        val d = m[0] * m[3] + m[1] * m[4] + m[2] * m[5]
        m[3] -= d * m[0]; m[4] -= d * m[1]; m[5] -= d * m[2]
        n = sqrt(m[3] * m[3] + m[4] * m[4] + m[5] * m[5])
        m[3] /= n; m[4] /= n; m[5] /= n
        m[6] = m[1] * m[5] - m[2] * m[4]
        m[7] = m[2] * m[3] - m[0] * m[5]
        m[8] = m[0] * m[4] - m[1] * m[3]
    }
}

/** What happened during the current shot; the rules read this once the balls stop. */
class ShotLog {
    var firstHit = -1
    val potted = ArrayList<Int>()
    var railAfterContact = false
    var cushionHits = 0

    /** Times the cue ball has met another ball, and a cushion or jaw: the aiming guide stops at the next of either. */
    var cueContacts = 0
    var cueRails = 0

    /** The cue ball passed over a ball before it had touched one: a foul in snooker. */
    var jumped = false

    /** The first ball was struck with the cue ball still where it lay: it was pushed, not hit. */
    var pushed = false
    var startX = 0f
    var startY = 0f

    /** Where the cue ball was at its first contact, and the direction the ball it hit left in. */
    var hitX = 0f
    var hitY = 0f
    var hitNx = 0f
    var hitNy = 0f

    fun reset() {
        firstHit = -1
        potted.clear()
        railAfterContact = false
        cushionHits = 0
        cueContacts = 0
        cueRails = 0
        jumped = false
        pushed = false
    }
}

class Sound(val type: Int, val vol: Float) {
    companion object {
        const val BALL = 0
        const val CUSHION = 1
        const val POCKET = 2
        const val CUE = 3
        const val CLICK = 4
    }
}

/** The predicted path of a shot up to and just past the cue ball's first contact. Points are x, y pairs. */
class Trace(private val cap: Int = CAP) {
    companion object {
        /** Room for the longest path [World.trace] follows, so that a slow ball's line is never cut off on the way. */
        const val CAP = 810
    }


    val pts = FloatArray(cap * 2)
    var n = 0
    val after = FloatArray(cap * 2)
    var an = 0
    var hitBall = -1

    /** True when the ball came to rest before it reached a ball or a cushion. */
    var stopped = false

    /** Cue ball position at contact (or where its path ends). */
    var gx = 0f
    var gy = 0f

    /** Direction the object ball leaves in. */
    var nx = 0f
    var ny = 0f

    fun add(x: Float, y: Float) {
        if (n < cap) {
            pts[n * 2] = x; pts[n * 2 + 1] = y; n++
        }
    }

    fun addAfter(x: Float, y: Float) {
        if (an < cap) {
            after[an * 2] = x; after[an * 2 + 1] = y; an++
        }
    }
}

/**
 * The balls and their motion. Stepping is deterministic: the same strike on the same layout gives
 * the same result whether [visual] is on or not, so the computer player can try shots on a copy.
 */
class World(val visual: Boolean = true) {
    val balls = Array(BALLS) { Ball(it) }
    val log = ShotLog()
    val sounds = ArrayList<Sound>()
    var time = 0f
    private var scratch: World? = null

    fun copy(): World {
        val w = World(false)
        for (i in balls.indices) w.balls[i].set(balls[i])
        return w
    }

    fun moving(): Boolean {
        for (b in balls) if (!b.potted && b.active) return true
        return false
    }

    /** Racks for [game]: the 8-ball triangle, or the 9-ball diamond with balls 10 to 15 put away. */
    fun rack(rng: Random, game: Game) {
        when (game) {
            Game.EIGHT -> rack(rng)
            Game.NINE -> rack9(rng)
            Game.SNOOKER -> rackSnooker(rng)
        }
    }

    /** Snooker: fifteen reds in a triangle just behind the pink, and the colours on their spots. */
    fun rackSnooker(rng: Random) {
        val gap = 0.0004f
        val dy = 2f * R + gap
        val dx = dy * 0.8660254f
        val x0 = Table.spots[8] + 2f * R + 0.003f
        var id = 1
        for (row in 0..4) for (k in 0..row) {
            val b = balls[id++]
            b.stop()
            b.potted = false
            b.pocket = -1
            b.x = x0 + row * dx
            b.y = Table.H / 2 + (k - row / 2f) * dy
            resetOrientation(b, rng)
        }
        for (k in 0..5) {
            val b = balls[16 + k]
            b.stop()
            b.potted = false
            b.pocket = -1
            b.x = Table.spots[k * 2]
            b.y = Table.spots[k * 2 + 1]
            resetOrientation(b, rng)
        }
        val cue = balls[0]
        cue.stop()
        cue.potted = false
        cue.pocket = -1
        cue.x = Table.HEAD_X - 0.3f * Table.D_R
        cue.y = Table.H / 2 + 0.45f * Table.D_R
        resetOrientation(cue, rng)
        log.reset()
        sounds.clear()
    }

    /** The 9-ball diamond: the 1 on the foot spot, the 9 in the middle, the others anywhere. */
    fun rack9(rng: Random) {
        val gap = 0.0005f
        val dy = 2f * R + gap
        val dx = dy * 0.8660254f
        val rows = intArrayOf(1, 2, 3, 2, 1)
        val others = (2..8).shuffled(rng).toMutableList()
        var slot = 0
        for (row in rows.indices) for (k in 0 until rows[row]) {
            val id = when (slot) {
                0 -> 1
                4 -> 9
                else -> others.removeAt(0)
            }
            val b = balls[id]
            b.stop()
            b.potted = false
            b.pocket = -1
            b.x = Table.FOOT_X + row * dx
            b.y = Table.H / 2 + (k - (rows[row] - 1) / 2f) * dy
            resetOrientation(b, rng)
            slot++
        }
        for (id in 10 until BALLS) putAway(balls[id])
        for (id in 16 until BALLS) putAway(balls[id])
        val cue = balls[0]
        cue.stop()
        cue.potted = false
        cue.pocket = -1
        cue.x = Table.HEAD_X
        cue.y = Table.H / 2
        resetOrientation(cue, rng)
        log.reset()
        sounds.clear()
    }

    fun rack(rng: Random) {
        val gap = 0.0005f
        val dy = 2f * R + gap
        val dx = dy * 0.8660254f
        val slotX = FloatArray(15)
        val slotY = FloatArray(15)
        var i = 0
        for (row in 0..4) for (k in 0..row) {
            slotX[i] = Table.FOOT_X + row * dx
            slotY[i] = Table.H / 2 + (k - row / 2f) * dy
            i++
        }
        val solids = (1..7).shuffled(rng).toMutableList()
        val stripes = (9..15).shuffled(rng).toMutableList()
        val ids = IntArray(15)
        ids[4] = 8
        // One solid and one stripe in the two back corners.
        val flip = rng.nextBoolean()
        ids[10] = if (flip) solids.removeAt(0) else stripes.removeAt(0)
        ids[14] = if (flip) stripes.removeAt(0) else solids.removeAt(0)
        val rest = (solids + stripes).shuffled(rng)
        var r = 0
        for (slot in 0 until 15) if (ids[slot] == 0) ids[slot] = rest[r++]
        for (slot in 0 until 15) {
            val b = balls[ids[slot]]
            b.stop()
            b.potted = false
            b.pocket = -1
            b.x = slotX[slot]
            b.y = slotY[slot]
            resetOrientation(b, rng)
        }
        for (id in 16 until BALLS) putAway(balls[id])
        val cue = balls[0]
        cue.stop()
        cue.potted = false
        cue.pocket = -1
        cue.x = Table.HEAD_X
        cue.y = Table.H / 2
        resetOrientation(cue, rng)
        log.reset()
        sounds.clear()
    }

    private fun resetOrientation(b: Ball, rng: Random) {
        if (!visual) return
        for (k in 0..8) b.m[k] = if (k % 4 == 0) 1f else 0f
        b.rotate(0f, 0f, (rng.nextFloat() - 0.5f) * 1.2f)
        b.rotate((rng.nextFloat() - 0.5f) * 0.9f, (rng.nextFloat() - 0.5f) * 0.9f, 0f)
        b.dirty = true
    }

    /**
     * Hits the cue ball. [side] and [top] are tip offsets as a fraction of the ball radius:
     * top > 0 is follow, top < 0 is draw, side > 0 is right-hand english. [elev] is the cue's
     * elevation in radians: striking down on the ball with side turns part of the sidespin into
     * spin about the line of travel, which makes the ball curve towards the side of the english.
     */
    /**
     * What is right behind the cue ball, where the cue would be, looking back along [angle]: 0 nothing
     * close, [BEHIND_CUSHION] or [BEHIND_BALL].
     */
    fun cueBehind(angle: Float): Int = behind(angle).second

    /**
     * The lowest the cue can strike the cue ball, as an offset below centre (negative), with the cue
     * along [angle] raised by [elev]. With a cushion or a ball right behind the cue ball a level cue
     * cannot get down to it: no screw, only centre ball or above, unless the butt is raised.
     */
    fun lowestTop(angle: Float, elev: Float): Float {
        val (gap, what) = behind(angle)
        if (what == 0) return -1f
        val free = (gap / (Phys.CUE_ROOM * R) + elev / Phys.SCREW_ELEV).coerceIn(0f, 1f)
        return -free
    }

    /** The room behind the cue ball along the line of the cue, from its surface, and what ends it. */
    private fun behind(angle: Float): Pair<Float, Int> {
        val c = balls[0]
        val bx = -cos(angle)
        val by = -sin(angle)
        val room = Phys.CUE_ROOM * R
        var gap = room
        var what = 0
        // the cushion noses are the edges of the table
        fun wall(t: Float) {
            if (t >= 0f && t - R < gap) { gap = max(0f, t - R); what = BEHIND_CUSHION }
        }
        if (bx < -1e-4f) wall(c.x / -bx)
        if (bx > 1e-4f) wall((Table.W - c.x) / bx)
        if (by < -1e-4f) wall(c.y / -by)
        if (by > 1e-4f) wall((Table.H - c.y) / by)
        for (i in 1 until BALLS) {
            val o = balls[i]
            if (o.potted) continue
            val dx = o.x - c.x
            val dy = o.y - c.y
            val along = dx * bx + dy * by
            if (along <= 0f) continue
            val off = abs(dx * by - dy * bx)
            if (off >= R) continue
            val g = max(0f, along - sqrt(R * R - off * off) - R)
            if (g < gap) { gap = g; what = BEHIND_BALL }
        }
        return gap to what
    }

    fun strike(angle: Float, speed: Float, side: Float, top0: Float, elev: Float = 0f) {
        // the cue can only reach as low on the cue ball as what is behind it lets it
        val top = max(top0, lowestTop(angle, elev))
        for (b in balls) {
            b.railHits = 0
            b.jawHits = 0
        }
        val c = balls[0]
        log.startX = c.x
        log.startY = c.y
        val dx = cos(angle)
        val dy = sin(angle)
        val ce = cos(elev)
        val se = sin(elev)
        c.vx = dx * speed * ce
        c.vy = dy * speed * ce
        val along = speed * 2.5f * top * ce
        val bite = 1f + (Phys.SWERVE_MAX - 1f) * ((elev - Phys.SWERVE_ELEV) / (Phys.JUMP_ELEV - Phys.SWERVE_ELEV)).coerceIn(0f, 1f)
        val across = speed * 2.5f * side * se * bite
        c.wx = dx * along - dy * across
        c.wy = dy * along + dx * across
        c.s = -2.5f * speed * side * ce
        // Jump: a steep, firm downward blow squeezes the ball into the slate and it springs up.
        val up = if (elev > Phys.JUMP_ELEV) speed * se * Phys.JUMP_GAIN else 0f
        c.z = 0f
        c.vz = if (up > Phys.JUMP_MIN) up.coerceAtMost(Phys.JUMP_MAX) else 0f
        if (visual) sounds += Sound(Sound.CUE, (0.35f + speed / 8f).coerceAtMost(1f))
    }

    fun step(dt: Float) {
        var remaining = dt
        var guard = 0
        while (remaining > 1e-7f && guard++ < 400) {
            var vmax2 = 0f
            for (b in balls) {
                if (b.potted) continue
                val sp2 = b.vx * b.vx + b.vy * b.vy
                if (sp2 > vmax2) vmax2 = sp2
            }
            val vmax = sqrt(vmax2)
            val h = if (vmax * remaining > Phys.MAX_MOVE) Phys.MAX_MOVE / vmax else remaining
            substep(h)
            remaining -= h
        }
    }

    private fun substep(h: Float) {
        time += h
        for (b in balls) {
            if (b.potted) continue
            val act = b.active
            if (b.z > 0f || b.vz > 0f) {
                // in the air: no cloth friction, just gravity
                b.vz -= Phys.G * h
                b.z += b.vz * h
                b.x += b.vx * h
                b.y += b.vy * h
                if (b.z <= 0f) {
                    b.z = 0f
                    if (-b.vz > 0.7f) {
                        if (visual) sounds += Sound(Sound.CUSHION, (-b.vz / 3f).coerceAtMost(0.8f))
                        b.vz = -b.vz * 0.45f
                    } else {
                        b.vz = 0f
                    }
                }
            } else if (act) {
                friction(b, h)
                b.x += b.vx * h
                b.y += b.vy * h
            }
            if (b.s != 0f) {
                val dec = Phys.spinDecel * h
                b.s = if (abs(b.s) <= dec) 0f else b.s - (if (b.s > 0f) dec else -dec)
            }
            if (visual && (act || b.s != 0f)) b.rotate(-b.wy / R * h, b.wx / R * h, b.s / R * h)
        }
        for (pass in 0 until 4) {
            var any = false
            for (i in 0 until BALLS) {
                val a = balls[i]
                if (a.potted) continue
                for (j in i + 1 until BALLS) {
                    val b = balls[j]
                    if (b.potted || (!a.active && !b.active)) continue
                    val dx = b.x - a.x
                    val dy = b.y - a.y
                    val d2 = dx * dx + dy * dy
                    if (abs(a.z - b.z) > Phys.CLEAR_BALL) {
                        if (i == 0 && d2 < D2 && log.firstHit < 0) log.jumped = true
                        continue
                    }
                    if (d2 < D2) {
                        collide(a, b, dx, dy, d2, h)
                        any = true
                    }
                }
            }
            if (!any) break
        }
        for (b in balls) {
            if (b.potted || !b.active) continue
            if (b.z <= Phys.CLEAR_BALL) cushions(b)
            pocketCheck(b)
        }
    }

    private fun friction(b: Ball, h: Float) {
        val ux = b.vx - b.wx
        val uy = b.vy - b.wy
        val u = sqrt(ux * ux + uy * uy)
        if (u > 1e-4f) {
            // Sliding: cloth friction acts against the contact point's slip.
            val a = Phys.muSlide * Phys.G
            val tRoll = u / (3.5f * a)
            val t = if (tRoll < h) tRoll else h
            val ex = ux / u
            val ey = uy / u
            b.vx -= a * t * ex
            b.vy -= a * t * ey
            if (tRoll <= h) {
                b.wx = b.vx
                b.wy = b.vy
            } else {
                b.wx += 2.5f * a * t * ex
                b.wy += 2.5f * a * t * ey
            }
        } else {
            val sp = sqrt(b.vx * b.vx + b.vy * b.vy)
            val dec = Phys.muRoll * Phys.G * h
            if (sp <= dec || sp < 0.004f) {
                b.vx = 0f; b.vy = 0f
            } else {
                val k = (sp - dec) / sp
                b.vx *= k
                b.vy *= k
            }
            b.wx = b.vx
            b.wy = b.vy
        }
    }

    private fun collide(a: Ball, b: Ball, dx0: Float, dy0: Float, d20: Float, h: Float) {
        var dx = dx0
        var dy = dy0
        val dvx = b.vx - a.vx
        val dvy = b.vy - a.vy
        val bq = dx * dvx + dy * dvy
        if (bq < 0f) {
            // Rewind to the instant of contact so the collision normal is exact.
            val aq = dvx * dvx + dvy * dvy
            val cq = d20 - D2
            var t = (-bq - sqrt(bq * bq - aq * cq)) / aq
            if (t < -h) t = -h
            a.x += a.vx * t; a.y += a.vy * t
            b.x += b.vx * t; b.y += b.vy * t
            dx = b.x - a.x
            dy = b.y - a.y
            val d = sqrt(dx * dx + dy * dy)
            val nx = dx / d
            val ny = dy / d
            val vn = (a.vx - b.vx) * nx + (a.vy - b.vy) * ny
            if (vn > 0f) {
                val j = (1f + Phys.E_BALL) * 0.5f * vn
                a.vx -= j * nx; a.vy -= j * ny
                b.vx += j * nx; b.vy += j * ny
                // Friction where the balls touch: throws the struck ball and transfers sidespin.
                val tx = -ny
                val ty = nx
                val slip = (a.vx * tx + a.vy * ty + a.s) - (b.vx * tx + b.vy * ty - b.s)
                val jt = (slip / 7f).coerceIn(-Phys.MU_BALL * j, Phys.MU_BALL * j)
                a.vx -= jt * tx; a.vy -= jt * ty; a.s -= 2.5f * jt
                b.vx += jt * tx; b.vy += jt * ty; b.s -= 2.5f * jt
                if (a.id == 0 || b.id == 0) log.cueContacts++
                if (a.id == 0 && log.firstHit < 0) {
                    log.firstHit = b.id
                    log.hitX = a.x
                    log.hitY = a.y
                    val mx = a.x - log.startX
                    val my = a.y - log.startY
                    log.pushed = mx * mx + my * my < 0.0015f * 0.0015f
                    val bs = sqrt(b.vx * b.vx + b.vy * b.vy)
                    log.hitNx = if (bs > 1e-6f) b.vx / bs else nx
                    log.hitNy = if (bs > 1e-6f) b.vy / bs else ny
                }
                if (visual && vn > 0.03f) sounds += Sound(Sound.BALL, (vn / 4f).coerceAtMost(1f))
            }
            a.x -= a.vx * t; a.y -= a.vy * t
            b.x -= b.vx * t; b.y -= b.vy * t
            dx = b.x - a.x
            dy = b.y - a.y
        }
        val d2 = dx * dx + dy * dy
        if (d2 < D2) {
            val d = sqrt(d2)
            val push = (2f * R * 1.00002f - d) * 0.5f
            val nx = if (d > 1e-6f) dx / d else 1f
            val ny = if (d > 1e-6f) dy / d else 0f
            a.x -= nx * push; a.y -= ny * push
            b.x += nx * push; b.y += ny * push
        }
    }

    private fun cushions(b: Ball) {
        if (b.x > R && b.x < Table.W - R && b.y > R && b.y < Table.H - R) return
        for (sg in Table.segs) {
            val ex = sg.bx - sg.ax
            val ey = sg.by - sg.ay
            var t = ((b.x - sg.ax) * ex + (b.y - sg.ay) * ey) / (ex * ex + ey * ey)
            if (t < 0f) t = 0f else if (t > 1f) t = 1f
            val cx = sg.ax + ex * t
            val cy = sg.ay + ey * t
            var nx = b.x - cx
            var ny = b.y - cy
            val d2 = nx * nx + ny * ny
            if (d2 >= R * R || d2 < 1e-12f) continue
            val d = sqrt(d2)
            nx /= d
            ny /= d
            b.x = cx + nx * R
            b.y = cy + ny * R
            val vn = b.vx * nx + b.vy * ny
            if (vn >= 0f) continue
            val e = (0.86f - 0.03f * -vn).coerceIn(0.62f, 0.86f)
            val tx = -ny
            val ty = nx
            val vt = b.vx * tx + b.vy * ty
            // Cushion friction against the slip of the contact point, which sidespin changes.
            val slip = vt - b.s
            val maxJ = Phys.muCushion * (1f + e) * -vn
            val dvt = (-slip * 2f / 7f).coerceIn(-maxJ, maxJ)
            val vt2 = vt + dvt
            b.s -= 2.5f * dvt
            val vn2 = -e * vn
            b.vx = vn2 * nx + vt2 * tx
            b.vy = vn2 * ny + vt2 * ty
            val wt = b.wx * tx + b.wy * ty
            val wn = 0.5f * vn2
            b.wx = wn * nx + wt * tx
            b.wy = wn * ny + wt * ty
            log.cushionHits++
            if (b.id == 0) log.cueRails++
            if (!sg.cushion) b.jawHits++
            if (sg.cushion) {
                b.railHits++
                b.railX = b.x
                b.railY = b.y
            }
            if (log.firstHit >= 0) log.railAfterContact = true
            if (visual && -vn > 0.05f) sounds += Sound(Sound.CUSHION, (-vn / 4f).coerceAtMost(1f))
        }
    }

    private fun pocketCheck(b: Ball) {
        val ps = Table.pockets
        for (i in ps.indices) {
            val p = ps[i]
            val dx = b.x - p.x
            val dy = b.y - p.y
            if (b.z < R && dx * dx + dy * dy < p.r * p.r) {
                pot(b, i)
                return
            }
        }
        // A ball all but at rest with its centre out over the hole has nothing under it, and falls in.
        if (b.active && b.z <= 0f && b.vx * b.vx + b.vy * b.vy < 0.09f) for (i in ps.indices) {
            val p = ps[i]
            val dx = b.x - p.hx
            val dy = b.y - p.hy
            if (dx * dx + dy * dy < 0.85f * p.hr * p.hr) {
                pot(b, i)
                return
            }
        }
        val over = 0.5f * R
        if (b.z <= 0f && (b.x < -over || b.x > Table.W + over || b.y < -over || b.y > Table.H + over) && b.vx * b.vx + b.vy * b.vy < 0.09f) {
            pot(b, nearestPocket(b))
            return
        }
        val lim = 2.2f * R
        if (b.x < -lim || b.x > Table.W + lim || b.y < -lim || b.y > Table.H + lim) {
            pot(b, nearestPocket(b))
        }
    }

    private fun nearestPocket(b: Ball): Int {
        val ps = Table.pockets
        var best = 0
        var bd = Float.MAX_VALUE
        for (i in ps.indices) {
            val dx = b.x - ps[i].x
            val dy = b.y - ps[i].y
            val d = dx * dx + dy * dy
            if (d < bd) {
                bd = d
                best = i
            }
        }
        return best
    }

    private fun pot(b: Ball, pocket: Int) {
        if (visual) {
            val sp = sqrt(b.vx * b.vx + b.vy * b.vy)
            sounds += Sound(Sound.POCKET, (0.5f + sp / 5f).coerceAtMost(1f))
        }
        b.stop()
        b.potted = true
        b.pocket = pocket
        b.potTime = time
        log.potted += b.id
        if (log.firstHit >= 0) log.railAfterContact = true
    }

    /** Extends a path that stopped short, straight on from its last direction, to the first ball or cushion. */
    private fun carryOn(out: Trace, angle: Float, through: Boolean) {
        val n = out.n
        val ox = out.pts[n * 2 - 2]
        val oy = out.pts[n * 2 - 1]
        var dx = cos(angle)
        var dy = sin(angle)
        // the direction the ball was last travelling in, from far enough back to be steady
        for (i in n - 2 downTo 0) {
            val ex = ox - out.pts[i * 2]
            val ey = oy - out.pts[i * 2 + 1]
            val d = sqrt(ex * ex + ey * ey)
            if (d > 0.5f * R) {
                dx = ex / d
                dy = ey / d
                break
            }
        }
        var best = Float.MAX_VALUE
        if (dx > 1e-6f) best = minOf(best, (Table.W - R - ox) / dx) else if (dx < -1e-6f) best = minOf(best, (R - ox) / dx)
        if (dy > 1e-6f) best = minOf(best, (Table.H - R - oy) / dy) else if (dy < -1e-6f) best = minOf(best, (R - oy) / dy)
        if (best == Float.MAX_VALUE || best < 0f) return
        var hit = -1
        if (!through) {
            for (i in 1 until balls.size) {
                val b = balls[i]
                if (b.potted) continue
                val mx = b.x - ox
                val my = b.y - oy
                val along = mx * dx + my * dy
                if (along <= 0f) continue
                val off2 = mx * mx + my * my - along * along
                if (off2 >= D2) continue
                val t = along - sqrt(D2 - off2)
                if (t >= 0f && t < best) {
                    best = t
                    hit = i
                }
            }
        }
        out.gx = ox + dx * best
        out.gy = oy + dy * best
        out.add(out.gx, out.gy)
        if (hit >= 0) {
            out.hitBall = hit
            out.nx = (balls[hit].x - out.gx) / (2f * R)
            out.ny = (balls[hit].y - out.gy) / (2f * R)
        }
    }

    /**
     * Plays the shot on a scratch copy of the table and records the cue ball's path to its first
     * contact, the direction the struck ball leaves in, and the next [afterLen] metres of the cue
     * ball's travel. Because it is the real simulation, curve, throw, follow and draw all show.
     *
     * [Trace.stopped] is set when the ball came to rest before reaching a ball or a cushion. With
     * [carry], such a path is carried straight on to the next ball or cushion. With [through] the
     * other balls are ignored and the path runs on to a cushion.
     */
    fun trace(angle: Float, speed: Float, side: Float, top: Float, elev: Float, afterLen: Float, out: Trace, through: Boolean = false, carry: Boolean = false) {
        val w = scratch ?: World(false).also { scratch = it }
        for (i in balls.indices) w.balls[i].set(balls[i])
        if (through) for (i in 1 until w.balls.size) w.balls[i].potted = true
        w.log.reset()
        val c = w.balls[0]
        out.n = 0
        out.an = 0
        out.hitBall = -1
        out.stopped = false
        out.add(c.x, c.y)
        w.strike(angle, speed, side, top, elev)
        var ticks = 0
        while (ticks++ < 2400) {
            w.step(Phys.TICK)
            if (w.log.firstHit >= 0 || w.log.cushionHits > 0 || c.potted || !c.active) break
            if (ticks % 3 == 0) out.add(c.x, c.y)
        }
        if (w.log.firstHit < 0) {
            out.gx = c.x
            out.gy = c.y
            out.add(c.x, c.y)
            if (!c.potted && w.log.cushionHits == 0) {
                out.stopped = true
                if (carry) carryOn(out, angle, through)
            }
            return
        }
        out.hitBall = w.log.firstHit
        out.gx = w.log.hitX
        out.gy = w.log.hitY
        out.nx = w.log.hitNx
        out.ny = w.log.hitNy
        out.add(out.gx, out.gy)
        out.addAfter(out.gx, out.gy)
        var len = 0f
        var px = out.gx
        var py = out.gy
        ticks = 0
        // the cue ball's way on is shown only to the next thing it meets: off a cushion, or into a
        // ball again (a double kiss), it is left to the player's eye
        val met = w.log.cueContacts
        while (ticks++ < 400 && len < afterLen && !c.potted && c.active) {
            w.step(Phys.TICK)
            if (w.log.cueRails > 0 || w.log.cueContacts > met) {
                out.addAfter(c.x, c.y)
                break
            }
            if (ticks % 2 == 0) {
                len += sqrt((c.x - px) * (c.x - px) + (c.y - py) * (c.y - py))
                px = c.x
                py = c.y
                out.addAfter(px, py)
            }
        }
    }
}
