package dev.rackrun.pool.core

import java.io.BufferedReader
import java.io.Closeable
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.util.concurrent.Executors

/**
 * A line-based connection to the other phone, over a Wi-Fi socket or a Bluetooth channel. Lines
 * arrive on a reader thread; [onLine] and [onClose] are called there, so the screen must hand them
 * to its own thread.
 */
class Link(input: InputStream, output: OutputStream, private val closer: Closeable) {
    /** Lines that came before anyone listened are kept, and handed over when [onLine] is set. */
    private val early = ArrayList<String>()
    var onLine: ((String) -> Unit)? = null
        set(v) {
            val held = synchronized(early) { field = v; early.toList().also { early.clear() } }
            if (v != null) for (l in held) v(l)
        }
    var onClose: (() -> Unit)? = null

    private val out = OutputStreamWriter(output, Charsets.UTF_8)
    private val writer = Executors.newSingleThreadExecutor { r -> Thread(r, "link-out").also { it.isDaemon = true } }
    @Volatile private var closed = false

    init {
        val reader = BufferedReader(InputStreamReader(input, Charsets.UTF_8))
        Thread({
            try {
                while (true) {
                    val l = reader.readLine() ?: break
                    val f = synchronized(early) { onLine ?: run { early += l; null } }
                    f?.invoke(l)
                }
            } catch (e: Exception) {
            }
            close()
        }, "link-in").also { it.isDaemon = true }.start()
    }

    fun send(line: String) {
        if (closed) return
        writer.execute {
            try {
                out.write(line)
                out.write("\n")
                out.flush()
            } catch (e: Exception) {
                close()
            }
        }
    }

    fun close() {
        if (closed) return
        closed = true
        try { closer.close() } catch (e: Exception) {}
        writer.shutdown()
        onClose?.invoke()
    }

    val isOpen: Boolean get() = !closed
}

/**
 * The messages two phones exchange in a game. Fields are separated by tabs; numbers that must
 * come out exactly the same (aim, speed, ball places) travel as the bits of the float.
 *
 * - HI: who I am (name, face, cue), sent by both on connecting.
 * - GO: the host's game: kind, match, rack seed, who breaks, call-pocket and break rules, the cloth.
 * - AIM: where the player's cue is pointing while they line the shot up, a few times a second.
 * - SHOT: the shot as struck.
 * - STATE: the table after the shot, from the shooter's phone, which the other phone takes as it is.
 * - PICK: snooker: what the player at the table chose after a foul, or that they concede (see [EightBall.choose]).
 * - NEXT / AGAIN: the host starts the next frame, or a new match.
 * - BYE: leaving.
 */
object Net {
    /**
     * 2: the host's cloth goes with the game, so both phones play the same table.
     * 3: snooker's free ball, play again, foul and a miss and conceding.
     * 4: a slow ball out over a hole drops.
     * 5: 8-ball with the pocket called for every shot.
     */
    const val VERSION = 5
    const val PORT = 47860
    const val SERVICE = "_moonrack._tcp."
    const val BT_UUID = "6f1c5e2a-3b9d-4f0e-9a51-2d7c8e4b6a10"

    fun f(x: Float): String = Integer.toHexString(x.toRawBits())
    fun pf(s: String): Float = Float.fromBits(s.toLong(16).toInt())
    fun clean(s: String): String = s.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ')

    class Hello(val name: String, val face: String, val bg: Int, val cue: CueConfig)

    fun hello(h: Hello) = listOf("HI", VERSION, clean(h.name), h.face, h.bg, h.cue.encode()).joinToString("\t")

    class Go(val kind: Int, val format: Int, val seed: Int, val breaker: Int, val call: Int, val breakRule: Int, val cloth: Float, val missRule: Boolean = false)

    fun go(g: Go) = listOf("GO", g.kind, g.format, g.seed, g.breaker, g.call, g.breakRule, f(g.cloth), if (g.missRule) 1 else 0).joinToString("\t")

    class Shot(
        val angle: Float, val speedFrac: Float, val side: Float, val top: Float, val elev: Float,
        val place: Boolean, val cueX: Float, val cueY: Float, val pocket: Int,
    )

    fun shot(s: Shot) = listOf(
        "SHOT", f(s.angle), f(s.speedFrac), f(s.side), f(s.top), f(s.elev),
        if (s.place) 1 else 0, f(s.cueX), f(s.cueY), s.pocket,
    ).joinToString("\t")

    fun aim(angle: Float, power: Float, spinX: Float, spinY: Float) =
        listOf("AIM", f(angle), f(power), f(spinX), f(spinY)).joinToString("\t")

    /** The table and what happened in the shot, exactly. */
    fun state(w: World): String {
        val sb = StringBuilder("STATE\t")
        sb.append(f(w.time)).append('\t').append(w.log.firstHit).append('\t').append((if (w.log.railAfterContact) 1 else 0) or (if (w.log.pushed) 2 else 0) or (if (w.log.jumped) 4 else 0))
        sb.append('\t').append(w.log.potted.joinToString(",").ifEmpty { "-" })
        for (b in w.balls) {
            sb.append('\t').append(f(b.x)).append(',').append(f(b.y)).append(',').append(if (b.potted) 1 else 0)
                .append(',').append(b.pocket).append(',').append(f(b.potTime))
        }
        return sb.toString()
    }

    /** How many balls of [w] are not where [state] put them, to the bit: 0 when two phones agree. */
    fun drift(w: World, p: List<String>): Int {
        if (p.size != 5 + BALLS || p[0] != "STATE") return BALLS
        var n = 0
        for (k in 0 until BALLS) {
            val q = p[5 + k].split(",")
            val b = w.balls[k]
            if ((q[2] == "1") != b.potted || (!b.potted && (pf(q[0]) != b.x || pf(q[1]) != b.y))) n++
        }
        return n
    }

    /** Puts what [state] wrote onto [w]: the balls where the shooter's phone had them, and the shot's record. */
    fun applyState(w: World, p: List<String>): Boolean {
        if (p.size != 5 + BALLS || p[0] != "STATE") return false
        try {
            w.time = pf(p[1])
            w.log.firstHit = p[2].toInt()
            val flags = p[3].toInt()
            w.log.railAfterContact = flags and 1 != 0
            w.log.pushed = flags and 2 != 0
            w.log.jumped = flags and 4 != 0
            w.log.potted.clear()
            if (p[4] != "-") for (x in p[4].split(",")) w.log.potted += x.toInt()
            for (k in 0 until BALLS) {
                val q = p[5 + k].split(",")
                val b = w.balls[k]
                val wasPotted = b.potted
                b.stop()
                b.x = pf(q[0]); b.y = pf(q[1])
                b.potted = q[2] == "1"
                b.pocket = q[3].toInt()
                b.potTime = pf(q[4])
                b.z = 0f
                if (wasPotted != b.potted) b.dirty = true
            }
            return true
        } catch (e: Exception) {
            return false
        }
    }
}
