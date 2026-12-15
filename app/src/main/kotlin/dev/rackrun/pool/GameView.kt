package dev.rackrun.pool

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.os.Build
import android.text.InputFilter
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.widget.EditText
import dev.rackrun.pool.core.Ai
import dev.rackrun.pool.core.AiProfile
import dev.rackrun.pool.core.AiShot
import dev.rackrun.pool.core.Ball
import dev.rackrun.pool.core.CueConfig
import dev.rackrun.pool.core.EightBall
import dev.rackrun.pool.core.Face
import dev.rackrun.pool.core.Group
import dev.rackrun.pool.core.Mode
import dev.rackrun.pool.core.Outcome
import dev.rackrun.pool.core.Phys
import dev.rackrun.pool.core.PlayerSpec
import dev.rackrun.pool.core.Sound
import dev.rackrun.pool.core.Table
import dev.rackrun.pool.core.Trace
import dev.rackrun.pool.core.World
import kotlin.concurrent.thread
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/** The whole game: menu, cue workshop, settings and the table, drawn on one canvas. */
class GameView(private val act: Activity) : View(act) {
    private enum class Screen { MENU, CUES, SETTINGS, OPPONENTS, PLAYER, LOOK, REPLAYS, CREDITS, GAME }
    private enum class Phase { AIM, STRIKE, MOVING, AI_THINK, AI_AIM, OVER }

    private class Btn(val r: RectF, val label: String, val kind: Int, val sel: Boolean, val color: Int, val on: () -> Unit)

    private val store = Store(act)

    /**
     * True when this build carries its owner's own names file (an untracked asset, see the Gradle
     * script), which is applied to the roster here. Such a build is for private use and has no
     * credits screen; the public one has none of this and shows it.
     */
    private val localBuild: Boolean = try {
        act.assets.open("players.txt").bufferedReader().use { AiProfile.applyNames(it.readText()) } > 0
    } catch (e: java.io.IOException) {
        false
    }
    private val sfx = Sfx(act).also { it.enabled = store.sound }
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val tp = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bp = Paint(Paint.FILTER_BITMAP_FLAG)
    private val rect = RectF()
    private val btns = ArrayList<Btn>()
    private val rng = Random(System.nanoTime())

    private var screen = Screen.MENU
    private var vw = 1f
    private var vh = 1f
    private var u = 1f
    private var il = 0f
    private var ir = 0f

    // match state
    private var world = World(true)
    private var mode = Mode.VS_AI
    private var game = EightBall(mode, false)
    private var phase = Phase.AIM
    private var angle = 0f
    private var power = 0f
    private val loudest = FloatArray(5)

    /** A shot as it was played: the table just before it and how the cue ball was struck. Enough to play it again exactly. */
    private class Shot(
        val before: World, val angle: Float, val speed: Float, val side: Float, val top: Float, val elev: Float, val who: String,
        /** For showing the aim again: the cue used, power as a fraction of its top speed, and the tip position from -1 to 1. */
        val cue: CueConfig, val power: Float, val spinX: Float, val spinY: Float,
    ) {
        /**
         * Where every ball went, 60 times a second, with the sounds: see [buildTrack]. A saved shot is
         * shown from this and not worked out again, so it stays as it was played after the physics change.
         */
        var track: ByteArray? = null
    }

    private val shots = ArrayList<Shot>()
    /** The shot being replayed, or -1 when the live game is showing. */
    private var replay = -1
    private var rpWorld = World(true)
    private var rpT = 0f
    private var rpStruck = false
    /** Seconds the replayed shot has been at rest, and whether to carry on to the next shot by itself. */
    private var rpIdle = 0f
    /** Whether the frame just finished has been saved from its result card. */
    private var frameSaved = false
    /**
     * The sound of the balls being racked, made from the game's own ball and cushion sounds: each
     * entry is a time in seconds, a sound type and a volume. [rackT] runs while it plays, -1 when not.
     */
    private val rackSeq = ArrayList<FloatArray>()
    private var rackT = -1f
    private var rackNext = 0
    /** A plain pale wooden cue for the side views of the cue's angle: it shows on the dark panel whatever cue is in play. */
    private val woodCue = CueConfig("Wood", 5, 5, 5, 5, 0xFFE2C48D.toInt(), 0xFFC99A5B.toInt(), 0xFFB07F45.toInt(), 0xFFF0DDB0.toInt(), 0)
    /** The recorded path being shown, if the shot has one, the frames of it shown so far and the time into it. */
    private var rpBuf: java.nio.ByteBuffer? = null
    private var rpFrames = 0
    private var rpPlay = 0f
    private var rpAuto = false
    /** True while a saved game is being watched from the Replays screen, with its title. */
    private var viewing = false
    private var viewTitle = ""

    private class Saved(val file: java.io.File, val title: String)

    private var saved = listOf<Saved>()
    /** Which list the Replays screen shows: 0 saved games, 1 saved shots. */
    private var savedTab = 0
    /** The aim without the over-power tremble, while a frame is being drawn. */
    private var aimTrue = 0f
    private var spinX = 0f
    private var spinY = 0f

    /** Cue elevation in radians; with side spin it makes the cue ball curve. */
    private var elev = 0f
    private val trace = Trace()
    private val fan = Trace()
    private val fanPts = Array(FAN_N) { FloatArray(400) }
    private val fanN = IntArray(FAN_N)
    private val fanEven = Array(FAN_N) { FloatArray(FAN_PTS * 2) }
    private val lineEven = FloatArray(FAN_PTS * 2)
    /** Computer against computer: both seats are played by roster profiles and the user only watches. */
    private var watch = false
    /** On the opponents screen: 0 picks the user's opponent, 1 or 2 picks that seat of a watched match. */
    private var oppPick = 0
    private fun seatOpp(seat: Int): Int = if (!watch) store.opp else if (seat == 0) store.watchA else store.watchB
    private val opponent: AiProfile get() = AiProfile.ROSTER[if (watch) seatOpp(game.current) else store.opp]
    private val aiCue: CueConfig get() = opponent.cue
    private var aiThinkFor = 1f

    /** For each player, whether a hard shot of theirs has already gone wrong in this frame. */
    private val slipDone = BooleanArray(2)
    @Volatile private var aiShot: AiShot? = null
    private var aiToken = 0
    private var aiT = 0f
    private var aiFrom = 0f
    private var strikeT = 0f
    private var pAngle = 0f
    private var pSpeed = 0f
    private var pSide = 0f
    private var pTop = 0f
    private var pElev = 0f

    // The cue after the hit: it follows through, rests, then is drawn back off the table.
    private var outT = 100f
    private var outX = 0f
    private var outY = 0f
    private var outAngle = 0f
    private var outLift = 0f
    private var outPower = 0f
    /** A crowd build-up and let-down queued for a near miss: when to start it (table time), which cut, and whether it played. */
    private var letAt = -1f
    private var letKind = 0
    private var letPlayed = false
    /** Applause queued for a pot: when to start it, how big, and the praise that goes with it. */
    private var clapAt = -1f
    /** The groan for a potted cue ball: when it is due and whether it has played. */
    private var scratchAt = -1f
    private var scratchPlayed = false
    private var clapPlayed = false
    private var clapWow = 0
    private var clapVol = 0.45f
    private var clapPraise = ""
    /** A word of praise for a good shot, which fades out. */
    private var praise = ""
    private var praiseT = 0f
    private var praiseBig = false
    /** How far the cue tip carries on past where the cue ball was, in metres. */
    private var outFollow = 0f
    private var outCue: CueConfig = aiCue
    private var settleT = 0f
    private var paused = false
    private var spinOpen = false
    private var banner = ""
    private var bannerT = 0f
    /** When, in table time, to say which group the shooter has taken: as the ball drops, not once all is still. -1 for none. */
    private var groupAt = -1f
    private var groupText = ""
    private var groupSaid = false
    /** The same for "… to shoot" after a miss: said just before the balls stop. */
    private var turnAt = -1f
    private var turnText = ""
    private var turnSaid = false
    private var overReason = ""
    /** The match in progress: its format, frames won by each seat, who won the last frame and how many in a row, who broke, and whether it is decided. */
    private var matchFormat = 0
    private val frames = IntArray(2)
    private var streakOf = -1
    private var streak = 0
    private var breaker = 0
    private var matchOver = true
    /** The lag for the first break: -1 none, 0 or 1 the seat lagging now, 2 showing the result. */
    private var lag = -1
    private var lagT = 0f
    private val lagPos = FloatArray(2)
    private val lagX = FloatArray(2)
    private val lagY = FloatArray(2)
    private var lagMaxX = 0f
    /**
     * Against the computer both lag at once, as at a real table: the second seat's ball (the 1) is
     * sent on its way, at [lagAiSpeed] m/s, the moment the first is struck. [lagMax1] is how far it got.
     */
    private var lagBoth = false
    private var lagAiSpeed = 0f
    private var lagMax1 = 0f
    private var timeLeft = 0f
    private var acc = 0f
    private var lastNs = 0L
    private var clock = 0f

    // table layout
    private var sc = 1f
    private var ox = 0f
    private var oy = 0f
    private var tableBmp: Bitmap? = null
    private var tableFelt = -1
    private var tableSc = 0f
    private var skin: BallSkin? = null
    private var menuSkin: BallSkin? = null
    private val menuBalls = arrayOf(Ball(8), Ball(3), Ball(11))
    private val powerRect = RectF()
    private val wheelRect = RectF()

    /** The ball-return rack beside the table, and the potted balls in the order they went down. */
    private val trayRect = RectF()
    private val tray = ArrayList<Int>()
    private var wheelOff = 0f
    /** The computer's last correction of its aim, made on the fine-aim wheel, and how much of it is done. */
    private var aiFine = 0f
    private var aiFineDone = 0f

    /** Whether the computer is rolling the fine-aim wheel right now. */
    private val aiWheel: Boolean get() = phase == Phase.AI_AIM && aiT > 0.7f && aiT < 1.15f && replay < 0

    /** Rolls the fine-aim wheel by [dy] pixels, with a light tick of vibration as each of its lines passes. */
    private fun turnWheel(dy: Float) {
        val step = 2.4f * u
        val before = kotlin.math.floor(wheelOff / step)
        wheelOff += dy
        if (kotlin.math.floor(wheelOff / step) != before) buzz(BUZZ_TICK)
    }

    // touch
    private var touchMode = 0
    private var downBtn: Btn? = null

    /** The finger that started the touch, and a second one put down while the first holds the power bar. */
    private var mainId = -1
    private var sideId = -1
    private var sideMode = 0
    private var sideLastY = 0f

    /** True once the first finger has lifted while another is still down: the rest of the touch is ignored. */
    private var mainGone = false

    /** True once a tap on the table has set the aim in this turn; only the first tap does. */
    private var tapAimed = false

    /** 0 to 1: how far the glow that marks the fine-aim bar and the spin ball has faded in. */
    private var pullGlow = 0f
    private var downX = 0f
    private var downY = 0f
    private var lastY = 0f
    private var lastAng = 0f
    private var moved = false

    private val myCue: CueConfig get() = store.cues[store.cueIdx]
    private val aiTurn: Boolean get() = mode == Mode.VS_AI && (watch || game.current == 1)
    private val shooterCue: CueConfig get() = if (aiTurn) aiCue else myCue

    init {
        Phys.cloth = store.cloth
        isHapticFeedbackEnabled = true
        for (b in menuBalls) b.rotate(rng.nextFloat() - 0.5f, rng.nextFloat() - 0.5f, 0f)
    }

    // ------------------------------------------------------------------ host hooks

    fun onBack(): Boolean {
        when (screen) {
            Screen.MENU -> return false
            Screen.CREDITS -> screen = Screen.SETTINGS
            Screen.PLAYER -> closeEditor(-1)
            Screen.LOOK -> if (lookSeat == LOOK_NEW) screen = Screen.PLAYER else { store.save(); screen = Screen.SETTINGS }
            Screen.CUES, Screen.SETTINGS, Screen.OPPONENTS, Screen.REPLAYS -> {
                store.save()
                screen = Screen.MENU
            }
            Screen.GAME -> when {
                replay >= 0 -> closeReplay()
                spinOpen -> spinOpen = false
                phase == Phase.OVER -> leaveGame()
                else -> paused = !paused
            }
        }
        return true
    }

    fun onHostPause() {
        if (screen == Screen.GAME && phase != Phase.OVER) paused = true
        sfx.room(false)
        store.save()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        vw = w.toFloat()
        vh = h.toFloat()
        u = vh / 100f
        readInsets()
        layoutTable()
    }

    override fun onApplyWindowInsets(insets: WindowInsets): WindowInsets {
        val r = super.onApplyWindowInsets(insets)
        readInsets()
        layoutTable()
        return r
    }

    private fun readInsets() {
        il = 0f
        ir = 0f
        if (Build.VERSION.SDK_INT >= 28) {
            rootWindowInsets?.displayCutout?.let {
                il = it.safeInsetLeft.toFloat()
                ir = it.safeInsetRight.toFloat()
            }
        }
    }

    private fun layoutTable() {
        if (vw < 10f || vh < 10f) return
        val hud = 13f * u
        val x0 = il + 13f * u
        val x1 = vw - ir - 13f * u - 8.5f * u
        val y0 = hud + 1f * u
        val y1 = vh - 2f * u
        val rail = TableArt.RAIL
        sc = min((x1 - x0) / (Table.W + 2 * rail), (y1 - y0) / (Table.H + 2 * rail))
        ox = (x0 + x1) / 2 - Table.W * sc / 2
        oy = (y0 + y1) / 2 - Table.H * sc / 2
        val top = oy - rail * sc + 3f * u
        val bottom = oy + (Table.H + rail) * sc - 3f * u
        powerRect.set(il + 2.5f * u, top, il + 10.5f * u, bottom)
        wheelRect.set(vw - ir - 10.5f * u, top, vw - ir - 2.5f * u, bottom)
        trayRect.set(wheelRect.left - 8.2f * u, top, wheelRect.left - 1.6f * u, bottom)
    }

    private fun ensureTable() {
        if (tableBmp == null || tableFelt != store.felt || tableSc != sc) {
            tableBmp?.recycle()
            tableBmp = TableArt.build(sc, store.felt)
            tableFelt = store.felt
            tableSc = sc
            val size = (2f * Table.R * sc).roundToInt() + 2
            if (skin?.size != size) {
                skin = BallSkin(size)
                for (b in world.balls) b.dirty = true
            }
        }
    }

    // ------------------------------------------------------------------ match flow

    private fun nameOf(i: Int): String = when {
        mode == Mode.VS_AI && (watch || i == 1) -> oppName(seatOpp(i))
        i == 0 -> store.p1
        else -> store.p2
    }

    private fun oppName(i: Int): String = store.oppNames[i] ?: AiProfile.ROSTER[i].name

    /** Starts a new match in the format chosen in settings. */
    private fun startGame(m: Mode) {
        lastByAi = false
        matchFormat = if (m == Mode.PRACTICE) 0 else store.format
        frames[0] = 0
        frames[1] = 0
        streakOf = -1
        streak = 0
        matchOver = false
        breaker = rng.nextInt(2) // the coin toss
        if (m == Mode.PRACTICE) sfx.stopIntro() else sfx.roomIntro()
        // with the lag chosen, the table is set up and the players lag before anyone breaks
        lag = if (m != Mode.PRACTICE && store.breakRule >= 2) 0 else -1
        lagT = 0f
        lagPos[0] = 0f
        lagPos[1] = 0f
        startFrame(m)
    }

    /** The next frame of the same match: the winner breaks, or the break alternates, as set. */
    private fun nextFrame() {
        breaker = if (store.breakRule and 1 != 0 && game.winner >= 0) game.winner else 1 - breaker
        startFrame(mode)
    }

    private fun seatIsAi(seat: Int) = mode == Mode.VS_AI && (watch || seat == 1)

    private fun laneY(seat: Int) = Table.H * (if (seat == 0) 0.3f else 0.7f)

    /** Sets [seat] up to lag: a ball on the head string in that player's lane, aimed straight down the table. */
    private fun lagTurn(seat: Int) {
        lag = seat
        game.current = seat
        val b = world.balls[0]
        b.stop()
        b.potted = false
        b.z = 0f
        b.vz = 0f
        b.x = Table.HEAD_X
        b.y = laneY(seat)
        b.dirty = true
        world.log.reset()
        lagMaxX = 0f
        lagMax1 = 0f
        lagBoth = seat == 0 && seatIsAi(1)
        if (lagBoth) {
            lagAiSpeed = aiLagSpeed(1) * AiProfile.ROSTER[seatOpp(1)].cue.maxSpeed()
            val o = world.balls[1]
            o.stop()
            o.potted = false
            o.pocket = -1
            o.z = 0f
            o.vz = 0f
            o.x = Table.HEAD_X
            o.y = laneY(1)
            o.dirty = true
        }
        power = 0f
        spinX = 0f
        spinY = 0f
        elev = 0f
        angle = 0f
        timeLeft = 99f
        if (aiTurn) {
            aiShot = AiShot(0f, aiLagSpeed(seat), 0f, 0f, false, b.x, b.y, -1)
            aiFrom = 0f
            aiT = 0f
            phase = Phase.AI_AIM
        } else {
            phase = Phase.AIM
        }
        toast(if (lagBoth) "Lag together: down to the far cushion and back" else "${nameOf(seat)} to lag: down to the far cushion and back")
    }

    /** Plays a lag at the given fraction of the cue's top speed on a copy of the table; returns where the ball stops and the furthest it got. */
    private fun lagTry(frac: Float, cue: CueConfig, out: FloatArray) {
        val w = world.copy()
        w.strike(0f, frac * cue.maxSpeed(), 0f, 0f, 0f)
        var t = 0f
        var far = 0f
        while (t < 40f) {
            w.step(Phys.TICK)
            t += Phys.TICK
            far = max(far, w.balls[0].x)
            if (!w.moving()) break
        }
        out[0] = if (w.balls[0].potted || far < Table.W - Table.R - 0.02f) 99f else w.balls[0].x
        out[1] = far
    }

    /** The speed a computer player lags at: the ideal one, found by trying speeds, then missed by a little; less by better players. */
    private fun aiLagSpeed(seat: Int): Float {
        val prof = AiProfile.ROSTER[seatOpp(seat)]
        val out = FloatArray(2)
        var best = 0.4f
        var bestX = 99f
        var f = 0.15f
        while (f <= 0.85f) {
            lagTry(f, prof.cue, out)
            if (out[0] < bestX) {
                bestX = out[0]
                best = f
            }
            f += 0.02f
        }
        val centre = best
        for (k in -4..4) {
            val g = centre + k * 0.004f
            lagTry(g, prof.cue, out)
            if (out[0] < bestX) {
                bestX = out[0]
                best = g
            }
        }
        val err = (rng.nextFloat() + rng.nextFloat() + rng.nextFloat() - 1.5f) * (0.008f + prof.noiseDeg * 0.05f)
        return best * (1f + err)
    }

    /** A lag ball has stopped: note how far it finished from the head cushion and move on. */
    private fun lagShotDone() {
        val seat = lag
        val b = world.balls[0]
        val reached = lagMaxX > Table.W - Table.R - 0.02f
        lagPos[seat] = if (b.potted || !reached) 9f else max(0f, b.x - Table.R)
        lagX[seat] = b.x
        lagY[seat] = b.y
        if (lagBoth) {
            val o = world.balls[1]
            lagPos[1] = if (o.potted || lagMax1 <= Table.W - Table.R - 0.02f) 9f else max(0f, o.x - Table.R)
        }
        if (seat == 0 && !lagBoth) lagTurn(1) else {
            lag = 2
            lagT = 0f
            phase = Phase.AIM
            power = 0f
        }
    }

    private fun lagWinner(): Int = if (lagPos[0] == lagPos[1]) -1 else if (lagPos[0] < lagPos[1]) 0 else 1

    /** The lag is settled: rack the balls and let the winner break. */
    private fun lagDone() {
        val w = lagWinner()
        breaker = if (w < 0) rng.nextInt(2) else w
        lag = -1
        startFrame(mode)
    }

    private fun lagText(seat: Int): String = if (lagPos[seat] >= 9f) "did not come back" else "${(lagPos[seat] * 100f).roundToInt()} cm"

    /** Lane names, results and the first player's resting ball, drawn over the empty table during the lag. */
    private fun drawLag(c: Canvas) {
        val r = Table.R * sc
        txt(c, "LAG FOR THE BREAK", ox + Table.W * sc / 2, oy + 5f * u, 3.6f * u, Pal.GOLD, Paint.Align.CENTER)
        txt(c, "Down to the far cushion and back. Closest to the near cushion breaks.", ox + Table.W * sc / 2, oy + 9.6f * u, 2.3f * u, Pal.alpha(Pal.TEXT, 210), Paint.Align.CENTER, false)
        for (s in 0..1) {
            val ly = oy + laneY(s) * sc
            val done = s < lag
            val label = if (done) "${nameOf(s)}  ·  ${lagText(s)}" else nameOf(s)
            txt(c, label, ox + Table.W * sc * 0.55f, ly - 5.5f * u, 2.9f * u, if (lag == s || lagBoth && lag == 0) Pal.GOLD else Pal.alpha(Pal.TEXT, 200), Paint.Align.CENTER, maxW = Table.W * sc * 0.6f)
        }
        if (lag >= 1 && lagPos[0] < 9f && !lagBoth) {
            // the first player's ball stays where it stopped
            val x = ox + lagX[0] * sc
            val y = oy + lagY[0] * sc
            fill(0x55000000)
            c.drawCircle(x + r * 0.16f, y + r * 0.22f, r, p)
            fill(Pal.IVORY)
            c.drawCircle(x, y, r, p)
        }
        if (lag == 2) {
            val w = 96f * u
            val l = vw / 2 - w / 2
            panel(c, l, 42f * u, l + w, 62f * u, 3f * u)
            val win = lagWinner()
            txt(c, if (win < 0) "Dead level: toss for the break" else "${nameOf(win)} wins the lag and breaks", vw / 2, 49.5f * u, 4.4f * u, Pal.GOLD, Paint.Align.CENTER, maxW = w - 6f * u)
            txt(c, "tap to continue", vw / 2, 57f * u, 2.4f * u, Pal.DIM, Paint.Align.CENTER, false)
        }
    }

    /** Shows shot [i] again from the start. */
    private fun showReplay(i: Int) {
        if (shots.isEmpty()) return
        replay = i.coerceIn(0, shots.size - 1)
        val sh = shots[replay]
        rpWorld = World(true)
        for (k in rpWorld.balls.indices) rpWorld.balls[k].set(sh.before.balls[k])
        rpWorld.time = sh.before.time
        rpT = 0f
        rpStruck = false
        rpIdle = 0f
        rpBuf = sh.track?.let { java.nio.ByteBuffer.wrap(it) }
        rpFrames = 0
        rpPlay = 0f
        acc = 0f
        spinOpen = false
    }

    private fun rpMoving(): Boolean = rpBuf?.hasRemaining() ?: rpWorld.moving()

    private fun qx(v: Float) = (((v + 0.3f) / (Table.W + 0.6f)).coerceIn(0f, 1f) * 65535f).roundToInt()
    private fun qy(v: Float) = (((v + 0.3f) / (Table.H + 0.6f)).coerceIn(0f, 1f) * 65535f).roundToInt()
    private fun qz(v: Float) = (v * 400f).roundToInt().coerceIn(0, 255)

    /**
     * Plays the shot once out of sight and writes down, for each sixtieth of a second, the balls that
     * moved (place, height, pocket) and the sounds made. Done in the version that played the shot, so
     * it is exactly what happened.
     */
    private fun buildTrack(sh: Shot): ByteArray {
        val w = World(true)
        for (k in w.balls.indices) w.balls[k].set(sh.before.balls[k])
        w.time = sh.before.time
        val lx = IntArray(16) { qx(w.balls[it].x) }
        val ly = IntArray(16) { qy(w.balls[it].y) }
        val lz = IntArray(16) { qz(w.balls[it].z) }
        val lp = IntArray(16) { if (w.balls[it].potted) w.balls[it].pocket + 1 else 0 }
        val bytes = java.io.ByteArrayOutputStream()
        val o = java.io.DataOutputStream(bytes)
        w.strike(sh.angle, sh.speed, sh.side, sh.top, sh.elev)
        var frame = 0
        while (true) {
            var mask = 0
            for (k in 0 until 16) {
                val b = w.balls[k]
                val pk = if (b.potted) b.pocket + 1 else 0
                if (qx(b.x) != lx[k] || qy(b.y) != ly[k] || qz(b.z) != lz[k] || pk != lp[k]) mask = mask or (1 shl k)
            }
            o.writeShort(mask)
            for (k in 0 until 16) {
                if (mask and (1 shl k) == 0) continue
                val b = w.balls[k]
                lx[k] = qx(b.x); ly[k] = qy(b.y); lz[k] = qz(b.z)
                lp[k] = if (b.potted) b.pocket + 1 else 0
                o.writeShort(lx[k]); o.writeShort(ly[k]); o.writeByte(lz[k]); o.writeByte(lp[k])
            }
            java.util.Arrays.fill(loudest, 0f)
            for (s in w.sounds) if (s.vol > loudest[s.type]) loudest[s.type] = s.vol
            w.sounds.clear()
            o.writeByte(loudest.count { it > 0f })
            for (t in loudest.indices) if (loudest[t] > 0f) {
                o.writeByte(t)
                o.writeByte((loudest[t] * 255f).roundToInt().coerceIn(1, 255))
            }
            if (!w.moving() || frame >= 60 * 60) break
            for (k in 0 until 4) w.step(Phys.TICK)
            frame++
        }
        return bytes.toByteArray()
    }

    /** Shows the next recorded frame on the replay table. */
    private fun trackFrame(buf: java.nio.ByteBuffer) {
        val w = rpWorld
        w.time = shots[replay].before.time + rpFrames / 60f
        val mask = buf.short.toInt() and 0xFFFF
        for (k in 0 until 16) {
            if (mask and (1 shl k) == 0) continue
            val b = w.balls[k]
            val nx = (buf.short.toInt() and 0xFFFF) / 65535f * (Table.W + 0.6f) - 0.3f
            val ny = (buf.short.toInt() and 0xFFFF) / 65535f * (Table.H + 0.6f) - 0.3f
            val z = (buf.get().toInt() and 0xFF) / 400f
            val pk = (buf.get().toInt() and 0xFF) - 1
            // on the cloth the ball turns as it rolls
            if (!b.potted && z == 0f && b.z == 0f) b.rotate(-(ny - b.y) / Table.R, (nx - b.x) / Table.R, 0f)
            b.x = nx; b.y = ny; b.z = z
            if (pk >= 0 && !b.potted) {
                b.potted = true
                b.pocket = pk
                b.potTime = w.time
            } else if (pk < 0) b.potted = false
        }
        val n = buf.get().toInt()
        for (k in 0 until n) {
            val t = buf.get().toInt()
            w.sounds += Sound(t, (buf.get().toInt() and 0xFF) / 255f)
        }
        rpFrames++
    }

    /**
     * The aim of the shot being replayed: the line, the cue drawing back, and a card with where the
     * cue ball was struck, the cue's angle and the power. Only the final aim, not how it was arrived at.
     */
    private fun drawReplayAim(c: Canvas) {
        val sh = shots[replay]
        val r = Table.R * sc
        if (!rpStruck) {
            val cb = world.balls[0]
            world.trace(sh.angle, sh.speed, sh.side, sh.top, sh.elev, sh.cue.guideLen() * 0.55f, trace)
            val w = max(2f, r * 0.17f)
            stroke(0xE6FFFFFF.toInt(), w)
            p.strokeCap = Paint.Cap.ROUND
            p.strokeJoin = Paint.Join.ROUND
            guidePath.rewind()
            for (i in 0 until trace.n) {
                val x = ox + trace.pts[i * 2] * sc
                val y = oy + trace.pts[i * 2 + 1] * sc
                if (i == 0) guidePath.moveTo(x, y) else guidePath.lineTo(x, y)
            }
            c.drawPath(guidePath, p)
            val gx = ox + trace.gx * sc
            val gy = oy + trace.gy * sc
            c.drawCircle(gx, gy, r - w * 0.5f, p)
            if (trace.hitBall >= 0) {
                val b = world.balls[trace.hitBall]
                val bx = ox + b.x * sc
                val by = oy + b.y * sc
                val l = sh.cue.guideLen() * sc * cutFullness()
                c.drawLine(bx + trace.nx * r, by + trace.ny * r, bx + trace.nx * (r + l), by + trace.ny * (r + l), p)
            }
            // the cue draws back over the last second before the hit
            val pull = ((rpT - (RP_AIM - 1f)) / 0.8f).coerceIn(0f, 1f) * sliderOf(sh.power)
            val along = (Table.R * 1.12f + pull * 0.34f) * sc
            CueArt.draw(c, sh.cue, ox + cb.x * sc - cos(sh.angle) * along, oy + cb.y * sc - sin(sh.angle) * along, sh.angle + PI.toFloat(), 1.45f * sc * cos(sh.elev), 255, TABLE_CUE / cos(sh.elev))
        }
        // how it was struck, beside the table so that nothing covers the cloth
        val l = colL()
        val rgt = colR()
        val cx = (l + rgt) / 2
        val cy = vh * 0.5f
        val w = rgt - l
        val mw = w - 2f * u
        panel(c, l, cy - 30f * u, rgt, cy + 27.5f * u, 2f * u, 0xF214201B.toInt())
        txt(c, "REPLAY", cx, cy - 26f * u, 2.6f * u, Pal.GOLD, Paint.Align.CENTER, maxW = mw)
        txt(c, "shot ${replay + 1} of ${shots.size}", cx, cy - 21.5f * u, 2.3f * u, Pal.TEXT, Paint.Align.CENTER, maxW = mw)
        txt(c, sh.who, cx, cy - 17.3f * u, 2.2f * u, Pal.DIM, Paint.Align.CENTER, maxW = mw)
        val br = min(6f * u, w / 2 - 2f * u)
        val by = cy - 6f * u
        fill(Pal.IVORY)
        c.drawCircle(cx, by, br, p)
        stroke(0x50000000, 0.25f * u)
        c.drawLine(cx - br, by, cx + br, by, p)
        c.drawLine(cx, by - br, cx, by + br, p)
        fill(Pal.RED)
        c.drawCircle(cx + sh.spinX * br * 0.78f, by - sh.spinY * br * 0.78f, 1.1f * u, p)
        val spin = when {
            abs(sh.spinX) < 0.08f && abs(sh.spinY) < 0.08f -> "Centre ball"
            else -> listOfNotNull(
                if (sh.spinY > 0.08f) "top" else if (sh.spinY < -0.08f) "bottom" else null,
                if (sh.spinX > 0.08f) "right" else if (sh.spinX < -0.08f) "left" else null,
            ).joinToString(" ").replaceFirstChar { it.uppercase() } + " spin"
        }
        txt(c, spin, cx, cy + 3.5f * u, 2.2f * u, Pal.TEXT, Paint.Align.CENTER, maxW = mw)
        val deg = Math.toDegrees(sh.elev.toDouble()).roundToInt()
        drawCueSide(c, sh.cue, cx, cy + 15.5f * u, w, sh.elev)
        val pct = (sliderOf(sh.power) * 100f).roundToInt()
        txt(c, "Power $pct%", cx, cy + 20f * u, 2.2f * u, if (pct > 100) Pal.RED else Pal.TEXT, Paint.Align.CENTER, maxW = mw)
        if (rpAuto) txt(c, "playing all", cx, cy + 24.3f * u, 2f * u, Pal.GOLD, Paint.Align.CENTER, maxW = mw)
    }

    /** Saved games live in one folder and individually saved shots in another; each keeps its newest [MAX_SAVED]. */
    private fun replayDir(single: Boolean = false) = java.io.File(context.filesDir, if (single) "replays/shots" else "replays").also { it.mkdirs() }

    /** Writes the frame just played to a file. */
    private fun saveGame(title: String) = saveShots(title, shots, false)

    private fun saveShots(title: String, shots: List<Shot>, single: Boolean): Boolean {
        if (shots.isEmpty()) return false
        try {
            val f = java.io.File(replayDir(single), "${System.currentTimeMillis()}.rr")
            java.io.DataOutputStream(java.io.BufferedOutputStream(f.outputStream())).use { o ->
                o.writeInt(2)
                o.writeUTF(title)
                o.writeInt(shots.size)
                for (sh in shots) {
                    o.writeUTF(sh.who)
                    for (v in floatArrayOf(sh.angle, sh.speed, sh.side, sh.top, sh.elev, sh.power, sh.spinX, sh.spinY, sh.before.time)) o.writeFloat(v)
                    val q = sh.cue
                    o.writeUTF(q.name)
                    for (v in intArrayOf(q.power, q.guide, q.spin, q.time, q.shaft, q.butt, q.wrap, q.accent, q.pattern)) o.writeInt(v)
                    for (b in sh.before.balls) {
                        o.writeFloat(b.x)
                        o.writeFloat(b.y)
                        o.writeBoolean(b.potted)
                        o.writeInt(b.pocket)
                        o.writeFloat(b.potTime)
                    }
                    val tr = sh.track ?: buildTrack(sh).also { sh.track = it }
                    o.writeInt(tr.size)
                    o.write(tr)
                }
            }
            val all = replayDir(single).listFiles { x -> x.name.endsWith(".rr") }?.sortedByDescending { it.name } ?: return true
            for (old in all.drop(MAX_SAVED)) old.delete()
            return true
        } catch (e: Exception) {
            // saving a replay is a convenience; the game carries on without it
            return false
        }
    }

    /** Keeps the shot on screen in the saved shots. */
    private fun saveCurrentShot() {
        val sh = shots[replay]
        val pct = (sliderOf(sh.power) * 100f).roundToInt()
        val ok = saveShots("${sh.who}  ·  power $pct%", listOf(sh), true)
        toast(if (ok) "Shot saved" else "The shot could not be saved")
    }

    private fun loadSavedList() {
        val fmt = java.text.SimpleDateFormat("d MMM HH:mm", java.util.Locale.getDefault())
        val out = ArrayList<Saved>()
        val all = replayDir(savedTab == 1).listFiles { x -> x.name.endsWith(".rr") }?.sortedByDescending { it.name } ?: emptyList()
        for (f in all.take(MAX_SAVED)) {
            try {
                java.io.DataInputStream(java.io.BufferedInputStream(f.inputStream())).use { i ->
                    if (i.readInt() !in 1..2) return@use
                    val title = i.readUTF()
                    val n = i.readInt()
                    val time = f.name.removeSuffix(".rr").toLongOrNull() ?: f.lastModified()
                    out += Saved(f, "${fmt.format(java.util.Date(time))}   $title" + if (savedTab == 0) "   ($n shots)" else "")
                }
            } catch (e: Exception) {
            }
        }
        saved = out
    }

    /** Opens a saved game and plays it through from the first shot. */
    private fun watchSaved(sv: Saved) {
        val list = ArrayList<Shot>()
        try {
            java.io.DataInputStream(java.io.BufferedInputStream(sv.file.inputStream())).use { i ->
                val ver = i.readInt()
                i.readUTF()
                val n = i.readInt()
                for (k in 0 until n) {
                    val who = i.readUTF()
                    val v = FloatArray(9) { i.readFloat() }
                    val name = i.readUTF()
                    val q = IntArray(9) { i.readInt() }
                    val w = World(false)
                    w.time = v[8]
                    for (b in w.balls) {
                        b.x = i.readFloat()
                        b.y = i.readFloat()
                        b.potted = i.readBoolean()
                        b.pocket = i.readInt()
                        b.potTime = i.readFloat()
                    }
                    val sh = Shot(w, v[0], v[1], v[2], v[3], v[4], who, CueConfig(name, q[0], q[1], q[2], q[3], q[4], q[5], q[6], q[7], q[8]), v[5], v[6], v[7])
                    // saves from before paths were kept have none and are played by the physics
                    if (ver >= 2) sh.track = ByteArray(i.readInt()).also { i.readFully(it) }
                    list += sh
                }
            }
        } catch (e: Exception) {
            toast("That replay could not be opened")
            return
        }
        if (list.isEmpty()) return
        aiToken++
        mode = Mode.PRACTICE
        world = World(true)
        game = EightBall(Mode.PRACTICE, false)
        lag = -1
        paused = false
        spinOpen = false
        tray.clear()
        phase = Phase.OVER
        matchOver = true
        shots.clear()
        shots.addAll(list)
        viewing = true
        rackT = -1f
        viewTitle = sv.title
        rpAuto = list.size > 1
        screen = Screen.GAME
        showReplay(0)
    }

    private fun uiReplays() {
        btn(il + 3f * u, 3f * u, 16f * u, 8f * u, "‹ Back") { onBack() }
        btn(il + 62f * u, 3f * u, 24f * u, 8f * u, "Games", K_CHIP, savedTab == 0) { savedTab = 0; loadSavedList() }
        btn(il + 87.5f * u, 3f * u, 24f * u, 8f * u, "Shots", K_CHIP, savedTab == 1) { savedTab = 1; loadSavedList() }
        val cols = 2
        val gap = 1.5f * u
        val w = (vw - il - ir - 6f * u - gap) / cols
        for (k in saved.indices) {
            val sv = saved[k]
            btn(il + 3f * u + (k % cols) * (w + gap), 14f * u + (k / cols) * 8.3f * u, w, 7.2f * u, sv.title) { watchSaved(sv) }
        }
    }

    private fun drawReplays(c: Canvas) {
        drawBackdrop(c)
        txt(c, "REPLAYS", il + 23f * u, 7f * u, 6f * u, Pal.GOLD)
        txt(c, "the newest $MAX_SAVED of each are kept", il + 115f * u, 7.2f * u, 2.6f * u, Pal.DIM, Paint.Align.LEFT, false)
        if (saved.isEmpty()) txt(
            c, if (savedTab == 0) "No saved games yet. When a frame ends, press Save game on its result card." else "No saved shots yet. Open a replay and press Save shot.",
            vw / 2, 45f * u, 3.4f * u, Pal.TEXT, Paint.Align.CENTER, false,
        )
    }

    private fun closeReplay() {
        rpAuto = false
        if (viewing) {
            viewing = false
            replay = -1
            loadSavedList()
            screen = Screen.REPLAYS
            return
        }
        replay = -1
        acc = 0f
        for (b in world.balls) b.dirty = true
    }

    private fun replayUpdate(dt: Float) {
        rpT += dt
        // the table is shown still for a moment, then the shot is played exactly as it was
        if (!rpStruck && rpT > RP_AIM) {
            val sh = shots[replay]
            if (rpBuf == null) rpWorld.strike(sh.angle, sh.speed, sh.side, sh.top, sh.elev)
            rpStruck = true
        }
        val buf = rpBuf
        if (rpStruck && buf != null) {
            try {
                var n = 0
                while (buf.hasRemaining() && rpFrames / 60f <= rpPlay && n++ < 8) trackFrame(buf)
            } catch (e: RuntimeException) {
                // a damaged recording stops where it breaks
                buf.position(buf.limit())
            }
            rpPlay += dt
        } else if (rpStruck) {
            acc += dt
            var n = 0
            while (acc >= Phys.TICK && n++ < 16) {
                rpWorld.step(Phys.TICK)
                acc -= Phys.TICK
            }
            if (acc > Phys.TICK) acc = 0f
        }
        if (rpStruck && !rpMoving()) {
            rpIdle += dt
            // playing the whole game: on to the next shot once this one has settled
            if (rpAuto && rpIdle > 0.9f) {
                if (replay < shots.size - 1) showReplay(replay + 1) else rpAuto = false
            }
        } else rpIdle = 0f
        if (rpWorld.sounds.isNotEmpty()) {
            java.util.Arrays.fill(loudest, 0f)
            for (s in rpWorld.sounds) if (s.vol > loudest[s.type]) loudest[s.type] = s.vol
            for (t in loudest.indices) if (loudest[t] > 0f) sfx.play(t, loudest[t])
            rpWorld.sounds.clear()
        }
    }

    private fun soundName() = if (!store.sound) "Off" else if (store.crowd) "Table + crowd" else "Table only"

    /** Steps the sound setting: table + crowd, then table only (crowd off), then everything off. */
    private fun cycleSound() {
        when {
            !store.sound -> { store.sound = true; store.crowd = true }
            store.crowd -> store.crowd = false
            else -> store.sound = false
        }
        sfx.enabled = store.sound
        sfx.crowdOn = store.crowd
        store.save()
    }

    private fun formatName(f: Int) = arrayOf("Single frame", "Best of 3", "Best of 5", "Best of 7", "Two in a row")[f]

    /** Lines up the racking sound, or with [on] false (the lag's empty table) clears it. */
    private fun rackSound(on: Boolean) {
        rackSeq.clear()
        rackNext = 0
        rackT = -1f
        if (!on) return
        fun add(t: Float, type: Int, vol: Float) { rackSeq += floatArrayOf(t, type.toFloat(), vol) }
        // "crrrrrak": an even, fast roll of light clicks, swelling, and one sharp crack to end it
        var t = 0f
        for (k in 0 until 12) {
            add(t, Sound.BALL, 0.07f + k * 0.012f + rng.nextFloat() * 0.03f)
            t += 0.013f + rng.nextFloat() * 0.004f
        }
        add(t + 0.012f, Sound.BALL, 0.6f)
        rackT = 0f
    }

    private fun startFrame(m: Mode) {
        mode = m
        world = World(true)
        world.rack(rng)
        rackSound(lag < 0)
        game = EightBall(m, store.callPocket)
        if (m != Mode.PRACTICE) game.current = breaker
        slipDone.fill(false)
        aiToken++
        paused = false
        spinOpen = false
        acc = 0f
        tray.clear()
        shots.clear()
        frameSaved = false
        replay = -1
        viewing = false
        rpAuto = false
        overReason = ""
        screen = Screen.GAME
        skin?.let { for (b in world.balls) b.dirty = true }
        if (lag >= 0) {
            // the lag is played on an empty table; the balls are racked once it is settled
            for (i in 1..15) {
                world.balls[i].potted = true
                world.balls[i].potTime = -100f
            }
            lagTurn(0)
            return
        }
        toast(if (m == Mode.PRACTICE) "Practice: drag the cue ball anywhere" else "${nameOf(game.current)} breaks")
        startTurn()
    }

    private fun leaveGame() {
        rackT = -1f
        viewing = false
        replay = -1
        rpAuto = false
        sfx.stopIntro()
        aiToken++
        paused = false
        screen = Screen.MENU
        store.save()
    }

    private fun startTurn() {
        tapAimed = false
        power = 0f
        spinX = 0f
        spinY = 0f
        elev = 0f
        timeLeft = store.timer + shooterCue.bonusTime()
        if (aiTurn) {
            phase = Phase.AI_THINK
            aiShot = null
            aiT = 0f
            val token = ++aiToken
            val snap = world.copy()
            val g = game
            val prof = opponent
            // Each opponent takes their own time over a shot, but never runs the clock out.
            aiThinkFor = prof.thinkMin + rng.nextFloat() * (prof.thinkMax - prof.thinkMin)
            if (store.timer > 0) aiThinkFor = min(aiThinkFor, timeLeft - 4f)
            aiThinkFor = max(0.8f, aiThinkFor)
            // A hard shot can go slightly wrong, but for each player only once in a frame.
            val who = g.current.coerceIn(0, 1)
            val slips = !slipDone[who]
            thread(isDaemon = true) {
                val r = Random(System.nanoTime())
                val s = dramatic(Ai.think(snap, g, prof.cue, prof, r, slips), prof, snap, g, r)
                post {
                    if (token == aiToken) {
                        aiShot = s
                        if (s.slipped) slipDone[who] = true
                    }
                }
            }
        } else {
            phase = Phase.AIM
            aimAtNearest()
            // back to the table after the computer's turn: a long buzz and the sound of chalking
            // not on a break: a game or a frame starting needs no alert
            if (lastByAi && mode == Mode.VS_AI && !watch && !game.breakShot && screen == Screen.GAME) {
                buzz(BUZZ_TURN)
                sfx.chalk()
            }
        }
        lastByAi = false
    }

    /** Whether the last shot played was the computer's. */
    private var lastByAi = false

    private val vibrator: android.os.Vibrator? = try {
        if (Build.VERSION.SDK_INT >= 31) act.getSystemService(android.os.VibratorManager::class.java)?.defaultVibrator
        else @Suppress("DEPRECATION") act.getSystemService(android.os.Vibrator::class.java)
    } catch (e: Exception) {
        null
    }

    /** A vibration: [BUZZ_TICK] for a notch of the fine-aim wheel, [BUZZ_SHOT] for a shot, [BUZZ_TURN] when it is the player's turn. */
    private fun buzz(kind: Int) {
        val v = vibrator ?: return
        if (!v.hasVibrator()) return
        try {
            val e = when (kind) {
                BUZZ_TICK -> if (Build.VERSION.SDK_INT >= 29) android.os.VibrationEffect.createPredefined(android.os.VibrationEffect.EFFECT_TICK)
                    else android.os.VibrationEffect.createOneShot(8, 60)
                BUZZ_SHOT -> if (Build.VERSION.SDK_INT >= 29) android.os.VibrationEffect.createPredefined(android.os.VibrationEffect.EFFECT_CLICK)
                    else android.os.VibrationEffect.createOneShot(20, 150)
                else -> android.os.VibrationEffect.createOneShot(450, android.os.VibrationEffect.DEFAULT_AMPLITUDE)
            }
            v.vibrate(e)
        } catch (e: Exception) {
            // a phone that will not vibrate just stays still
        }
    }

    private fun aimAtNearest() {
        val c = world.balls[0]
        var best = -1
        var bd = Float.MAX_VALUE
        for (i in 1..15) {
            val b = world.balls[i]
            if (b.potted || !game.isLegalTarget(world, i)) continue
            val d = hypot(b.x - c.x, b.y - c.y)
            if (d < bd) {
                bd = d
                best = i
            }
        }
        if (best >= 0) angle = atan2(world.balls[best].y - c.y, world.balls[best].x - c.x)
    }

    /** The player let go of the power bar. */
    private fun shoot() {
        if (lag >= 0) {
            beginStrike(0f, speedFrac(min(power, 1f)), 0f, 0f, 0f)
            return
        }
        if (game.needsCall(world) && game.calledPocket < 0) {
            toast("Tap a pocket to call the 8-ball")
            power = 0f
            return
        }
        val cue = myCue
        // Past 100% the cue trembles, and the shot goes wherever the tremble has it at the moment of release.
        val wild = wildness(power)
        if (wild > 0f) {
            angle += shakeNow()
            val k = wild / WILD_MAX * 0.15f
            spinX = (spinX + (rng.nextFloat() * 2f - 1f) * k).coerceIn(-1f, 1f)
            spinY = (spinY + (rng.nextFloat() * 2f - 1f) * k).coerceIn(-1f, 1f)
        }
        beginStrike(angle, speedFrac(power), spinX * cue.maxOffset(), spinY * cue.maxOffset(), elev)
    }

    /** Power bar position to fraction of the cue's top speed; the curve gives finer control of soft shots. */
    private fun speedFrac(slider: Float): Float = if (slider > 1f) slider else max(0.03f, slider.pow(1.25f))

    /** The widest the aim can stray, in radians, when the bar is pulled past 100%: nothing at 100, about 2 degrees at 120. */
    private fun wildness(slider: Float): Float = ((slider - 1f) / (MAX_POWER - 1f)).coerceIn(0f, 1f) * WILD_MAX

    /** The cue's tremble right now, in radians: zero up to 100% power, growing to [WILD_MAX] at 120%. */
    private fun shakeNow(): Float {
        val wild = wildness(power)
        if (wild <= 0f) return 0f
        return wild * (0.6f * sin(clock * 37f) + 0.4f * sin(clock * 59f + 1.3f))
    }

    /** Power-bar position for a speed fraction: the inverse of [speedFrac]. */
    private fun sliderOf(frac: Float): Float = if (frac > 1f) frac else frac.pow(0.8f)

    /**
     * A computer player winding up past 100%. Big hitters do it often, the rest only now and then on
     * the break. To keep it believable it is only ever done on the break or on a shot that was already
     * firm, and only when playing the harder hit out on a copy of the table still pots everything the
     * planned shot potted without losing the cue ball. Runs on the thinking thread.
     */
    private fun dramatic(s: AiShot, prof: AiProfile, snap: World, g: EightBall, r: Random): AiShot {
        val hitter = prof.has(AiProfile.PERK_POWER)
        val breaking = g.breakShot
        val chance = when {
            breaking -> if (hitter) 0.9f else 0.2f
            s.speedFrac >= 0.7f -> if (hitter) 0.75f else 0.08f
            else -> 0f
        }
        if (r.nextFloat() >= chance) return s
        val f = (if (hitter) 1.1f else 1.04f) + r.nextFloat() * (MAX_POWER - 1.1f)
        if (!breaking) {
            val top = prof.cue.maxSpeed()
            val plan = playOut(snap, s, s.speedFrac * top)
            val hard = playOut(snap, s, f * top)
            if (hard.balls[0].potted) return s
            for (i in 1..15) if (plan.balls[i].potted != hard.balls[i].potted) return s
        }
        return AiShot(s.angle, f, s.side, s.top, s.place, s.cueX, s.cueY, s.pocket, s.elev, s.slipped)
    }

    private fun playOut(snap: World, s: AiShot, speed: Float): World {
        val w = snap.copy()
        if (s.place) {
            w.balls[0].x = s.cueX
            w.balls[0].y = s.cueY
        }
        w.strike(s.angle, speed, s.side, s.top, s.elev)
        var t = 0f
        while (t < 25f) {
            w.step(Phys.TICK)
            t += Phys.TICK
            if (!w.moving()) break
        }
        return w
    }

    private fun beginStrike(a: Float, speedFrac: Float, side: Float, top: Float, elevation: Float = 0f) {
        pElev = elevation
        pAngle = a
        pSpeed = speedFrac
        pSide = side
        pTop = top
        strikeT = 0f
        phase = Phase.STRIKE
    }

    /**
     * A normal stroke carries the tip a little way through the ball. There is no room for that when
     * the cue is raised steeply, when the cue ball sits by a cushion, or when another ball is just ahead.
     */
    private fun followThrough(x: Float, y: Float, a: Float, speed: Float, lift: Float): Float {
        val r = Table.R
        val steep = (1f - lift / 0.45f).coerceIn(0f, 1f)
        if (steep <= 0f) return 0f
        val edge = min(min(x - r, Table.W - r - x), min(y - r, Table.H - r - y))
        if (edge < 1.3f * r) return 0f
        val dx = cos(a)
        val dy = sin(a)
        var room = Float.MAX_VALUE
        if (dx > 1e-4f) room = min(room, (Table.W - r - x) / dx) else if (dx < -1e-4f) room = min(room, (r - x) / dx)
        if (dy > 1e-4f) room = min(room, (Table.H - r - y) / dy) else if (dy < -1e-4f) room = min(room, (r - y) / dy)
        for (i in 1..15) {
            val b = world.balls[i]
            if (b.potted) continue
            val along = (b.x - x) * dx + (b.y - y) * dy
            if (along <= 0f) continue
            val off = abs((b.x - x) * dy - (b.y - y) * dx)
            if (off < 2f * r) room = min(room, along - 2f * r)
        }
        val space = ((room - r) / (3f * r)).coerceIn(0f, 1f)
        return r * (0.45f + 0.75f * speed) * steep * space
    }

    /**
     * Plays the shot ahead on a copy of the table so the crowd can react on time instead of after
     * every ball has stopped. A clean pot queues the applause to start just before the ball drops.
     * A near miss (a ball rattling the jaws, or coming off a cushion and just missing a pocket) queues
     * the build-up and groan so the groan lands as the ball misses.
     */
    /** True when nothing but [ignore] lies on the straight path of a ball rolled from one point to the other. */
    private fun pathClear(w: World, x1: Float, y1: Float, x2: Float, y2: Float, ignore: Int): Boolean {
        val ex = x2 - x1
        val ey = y2 - y1
        val len2 = ex * ex + ey * ey
        val lim = 2f * Table.R * 0.99f
        for (i in 1..15) {
            if (i == ignore) continue
            val b = w.balls[i]
            if (b.potted) continue
            val k = if (len2 < 1e-9f) 0f else (((b.x - x1) * ex + (b.y - y1) * ey) / len2).coerceIn(0f, 1f)
            if (hypot(b.x - (x1 + ex * k), b.y - (y1 + ey * k)) < lim) return false
        }
        return true
    }

    /**
     * What the table [w] offers [player]: 2 if some ball of theirs can be potted directly, 1 if one
     * can at least be hit directly, 0 if every one is hidden behind another ball.
     */
    private fun leaves(w: World, player: Int): Int {
        val cb = w.balls[0]
        val g = game.groups[player]
        var mine = (1..15).filter { !w.balls[it].potted && (if (g == null) it != 8 else game.groupOf(it) == g) }
        if (mine.isEmpty()) mine = listOf(8)
        var seen = 0
        for (i in mine) {
            val b = w.balls[i]
            if (pathClear(w, cb.x, cb.y, b.x, b.y, i)) seen = 1
            for (pk in Table.pockets) {
                var ox = pk.aimX - b.x
                var oy = pk.aimY - b.y
                val d = hypot(ox, oy)
                if (d < 1e-4f) continue
                ox /= d
                oy /= d
                val gx = b.x - ox * 2f * Table.R
                val gy = b.y - oy * 2f * Table.R
                val d1 = hypot(gx - cb.x, gy - cb.y)
                if (d1 < 1e-4f) continue
                // too thin a cut is no real chance
                if (((gx - cb.x) * ox + (gy - cb.y) * oy) / d1 < 0.3f) continue
                if (pathClear(w, b.x, b.y, pk.aimX, pk.aimY, i) && pathClear(w, cb.x, cb.y, gx, gy, i)) return 2
            }
        }
        return seen
    }

    private fun planCrowd(angle: Float, speed: Float, side: Float, top: Float, lift: Float) {
        letAt = -1f
        letPlayed = false
        clapAt = -1f
        clapPlayed = false
        scratchAt = -1f
        scratchPlayed = false
        groupAt = -1f
        groupSaid = false
        turnAt = -1f
        turnSaid = false
        if (mode == Mode.PRACTICE || lag >= 0) return
        val legal = BooleanArray(16) { it in 1..15 && !world.balls[it].potted && game.isLegalTarget(world, it) }
        val sim = world.copy()
        sim.log.reset()
        sim.strike(angle, speed, side, top, lift)
        var t = 0f
        var missT = -1f
        var best = 3.2f * Table.R
        val jaws = IntArray(16)
        val down = BooleanArray(16)
        var potT = -1f
        var scratchT = -1f
        var pots = 0
        var bank = false
        var combo = false
        // cushions the cue ball used before it reached a ball, and when it got there
        var kick = -1
        var kickT = 0f
        var firstPot = -1
        while (t < 25f) {
            sim.step(Phys.TICK)
            t += Phys.TICK
            if (kick < 0 && sim.log.firstHit >= 0) {
                kick = sim.balls[0].railHits
                kickT = t
            }
            for (i in 1..15) {
                if (!legal[i] || down[i]) continue
                val b = sim.balls[i]
                if (b.potted) {
                    down[i] = true
                    pots++
                    if (potT < 0f) {
                        potT = t
                        firstPot = i
                    }
                    val pk = Table.pockets[b.pocket.coerceIn(0, 5)]
                    // a cushion touched well away from the pocket it fell in, not a brush past the jaw
                    if (b.railHits > 0 && hypot(b.railX - pk.hx, b.railY - pk.hy) > 8f * Table.R) bank = true
                    if (i != sim.log.firstHit) combo = true
                } else if (b.jawHits > jaws[i]) {
                    jaws[i] = b.jawHits
                    if (best > 0f) missT = t
                    best = 0f
                } else if (b.railHits > 0 && best > 0f && b.active) {
                    for (pk in Table.pockets) {
                        val d = hypot(b.x - pk.hx, b.y - pk.hy)
                        if (d < best) {
                            best = d
                            missT = t
                        }
                    }
                }
            }
            // the first foul of the shot: cue ball in, the wrong ball hit first, or the 8-ball potted too early
            if (scratchT < 0f) {
                val hit = sim.log.firstHit
                if (sim.balls[0].potted || (hit >= 0 && !legal[hit]) || (sim.balls[8].potted && !legal[8])) scratchT = t
            }
            if (!sim.moving()) break
        }
        // such a foul gets its groan the moment it happens, not when the balls stop
        if (scratchT >= 0f) scratchAt = world.time + scratchT
        val first = sim.log.firstHit
        val foul = sim.balls[0].potted || first < 0 || !legal[first] || (sim.balls[8].potted && !legal[8])
        if (foul) return
        if (pots > 0 && !game.breakShot && game.groups[game.current] == null && firstPot != 8) {
            // the table was open: the first ball down decides the groups, and it is said as it drops
            groupAt = world.time + potT
            groupText = "${nameOf(game.current)} plays ${if (firstPot < 8) "solids" else "stripes"}"
        }
        if (pots > 0) {
            clapAt = world.time + max(0f, potT - CLAP_LEAD)
            if (game.breakShot) {
                clapWow = 0
                clapVol = 0.5f + 0.1f * pots
                clapPraise = if (pots >= 2) "$pots ON THE BREAK!" else "Good break"
            } else {
                clapWow = (if (bank) 1 else 0) + (if (combo) 1 else 0) + (pots - 1)
                clapVol = 0.45f
                clapPraise = when {
                    bank && combo -> "UNBELIEVABLE!"
                    pots >= 3 -> "$pots BALLS IN ONE SHOT!"
                    bank && pots == 2 -> "BANK AND A DOUBLE!"
                    bank -> "BANK SHOT!"
                    combo && pots == 2 -> "COMBINATION DOUBLE!"
                    combo -> "COMBINATION!"
                    pots == 2 -> "TWO IN ONE!"
                    else -> plainPraise()
                }
            }
            return
        }
        if (!game.breakShot && sim.log.railAfterContact) {
            // a plain miss: the turn passes, and it is said just before the balls stop, fading once they have
            turnAt = world.time + max(kickT, t - 0.7f)
            turnText = "${nameOf(1 - game.current)} to shoot"
        }
        if (kick >= 2 && !game.breakShot && sim.log.railAfterContact) {
            // found the ball off two or more cushions: a fine escape, applauded as it lands
            clapAt = world.time + kickT
            clapWow = 1
            clapVol = 0.45f
            clapPraise = "$kick-CUSHION ESCAPE!"
            return
        }
        if (missT < 0f && !game.breakShot && sim.log.railAfterContact) {
            // not an attempt at a pot, and the other player is left with nothing: a safety, applauded as it comes to rest
            val left = leaves(sim, 1 - game.current)
            if (left < 2) {
                clapAt = world.time + max(kickT, t - 0.5f)
                clapWow = if (left == 0) 1 else 0
                clapVol = 0.5f
                clapPraise = if (left == 0) "SNOOKERED!" else "Good safety"
                turnText = (if (left == 0) "Snookered!  " else "Good safety.  ") + turnText
                return
            }
        }
        if (missT < 0f || game.breakShot) return
        // a rattled or narrowly missed pot gets the same groan as any miss, a little louder and right on the miss
        letKind = Sfx.SIGH
        letAt = world.time + max(0f, missT - 0.1f)
    }

    private fun fire() {
        world.log.reset()
        game.ballInHand = false
        val cb = world.balls[0]
        outT = 0f
        outX = cb.x
        outY = cb.y
        outAngle = pAngle
        outLift = pElev
        outPower = pSpeed
        outFollow = followThrough(cb.x, cb.y, pAngle, pSpeed, pElev)
        outCue = shooterCue
        if (lag < 0) {
            val before = world.copy()
            before.time = world.time
            val q = shooterCue
            shots += Shot(
                before, pAngle, pSpeed * q.maxSpeed(), pSide, pTop, pElev, nameOf(game.current),
                q, pSpeed, (pSide / q.maxOffset()).coerceIn(-1f, 1f), (pTop / q.maxOffset()).coerceIn(-1f, 1f),
            )
            if (shots.size > 400) shots.removeAt(0)
        }
        planCrowd(pAngle, pSpeed * shooterCue.maxSpeed(), pSide, pTop, pElev)
        world.strike(pAngle, pSpeed * shooterCue.maxSpeed(), pSide, pTop, pElev)
        if (lag == 0 && lagBoth) {
            // the other player's lag goes at the same moment
            val o = world.balls[1]
            o.vx = lagAiSpeed
            o.vy = 0f
            o.wx = 0f
            o.wy = 0f
            o.s = 0f
        }
        // the player feels their own shot; the computer's go off without a buzz
        lastByAi = aiTurn
        if (!lastByAi) buzz(BUZZ_SHOT)
        phase = Phase.MOVING
        settleT = 0f
        power = 0f
    }

    /** The audience reacts to the shot: louder for banks, combinations and several balls at once. */
    /** Words for an ordinary pot: only now and then, so that they still mean something. Special shots always get theirs. */
    private fun plainPraise(): String =
        if (rng.nextFloat() < 0.25f) listOf("Nice shot", "Good pot", "Well played", "Clean", "Lovely")[rng.nextInt(5)] else ""

    private fun crowdReact(o: Outcome, shooter: Int, wasBreak: Boolean, pots: List<Int>, firstHit: Int) {
        if (mode == Mode.PRACTICE) return
        if (o.winner >= 0) return // the result card needs no extra sound
        if (o.foul != null) {
            if (!scratchPlayed) sfx.crowd(Sfx.SIGH, 0.35f)
            return
        }
        if (o.turnChanged || pots.isEmpty()) {
            // a miss draws a sigh from the room, but not every time
            if (!wasBreak && !letPlayed && !clapPlayed && rng.nextFloat() < 0.5f) sfx.crowd(Sfx.SIGH, 0.2f)
            return
        }
        if (clapPlayed) return // the applause already started as the ball dropped
        if (wasBreak) {
            sfx.crowd(Sfx.CLAP, 0.5f + 0.1f * pots.size)
            return
        }
        var bank = false
        var combo = false
        for (i in pots) {
            val b = world.balls[i]
            val pk = Table.pockets[b.pocket.coerceIn(0, 5)]
            // a cushion touched well away from the pocket it fell in, not a brush past the jaw
            if (b.railHits > 0 && hypot(b.railX - pk.hx, b.railY - pk.hy) > 8f * Table.R) bank = true
            if (i != firstHit) combo = true
        }
        val wow = (if (bank) 1 else 0) + (if (combo) 1 else 0) + (pots.size - 1)
        praise = when {
            bank && combo -> "UNBELIEVABLE!"
            pots.size >= 3 -> "${pots.size} BALLS IN ONE SHOT!"
            bank && pots.size == 2 -> "BANK AND A DOUBLE!"
            bank -> "BANK SHOT!"
            combo && pots.size == 2 -> "COMBINATION DOUBLE!"
            combo -> "COMBINATION!"
            pots.size == 2 -> "TWO IN ONE!"
            else -> plainPraise()
        }
        praiseT = if (praise.isEmpty()) 0f else if (wow > 0) 2.4f else 1.5f
        praiseBig = wow > 0
        when {
            wow >= 2 -> sfx.crowd(Sfx.APPLAUSE, 1f)
            wow == 1 -> sfx.crowd(Sfx.APPLAUSE, 0.8f)
            else -> sfx.crowd(Sfx.CLAP, 0.45f)
        }
    }

    private fun endShot() {
        if (lag >= 0) {
            lagShotDone()
            lagBoth = lagBoth && lag == 2
            return
        }
        val shooter = game.current
        val wasBreak = game.breakShot
        val pots = world.log.potted.filter { it != 0 }
        val firstHit = world.log.firstHit
        val o = game.resolve(world)
        letAt = -1f
        clapAt = -1f
        scratchAt = -1f
        crowdReact(o, shooter, wasBreak, pots, firstHit)
        if (o.rerack) {
            world.rack(rng)
            toast("Table cleared: new rack")
        }
        if (world.balls[0].potted) game.placeCueDefault(world)
        announce(o, shooter)
        if (o.winner >= 0) {
            phase = Phase.OVER
            overReason = o.foul ?: "8-ball potted"
            frames[o.winner]++
            if (streakOf == o.winner) streak++ else {
                streakOf = o.winner
                streak = 1
            }
            matchOver = when (matchFormat) {
                0 -> true
                4 -> streak >= 2
                else -> frames[o.winner] > (2 * matchFormat + 1) / 2
            }
            // the record against an opponent counts matches, not frames
            if (matchOver && mode == Mode.VS_AI && !watch) {
                if (o.winner == 0) store.oppWins[store.opp]++ else store.oppLosses[store.opp]++
                store.oppLast[store.opp] = System.currentTimeMillis()
                store.save()
            }
        } else {
            startTurn()
        }
    }

    private fun announce(o: Outcome, shooter: Int) {
        if (o.winner >= 0 || mode == Mode.PRACTICE) {
            if (o.foul != null && mode == Mode.PRACTICE) toast("Scratch")
            return
        }
        val next = nameOf(game.current)
        when {
            o.foul != null -> toast("Foul: ${o.foul}. $next has ball in hand")
            o.assigned != null -> if (!groupSaid) toast("${nameOf(shooter)} plays ${if (o.assigned == Group.SOLIDS) "solids" else "stripes"}")
            o.eightRespotted -> toast("8-ball re-spotted")
            o.turnChanged -> if (!turnSaid) toast("$next to shoot")
        }
    }

    private fun toast(s: String) {
        banner = s
        bannerT = 2.6f
    }

    private fun update(dt: Float) {
        clock += dt
        sfx.room(screen == Screen.GAME && !paused && mode != Mode.PRACTICE)
        if (bannerT > 0f) bannerT -= dt
        if (praiseT > 0f) praiseT -= dt
        if (screen == Screen.OPPONENTS && pressIdx >= 0 && android.os.SystemClock.uptimeMillis() - pressT > LONG_PRESS) {
            // held long enough: show that player's stats, and do not treat the release as a tap
            oppDetail = pressIdx
            pressIdx = -1
            touchMode = 0
            sfx.click()
        }
        if (screen != Screen.GAME) {
            for (i in menuBalls.indices) menuBalls[i].rotate(dt * (0.5f + i * 0.15f), dt * (0.35f - i * 0.2f), dt * 0.1f)
            return
        }
        if (paused) return
        if (rackT >= 0f) {
            rackT += dt
            while (rackNext < rackSeq.size && rackSeq[rackNext][0] <= rackT) {
                val e = rackSeq[rackNext++]
                sfx.play(e[1].toInt(), e[2], true)
            }
            if (rackNext >= rackSeq.size) rackT = -1f
        }
        if (replay >= 0) {
            replayUpdate(dt)
            return
        }
        if (lag == 2) {
            lagT += dt
            if (lagT > 4f) lagDone()
            return
        }
        if (lag >= 0) {
            lagMaxX = max(lagMaxX, world.balls[0].x)
            lagMax1 = max(lagMax1, world.balls[1].x)
        }
        if (clapAt >= 0f && world.time >= clapAt) {
            clapAt = -1f
            clapPlayed = true
            when {
                clapWow >= 2 -> sfx.crowd(Sfx.APPLAUSE, 1f)
                clapWow == 1 -> sfx.crowd(Sfx.APPLAUSE, 0.8f)
                else -> sfx.crowd(Sfx.CLAP, clapVol)
            }
            praise = clapPraise
            praiseBig = clapWow > 0
            praiseT = if (praise.isEmpty()) 0f else if (clapWow > 0) 2.4f else 1.5f
        }
        if (groupAt >= 0f && world.time >= groupAt) {
            groupAt = -1f
            groupSaid = true
            toast(groupText)
        }
        if (turnAt >= 0f && world.time >= turnAt) {
            turnAt = -1f
            turnSaid = true
            toast(turnText)
        }
        if (scratchAt >= 0f && world.time >= scratchAt) {
            scratchAt = -1f
            scratchPlayed = true
            sfx.crowd(Sfx.SIGH, 0.4f)
        }
        if (letAt >= 0f && world.time >= letAt) {
            sfx.crowd(letKind, 0.3f)
            letAt = -1f
            letPlayed = true
        }
        // the glow that shows what a second finger can reach while the power is held
        val pulling = touchMode == T_POWER && !aiTurn && lag < 0 && phase == Phase.AIM
        pullGlow = (pullGlow + (if (pulling) dt else -dt) / 0.2f).coerceIn(0f, 1f)
        outT += dt
        acc += dt
        var n = 0
        while (acc >= Phys.TICK && n++ < 16) {
            world.step(Phys.TICK)
            acc -= Phys.TICK
        }
        if (acc > Phys.TICK) acc = 0f
        // One sound of each kind per frame, the loudest: a break makes dozens of contacts at once, and
        // playing them all overloads the phone's mixer until the audio breaks up.
        if (world.sounds.isNotEmpty()) {
            java.util.Arrays.fill(loudest, 0f)
            for (s in world.sounds) if (s.vol > loudest[s.type]) loudest[s.type] = s.vol
            for (t in loudest.indices) if (loudest[t] > 0f) sfx.play(t, loudest[t])
            world.sounds.clear()
        }
        tray.removeAll { !world.balls[it].potted }
        if (lag < 0) for (i in 1..15) if (world.balls[i].potted && i !in tray) tray += i

        when (phase) {
            Phase.AIM -> if (store.timer > 0 && mode != Mode.PRACTICE && !spinOpen && lag < 0) {
                timeLeft -= dt
                if (timeLeft <= 0f) {
                    val shooter = game.current
                    val o = game.timeoutFoul()
                    touchMode = 0
                    announce(o, shooter)
                    startTurn()
                }
            }
            Phase.STRIKE -> {
                strikeT += dt
                if (strikeT >= STRIKE_TIME) fire()
            }
            Phase.MOVING -> if (world.moving()) settleT = 0f else {
                settleT += dt
                if (settleT > 0.4f) endShot()
            }
            Phase.AI_THINK -> {
                aiT += dt
                timeLeft -= dt
                val s = aiShot
                if (s != null && aiT > aiThinkFor) {
                    if (s.place && game.canPlace(world, s.cueX, s.cueY)) {
                        world.balls[0].x = s.cueX
                        world.balls[0].y = s.cueY
                    }
                    aiFrom = angle
                    aiT = 0f
                    // the swing stops a little short, and the last part is done on the fine-aim wheel
                    aiFine = (0.5f + rng.nextFloat() * 0.7f) * 0.017453292f * (if (rng.nextBoolean()) 1f else -1f)
                    aiFineDone = 0f
                    phase = Phase.AI_AIM
                }
            }
            Phase.AI_AIM -> {
                val s = aiShot!!
                aiT += dt
                timeLeft -= dt
                val k = min(1f, aiT / 0.65f)
                val near = s.angle - aiFine
                // then the fine-aim wheel is rolled until the cue is exactly on the line
                val f = ((aiT - 0.7f) / 0.45f).coerceIn(0f, 1f)
                val fine = aiFine * (f * f * (3f - 2f * f))
                wheelOff += (fine - aiFineDone) / 0.0012f * u
                aiFineDone = fine
                angle = aiFrom + wrap(near - aiFrom) * (k * k * (3f - 2f * k)) + fine
                // show where the cue ball is being struck, then hold the aim a moment before pulling back
                val mo = shooterCue.maxOffset()
                spinX = (s.side / mo).coerceIn(-1f, 1f) * k
                spinY = (s.top / mo).coerceIn(-1f, 1f) * k
                // a curve shot: the butt of the cue comes up as the aim settles
                elev = s.elev * k
                power = ((aiT - 1.25f) / 0.45f).coerceIn(0f, 1f) * sliderOf(s.speedFrac)
                // an over-hit is held a little longer, so the tremble is seen before the cue goes through
                if (aiT > (if (s.speedFrac > 1f) 2.5f else 1.8f)) {
                    if (game.needsCall(world)) game.calledPocket = s.pocket.coerceIn(0, 5)
                    beginStrike(s.angle + shakeNow(), s.speedFrac, s.side, s.top, s.elev)
                    elev = 0f
                }
            }
            Phase.OVER -> {}
        }
    }

    private fun wrap(a: Float): Float {
        var x = a
        while (x > PI) x -= (2 * PI).toFloat()
        while (x < -PI) x += (2 * PI).toFloat()
        return x
    }

    // ------------------------------------------------------------------ buttons

    private fun btn(x: Float, y: Float, w: Float, h: Float, label: String, kind: Int = 0, sel: Boolean = false, color: Int = 0, on: () -> Unit) {
        btns += Btn(RectF(x, y, x + w, y + h), label, kind, sel, color, on)
    }

    private fun ui() {
        btns.clear()
        when (screen) {
            Screen.MENU -> uiMenu()
            Screen.CUES -> uiCues()
            Screen.SETTINGS -> uiSettings()
            Screen.OPPONENTS -> uiOpponents()
            Screen.PLAYER -> uiPlayer()
            Screen.LOOK -> uiLook()
            Screen.REPLAYS -> uiReplays()
            Screen.CREDITS -> btn(il + 3f * u, 3f * u, 16f * u, 8f * u, "‹ Back") { onBack() }
            Screen.GAME -> uiGame()
        }
    }

    private fun uiMenu() {
        val x = il + 10f * u
        val w = 58f * u
        val h = 11f * u
        var y = 37f * u
        btn(x, y, w, h, "Play vs Computer", K_PRIMARY) { watch = false; startGame(Mode.VS_AI) }
        btn(x + w + 2f * u, y, 28f * u, h, "vs " + oppName(store.opp).substringBefore(' '), K_CHIP) { openOpponents(0) }
        y += h + 2.5f * u
        btn(x, y, w, h, "2 Players  (pass & play)") { watch = false; startGame(Mode.TWO_PLAYER) }
        // the match type, changed here with a tap as well as in the settings
        btn(x + w + 2f * u, y, 28f * u, h, formatName(store.format), K_CHIP) {
            store.format = (store.format + 1) % 5
            store.save()
        }
        y += h + 2.5f * u
        btn(x, y, w, h, "Computer vs Computer") { openOpponents(1) }
        val third = (w - 3f * u) / 3f
        btn(x + w + 2f * u, y, 28f * u, h, oppName(store.watchA).substringAfterLast(' ') + " v " + oppName(store.watchB).substringAfterLast(' '), K_CHIP) { openOpponents(1) }
        y += h + 2.5f * u
        if (!localBuild) {
            // who made it, and where to find them, in small print under the cue panel: only in the public build
            val cx = max(il + 102f * u, vw - ir - 84f * u)
            val cw = vw - ir - 6f * u - cx
            if (cw >= 46f * u) {
                // three round shortcuts: the photo is the website, then GitHub and LinkedIn
                for (k in 0..2) {
                    val url = arrayOf(MAKER_SITE, MAKER_GITHUB, MAKER_LINKEDIN)[k]
                    btn(makerX(cx, cw, k) - 3.4f * u, 92.2f * u, 6.8f * u, 7.6f * u, "", K_GHOST) { openLink(url) }
                }
            }
        }
        val q = (w + 30f * u - 4.5f * u) / 4f
        btn(x, y, q, h, "Practice") { watch = false; startGame(Mode.PRACTICE) }
        btn(x + (q + 1.5f * u), y, q, h, "Replays") { loadSavedList(); screen = Screen.REPLAYS }
        btn(x + 2f * (q + 1.5f * u), y, q, h, "Cues") { screen = Screen.CUES }
        btn(x + 3f * (q + 1.5f * u), y, q, h, "Settings") { screen = Screen.SETTINGS }
    }

    private fun cuesLayout(out: FloatArray) {
        val left = il + 3f * u
        val avail = vw - il - ir - 6f * u
        out[0] = left
        out[1] = avail * 0.24f              // list width
        out[2] = left + out[1] + 2.5f * u   // panel x
        out[3] = left + avail - out[2]      // panel width
    }

    private val lay = FloatArray(4)

    private fun uiCues() {
        cuesLayout(lay)
        val q = myCue
        btn(lay[0], 3f * u, 16f * u, 8f * u, "‹ Back") { onBack() }
        for (i in store.cues.indices) {
            btn(lay[0], 14f * u + i * 14.1f * u, lay[1], 13f * u, store.cues[i].name, K_LIST, i == store.cueIdx, i) {
                store.cueIdx = i
            }
        }
        val px = lay[2]
        val pw = lay[3]
        btn(px + pw - 37f * u, 15.5f * u, 17f * u, 6.5f * u, "Rename", K_CHIP) {
            prompt("Cue name", q.name) { q.name = it; store.save() }
        }
        btn(px + pw - 18.5f * u, 15.5f * u, 17f * u, 6.5f * u, "Reset", K_CHIP) {
            q.copyFrom(CueConfig.presets()[store.cueIdx])
            store.save()
        }
        val sw = pw * 0.4f
        for (s in 0..3) {
            val y = 39f * u + s * 11.5f * u
            val pipW = sw / 10f
            for (k in 1..10) {
                btn(px + (k - 1) * pipW, y + 5f * u, pipW - 0.6f * u, 4.6f * u, "", K_PIP, k <= q.stat(s)) { setStat(s, k) }
            }
        }
        val lx = px + sw + 4f * u
        val lw = pw - sw - 4f * u
        val cw = lw / 12f
        fun swatches(row: Int, colors: IntArray, current: Int, set: (Int) -> Unit) =
            swatchRow(lx, 38f * u + row * 12f * u + 4.2f * u, cw, colors, current) { set(it); store.save() }
        swatches(0, CueConfig.SHAFTS, q.shaft) { q.shaft = it }
        swatches(1, CueConfig.COLORS, q.butt) { q.butt = it }
        swatches(2, CueConfig.COLORS, q.wrap) { q.wrap = it }
        swatches(3, CueConfig.COLORS, q.accent) { q.accent = it }
        val pwid = lw / 5f
        for (k in 0..4) {
            btn(lx + k * pwid, 38f * u + 4 * 12f * u + 4.2f * u, pwid - 0.8f * u, 6.2f * u, CueConfig.PATTERN_NAMES[k], K_CHIP, q.pattern == k) {
                q.pattern = k
                store.save()
            }
        }
    }

    /** A row of colour swatches from ([x], [y]), each [cw] wide; [set] gets the one tapped. */
    private fun swatchRow(x: Float, y: Float, cw: Float, colors: IntArray, current: Int, set: (Int) -> Unit) {
        for (k in colors.indices) btn(x + k * cw, y, cw - 0.7f * u, 5.8f * u, "", K_SWATCH, colors[k] == current, colors[k]) { set(colors[k]) }
    }

    private fun setStat(s: Int, v: Int) {
        val q = myCue
        val others = q.total() - q.stat(s)
        val cap = if (store.freeBuild) 10 else min(10, CueConfig.BUDGET - others)
        if (v > cap) toast("No points left. Lower another stat first")
        q.setStat(s, v.coerceIn(1, max(1, cap)))
        store.save()
    }

    private fun uiSettings() {
        btn(il + 3f * u, 3f * u, 16f * u, 8f * u, "‹ Back") { onBack() }
        if (!localBuild) btn(vw - ir - 27f * u, 3f * u, 24f * u, 8f * u, "Credits", K_CHIP) { screen = Screen.CREDITS }
        val x = il + 62f * u
        val h = 7f * u
        fun rowY(i: Int) = 14f * u + i * SET_PITCH * u
        fun chips(row: Int, labels: List<String>, current: Int, w: Float = 21f * u, set: (Int) -> Unit) {
            for (k in labels.indices) {
                btn(x + k * (w + 1.5f * u), rowY(row), w, h, labels[k], K_CHIP, k == current) {
                    set(k)
                    store.save()
                }
            }
        }
        for (k in Pal.felt.indices) {
            btn(x + k * 12.5f * u, rowY(0), 11f * u, h, "", K_SWATCH, k == store.felt, Pal.felt[k]) {
                store.felt = k
                store.save()
            }
        }
        btn(x, rowY(2), 44f * u, h, oppName(store.opp), K_CHIP) { openOpponents(0) }
        chips(3, listOf("Single", "Best of 3", "Best of 5", "Best of 7", "2 in a row"), store.format, 19f * u) { store.format = it }
        chips(4, listOf("Toss · alternate", "Toss · winner", "Lag · alternate", "Lag · winner"), store.breakRule, 26f * u) { store.breakRule = it }
        chips(5, listOf("Off", "20 s", "30 s", "45 s"), TIMERS.indexOf(store.timer).coerceAtLeast(0)) { store.timer = TIMERS[it] }
        chips(6, listOf("Off", "On"), if (store.callPocket) 1 else 0) { store.callPocket = it == 1 }
        chips(7, listOf("Off", "Table only", "Table + crowd"), if (!store.sound) 0 else if (store.crowd) 2 else 1, 25f * u) {
            store.sound = it >= 1
            store.crowd = it == 2
            sfx.enabled = store.sound
            sfx.crowdOn = store.crowd
        }
        chips(8, listOf("${CueConfig.BUDGET}-point budget", "Free build"), if (store.freeBuild) 1 else 0, 36f * u) {
            store.freeBuild = it == 1
            if (!store.freeBuild) for (q in store.cues) while (q.total() > CueConfig.BUDGET) {
                var hi = 0
                for (s in 1..3) if (q.stat(s) > q.stat(hi)) hi = s
                q.setStat(hi, q.stat(hi) - 1)
            }
        }
        // each player: the portrait (tap to change the look), then the name
        for (k in 0..1) {
            val bx = x + k * 38.5f * u
            btn(bx, rowY(9), 8f * u, h, "", K_GHOST) { lookSeat = k; screen = Screen.LOOK }
            btn(bx + 8.5f * u, rowY(9), 28f * u, h, if (k == 0) store.p1 else store.p2, K_CHIP) {
                prompt("Player ${k + 1} name", if (k == 0) store.p1 else store.p2) { if (k == 0) store.p1 = it else store.p2 = it; store.save() }
            }
        }
    }

    // ------------------------------------------------------------------ a player's look

    /** Whose look is being changed: 0 for player 1, 1 for player 2, [LOOK_NEW] for the player being made. */
    private var lookSeat = 0

    private var lookTraits: String
        get() = if (lookSeat == LOOK_NEW) Face.valid(edit.face, "1b100") else store.faces[lookSeat]
        set(v) {
            if (lookSeat == LOOK_NEW) { edit.face = v; edited() } else { store.faces[lookSeat] = v; store.save() }
        }

    private var lookBg: Int
        get() = if (lookSeat == LOOK_NEW) edit.color else store.faceBg[lookSeat]
        set(v) {
            if (lookSeat == LOOK_NEW) { edit.color = v; edited() } else { store.faceBg[lookSeat] = v; store.save() }
        }

    private fun lookX(): Float = il + 74f * u

    private fun lookY(row: Int): Float = 14.5f * u + row * 12f * u

    private fun uiLook() {
        btn(il + 3f * u, 3f * u, 16f * u, 8f * u, "‹ Back") { onBack() }
        val t = lookTraits
        val x = lookX()
        val w = vw - ir - 3f * u - x
        fun put(pos: Int, ch: Char) {
            val full = t.padEnd(6, '0')
            lookTraits = full.substring(0, pos) + ch + full.substring(pos + 1)
        }
        fun chips(row: Int, labels: Array<String>, current: Int, set: (Int) -> Unit) {
            val cw = min(24f * u, w / labels.size)
            for (k in labels.indices) btn(x + k * cw, lookY(row) + 4.4f * u, cw - 0.8f * u, 6.2f * u, labels[k], K_CHIP, k == current) { set(k) }
        }
        swatchRow(x, lookY(0) + 4.6f * u, 9f * u, Face.SKIN, Face.SKIN[t[0] - '0']) { put(0, '0' + Face.SKIN.indexOf(it)) }
        swatchRow(x, lookY(1) + 4.6f * u, 9f * u, Face.HAIR, Face.HAIR[Face.HAIR_KEYS.indexOf(t[1])]) { put(1, Face.HAIR_KEYS[Face.HAIR.indexOf(it)]) }
        chips(2, Face.SHAPE_NAMES, if (t.length > 5) t[5] - '0' else 0) { put(5, '0' + it) }
        chips(3, Face.STYLE_NAMES, t[2] - '0') { put(2, '0' + it) }
        chips(4, Face.BEARD_NAMES, t[3] - '0') { put(3, '0' + it) }
        chips(5, arrayOf("No glasses", "Glasses"), t[4] - '0') { put(4, '0' + it) }
        swatchRow(x, lookY(6) + 4.6f * u, min(9f * u, w / 12f), CueConfig.COLORS, lookBg) { lookBg = it }
    }

    private fun drawLook(c: Canvas) {
        drawBackdrop(c)
        val mine = lookSeat == LOOK_NEW
        txt(c, if (mine) "NEW PLAYER" else "PLAYER ${lookSeat + 1}", il + 23f * u, 7f * u, 6f * u, Pal.GOLD)
        val cx = il + 38f * u
        if (mine) avatar(c, edit.name, editProf, cx, 46f * u, 22f * u) else humanAvatar(c, lookSeat, cx, 46f * u, 22f * u)
        txt(c, if (mine) edit.name else if (lookSeat == 0) store.p1 else store.p2, cx, 75f * u, 4.6f * u, Pal.TEXT, Paint.Align.CENTER, true, 60f * u)
        txt(c, if (mine) "Fixed once the player is saved" else "Shown beside your name at the table", cx, 81f * u, 2.4f * u, Pal.DIM, Paint.Align.CENTER, false, 62f * u)
        val names = arrayOf("Skin", "Hair colour", "Face shape", "Hair", "Facial hair", "Glasses", "Background")
        for (i in names.indices) txt(c, names[i], lookX(), lookY(i) + 2f * u, 3f * u, Pal.DIM)
    }

    private val oppRect = RectF()
    private val iconPath = android.graphics.Path()
    private var oppScroll = 0f
    /** Long-press on a player: which card is held, since when, and whose stats are showing. */
    private var pressIdx = -1
    private var pressT = 0L
    private var oppDetail = -1

    /** Card [i] of the opponent grid: three across, two down. */
    private val oppCols: Int get() = if (store.oppView == 2) 3 else 4
    private val oppH: Float get() = when (store.oppView) { 0 -> 9f * u; 1 -> 21f * u; else -> 39f * u }
    private val oppGap: Float get() = if (store.oppView == 2) 2.2f * u else 1.6f * u

    /** Card [i] of the opponent grid in the chosen layout. */
    private fun oppCard(i: Int): RectF {
        val left = il + 3f * u
        val cols = oppCols
        val w = (vw - il - ir - 6f * u - (cols - 1) * oppGap) / cols
        val x = left + (i % cols) * (w + oppGap)
        val y = 14.5f * u + (i / cols) * (oppH + oppGap) - oppScroll
        oppRect.set(x, y, x + w, y + oppH)
        return oppRect
    }

    /** Roster indices in display order. */
    private var oppOrder = IntArray(0)

    private fun sortOpponents() {
        val idx = AiProfile.ROSTER.indices.toList()
        val byName = compareBy<Int> { oppName(it).lowercase() }
        oppOrder = when (store.oppSort) {
            1 -> idx.sortedWith(byName)
            2 -> idx.sortedWith(compareByDescending<Int> { store.oppWins[it] + store.oppLosses[it] }.then(byName))
            3 -> idx.sortedWith(compareByDescending<Int> { store.oppLast[it] }.then(byName))
            else -> idx.sortedWith(compareByDescending<Int> { AiProfile.ROSTER[it].overall }.then(byName))
        }.toIntArray()
    }

    private fun oppMaxScroll(): Float {
        val rows = (AiProfile.ROSTER.size + oppCols - 1) / oppCols
        return max(0f, 14.5f * u + rows * (oppH + oppGap) + u - vh)
    }

    private fun oppScrollTo(i: Int) {
        oppScroll = min(oppMaxScroll(), (max(0, oppOrder.indexOf(i)) / oppCols) * (oppH + oppGap))
    }

    private fun oppAt(x: Float, y: Float): Int {
        if (y < 13f * u) return -1
        for (pos in oppOrder.indices) if (oppCard(pos).contains(x, y)) return oppOrder[pos]
        return -1
    }

    /** Left edge of the three layout icons in the header. */
    private fun oppIconsX(): Float = vw - ir - 3f * u - (if (oppPick > 0) 134f * u else 94f * u)

    private fun openOpponents(pick: Int) {
        oppPick = pick
        oppDetail = -1
        sortOpponents()
        oppScrollTo(if (pick == 0) store.opp else store.watchA)
        screen = Screen.OPPONENTS
    }

    private fun uiOpponents() {
        if (oppOrder.size != AiProfile.ROSTER.size) sortOpponents()
        for (pos in oppOrder.indices) {
            val i = oppOrder[pos]
            val r = oppCard(pos)
            if (r.bottom < 13f * u || r.top > vh) continue
            btn(r.left, max(r.top, 13f * u), r.width(), r.bottom - max(r.top, 13f * u), "", K_GHOST) {
                when (oppPick) {
                    0 -> store.opp = i
                    1 -> { store.watchA = i; oppPick = 2 }
                    else -> { store.watchB = i; oppPick = 1 }
                }
                store.save()
            }
        }
        btn(il + 3f * u, 3f * u, 16f * u, 8f * u, "‹ Back") { onBack() }
        val right = vw - ir - 3f * u
        val sortNames = arrayOf("Rating", "Name", "Most played", "Last played")
        btn(oppIconsX() - 30f * u, 3.7f * u, 28.5f * u, 6.6f * u, "Sort: " + sortNames[store.oppSort], K_CHIP) {
            store.oppSort = (store.oppSort + 1) % 4
            store.save()
            sortOpponents()
            oppScroll = 0f
        }
        for (k in 0..2) btn(oppIconsX() + k * 8.4f * u, 3.7f * u, 7.6f * u, 6.6f * u, "", K_GHOST) {
            val keep = if (oppPick == 0) store.opp else store.watchA
            store.oppView = k
            store.save()
            oppScrollTo(keep)
        }
        if (oppPick > 0) {
            btn(right - 30f * u, 3f * u, 30f * u, 8f * u, "Watch", K_PRIMARY) { watch = true; startGame(Mode.VS_AI) }
            btn(right - 68f * u, 3.7f * u, 36f * u, 6.6f * u, "2  " + oppName(store.watchB), if (oppPick == 2) K_PRIMARY else K_CHIP) { oppPick = 2 }
            btn(right - 106f * u, 3.7f * u, 36f * u, 6.6f * u, "1  " + oppName(store.watchA), if (oppPick == 1) K_PRIMARY else K_CHIP) { oppPick = 1 }
            return
        }
        btn(right - 30f * u, 3f * u, 30f * u, 8f * u, "Play", K_PRIMARY) { watch = false; startGame(Mode.VS_AI) }
        btn(right - 50f * u, 3.7f * u, 18f * u, 6.6f * u, "Rename", K_CHIP) {
            val i = store.opp
            prompt("Opponent name", oppName(i)) { store.oppNames[i] = it; store.save(); sortOpponents() }
        }
        btn(right - 65.5f * u, 3.7f * u, 14f * u, 6.6f * u, "+ New", K_CHIP) {
            if (store.custom.size >= AiProfile.MAX_CUSTOM) toast("${AiProfile.MAX_CUSTOM} players is the limit. Delete one first") else openEditor()
        }
    }

    private fun drawOpponents(c: Canvas) {
        drawBackdrop(c)
        txt(c, if (oppPick > 0) "WATCH" else "OPPONENTS", il + 23f * u, 7f * u, 6f * u, Pal.GOLD)
        val hint = if (oppPick > 0) "tap sets player $oppPick  ·  hold for stats" else "tap to choose  ·  hold for stats"
        val hintX = il + (if (oppPick > 0) 46f else 62f) * u
        val hintW = oppIconsX() - 32f * u - hintX
        if (hintW > 24f * u) txt(c, hint, hintX, 7.6f * u, 2.4f * u, Pal.DIM, bold = false, maxW = hintW)
        // layout icons: names, small cards, full cards
        for (k in 0..2) {
            val x = oppIconsX() + k * 8.4f * u
            val y = 3.7f * u
            val on = store.oppView == k
            panel(c, x, y, x + 7.6f * u, y + 6.6f * u, 1.6f * u, if (on) Pal.GOLD else Pal.PANEL)
            fill(if (on) 0xFF14100A.toInt() else Pal.TEXT)
            val l = x + 1.9f * u
            val t = y + 1.5f * u
            when (k) {
                0 -> for (j in 0..2) c.drawRoundRect(l, t + j * 1.4f * u, l + 3.8f * u, t + j * 1.4f * u + 0.7f * u, 0.3f * u, 0.3f * u, p)
                1 -> for (j in 0..3) c.drawRoundRect(l + (j % 2) * 2.1f * u, t + (j / 2) * 2f * u, l + (j % 2) * 2.1f * u + 1.7f * u, t + (j / 2) * 2f * u + 1.6f * u, 0.3f * u, 0.3f * u, p)
                else -> {
                    c.drawCircle(l + 0.8f * u, t + 0.7f * u, 0.8f * u, p)
                    c.drawRoundRect(l + 2f * u, t + 0.3f * u, l + 3.8f * u, t + 1f * u, 0.3f * u, 0.3f * u, p)
                    c.drawRoundRect(l, t + 2f * u, l + 3.8f * u, t + 2.6f * u, 0.3f * u, 0.3f * u, p)
                    c.drawRoundRect(l, t + 3.1f * u, l + 2.6f * u, t + 3.7f * u, 0.3f * u, 0.3f * u, p)
                }
            }
        }
        c.save()
        c.clipRect(0f, 13f * u, vw, vh)
        for (pos in oppOrder.indices) {
            val i = oppOrder[pos]
            val r = oppCard(pos)
            if (r.bottom < 13f * u || r.top > vh) continue
            when (store.oppView) {
                0 -> drawOppName(c, i, r)
                1 -> drawOppMini(c, i, r)
                else -> drawOppFull(c, i, r)
            }
        }
        c.restore()
        // scroll position
        val maxS = oppMaxScroll()
        if (maxS > 0f) {
            val trackH = vh - 15f * u
            val thumb = trackH * 0.12f
            fill(0x60FFFFFF)
            val ty = 14f * u + (trackH - thumb) * (oppScroll / maxS)
            c.drawRoundRect(vw - ir - 1.6f * u, ty, vw - ir - 0.8f * u, ty + thumb, 0.4f * u, 0.4f * u, p)
        }
    }

    private fun oppSel(i: Int) = if (oppPick == 0) i == store.opp else i == store.watchA || i == store.watchB

    private fun oppSeatTag(i: Int): String = when {
        oppPick == 0 || !oppSel(i) -> ""
        i == store.watchA && i == store.watchB -> "1+2"
        i == store.watchA -> "1"
        else -> "2"
    }

    private fun oppFrame(c: Canvas, i: Int, r: RectF, rad: Float) {
        panel(c, r.left, r.top, r.right, r.bottom, rad)
        if (oppSel(i) || pressIdx == i) {
            stroke(if (oppSel(i)) Pal.GOLD else 0x80FFFFFF.toInt(), 0.5f * u)
            c.drawRoundRect(r, rad, rad, p)
        }
    }

    private fun oppAvatar(c: Canvas, i: Int, ax: Float, ay: Float, rad: Float) = avatar(c, oppName(i), AiProfile.ROSTER[i], ax, ay, rad)

    /** Pixel portraits of the built-in players, made the first time each is shown. */
    private val faces = HashMap<String, Bitmap>()
    private val facePaint = Paint().also { it.isFilterBitmap = false; it.isAntiAlias = false }
    private val faceClip = android.graphics.Path()

    /** A player's round badge: a pixel portrait for a built-in player, initials for one the user made. */
    private fun avatar(c: Canvas, name: String, o: AiProfile, ax: Float, ay: Float, rad: Float) {
        val px = if (Face.has(o)) Face.pixels(o) else null
        if (px == null) {
            val initials = name.split(" ").filter { it.isNotEmpty() }.take(2).joinToString("") { it.take(1).uppercase() }
            fill(o.color)
            c.drawCircle(ax, ay, rad, p)
            stroke(0x50FFFFFF, 0.3f * u)
            c.drawCircle(ax, ay, rad, p)
            txt(c, initials, ax, ay, rad * 0.8f, 0xFF14100A.toInt(), Paint.Align.CENTER)
            return
        }
        // a made player's face can change in the editor, so it is part of what the picture is kept under
        portrait(c, if (o.face == null) o.key else "${o.key}:${o.face}:${o.color}:${o.cue.butt}", px, Face.backdrop(o), ax, ay, rad)
    }

    /** Player 1 or 2 ([i] 0 or 1) as they chose to look. */
    private fun humanAvatar(c: Canvas, i: Int, ax: Float, ay: Float, rad: Float) {
        val t = store.faces[i]
        val bg = store.faceBg[i]
        portrait(c, "you:$t:$bg", Face.human(t, bg), bg, ax, ay, rad)
    }

    /** Whoever sits in seat [i] of the game being played. */
    private fun seatAvatar(c: Canvas, i: Int, ax: Float, ay: Float, rad: Float) {
        if (mode == Mode.VS_AI && (watch || i == 1)) oppAvatar(c, seatOpp(i), ax, ay, rad) else humanAvatar(c, i, ax, ay, rad)
    }

    private fun portrait(c: Canvas, key: String, px: IntArray, bg: Int, ax: Float, ay: Float, rad: Float) {
        if (faces.size > 160) faces.clear()
        val bmp = faces.getOrPut(key) { Bitmap.createBitmap(px, Face.N, Face.N, Bitmap.Config.ARGB_8888) }
        fill(bg)
        c.drawCircle(ax, ay, rad, p)
        c.save()
        faceClip.rewind()
        faceClip.addCircle(ax, ay, rad, android.graphics.Path.Direction.CW)
        c.clipPath(faceClip)
        rect.set(ax - rad, ay - rad * 0.92f, ax + rad, ay + rad * 1.08f)
        c.drawBitmap(bmp, null, rect, facePaint)
        c.restore()
        stroke(0x70FFFFFF, 0.3f * u)
        c.drawCircle(ax, ay, rad, p)
    }

    /** Names only: a small avatar and the name. */
    private fun drawOppName(c: Canvas, i: Int, r: RectF) {
        oppFrame(c, i, r, 2f * u)
        oppAvatar(c, i, r.left + 4.8f * u, r.centerY(), 3f * u)
        val tag = oppSeatTag(i)
        val tx = r.left + 9.4f * u
        val o = AiProfile.ROSTER[i]
        val ratingR = r.right - (if (tag.isEmpty()) 2.5f else 7.5f) * u
        txt(c, oppName(i), tx, r.centerY(), 3.3f * u, if (oppSel(i)) Pal.GOLD else Pal.TEXT, maxW = ratingR - 7f * u - tx)
        txt(c, "${o.overall}", ratingR, r.centerY(), 3.3f * u, Pal.GOLD, Paint.Align.RIGHT)
        if (tag.isNotEmpty()) txt(c, tag, r.right - 2.5f * u, r.centerY(), 3.2f * u, Pal.DIM, Paint.Align.RIGHT)
    }

    /** Small card: overall rating, name, and three stat numbers. */
    private fun drawOppMini(c: Canvas, i: Int, r: RectF) {
        val o = AiProfile.ROSTER[i]
        oppFrame(c, i, r, 2.2f * u)
        txt(c, "${o.overall}", r.left + 6f * u, r.top + 5.2f * u, 5.4f * u, Pal.GOLD, Paint.Align.CENTER)
        txt(c, "OVR", r.left + 6f * u, r.top + 9.3f * u, 1.9f * u, Pal.DIM, Paint.Align.CENTER)
        oppAvatar(c, i, r.right - 6f * u, r.top + 6.2f * u, 3.8f * u)
        val tag = oppSeatTag(i)
        if (tag.isNotEmpty()) txt(c, "P$tag", r.right - 12f * u, r.top + 3.6f * u, 2.4f * u, Pal.GOLD, Paint.Align.RIGHT)
        val nx = r.left + 12f * u
        txt(c, oppName(i), nx, r.top + 4.6f * u, 3.1f * u, if (oppSel(i)) Pal.GOLD else Pal.TEXT, maxW = r.right - 11.5f * u - nx)
        drawPerks(c, o, nx, r.top + 9f * u, 1.25f * u, false, r.right - 11.5f * u - nx)
        fill(0xFF2C3F37.toInt())
        c.drawRect(r.left + 3f * u, r.top + 12f * u, r.right - 3f * u, r.top + 12.15f * u, p)
        val labels = arrayOf("ACC", "POW", "PAC")
        val vals = intArrayOf(o.accuracy, o.cue.power, o.pace)
        for (k in 0..2) {
            val x = r.left + r.width() * (k + 0.5f) / 3f
            txt(c, "${vals[k]}", x - 0.6f * u, r.top + 16.6f * u, 3.6f * u, Pal.TEXT, Paint.Align.RIGHT)
            txt(c, labels[k], x + 0.4f * u, r.top + 16.9f * u, 2f * u, Pal.DIM)
        }
    }

    /** Full card: title, style, stat bars, cue and record. Needs a rect about 39u tall. */
    private fun drawOppFull(c: Canvas, i: Int, r: RectF) {
        oppFrame(c, i, r, 2.6f * u)
        drawCard(c, AiProfile.ROSTER[i], oppName(i), oppSel(i), oppSeatTag(i), "Won ${store.oppWins[i]}  Lost ${store.oppLosses[i]}", r)
    }

    /** The inside of a full card for [o], shown under [name]; the frame is the caller's. */
    private fun drawCard(c: Canvas, o: AiProfile, name: String, sel: Boolean, tag: String, record: String, r: RectF) {
        if (tag.isNotEmpty()) txt(c, "PLAYER $tag", r.right - 3f * u, r.top + 3.4f * u, 2.3f * u, Pal.GOLD, Paint.Align.RIGHT)
        avatar(c, name, o, r.left + 8f * u, r.top + 8.5f * u, 5.2f * u)
        val tx = r.left + 15.5f * u
        val tw = r.right - tx - 2.5f * u
        // the overall rating, top right, as on the small card
        txt(c, "${o.overall}", r.right - 3f * u, r.top + 8.2f * u, 5.4f * u, Pal.GOLD, Paint.Align.RIGHT)
        txt(c, "OVERALL", r.right - 3f * u, r.top + 11.8f * u, 1.6f * u, Pal.DIM, Paint.Align.RIGHT)
        txt(c, name, tx, r.top + 6.6f * u, 4.1f * u, if (sel) Pal.GOLD else Pal.TEXT, maxW = tw - 11f * u)
        txt(c, o.title, tx, r.top + 10.4f * u, 2.6f * u, Pal.DIM, maxW = tw - 11f * u)
        drawPerks(c, o, tx, r.top + 13.9f * u, 1.05f * u, true, tw)
        txt(c, o.blurb, r.left + 3f * u, r.top + 17.2f * u, 2.25f * u, Pal.DIM, Paint.Align.LEFT, false, r.width() - 6f * u)
        val labels = arrayOf("Accuracy", "Power", "Pace")
        val vals = intArrayOf(o.accuracy, o.cue.power, o.pace)
        for (k in 0..2) {
            val y = r.top + 21.6f * u + k * 4.3f * u
            txt(c, labels[k], r.left + 3f * u, y, 2.4f * u, Pal.TEXT)
            val bx = r.left + 17f * u
            val bw = r.right - 3f * u - bx
            fill(0xFF263730.toInt())
            c.drawRoundRect(bx, y - 0.8f * u, bx + bw, y + 0.8f * u, u, u, p)
            fill(Pal.GOLD)
            c.drawRoundRect(bx, y - 0.8f * u, bx + bw * vals[k] / 10f, y + 0.8f * u, u, u, p)
        }
        CueArt.draw(c, o.cue, r.left + 3f * u, r.top + 34.6f * u, 0f, r.width() * 0.5f)
        txt(c, record, r.right - 3f * u, r.top + 34.6f * u, 2.5f * u, Pal.TEXT, Paint.Align.RIGHT)
    }

    // ------------------------------------------------------------------ player editor

    /** The player being made, and the card it gives. Once saved it is in the roster for good. */
    private var edit: PlayerSpec = PlayerSpec.fresh()
    private var editProf: AiProfile = edit.build()

    private fun openEditor() {
        edit = PlayerSpec.fresh()
        edited()
        screen = Screen.PLAYER
    }

    private fun edited() {
        editProf = edit.build()
    }

    /** Back to the opponent list, scrolled to roster place [show] if there is one. */
    private fun closeEditor(show: Int) {
        sortOpponents()
        if (show >= 0) oppScrollTo(show)
        screen = Screen.OPPONENTS
    }

    private fun savePlayer() {
        AlertDialog.Builder(act).setTitle("Save ${edit.name}?").setMessage("A saved player cannot be changed or deleted afterwards.")
            .setPositiveButton("Save") { _, _ ->
                val i = store.addPlayer(edit.copy())
                if (i >= 0) {
                    store.opp = i
                    store.save()
                    closeEditor(i)
                }
            }
            .setNegativeButton("Keep editing", null).show()
    }

    private fun editCardW(): Float = min(78f * u, (vw - il - ir - 6f * u) * 0.37f)

    /** Editor columns: x and width of the stats, x and width of the cue style. */
    private fun editLayout(out: FloatArray) {
        val x0 = il + 3f * u + editCardW() + 4f * u
        val w = vw - ir - 3f * u - x0
        out[0] = x0
        out[1] = w * 0.42f
        out[2] = x0 + out[1] + 5f * u
        out[3] = w - out[1] - 5f * u
    }

    private fun editRowY(k: Int): Float = 14.5f * u + k * 13f * u

    /** Stat [s] of the player being edited, as lit pips out of ten: rating, power, pace, flair, caution. */
    private fun editPip(s: Int): Int = when (s) {
        0 -> ((edit.rating - 36) / 6).coerceIn(1, 10)
        1 -> edit.power
        2 -> edit.pace
        3 -> edit.flair
        else -> edit.caution
    }

    private fun setEditPip(s: Int, k: Int) {
        when (s) {
            0 -> edit.rating = (39 + 6 * k).coerceIn(PlayerSpec.MIN_RATING, 99)
            1 -> edit.power = k
            2 -> edit.pace = k
            3 -> edit.flair = k
            else -> edit.caution = k
        }
        edited()
    }

    private fun uiPlayer() {
        editLayout(lay)
        val e = edit
        val left = il + 3f * u
        val cardW = editCardW()
        btn(left, 3f * u, 16f * u, 8f * u, "‹ Back") { onBack() }
        btn(vw - ir - 33f * u, 3f * u, 30f * u, 8f * u, "Save", K_PRIMARY) { savePlayer() }
        // under the card: name, nickname, badge colour
        val hw = (cardW - 2f * u) / 2f
        btn(left, 59.5f * u, hw, 7f * u, e.name, K_CHIP) { prompt("Player name", e.name) { e.name = it; edited() } }
        btn(left + hw + 2f * u, 59.5f * u, hw, 7f * u, e.nick.ifEmpty { "None" }, K_CHIP) {
            prompt("Nickname", e.nick, 24, true) { e.nick = it; edited() }
        }
        swatchRow(left, 74.5f * u, cardW / 12f, CueConfig.COLORS, e.color) { e.color = it; edited() }
        btn(left + cardW - 24f * u, 68.4f * u, 24f * u, 5.4f * u, "Change face", K_CHIP) { lookSeat = LOOK_NEW; screen = Screen.LOOK }
        // stats
        val sx = lay[0]
        val sw = lay[1]
        for (s in 0..4) {
            val y = editRowY(s) + 4.8f * u
            val pipW = (if (s == 0) sw - 13.5f * u else sw) / 10f
            val cur = editPip(s)
            for (k in 1..10) btn(sx + (k - 1) * pipW, y, pipW - 0.6f * u, 4.6f * u, "", K_PIP, k <= cur) { setEditPip(s, k) }
        }
        // the rating also moves a point at a time
        btn(sx + sw - 12.6f * u, editRowY(0) + 4.1f * u, 6f * u, 6f * u, "−", K_CHIP) { e.rating = max(PlayerSpec.MIN_RATING, e.rating - 1); edited() }
        btn(sx + sw - 6f * u, editRowY(0) + 4.1f * u, 6f * u, 6f * u, "+", K_CHIP) { e.rating = min(99, e.rating + 1); edited() }
        // cue style
        val cx = lay[2]
        val cw = lay[3] / 12f
        swatchRow(cx, editRowY(0) + 4.6f * u, cw, CueConfig.SHAFTS, e.shaft) { e.shaft = it; edited() }
        swatchRow(cx, editRowY(1) + 4.6f * u, cw, CueConfig.COLORS, e.butt) { e.butt = it; edited() }
        swatchRow(cx, editRowY(2) + 4.6f * u, cw, CueConfig.COLORS, e.wrap) { e.wrap = it; edited() }
        swatchRow(cx, editRowY(3) + 4.6f * u, cw, CueConfig.COLORS, e.accent) { e.accent = it; edited() }
        val pw = lay[3] / 5f
        for (k in 0..4) btn(cx + k * pw, editRowY(4) + 4.4f * u, pw - 0.8f * u, 6.2f * u, CueConfig.PATTERN_NAMES[k], K_CHIP, e.pattern == k) { e.pattern = k; edited() }
        // perks: drawn in drawPlayer, these only take the tap
        val pkW = (lay[2] + lay[3] - sx - 6f * PERK_GAP * u) / 7f
        for (k in 0..6) btn(sx + k * (pkW + PERK_GAP * u), 83.5f * u, pkW, 8f * u, "", K_GHOST) { e.toggle(1 shl k); edited() }
    }

    private fun drawPlayer(c: Canvas) {
        drawBackdrop(c)
        editLayout(lay)
        val e = edit
        val left = il + 3f * u
        val cardW = editCardW()
        txt(c, "NEW PLAYER", il + 23f * u, 7f * u, 6f * u, Pal.GOLD)
        oppRect.set(left, 14.5f * u, left + cardW, 53.5f * u)
        panel(c, oppRect.left, oppRect.top, oppRect.right, oppRect.bottom, 2.6f * u)
        drawCard(c, editProf, e.name, false, "", "", oppRect)
        val hw = (cardW - 2f * u) / 2f
        txt(c, "Name", left, 57.3f * u, 2.6f * u, Pal.DIM)
        txt(c, "Nickname", left + hw + 2f * u, 57.3f * u, 2.6f * u, Pal.DIM)
        txt(c, "Badge and face", left, 72f * u, 2.6f * u, Pal.DIM)
        // stats
        val sx = lay[0]
        val sw = lay[1]
        val names = arrayOf("Rating", "Power", "Pace", "Flair", "Caution")
        val vals = intArrayOf(e.rating, e.power, e.pace, e.flair, e.caution)
        val hints = arrayOf(
            if (e.rating >= 90) "plans position with spin" else if (e.rating >= 65) "checks the shot first" else "takes what looks easy",
            "how hard it hits",
            "about " + (Math.round(e.seconds * 10f) / 10f) + " s a shot",
            "banks and combinations",
            "safety over a risky pot",
        )
        for (s in 0..4) {
            val y = editRowY(s) + 2.2f * u
            txt(c, names[s], sx, y, 3.3f * u, Pal.TEXT)
            txt(c, "${vals[s]}", sx + 15.5f * u, y, 3.3f * u, Pal.GOLD)
            txt(c, hints[s], sx + sw - 0.6f * u, y, 2.3f * u, Pal.DIM, Paint.Align.RIGHT, false, sw - 23f * u)
        }
        // cue style
        val cx = lay[2]
        val cueNames = arrayOf("Shaft", "Butt", "Wrap", "Accent", "Inlay")
        for (i in cueNames.indices) txt(c, cueNames[i], cx, editRowY(i) + 2.2f * u, 3f * u, Pal.DIM)
        // perks
        val all = lay[2] + lay[3] - sx
        val pkW = (all - 6f * PERK_GAP * u) / 7f
        txt(c, "Perks", sx, 80.6f * u, 3f * u, Pal.DIM)
        for (k in 0..6) {
            val x = sx + k * (pkW + PERK_GAP * u)
            val on = e.has(1 shl k)
            panel(c, x, 83.5f * u, x + pkW, 91.5f * u, 1.6f * u, if (on) Pal.GOLD else Pal.PANEL_HI)
            val ink = if (on) 0xFF1B1405.toInt() else Pal.TEXT
            drawPerk(c, 1 shl k, x + 3.2f * u, 87.5f * u, 1.3f * u, ink)
            txt(c, AiProfile.PERK_NAMES[k], x + 5.8f * u, 87.5f * u, 2.6f * u, ink, maxW = pkW - 6.8f * u)
        }
        txt(c, "Combos and Curve are switches. The other perks come from a stat, so tapping one moves that stat.", sx, 95.4f * u, 2.3f * u, Pal.DIM, bold = false, maxW = all)
    }

    /** The held player's full card, over a dimmed screen, until the next touch. */
    private fun drawOppDetail(c: Canvas) {
        fill(0xC0000000.toInt())
        c.drawRect(0f, 0f, vw, vh, p)
        val w = 78f * u
        val l = (vw - w) / 2f
        val t = (vh - 39f * u) / 2f - 2f * u
        oppRect.set(l, t, l + w, t + 39f * u)
        fill(Pal.BG)
        c.drawRoundRect(oppRect, 2.6f * u, 2.6f * u, p)
        drawOppFull(c, oppDetail, oppRect)
        txt(c, "tap anywhere to close", vw / 2f, t + 44f * u, 2.6f * u, Pal.DIM, Paint.Align.CENTER, false)
    }

    private fun uiGame() {
        if (paused) {
            val w = 50f * u
            val x = vw / 2 - w / 2
            var y = 27f * u
            btn(x, y, w, 10f * u, "Resume", K_PRIMARY) { paused = false }
            y += 12.5f * u
            btn(x, y, w, 10f * u, "Restart") { startGame(mode) }
            y += 12.5f * u
            btn(x, y, w, 10f * u, "Sound: " + soundName()) { cycleSound() }
            y += 12.5f * u
            btn(x, y, w, 10f * u, "Main menu") { leaveGame() }
            return
        }
        if (replay >= 0) {
            val gap = 1.5f * u
            // a saved single shot has nothing to step through or save again
            val single = viewing && shots.size == 1
            val labels = if (single) listOf("Again", "Close") else listOf("‹ Previous", "Again", "Next ›", if (rpAuto) "Stop" else "Play all", "Save shot", if (viewing) "Close" else "Back to game")
            // along the top bar, where the players' panels are during play
            val x0 = il + 35f * u
            val bw = min(30f * u, (vw - ir - 15f * u - x0 - (labels.size - 1) * gap) / labels.size)
            val y = 2f * u
            for (k in labels.indices) {
                val name = labels[k]
                val last = k == labels.size - 1
                btn(x0 + k * (bw + gap), y, bw, 9f * u, name, if (last) K_PRIMARY else if (name == "Stop") K_CHIP else 0, name == "Stop") {
                    when {
                        last -> closeReplay()
                        name == "‹ Previous" -> { rpAuto = false; showReplay(replay - 1) }
                        name == "Again" -> { rpAuto = false; showReplay(replay) }
                        name == "Next ›" -> { rpAuto = false; showReplay(replay + 1) }
                        name == "Save shot" -> saveCurrentShot()
                        else -> {
                            rpAuto = !rpAuto
                            // from the end, playing all starts over from the first shot
                            if (rpAuto && replay == shots.size - 1 && rpStruck && !rpMoving()) showReplay(0)
                        }
                    }
                }
            }
            return
        }
        if (phase == Phase.OVER) {
            val w = 21.8f * u
            val gap = 1.5f * u
            val x0 = vw / 2 - 2f * w - 1.5f * gap
            if (matchOver) btn(x0, 58f * u, w, 10f * u, "Rematch", K_PRIMARY) { startGame(mode) }
            else btn(x0, 58f * u, w, 10f * u, "Next frame", K_PRIMARY) { nextFrame() }
            btn(x0 + (w + gap), 58f * u, w, 10f * u, "Watch replay") {
                if (shots.isEmpty()) toast("No shots to replay") else {
                    rpAuto = true
                    showReplay(0)
                }
            }
            // a game is kept only when asked for
            btn(x0 + 2 * (w + gap), 58f * u, w, 10f * u, if (frameSaved) "Saved" else "Save game", K_CHIP, frameSaved) {
                if (!frameSaved && shots.isNotEmpty() && game.winner >= 0) {
                    saveGame("${nameOf(0).substringAfterLast(' ')} v ${nameOf(1).substringAfterLast(' ')}  ·  ${nameOf(game.winner).substringAfterLast(' ')} won")
                    frameSaved = true
                }
            }
            btn(x0 + 3 * (w + gap), 58f * u, w, 10f * u, "Main menu") { leaveGame() }
            return
        }
        if (spinOpen) return
        btn(il + 2f * u, 2f * u, 9f * u, 9f * u, "", K_GHOST) { paused = true }
        if (lag >= 0) return
        btn(il + 23f * u, 2f * u, 9f * u, 9f * u, "", K_GHOST) {
            if (shots.isEmpty()) toast("No shots to replay yet") else showReplay(shots.size - 1)
        }
        btn(il + 12.5f * u, 2f * u, 9f * u, 9f * u, "", K_GHOST) {
            cycleSound()
            toast("Sound: " + soundName())
        }
        // no spin button, and so no click, while the computer plays and the icon is hidden
        if (!aiTurn) btn(vw - ir - 24f * u, 1f * u, 23f * u, 11f * u, "", K_GHOST) {
            if (phase == Phase.AIM) spinOpen = true
        }
    }

    private fun prompt(title: String, initial: String, maxLen: Int = 16, allowEmpty: Boolean = false, done: (String) -> Unit) {
        val et = EditText(act)
        et.setText(initial)
        et.setSingleLine()
        et.filters = arrayOf(InputFilter.LengthFilter(maxLen))
        et.setSelection(et.text.length)
        AlertDialog.Builder(act).setTitle(title).setView(et)
            .setPositiveButton("OK") { _, _ ->
                val s = et.text.toString().trim()
                if (allowEmpty || s.isNotEmpty()) done(s)
            }
            .setNegativeButton("Cancel", null).show()
    }

    // ------------------------------------------------------------------ touch

    override fun onTouchEvent(e: MotionEvent): Boolean {
        val action = e.actionMasked
        if (mainGone) {
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) mainGone = false
            if (action != MotionEvent.ACTION_DOWN) return true
            mainGone = false
        }
        if (action == MotionEvent.ACTION_DOWN) {
            mainId = e.getPointerId(0)
            sideId = -1
        }
        // everything below follows the first finger, wherever it sits among the pointers
        val mi = e.findPointerIndex(mainId).coerceAtLeast(0)
        val x = e.getX(mi)
        val y = e.getY(mi)
        when (action) {
            MotionEvent.ACTION_POINTER_DOWN -> {
                val i = e.actionIndex
                if (sideId < 0 && touchMode == T_POWER && screen == Screen.GAME && phase == Phase.AIM && !aiTurn && lag < 0 && !paused && replay < 0) {
                    sideDown(e.getPointerId(i), e.getX(i), e.getY(i))
                }
            }
            MotionEvent.ACTION_POINTER_UP -> {
                val id = e.getPointerId(e.actionIndex)
                if (id == sideId) {
                    sideId = -1
                } else if (id == mainId) {
                    // the first finger has gone: that ends the touch, whatever else is still down
                    val b = downBtn
                    if (touchMode == T_BTN && b != null && b.r.contains(x, y)) {
                        sfx.click()
                        b.on()
                    } else if (screen == Screen.GAME) {
                        gameUp(x, y)
                    }
                    if (touchMode == T_CLOTH) store.save()
                    touchMode = 0
                    downBtn = null
                    pressIdx = -1
                    sideId = -1
                    mainGone = true
                }
            }
            MotionEvent.ACTION_DOWN -> {
                downX = x
                downY = y
                lastY = y
                moved = false
                touchMode = 0
                pressIdx = -1
                if (screen == Screen.OPPONENTS) {
                    if (oppDetail >= 0) {
                        oppDetail = -1
                        downBtn = null
                        return true
                    }
                    pressIdx = oppAt(x, y)
                    pressT = android.os.SystemClock.uptimeMillis()
                }
                downBtn = btns.lastOrNull { it.r.contains(x, y) }
                if (downBtn != null) {
                    touchMode = T_BTN
                } else if (screen == Screen.SETTINGS && abs(y - clothY()) < 4f * u && x > clothX0() - 4f * u && x < clothX1() + 4f * u) {
                    touchMode = T_CLOTH
                    setCloth(x)
                } else if (screen == Screen.GAME) {
                    gameDown(x, y)
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (hypot(x - downX, y - downY) > 1.5f * u) moved = true
                if (screen == Screen.OPPONENTS && moved && downY > 13f * u) {
                    // dragging the list scrolls it and is not a tap on a card
                    touchMode = 0
                    pressIdx = -1
                    oppScroll = (oppScroll - (y - lastY)).coerceIn(0f, oppMaxScroll())
                }
                if (screen == Screen.GAME) gameMove(x, y)
                if (touchMode == T_CLOTH) setCloth(x)
                lastY = y
                val si = if (sideId >= 0) e.findPointerIndex(sideId) else -1
                if (si >= 0 && touchMode == T_POWER) {
                    val qx = e.getX(si)
                    val qy = e.getY(si)
                    when (sideMode) {
                        T_WHEEL -> {
                            angle += (qy - sideLastY) / u * 0.0012f
                            turnWheel(qy - sideLastY)
                            sideLastY = qy
                        }
                        T_SPIN -> setSpin(qx, qy, spinLimit())
                        T_ELEV -> setElev(qx, qy)
                    }
                }
            }
            MotionEvent.ACTION_UP -> {
                val b = downBtn
                if (touchMode == T_BTN && b != null && b.r.contains(x, y)) {
                    sfx.click()
                    b.on()
                } else if (screen == Screen.GAME) {
                    gameUp(x, y)
                }
                if (touchMode == T_CLOTH) store.save()
                touchMode = 0
                downBtn = null
                pressIdx = -1
                sideId = -1
            }
            MotionEvent.ACTION_CANCEL -> {
                pressIdx = -1
                sideId = -1
                if (touchMode == T_POWER) power = 0f
                touchMode = 0
                downBtn = null
            }
        }
        return true
    }

    /**
     * A second finger, put down while the first holds the power bar. It can turn the fine-aim bar,
     * open or close the spin panel by its ball in the corner, and in the panel move the spin or raise
     * the cue. The table is left alone, so a stray touch cannot throw the aim.
     */
    private fun sideDown(id: Int, x: Float, y: Float) {
        if (x > vw - ir - 24f * u && y < 12.5f * u) {
            spinOpen = !spinOpen
            sfx.click()
            return
        }
        if (spinOpen) {
            if (onElevCue(x, y)) {
                sideMode = T_ELEV
                sideId = id
                setElev(x, y)
            } else if (hypot(x - spinCx(), y - spinCy()) <= spinR() * 1.15f) {
                sideMode = T_SPIN
                sideId = id
                setSpin(x, y, spinLimit())
            }
        } else if (onWheel(x)) {
            sideMode = T_WHEEL
            sideId = id
            sideLastY = y
        }
    }

    /**
     * The fine-aim bar is drawn slim, but it answers to a touch anywhere from the outer edge of the
     * table's rail to the right end of the screen, the rack of potted balls included.
     */
    private fun onWheel(x: Float): Boolean = x > ox + (Table.W + TableArt.RAIL) * sc

    private fun gameDown(x: Float, y: Float) {
        if (paused) {
            // a touch anywhere off the pause menu's buttons carries on with the game
            paused = false
            return
        }
        if (phase == Phase.OVER) return
        if (replay >= 0) return
        if (lag >= 0) {
            // during the lag only the power bar is live: the shot is straight down the table
            if (lag == 2) lagDone() else if (phase == Phase.AIM && !aiTurn && x < powerRect.right + 2f * u) {
                touchMode = T_POWER
                power = 0f
            }
            return
        }
        if (spinOpen) {
            if (onElevCue(x, y)) {
                touchMode = T_ELEV
                setElev(x, y)
            } else if (hypot(x - spinCx(), y - spinCy()) <= spinR() * 1.15f) {
                touchMode = T_SPIN
                setSpin(x, y, spinLimit())
            } else if (x < colL() || y < 13f * u) {
                // a touch outside the panel closes it
                spinOpen = false
            }
            return
        }
        if (phase != Phase.AIM || aiTurn) return
        val c = world.balls[0]
        val cx = ox + c.x * sc
        val cy = oy + c.y * sc
        when {
            x < powerRect.right + 2f * u -> {
                touchMode = T_POWER
                power = 0f
            }
            onWheel(x) -> touchMode = T_WHEEL
            game.ballInHand && hypot(x - cx, y - cy) < max(2.4f * Table.R * sc, 5f * u) -> touchMode = T_CUE
            else -> {
                if (game.needsCall(world)) {
                    for (i in Table.pockets.indices) {
                        val pk = Table.pockets[i]
                        if (hypot(x - (ox + pk.hx * sc), y - (oy + pk.hy * sc)) < 4.5f * Table.R * sc) {
                            game.calledPocket = i
                            sfx.click()
                            return
                        }
                    }
                }
                // aiming starts only from a touch on the table itself, rails included; anywhere else is ignored
                val m = TableArt.RAIL * sc
                if (x < ox - m || x > ox + Table.W * sc + m || y < oy - m || y > oy + Table.H * sc + m) return
                touchMode = T_AIM
                lastAng = atan2(y - cy, x - cx)
            }
        }
    }

    private fun gameMove(x: Float, y: Float) {
        val c = world.balls[0]
        when (touchMode) {
            T_SPIN -> setSpin(x, y, spinLimit())
            T_ELEV -> setElev(x, y)
            // dragging down half the screen is 100%; a little further reaches 120%
            T_POWER -> power = ((y - downY) / (vh * 0.5f)).coerceIn(0f, MAX_POWER)
            T_WHEEL -> {
                angle += (y - lastY) / u * 0.0012f
                turnWheel(y - lastY)
            }
            T_CUE -> {
                val nx = (x - ox) / sc
                val ny = (y - oy) / sc
                if (game.canPlace(world, nx, ny)) {
                    c.x = nx
                    c.y = ny
                }
            }
            T_AIM -> if (moved) {
                val a = atan2(y - (oy + c.y * sc), x - (ox + c.x * sc))
                angle += wrap(a - lastAng)
                lastAng = a
            }
        }
    }

    private fun gameUp(x: Float, y: Float) {
        when (touchMode) {
            T_POWER -> if (power > 0.03f) {
                spinOpen = false
                shoot()
            } else power = 0f
            T_CUE -> aimAtNearest()
            // the first tap on the table in a turn points the cue at it; later taps are left alone
            T_AIM -> if (!moved && !tapAimed && phase == Phase.AIM) {
                val c = world.balls[0]
                angle = atan2(y - (oy + c.y * sc), x - (ox + c.x * sc))
                tapAimed = true
            }
        }
    }

    /** The spin and cue-angle panel sits in the column right of the table, so the table and the aim line stay in view. */
    /**
     * The cue seen from the side, at the angle it is held, over the cue ball on the cloth; the degrees
     * are written beside it when it is raised. [y] is the cloth line.
     */
    private fun drawCueSide(c: Canvas, q: CueConfig, cx: Float, y: Float, w: Float, e: Float) {
        val rb = 1.5f * u
        val bx = cx - w * 0.3f
        stroke(Pal.alpha(Pal.TEXT, 70), 0.25f * u)
        c.drawLine(cx - w * 0.42f, y, cx + w * 0.42f, y, p)
        fill(Pal.IVORY)
        c.drawCircle(bx, y - rb, rb, p)
        val len = min(w * 0.62f, 13f * u)
        c.save()
        c.clipRect(cx - w * 0.46f, y - 9f * u, cx + w * 0.46f, y)
        val tx = bx + cos(e) * rb * 1.25f
        val tyy = y - rb - sin(e) * rb * 1.25f
        CueArt.draw(c, woodCue, tx, tyy, -e, len, 255, 1.6f)
        c.restore()
        val deg = Math.toDegrees(e.toDouble()).roundToInt()
        if (deg > 0) txt(c, "$deg°", cx - w * 0.3f, y - 6.8f * u, 2.3f * u, Pal.GOLD, Paint.Align.CENTER)
    }

    private fun colL(): Float = ox + (Table.W + TableArt.RAIL) * sc + 0.8f * u

    private fun colR(): Float = vw - ir - 1f * u

    private fun spinR(): Float = min(15f * u, (colR() - colL()) / 2 - 2.5f * u)

    private fun spinLimit(): Float = spinR() * 0.82f * (myCue.maxOffset() / 0.55f)

    private fun spinCx(): Float = (colL() + colR()) / 2

    private fun spinCy(): Float = 21f * u + spinR()

    /** Centre of the side-view cue ball that the raised cue pivots on. */
    private fun elevBallX(): Float = colL() + 5f * u

    private fun elevBallY(): Float = 91f * u

    private fun elevLen(): Float = min(colR() - colL() - 8.5f * u, 32f * u)

    /** True if the touch is on the side-view cue itself (with a finger's width of slack), not just near it. */
    private fun onElevCue(x: Float, y: Float): Boolean {
        val ax = elevBallX()
        val ay = elevBallY()
        val len = elevLen()
        val ex = cos(elev)
        val ey = -sin(elev)
        val t = ((x - ax) * ex + (y - ay) * ey).coerceIn(4f * u, len + 3f * u)
        return hypot(x - (ax + ex * t), y - (ay + ey * t)) < 5.5f * u
    }

    /** The cue's butt follows the finger: the angle from the side-view ball up to the touch is the elevation. */
    private fun setElev(x: Float, y: Float) {
        val dx = max(4f * u, x - elevBallX())
        elev = atan2(elevBallY() - y, dx).coerceIn(0f, MAX_ELEV)
        if (elev < 0.04f) elev = 0f
    }

    private fun setSpin(x: Float, y: Float, lim: Float) {
        var dx = (x - spinCx()) / lim
        var dy = (y - spinCy()) / lim
        val d = hypot(dx, dy)
        if (d > 1f) {
            dx /= d
            dy /= d
        }
        spinX = dx
        spinY = -dy
    }

    // ------------------------------------------------------------------ drawing

    override fun onDraw(c: Canvas) {
        val now = System.nanoTime()
        val dt = if (lastNs == 0L) 0f else min(0.05f, (now - lastNs) / 1e9f)
        lastNs = now
        update(dt)
        ui()
        when (screen) {
            Screen.MENU -> drawMenu(c)
            Screen.CUES -> drawCues(c)
            Screen.SETTINGS -> drawSettings(c)
            Screen.OPPONENTS -> drawOpponents(c)
            Screen.PLAYER -> drawPlayer(c)
            Screen.LOOK -> drawLook(c)
            Screen.REPLAYS -> drawReplays(c)
            Screen.CREDITS -> drawCredits(c)
            Screen.GAME -> {
                // while the bar is past 100% everything that shows the aim (cue, line, ghost ball) trembles with it
                aimTrue = angle
                val live = (phase == Phase.AIM || phase == Phase.AI_AIM) && !paused && replay < 0
                if (live) angle += shakeNow()
                // a replay is drawn by showing its own copy of the table in place of the live one
                val real = world
                if (replay >= 0) world = rpWorld
                drawGame(c)
                if (replay >= 0 && !paused) drawReplayAim(c)
                world = real
                angle = aimTrue
            }
        }
        for (b in btns) drawBtn(c, b)
        if (screen == Screen.OPPONENTS && oppDetail >= 0) drawOppDetail(c)
        if (screen == Screen.GAME && spinOpen) drawSpinPicker(c)
        // Messages sit in the top bar, over the clock, so that nothing is written across the table.
        // A notice (whose turn, a foul) takes the place before a word of praise.
        val quiet = screen == Screen.GAME && (paused || phase == Phase.OVER)
        if (bannerT > 0f && !quiet) drawBanner(c, banner, min(1f, bannerT / 0.4f), Pal.TEXT)
        else if (screen == Screen.GAME && praiseT > 0f && !quiet) drawBanner(c, praise, min(1f, praiseT / 0.6f), if (praiseBig) Pal.GOLD else Pal.IVORY)
        postInvalidateOnAnimation()
    }

    private fun txt(c: Canvas, s: String, x: Float, y: Float, size: Float, color: Int, align: Paint.Align = Paint.Align.LEFT, bold: Boolean = true, maxW: Float = 0f) {
        tp.typeface = if (bold) Pal.bold else Pal.regular
        tp.textSize = size
        tp.color = color
        tp.textAlign = align
        if (maxW > 0f) {
            val w = tp.measureText(s)
            if (w > maxW) tp.textSize = size * maxW / w
        }
        val fm = tp.fontMetrics
        c.drawText(s, x, y - (fm.ascent + fm.descent) / 2f, tp)
    }

    private fun fill(color: Int) {
        p.shader = null
        p.style = Paint.Style.FILL
        p.color = color
    }

    private fun stroke(color: Int, w: Float) {
        p.shader = null
        p.style = Paint.Style.STROKE
        p.strokeWidth = w
        p.color = color
    }

    private fun panel(c: Canvas, l: Float, t: Float, r: Float, b: Float, rad: Float = 2.2f * u, color: Int = Pal.PANEL) {
        fill(color)
        c.drawRoundRect(l, t, r, b, rad, rad, p)
        stroke(Pal.LINE, max(1f, 0.25f * u))
        c.drawRoundRect(l, t, r, b, rad, rad, p)
    }

    private fun drawBtn(c: Canvas, b: Btn) {
        val r = b.r
        val pressed = touchMode == T_BTN && downBtn === b
        when (b.kind) {
            K_NORMAL, K_PRIMARY, K_CHIP -> {
                val gold = b.kind == K_PRIMARY || b.sel
                val rad = if (b.kind == K_CHIP) 1.6f * u else 2.4f * u
                var col = if (gold) Pal.GOLD else Pal.PANEL_HI
                if (pressed) col = Pal.shade(col, if (gold) 0.85f else 1.35f)
                fill(col)
                c.drawRoundRect(r, rad, rad, p)
                if (!gold) {
                    stroke(Pal.LINE, max(1f, 0.25f * u))
                    c.drawRoundRect(r, rad, rad, p)
                }
                val size = if (b.kind == K_CHIP) min(3.4f * u, r.height() * 0.46f) else r.height() * 0.4f
                txt(c, b.label, r.centerX(), r.centerY(), size, if (gold) 0xFF1B1405.toInt() else Pal.TEXT, Paint.Align.CENTER, true, r.width() - 2.4f * u)
            }
            K_SWATCH -> {
                fill(b.color)
                c.drawRoundRect(r, 1.2f * u, 1.2f * u, p)
                if (b.sel) stroke(Pal.GOLD, 0.7f * u) else stroke(0x60FFFFFF, max(1f, 0.15f * u))
                c.drawRoundRect(r, 1.2f * u, 1.2f * u, p)
            }
            K_PIP -> {
                fill(if (b.sel) Pal.GOLD else 0xFF263730.toInt())
                c.drawRoundRect(r, 0.9f * u, 0.9f * u, p)
            }
            K_LIST -> {
                panel(c, r.left, r.top, r.right, r.bottom, 2f * u, if (pressed) Pal.PANEL_HI else Pal.PANEL)
                if (b.sel) {
                    stroke(Pal.GOLD, 0.5f * u)
                    c.drawRoundRect(r, 2f * u, 2f * u, p)
                }
                val q = store.cues[b.color]
                txt(c, q.name, r.left + 2.5f * u, r.top + 4f * u, 3.3f * u, if (b.sel) Pal.GOLD else Pal.TEXT, maxW = r.width() - 5f * u)
                CueArt.draw(c, q, r.left + 2.5f * u, r.top + 9f * u, 0f, r.width() - 5f * u)
            }
        }
    }

    private fun drawBackdrop(c: Canvas) {
        p.style = Paint.Style.FILL
        p.shader = RadialGradient(vw * 0.5f, vh * 0.35f, vw * 0.75f, intArrayOf(0xFF17362B.toInt(), Pal.BG), null, Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, vw, vh, p)
        p.shader = null
    }

    /** Opens a web page in the phone's browser; the game itself never goes online. */
    private fun openLink(url: String) {
        try {
            act.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url)))
        } catch (e: Exception) {
            toast("No browser to open the link")
        }
    }

    private var makerPhoto: Bitmap? = null
    private val makerPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

    /** Centre of the [k]th maker shortcut, counted from the left, in a cue panel at [cx] of width [cw]. */
    private fun makerX(cx: Float, cw: Float, k: Int) = cx + cw - 3.4f * u - (2 - k) * 6.8f * u

    /** A quiet credit in the corner: who made the game, and three small shortcuts: their photo (the website), GitHub and LinkedIn. */
    private fun drawMaker(c: Canvas, cx: Float, cw: Float) {
        val r = 2.3f * u
        val cy = 96f * u
        txt(c, "by $MAKER_NAME", makerX(cx, cw, 0) - r - 2f * u, cy, 2.3f * u, Pal.DIM, Paint.Align.RIGHT, false)
        val bmp = makerPhoto ?: android.graphics.BitmapFactory.decodeResource(resources, R.drawable.maker).also { makerPhoto = it }
        if (bmp != null) {
            val x = makerX(cx, cw, 0)
            val m = android.graphics.Matrix()
            val k = 2f * r / bmp.width
            m.setScale(k, k)
            m.postTranslate(x - r, cy - r)
            makerPaint.shader = android.graphics.BitmapShader(bmp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).also { it.setLocalMatrix(m) }
            c.drawCircle(x, cy, r, makerPaint)
            stroke(Pal.GOLD, 0.22f * u)
            c.drawCircle(x, cy, r, p)
        }
        val gh = makerGithub ?: resources.getDrawable(R.drawable.ic_github, null).also { makerGithub = it }
        val gx = makerX(cx, cw, 1)
        gh.setBounds((gx - r).roundToInt(), (cy - r).roundToInt(), (gx + r).roundToInt(), (cy + r).roundToInt())
        gh.alpha = 210
        gh.draw(c)
        val li = makerLinkedin ?: resources.getDrawable(R.drawable.ic_linkedin, null).also { makerLinkedin = it }
        val lx = makerX(cx, cw, 2)
        val h = r * 0.92f
        li.setBounds((lx - h).roundToInt(), (cy - h).roundToInt(), (lx + h).roundToInt(), (cy + h).roundToInt())
        li.draw(c)
    }

    private var makerGithub: android.graphics.drawable.Drawable? = null
    private var makerLinkedin: android.graphics.drawable.Drawable? = null

    private fun drawMenu(c: Canvas) {
        drawBackdrop(c)
        val x = il + 10f * u
        txt(c, "MOONRACK", x, 17f * u, 13f * u, Pal.GOLD)
        txt(c, "OFFLINE 8-BALL POOL", x + 0.6f * u, 28f * u, 3.6f * u, Pal.DIM)

        val cx = max(il + 102f * u, vw - ir - 84f * u)
        val cw = vw - ir - 6f * u - cx
        if (cw < 30f * u) return
        panel(c, cx, 10f * u, cx + cw, 92f * u, 3f * u)
        val q = myCue
        txt(c, "EQUIPPED CUE", cx + 4f * u, 16f * u, 2.8f * u, Pal.DIM)
        txt(c, q.name, cx + 4f * u, 22.5f * u, 5.2f * u, Pal.TEXT, maxW = cw - 8f * u)
        CueArt.draw(c, q, cx + 4f * u, 31f * u, 0f, cw - 8f * u)
        for (s in 0..3) {
            val y = 40f * u + s * 7.5f * u
            txt(c, CueConfig.STAT_NAMES[s], cx + 4f * u, y, 3.1f * u, Pal.TEXT)
            val bx = cx + 22f * u
            val bw = cw - 34f * u
            fill(0xFF263730.toInt())
            c.drawRoundRect(bx, y - u, bx + bw, y + u, u, u, p)
            fill(Pal.GOLD)
            c.drawRoundRect(bx, y - u, bx + bw * q.stat(s) / 10f, y + u, u, u, p)
            txt(c, q.stat(s).toString(), cx + cw - 4f * u, y, 3.1f * u, Pal.TEXT, Paint.Align.RIGHT)
        }
        txt(c, "VS ALL OPPONENTS", cx + 4f * u, 76f * u, 2.8f * u, Pal.DIM)
        txt(c, "${store.wins} won   ${store.losses} lost", cx + 4f * u, 82.5f * u, 4.4f * u, Pal.TEXT, maxW = cw - 50f * u)
        if (!localBuild && cw >= 46f * u) drawMaker(c, cx, cw)
        val size = (13f * u).roundToInt()
        if (menuSkin?.size != size) {
            menuSkin = BallSkin(size)
            for (b in menuBalls) b.dirty = true
        }
        for (i in menuBalls.indices) {
            val bx = cx + cw - 10f * u - i * 14f * u
            fill(0x50000000)
            c.drawOval(bx - 5.5f * u, 87f * u, bx + 6.5f * u, 89.6f * u, p)
            menuSkin!!.draw(c, menuBalls[i], bx, 81.5f * u)
        }
    }

    private fun drawCues(c: Canvas) {
        drawBackdrop(c)
        cuesLayout(lay)
        val q = myCue
        val px = lay[2]
        val pw = lay[3]
        txt(c, "CUE WORKSHOP", il + 23f * u, 7f * u, 6f * u, Pal.GOLD)
        panel(c, px, 14f * u, px + pw, 35f * u)
        txt(c, q.name, px + 3f * u, 18.8f * u, 4.6f * u, Pal.TEXT, maxW = pw - 45f * u)
        CueArt.draw(c, q, px + 3f * u, 28.5f * u, 0f, pw - 6f * u)

        val sw = pw * 0.4f
        for (s in 0..3) {
            val y = 39f * u + s * 11.5f * u
            txt(c, CueConfig.STAT_NAMES[s], px, y + 2f * u, 3.3f * u, Pal.TEXT)
            txt(c, CueConfig.STAT_HINTS[s], px + sw - 0.6f * u, y + 2f * u, 2.3f * u, Pal.DIM, Paint.Align.RIGHT, false, sw - 17f * u)
        }
        val left = CueConfig.BUDGET - q.total()
        val note = if (store.freeBuild) "Free build: no point limit" else "Points left: $left of ${CueConfig.BUDGET}"
        txt(c, note, px, 88f * u, 3.4f * u, if (!store.freeBuild && left == 0) Pal.DIM else Pal.GOLD)
        txt(c, "Switch between budget and free build in Settings", px, 93f * u, 2.3f * u, Pal.DIM, bold = false, maxW = sw)

        val lx = px + sw + 4f * u
        val names = arrayOf("Shaft", "Butt", "Wrap", "Accent", "Inlay")
        for (i in names.indices) txt(c, names[i], lx, 38f * u + i * 12f * u + 1.8f * u, 3f * u, Pal.DIM)
    }

    /** Draws [text] from ([x], [y]) wrapped to [maxW]; returns the y of the line after it. */
    private fun para(c: Canvas, text: String, x: Float, y: Float, size: Float, color: Int, maxW: Float): Float {
        tp.typeface = Pal.regular
        tp.textSize = size
        var line = ""
        var yy = y
        for (word in text.split(' ')) {
            val trial = if (line.isEmpty()) word else "$line $word"
            if (line.isNotEmpty() && tp.measureText(trial) > maxW) {
                txt(c, line, x, yy, size, color, Paint.Align.LEFT, false)
                yy += size * 1.45f
                line = word
            } else line = trial
        }
        if (line.isNotEmpty()) {
            txt(c, line, x, yy, size, color, Paint.Align.LEFT, false)
            yy += size * 1.45f
        }
        return yy
    }

    /** Whose work is in the game, and under what licence: the same as the NOTICE file. */
    private fun drawCredits(c: Canvas) {
        drawBackdrop(c)
        txt(c, "CREDITS", il + 23f * u, 7f * u, 6f * u, Pal.GOLD)
        val x = il + 8f * u
        val w = vw - il - ir - 16f * u
        val size = 2.45f * u
        var y = 15.5f * u
        fun head(t: String) {
            y += 1.2f * u
            txt(c, t, x, y, 2.5f * u, Pal.GOLD)
            y += 4.2f * u
        }
        fun item(t: String) {
            y = para(c, t, x, y, size, Pal.TEXT, w) + 0.9f * u
        }
        head("TABLE SOUNDS")
        item("Ball, cue, cushion and pocket sounds are from pooltool (github.com/ekiefl/pooltool), used unmodified under the Apache License 2.0 (apache.org/licenses/LICENSE-2.0).")
        head("AUDIENCE")
        item("Groan: seconds 3.5 to 5.6 of \"Football Crowd - 3 Near miss 2 - Southampton Vs Hull at Saint Mary's Stadium\" by Quistard (freesound.org/s/237675), CC BY 3.0 (creativecommons.org/licenses/by/3.0). Trimmed and levelled.")
        item("Room: \"audience becomes quiet 130525_14\" by klankbeeld (freesound.org/s/189798), CC BY 4.0 (creativecommons.org/licenses/by/4.0). Trimmed, levelled, compressed and looped.")
        item("Room tone: \"Atmos Museum quiet MET NYC\" by v_hazard (freesound.org/s/441964), CC0.  Applause: \"Applause i\" and \"Applause ii\" from Wikimedia Commons, public domain.")
        head("PLAYERS")
        item("The computer players are fictional. Where a name resembles that of a real person it is parody; no real player is involved with or endorses this game.")
        head("EVERYTHING ELSE")
        item("The code, the table, balls, cues and icons are original to Moonrack. No other third-party material is included.")
    }

    private fun drawSettings(c: Canvas) {
        drawBackdrop(c)
        txt(c, "SETTINGS", il + 23f * u, 7f * u, 6f * u, Pal.GOLD)
        val names = arrayOf("Table cloth", "Table speed", "Opponent", "Match", "Break", "Shot clock", "Call the 8-ball pocket", "Sound", "Cue building", "Players")
        for (i in names.indices) txt(c, names[i], il + 8f * u, 14f * u + i * SET_PITCH * u + 3.5f * u, 3.6f * u, Pal.TEXT)
        // the cloth slider: grip and spin to the left, speed to the right
        val y = clothY()
        val x0 = clothX0()
        val x1 = clothX1()
        txt(c, "Slow · grippy", x0 - 2.5f * u, y, 2.5f * u, if (store.cloth < 0f) Pal.GOLD else Pal.DIM, Paint.Align.RIGHT, false)
        txt(c, "Fast · slick", x1 + 2.5f * u, y, 2.5f * u, if (store.cloth > 0f) Pal.GOLD else Pal.DIM, Paint.Align.LEFT, false)
        fill(0xFF263730.toInt())
        c.drawRoundRect(x0, y - 0.7f * u, x1, y + 0.7f * u, 0.7f * u, 0.7f * u, p)
        val mid = (x0 + x1) / 2f
        val kx = mid + store.cloth * (x1 - x0) / 2f
        fill(Pal.GOLD)
        c.drawRoundRect(min(mid, kx), y - 0.7f * u, max(mid, kx), y + 0.7f * u, 0.7f * u, 0.7f * u, p)
        fill(Pal.DIM)
        c.drawRect(mid - 0.2f * u, y - 1.8f * u, mid + 0.2f * u, y + 1.8f * u, p)
        fill(if (touchMode == T_CLOTH) Pal.GOLD else Pal.TEXT)
        c.drawCircle(kx, y, 2.4f * u, p)
        // players 1 and 2: tap the portrait to change the look
        val py = 14f * u + 9 * SET_PITCH * u + 3.5f * u
        for (k in 0..1) humanAvatar(c, k, il + 62f * u + k * 38.5f * u + 4f * u, py, 3.5f * u)
        txt(c, "tap a face to change it", il + 62f * u + 77.5f * u, py, 2.4f * u, Pal.DIM, bold = false)
    }

    private fun clothY(): Float = 14f * u + 1 * SET_PITCH * u + 3.5f * u

    private fun clothX0(): Float = il + 62f * u + 22f * u

    private fun clothX1(): Float = clothX0() + min(60f * u, vw - ir - clothX0() - 22f * u)

    /** Moves the cloth slider to the finger, in nine steps with a notch at the standard table. */
    private fun setCloth(x: Float) {
        val half = (clothX1() - clothX0()) / 2f
        val v = ((x - clothX0() - half) / half).coerceIn(-1f, 1f)
        store.cloth = (v * 4f).roundToInt() / 4f
        Phys.cloth = store.cloth
    }

    private fun drawBanner(c: Canvas, text: String, k: Float, color: Int) {
        val a = (k * 255).toInt()
        tp.typeface = Pal.bold
        tp.textSize = 3.6f * u
        val game = screen == Screen.GAME
        val w = min(tp.measureText(text) + 8f * u, vw - il - ir - 60f * u)
        // in a game: in the top bar, centred where the clock is; elsewhere along the bottom
        val x = if (game) (il + 14f * u + vw - ir - 15f * u) / 2 else vw / 2
        val y = if (game) 6.5f * u else 93f * u
        val h = if (game) 4.4f * u else 4f * u
        if (game && color == Pal.TEXT) {
            // a notice in play (whose turn, a foul): a bright gold pill with a glow, dark lettering
            for (g in 3 downTo 1) {
                stroke(Pal.alpha(0xFFFFD866.toInt(), a * 34 / 255), (0.5f + g * 0.8f) * u)
                c.drawRoundRect(x - w / 2, y - h, x + w / 2, y + h, h, h, p)
            }
            fill(Pal.alpha(0xFFFFD866.toInt(), a))
            c.drawRoundRect(x - w / 2, y - h, x + w / 2, y + h, h, h, p)
            txt(c, text, x, y, 3.7f * u, Pal.alpha(0xFF1A1405.toInt(), a), Paint.Align.CENTER, maxW = w - 5f * u)
            return
        }
        fill(Pal.alpha(0xFF0A120F.toInt(), if (game) a else a * 225 / 255))
        c.drawRoundRect(x - w / 2, y - h, x + w / 2, y + h, h, h, p)
        stroke(Pal.alpha(Pal.GOLD, a * 160 / 255), max(1f, 0.25f * u))
        c.drawRoundRect(x - w / 2, y - h, x + w / 2, y + h, h, h, p)
        txt(c, text, x, y, 3.6f * u, Pal.alpha(color, a), Paint.Align.CENTER, maxW = w - 5f * u)
    }

    private fun drawGame(c: Canvas) {
        ensureTable()
        fill(Pal.BG)
        c.drawRect(0f, 0f, vw, vh, p)
        val m = TableArt.RAIL * sc
        c.drawBitmap(tableBmp!!, ox - m, oy - m, bp)
        val r = Table.R * sc
        val human = !aiTurn
        val aiming = phase == Phase.AIM && human && !paused && lag != 2 && replay < 0

        if (game.kitchen && game.ballInHand && aiming) {
            stroke(0x70FFFFFF, max(1.5f, 0.3f * u))
            c.drawLine(ox + Table.HEAD_X * sc, oy, ox + Table.HEAD_X * sc, oy + Table.H * sc, p)
        }
        if (lag < 0 && game.needsCall(world) && (aiming || game.calledPocket >= 0)) {
            for (i in Table.pockets.indices) {
                val pk = Table.pockets[i]
                val chosen = game.calledPocket == i
                if (!chosen && game.calledPocket >= 0) continue
                val pulse = if (chosen) 1f else 0.85f + 0.15f * sin(clock * 5f)
                stroke(if (chosen) Pal.GOLD else 0x90FFFFFF.toInt(), (if (chosen) 0.7f else 0.4f) * u)
                c.drawCircle(ox + pk.hx * sc, oy + pk.hy * sc, pk.hr * sc * 1.25f * pulse, p)
            }
        }

        // shadows
        fill(0x55000000)
        for (b in world.balls) {
            if (b.potted) continue
            // a ball in the air throws its shadow further away
            val lift = b.z * sc
            val x = ox + b.x * sc + r * 0.16f + lift * 0.9f
            val y = oy + b.y * sc + r * 0.22f + lift * 1.2f
            c.drawOval(x - r * 1.02f, y - r * 0.98f, x + r * 1.02f, y + r * 0.98f, p)
        }

        if (aiming && touchMode != T_CUE || phase == Phase.AI_AIM && !paused && replay < 0) drawGuide(c, r)

        val sk = skin!!
        for (b in world.balls) {
            if (b.potted) {
                val t = world.time - b.potTime
                if (b.pocket < 0 || t > POT_ANIM) continue
                val k = t / POT_ANIM
                val pk = Table.pockets[b.pocket]
                val x = b.x + (pk.hx - b.x) * k
                val y = b.y + (pk.hy - b.y) * k
                sk.draw(c, b, ox + x * sc, oy + y * sc, 1f - 0.45f * k)
                fill(Pal.alpha(Color.BLACK, (k * 200).toInt()))
                c.drawCircle(ox + x * sc, oy + y * sc, r * (1f - 0.45f * k), p)
            } else {
                sk.draw(c, b, ox + b.x * sc, oy + b.y * sc - b.z * sc * 0.5f, 1f + b.z * 3f)
            }
        }

        val cb = world.balls[0]
        if (game.ballInHand && aiming && !cb.potted) {
            stroke(Pal.GOLD, 0.35f * u)
            c.drawCircle(ox + cb.x * sc, oy + cb.y * sc, r * (1.5f + 0.15f * sin(clock * 5f)), p)
        }

        if (replay >= 0) {
            // no cue in a replay
        } else if (!cb.potted && !paused && (phase == Phase.AIM || phase == Phase.STRIKE || phase == Phase.AI_AIM)) {
            val a = if (phase == Phase.STRIKE) pAngle else angle
            val pull = shownPull()
            val along = (Table.R * 1.12f + pull * 0.34f) * sc
            val tx = ox + cb.x * sc - cos(a) * along
            val ty = oy + cb.y * sc - sin(a) * along
            val lift = if (phase == Phase.STRIKE) pElev else elev
            CueArt.draw(c, shooterCue, tx, ty, a + PI.toFloat(), 1.45f * sc * cos(lift), if (touchMode == T_CUE) 90 else 255, TABLE_CUE / cos(lift))
        } else if (phase == Phase.MOVING && !paused && outT < OUT_HOLD + OUT_PULL) {
            // Follow through past where the ball was, rest a moment, then slide back out along the same line.
            val f = min(1f, outT / 0.13f)
            val forward = outFollow * (1f - (1f - f) * (1f - f))
            var back = 0f
            var alpha = 255
            if (outT > OUT_HOLD) {
                val k = (outT - OUT_HOLD) / OUT_PULL
                back = k * k * (3f - 2f * k) * 0.8f
                alpha = (255 * (1f - k * k)).toInt()
            }
            // A hard hit sends a short shiver through the cue, dying away within a fraction of a second.
            val shake = impactShake()
            val dist = (Table.R * 1.12f - forward + back + sin(outT * 95f) * shake * 0.004f) * sc
            val across = sin(outT * 140f + 1f) * shake * 0.005f * sc
            CueArt.draw(
                c, outCue, ox + outX * sc - cos(outAngle) * dist - sin(outAngle) * across, oy + outY * sc - sin(outAngle) * dist + cos(outAngle) * across,
                outAngle + PI.toFloat(), 1.45f * sc * cos(outLift), alpha, TABLE_CUE / cos(outLift),
            )
        }

        drawTray(c, sk)
        drawHud(c)
        drawPowerBar(c, human)
        drawWheel(c, human)

        if (paused) {
            fill(0xC4060A08.toInt())
            c.drawRect(0f, 0f, vw, vh, p)
            txt(c, "PAUSED", vw / 2, 17f * u, 8f * u, Pal.GOLD, Paint.Align.CENTER)
        } else if (lag >= 0) {
            drawLag(c)
        } else if (phase == Phase.OVER && replay < 0) {
            fill(0xB4060A08.toInt())
            c.drawRect(0f, 0f, vw, vh, p)
            panel(c, vw / 2 - 48f * u, 24f * u, vw / 2 + 48f * u, 74f * u, 3f * u)
            val w = game.winner
            val title = when {
                matchFormat == 0 -> "${nameOf(w)} wins!"
                matchOver -> "${nameOf(w)} wins the match!"
                else -> "${nameOf(w)} wins the frame"
            }
            txt(c, title, vw / 2, 35f * u, 7.4f * u, Pal.GOLD, Paint.Align.CENTER, maxW = 88f * u)
            if (matchFormat == 0) {
                txt(c, overReason, vw / 2, 47f * u, 3.6f * u, Pal.DIM, Paint.Align.CENTER, false)
            } else {
                txt(c, "${nameOf(0)}  ${frames[0]} – ${frames[1]}  ${nameOf(1)}", vw / 2, 44.5f * u, 4.2f * u, Pal.TEXT, Paint.Align.CENTER, maxW = 88f * u)
                val need = when {
                    matchOver -> ""
                    matchFormat == 4 -> "  ·  one more in a row wins it"
                    else -> "  ·  first to ${(2 * matchFormat + 1) / 2 + 1}"
                }
                txt(c, formatName(matchFormat) + need + "  ·  " + overReason, vw / 2, 50.5f * u, 2.8f * u, Pal.DIM, Paint.Align.CENTER, false, 88f * u)
            }
        }
    }

    private val gentleKey = FloatArray(6) { Float.NaN }
    private var gentleFrac = 1f

    /**
     * The lowest power, as a fraction of the cue's top speed, at which the shot now aimed reaches a
     * ball or a cushion; [from] is a power known to fall short. It depends on the aim, spin and cue
     * angle but not on the power being pulled, so it is worked out once and kept until one of those changes.
     */
    private fun gentlest(from: Float, cue: CueConfig): Float {
        val top = cue.maxSpeed()
        // where every ball lies, as one number: the answer is kept until the table changes
        var layout = 0f
        for (b in world.balls) if (!b.potted) layout += (b.x * 31f + b.y * 17f) * (b.id + 1)
        val k = gentleKey
        if (k[0] == angle && k[1] == spinX && k[2] == spinY && k[3] == elev && k[4] == layout && k[5] == top) return max(gentleFrac, from)
        fun stops(f: Float): Boolean {
            world.trace(angle, f * top, spinX * cue.maxOffset(), spinY * cue.maxOffset(), elev, 0f, fan)
            return fan.stopped
        }
        // The search always starts from nothing, never from the power being pulled, so the same
        // shot always gives exactly the same answer.
        var lo = 0f
        var hi = 0.03f
        while (hi < 1f && stops(hi)) {
            lo = hi
            hi = min(1f, hi * 1.5f + 0.03f)
        }
        if (hi < 1f || !stops(1f)) {
            for (i in 0 until 10) {
                val mid = (lo + hi) / 2f
                if (stops(mid)) lo = mid else hi = mid
            }
            // a touch more, so the ball clearly arrives instead of dying on the cushion's edge
            hi = min(1f, hi * 1.04f)
        }
        k[0] = angle; k[1] = spinX; k[2] = spinY; k[3] = elev; k[4] = layout; k[5] = top
        gentleFrac = hi
        return max(hi, from)
    }

    /** Spreads the [n] points of [src] (x, y pairs) evenly along their path into the [FAN_PTS] points of [dst]. */
    private fun resample(src: FloatArray, n: Int, dst: FloatArray) {
        if (n < 2) return
        var total = 0f
        for (i in 1 until n) total += hypot(src[i * 2] - src[i * 2 - 2], src[i * 2 + 1] - src[i * 2 - 1])
        var seg = 1
        var before = 0f
        var segLen = hypot(src[2] - src[0], src[3] - src[1])
        for (j in 0 until FAN_PTS) {
            val want = total * j / (FAN_PTS - 1)
            while (seg < n - 1 && before + segLen < want) {
                before += segLen
                seg++
                segLen = hypot(src[seg * 2] - src[seg * 2 - 2], src[seg * 2 + 1] - src[seg * 2 - 1])
            }
            val t = if (segLen > 0f) ((want - before) / segLen).coerceIn(0f, 1f) else 0f
            dst[j * 2] = src[seg * 2 - 2] + (src[seg * 2] - src[seg * 2 - 2]) * t
            dst[j * 2 + 1] = src[seg * 2 - 1] + (src[seg * 2 + 1] - src[seg * 2 - 1]) * t
        }
    }

    /**
     * The aiming guide. It is traced with the real physics at the power being pulled (half power while aiming).
     * With the cue raised, for a curve or a jump, the path is a glow that fades as it goes; the contact
     * is marked, but the lines leading away from it are faint and fade out.
     */
    private fun drawGuide(c: Canvas, r: Float) {
        val cb = world.balls[0]
        if (cb.potted) return
        val cue = shooterCue
        // The computer's guide shows the shot it has decided on, spin and speed included.
        val ai = if (phase == Phase.AI_AIM) aiShot else null
        val frac = ai?.speedFrac ?: speedFrac(if (power > 0.03f) power else 0.5f)
        val len = cue.guideLen()
        world.trace(angle, frac * cue.maxSpeed(), spinX * cue.maxOffset(), spinY * cue.maxOffset(), elev, len * 0.55f, trace)
        if (ai == null && trace.stopped) {
            // Too soft to reach anything. The guide does not give away where the ball would die: it
            // shows the path of the gentlest hit that does get to a ball or a cushion. That hit is found
            // exactly, so the line holds still while the power is pulled up towards it.
            val f = gentlest(frac, cue)
            world.trace(angle, f * cue.maxSpeed(), spinX * cue.maxOffset(), spinY * cue.maxOffset(), elev, len * 0.55f, trace, false, true)
        }
        val gx = ox + trace.gx * sc
        val gy = oy + trace.gy * sc
        val legal = trace.hitBall < 0 || game.isLegalTarget(world, trace.hitBall)
        val w = max(2f, r * 0.17f)
        val short = ai == null && elev > 0.04f
        // With the cue raised the guide runs the whole way but fades as it goes, and there is no ghost
        // ball or object-ball line: the outcome is left to the player's eye.
        val fx = ox + cb.x * sc
        val fy = oy + cb.y * sc
        var fadeR = 0.3f * sc
        for (i in 0 until trace.n) fadeR = max(fadeR, hypot(ox + trace.pts[i * 2] * sc - fx, oy + trace.pts[i * 2 + 1] * sc - fy))
        // the soft light is not stopped by balls in the way: it washes on to the cushion
        var fanR = fadeR
        // With the cue raised the path depends on how hard the ball is hit. The whole range from a soft
        // hit to a full one is shown as a beam of light: brightest through the middle, fading to the edges.
        if (ai == null && elev > 0.04f) {
            for (k in 0 until FAN_N) {
                val pw = 0.12f + 0.88f * k / (FAN_N - 1)
                world.trace(angle, speedFrac(pw) * cue.maxSpeed(), spinX * cue.maxOffset(), spinY * cue.maxOffset(), elev, 0f, fan, true)
                // a hit too soft to reach a cushion adds no light
                fanN[k] = if (fan.stopped) 0 else fan.n
                System.arraycopy(fan.pts, 0, fanPts[k], 0, fan.n * 2)
                for (i in 0 until fan.n) fanR = max(fanR, hypot(ox + fan.pts[i * 2] * sc - fx, oy + fan.pts[i * 2 + 1] * sc - fy))
            }
            p.style = Paint.Style.FILL
            p.shader = RadialGradient(fx, fy, fanR, intArrayOf(0xFFFFF4C8.toInt(), 0xFFFFF4C8.toInt(), 0x00FFF4C8), floatArrayOf(0f, 0.1f, 1f), Shader.TileMode.CLAMP)
            // Each traced path is evened out to the same number of points, and the gaps between
            // neighbours are filled with thin in-between strips, so the beam shades smoothly.
            for (k in 0 until FAN_N) if (fanN[k] >= 2) resample(fanPts[k], fanN[k], fanEven[k])
            val mid = (FAN_N - 1) / 2f
            val total = (FAN_N - 1) * FAN_SUB
            for (j in 0 until total) {
                val k = j / FAN_SUB
                if (fanN[k] < 2 || fanN[k + 1] < 2) continue
                val t0 = (j % FAN_SUB).toFloat() / FAN_SUB
                val t1 = t0 + 1f / FAN_SUB
                val d = (k + (t0 + t1) / 2f - mid) / (FAN_N * 0.24f)
                // no floor to the brightness: the light dies away to nothing at the edges, with no outline
                p.color = Color.argb((104f * exp(-d * d)).toInt(), 255, 244, 200)
                val a = fanEven[k]
                val b = fanEven[k + 1]
                guidePath.rewind()
                for (i in 0 until FAN_PTS) {
                    val x = ox + (a[i * 2] + (b[i * 2] - a[i * 2]) * t0) * sc
                    val y = oy + (a[i * 2 + 1] + (b[i * 2 + 1] - a[i * 2 + 1]) * t0) * sc
                    if (i == 0) guidePath.moveTo(x, y) else guidePath.lineTo(x, y)
                }
                for (i in FAN_PTS - 1 downTo 0) {
                    guidePath.lineTo(ox + (a[i * 2] + (b[i * 2] - a[i * 2]) * t1) * sc, oy + (a[i * 2 + 1] + (b[i * 2 + 1] - a[i * 2 + 1]) * t1) * sc)
                }
                guidePath.close()
                c.drawPath(guidePath, p)
            }
            p.shader = null
        }
        stroke(0xE6FFFFFF.toInt(), w)
        if (short) p.shader = RadialGradient(fx, fy, fadeR, intArrayOf(Color.WHITE, Color.WHITE, 0x38FFFFFF), floatArrayOf(0f, 0.15f, 1f), Shader.TileMode.CLAMP)
        p.strokeCap = Paint.Cap.ROUND
        p.strokeJoin = Paint.Join.ROUND
        guidePath.rewind()
        if (short && trace.n > 2) {
            // a curved path is drawn as one smooth curve through evenly spaced points, not a chain of short straights
            resample(trace.pts, trace.n, lineEven)
            guidePath.moveTo(ox + lineEven[0] * sc, oy + lineEven[1] * sc)
            for (i in 1 until FAN_PTS - 1) {
                val x = ox + lineEven[i * 2] * sc
                val y = oy + lineEven[i * 2 + 1] * sc
                val nx = ox + lineEven[i * 2 + 2] * sc
                val ny = oy + lineEven[i * 2 + 3] * sc
                guidePath.quadTo(x, y, (x + nx) / 2f, (y + ny) / 2f)
            }
            guidePath.lineTo(ox + lineEven[FAN_PTS * 2 - 2] * sc, oy + lineEven[FAN_PTS * 2 - 1] * sc)
        } else {
            for (i in 0 until trace.n) {
                val x = ox + trace.pts[i * 2] * sc
                val y = oy + trace.pts[i * 2 + 1] * sc
                if (i == 0) guidePath.moveTo(x, y) else guidePath.lineTo(x, y)
            }
        }
        if (short) {
            // a glow: the same curve laid down in wide, faint layers that narrow towards the bright core,
            // like a strip of light lying on the cloth
            val core = p.shader
            p.shader = RadialGradient(fx, fy, fadeR, intArrayOf(0xFFFFF4C8.toInt(), 0xFFFFF4C8.toInt(), 0x30FFF4C8), floatArrayOf(0f, 0.15f, 1f), Shader.TileMode.CLAMP)
            for (i in GLOW_N downTo 1) {
                val t = i.toFloat() / GLOW_N
                p.strokeWidth = w * (1f + 13f * t * t)
                p.alpha = (9f + 22f * (1f - t)).toInt()
                c.drawPath(guidePath, p)
            }
            p.shader = core
            p.alpha = 255
            p.strokeWidth = w
        }
        c.drawPath(guidePath, p)
        p.shader = null
        val wild = wildness(power)
        if (wild > 0f) {
            // over 100%: the red wedge is how far off line the cue ball may start
            val cbx = ox + cb.x * sc
            val cby = oy + cb.y * sc
            val d = hypot(gx - cbx, gy - cby)
            p.style = Paint.Style.FILL
            p.color = 0x50E5533F
            guidePath.rewind()
            guidePath.moveTo(cbx, cby)
            guidePath.lineTo(cbx + cos(aimTrue - wild) * d, cby + sin(aimTrue - wild) * d)
            guidePath.lineTo(cbx + cos(aimTrue + wild) * d, cby + sin(aimTrue + wild) * d)
            guidePath.close()
            c.drawPath(guidePath, p)
        }
        // With the cue raised the contact is still marked, but quietly, and the two lines that lead
        // away from it fade out along their length.
        stroke(if (!legal) Pal.RED else if (short) 0x9CFFFFFF.toInt() else 0xF0FFFFFF.toInt(), w)
        c.drawCircle(gx, gy, r - w * 0.5f, p)
        if (trace.hitBall < 0) return
        if (!legal) {
            c.drawLine(gx - r * 0.5f, gy - r * 0.5f, gx + r * 0.5f, gy + r * 0.5f, p)
            c.drawLine(gx - r * 0.5f, gy + r * 0.5f, gx + r * 0.5f, gy - r * 0.5f, p)
            return
        }
        val b = world.balls[trace.hitBall]
        val bx = ox + b.x * sc
        val by = oy + b.y * sc
        val l = len * sc * cutFullness()
        stroke(0xE6FFFFFF.toInt(), w)
        if (short) p.shader = LinearGradient(bx + trace.nx * r, by + trace.ny * r, bx + trace.nx * (r + l), by + trace.ny * (r + l), 0x90FFFFFF.toInt(), 0x00FFFFFF, Shader.TileMode.CLAMP)
        c.drawLine(bx + trace.nx * r, by + trace.ny * r, bx + trace.nx * (r + l), by + trace.ny * (r + l), p)
        p.shader = null
        if (trace.an > 1) {
            stroke(0xB0FFFFFF.toInt(), w)
            if (short) {
                val ex = ox + trace.after[trace.an * 2 - 2] * sc
                val ey = oy + trace.after[trace.an * 2 - 1] * sc
                if (hypot(ex - gx, ey - gy) > 1f) p.shader = LinearGradient(gx, gy, ex, ey, 0x78FFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP)
            }
            guidePath.rewind()
            for (i in 0 until trace.an) {
                val x = ox + trace.after[i * 2] * sc
                val y = oy + trace.after[i * 2 + 1] * sc
                if (i == 0) guidePath.moveTo(x, y) else guidePath.lineTo(x, y)
            }
            c.drawPath(guidePath, p)
            p.shader = null
        }
    }

    private val guidePath = android.graphics.Path()

    /**
     * How full the hit in [trace] is, 1 for straight on down to a small fraction for the thinnest cut.
     * The object ball's line is drawn this much of its full length: a thin slice gives little to go on,
     * as on a real table.
     */
    private fun cutFullness(): Float {
        if (trace.n < 2) return 1f
        val i = (trace.n - 1) * 2
        val dx = trace.pts[i] - trace.pts[i - 2]
        val dy = trace.pts[i + 1] - trace.pts[i - 1]
        val d = hypot(dx, dy)
        if (d < 1e-6f) return 1f
        val cosCut = ((dx * trace.nx + dy * trace.ny) / d).coerceIn(0f, 1f)
        return max(0.1f, cosCut * cosCut)
    }

    private fun drawHud(c: Canvas) {
        // pause button
        panel(c, il + 2f * u, 2f * u, il + 11f * u, 11f * u, 2f * u)
        fill(Pal.TEXT)
        c.drawRoundRect(il + 4.9f * u, 4.7f * u, il + 6f * u, 8.3f * u, 0.4f * u, 0.4f * u, p)
        c.drawRoundRect(il + 7f * u, 4.7f * u, il + 8.1f * u, 8.3f * u, 0.4f * u, 0.4f * u, p)

        // sound: two waves for table + crowd, one for table only, a slash for off
        val bx = il + 12.5f * u
        panel(c, bx, 2f * u, bx + 9f * u, 11f * u, 2f * u)
        fill(if (store.sound) Pal.TEXT else Pal.DIM)
        iconPath.rewind()
        iconPath.moveTo(bx + 2.4f * u, 5.4f * u)
        iconPath.lineTo(bx + 3.6f * u, 5.4f * u)
        iconPath.lineTo(bx + 5.2f * u, 4f * u)
        iconPath.lineTo(bx + 5.2f * u, 9f * u)
        iconPath.lineTo(bx + 3.6f * u, 7.6f * u)
        iconPath.lineTo(bx + 2.4f * u, 7.6f * u)
        iconPath.close()
        c.drawPath(iconPath, p)
        if (store.sound) {
            stroke(Pal.TEXT, 0.45f * u)
            c.drawArc(bx + 4.3f * u, 5.1f * u, bx + 6.5f * u, 7.9f * u, -55f, 110f, false, p)
            // the outer wave is the crowd
            if (store.crowd) c.drawArc(bx + 3.6f * u, 4.1f * u, bx + 7.6f * u, 8.9f * u, -55f, 110f, false, p)
        } else {
            stroke(Pal.RED, 0.55f * u)
            c.drawLine(bx + 2.2f * u, 3.9f * u, bx + 6.8f * u, 9.1f * u, p)
        }

        // replay: an arrow going round anticlockwise
        val rx = il + 23f * u
        panel(c, rx, 2f * u, rx + 9f * u, 11f * u, 2f * u)
        val rc = if (shots.isEmpty()) Pal.DIM else Pal.TEXT
        stroke(rc, 0.55f * u)
        c.drawArc(rx + 2.5f * u, 4.5f * u, rx + 6.5f * u, 8.5f * u, -60f, 300f, false, p)
        fill(rc)
        iconPath.rewind()
        iconPath.moveTo(rx + 4.4f * u, 3.3f * u)
        iconPath.lineTo(rx + 6.9f * u, 4.6f * u)
        iconPath.lineTo(rx + 4.7f * u, 6.3f * u)
        iconPath.close()
        c.drawPath(iconPath, p)

        // The spin ball and the cue from the side. On the player's turn it is a button; on the computer's
        // it shows where the cue ball is being struck and how far the cue is raised.
        if (replay < 0) {
            // the ball sits a little in from the corner, with the side view of the cue on its right
            val sx = vw - ir - 18.5f * u
            val sy = 6.5f * u
            if (pullGlow > 0f) {
                // a soft light round the ball while the power is held: it can be reached with another finger
                val g = pullGlow * (0.85f + 0.15f * sin(clock * 2.6f))
                for (k in GLOW_N downTo 1) {
                    stroke(Pal.alpha(Pal.GOLD, (g * 26f * (1f - (k - 1f) / GLOW_N)).toInt()), k * 0.42f * u)
                    c.drawCircle(sx, sy, 4.6f * u, p)
                }
            }
            // the cue from the side, at the angle it is held, coming in to the ball from the right
            if (lag < 0) {
                c.save()
                c.clipRect(sx + 4.9f * u, 0.8f * u, vw - ir - 0.8f * u, 11.6f * u)
                // the computer's cue comes back down as it goes through the ball, so the planned angle is kept on show
                val e = if (aiTurn && phase == Phase.STRIKE) pElev else elev
                val lift = e > 0.005f
                CueArt.draw(c, woodCue, sx + 5.3f * u, sy + 2.6f * u, -e, 10.5f * u, if (lift) 255 else 170, 3.2f)
                c.restore()
            }
            fill(Pal.IVORY)
            c.drawCircle(sx, sy, 4.6f * u, p)
            stroke(0x40000000, 0.3f * u)
            c.drawCircle(sx, sy, 4.6f * u, p)
            fill(Pal.RED)
            c.drawCircle(sx + spinX * 3.2f * u, sy - spinY * 3.2f * u, 1.1f * u, p)
        }

        val l = il + 35f * u
        // room is kept left of the spin ball for the side view of the cue
        val rgt = vw - ir - 24.5f * u
        // the clock stays centred over the table even though the left panel starts further in
        val mid = (il + 14f * u + rgt) / 2
        val gap = 15f * u
        // a replay's buttons take the place of the players' panels
        if (replay >= 0) return
        if (mode == Mode.PRACTICE) {
            panel(c, l, 2f * u, rgt, 11f * u)
            val left = (1..15).count { !world.balls[it].potted }
            txt(c, "PRACTICE", l + 3f * u, 6.5f * u, 4f * u, Pal.GOLD)
            txt(c, "$left balls left", rgt - 3f * u, 6.5f * u, 3.4f * u, Pal.TEXT, Paint.Align.RIGHT)
            return
        }
        if (matchFormat != 0) {
            // frames won, either side of the clock
            txt(c, "${frames[0]}", mid - 11.5f * u, 6.5f * u, 4.6f * u, Pal.GOLD, Paint.Align.CENTER)
            txt(c, "${frames[1]}", mid + 11.5f * u, 6.5f * u, 4.6f * u, Pal.GOLD, Paint.Align.CENTER)
        }
        for (i in 0..1) {
            val x0 = if (i == 0) l else mid + gap
            val x1 = if (i == 0) mid - gap else rgt
            val active = game.current == i && phase != Phase.OVER
            if (active) {
                // the player at the table: a lit panel with a bright, slowly pulsing gold edge and glow
                val pulse = 0.5f + 0.5f * sin(clock * 3.2f)
                for (k in 3 downTo 1) {
                    stroke(Pal.alpha(Pal.GOLD, (22 + 26 * pulse).toInt()), (0.6f + k * 0.75f) * u)
                    c.drawRoundRect(x0, 2f * u, x1, 11f * u, 2.2f * u, 2.2f * u, p)
                }
                p.style = Paint.Style.FILL
                p.shader = LinearGradient(0f, 2f * u, 0f, 11f * u, 0xFF4A3D14.toInt(), 0xFF2B2611.toInt(), Shader.TileMode.CLAMP)
                c.drawRoundRect(x0, 2f * u, x1, 11f * u, 2.2f * u, 2.2f * u, p)
                p.shader = null
                stroke(Pal.alpha(0xFFFFD866.toInt(), (200 + 55 * pulse).toInt()), 0.6f * u)
                c.drawRoundRect(x0, 2f * u, x1, 11f * u, 2.2f * u, 2.2f * u, p)
            } else {
                panel(c, x0, 2f * u, x1, 11f * u)
            }
            val nameW = (x1 - x0) * 0.4f
            val align = if (i == 0) Paint.Align.LEFT else Paint.Align.RIGHT
            // the player's portrait sits at the outer end, with the name beside it
            val av = 6.6f * u
            seatAvatar(c, i, if (i == 0) x0 + 5.2f * u else x1 - 5.2f * u, 6.5f * u, 3.3f * u)
            val nx = if (i == 0) x0 + 2.5f * u + av else x1 - 2.5f * u - av
            txt(c, nameOf(i), nx, 5f * u, 3.5f * u, if (active) 0xFFFFD866.toInt() else Pal.alpha(Pal.TEXT, 150), align, true, nameW - 2f * u)
            val g = game.groups[i]
            val label = when (g) {
                null -> "open table"
                Group.SOLIDS -> "solids"
                Group.STRIPES -> "stripes"
            }
            txt(c, label, nx, 8.7f * u, 2.3f * u, Pal.DIM, align, false)
            if (active) {
                // and a bright tag saying what they are up to
                tp.typeface = Pal.regular
                tp.textSize = 2.3f * u
                val lw = tp.measureText(label)
                val tag = if (game.breakShot) "BREAKS" else "TO SHOOT"
                tp.typeface = Pal.bold
                tp.textSize = 1.9f * u
                val tw = tp.measureText(tag) + 2.4f * u
                val tl = if (i == 0) nx + lw + 1.5f * u else nx - lw - 1.5f * u - tw
                fill(0xFFFFD866.toInt())
                c.drawRoundRect(tl, 7.3f * u, tl + tw, 10.1f * u, 1.4f * u, 1.4f * u, p)
                txt(c, tag, tl + tw / 2, 8.7f * u, 1.9f * u, 0xFF1A1405.toInt(), Paint.Align.CENTER)
            }
            // balls still to pot
            val br = min(1.7f * u, (x1 - x0 - av - nameW - 5f * u) / 7f / 2.3f)
            val step = br * 2.3f
            val bx0 = if (i == 0) x1 - 2.5f * u - 6 * step - br else x0 + 2.5f * u + br
            if (g != null && game.onEight(world, i)) {
                BallSkin.flat(c, p, 8, if (i == 0) x1 - 2.5f * u - br * 1.3f else x0 + 2.5f * u + br * 1.3f, 6.5f * u, br * 1.3f)
            } else {
                for (k in 0..6) {
                    val id = if (g == Group.STRIPES) 9 + k else 1 + k
                    val bx = bx0 + k * step
                    if (g == null || world.balls[id].potted) {
                        stroke(0x40FFFFFF, max(1f, 0.2f * u))
                        c.drawCircle(bx, 6.5f * u, br * 0.85f, p)
                    } else {
                        BallSkin.flat(c, p, id, bx, 6.5f * u, br)
                    }
                }
            }
        }
        // centre status
        val status = when {
            phase == Phase.AI_THINK -> "THINKING"
            phase == Phase.OVER -> ""
            game.breakShot -> "BREAK"
            game.ballInHand && phase == Phase.AIM -> "BALL IN HAND"
            game.needsCall(world) && game.calledPocket < 0 && phase == Phase.AIM -> "CALL POCKET"
            else -> ""
        }
        if (store.timer > 0 && (phase == Phase.AIM || phase == Phase.AI_THINK || phase == Phase.AI_AIM)) {
            val t = max(0f, timeLeft)
            txt(c, kotlin.math.ceil(t).toInt().toString(), mid, 5.2f * u, 5f * u, if (t < 6f) Pal.RED else Pal.TEXT, Paint.Align.CENTER)
            txt(c, status, mid, 9.4f * u, 2.1f * u, Pal.GOLD, Paint.Align.CENTER, true, gap * 1.8f)
        } else {
            txt(c, if (status.isEmpty()) "VS" else status, mid, 6.5f * u, if (status.isEmpty()) 4f * u else 2.6f * u, if (status.isEmpty()) Pal.DIM else Pal.GOLD, Paint.Align.CENTER, true, gap * 1.8f)
        }
    }

    /** How far back the cue is drawn, 0 to 1: the power being pulled, or the forward thrust of the strike. */
    private fun shownPull(): Float {
        if (phase != Phase.STRIKE) return power
        val k = min(1f, strikeT / STRIKE_TIME)
        return pSpeed.pow(0.8f) * (1f - k * k)
    }

    /** Vibration of the cue just after a powerful hit: zero for soft shots, fading out over about 0.4 s. */
    private fun impactShake(): Float {
        if (phase != Phase.MOVING || outT > 0.5f) return 0f
        val s = ((outPower - 0.6f) / 0.4f).coerceIn(0f, 1f)
        return s * exp(-outT * 9f)
    }

    /** The power bar holds the shooter's cue: drag it down to pull back, let go to shoot. */
    private fun drawPowerBar(c: Canvas, human: Boolean) {
        val r = powerRect
        panel(c, r.left, r.top, r.right, r.bottom, 3f * u)
        val tl = r.left + 1.6f * u
        val tr = r.right - 1.6f * u
        val tt = r.top + 2.2f * u
        val tb = r.bottom - 8f * u
        fill(0xFF0C1411.toInt())
        c.drawRoundRect(tl, tt, tr, tb, 2f * u, 2f * u, p)
        val pull = shownPull()
        val shake = impactShake()
        val travel = (tb - tt) * 0.56f
        val tipY = tt + 1.2f * u + travel * pull + sin(outT * 95f) * shake * 0.5f * u
        val over = wildness(power) / WILD_MAX
        val cx = r.centerX() + sin(outT * 140f + 1f) * shake * 0.5f * u + (if (phase == Phase.STRIKE) 0f else sin(clock * 83f) * over * 0.55f * u)
        c.save()
        c.clipRect(tl, tt, tr, tb)
        if (pull > 0.005f) {
            // the gap the cue leaves behind fills with the power colour
            p.style = Paint.Style.FILL
            p.shader = LinearGradient(0f, tt, 0f, tt + travel, intArrayOf(0xFF4CC36B.toInt(), 0xFFE9B949.toInt(), 0xFFE5533F.toInt()), null, Shader.TileMode.CLAMP)
            c.drawRoundRect(tl + 0.8f * u, tt + 0.8f * u, tr - 0.8f * u, tipY - 0.6f * u, 1.4f * u, 1.4f * u, p)
            p.shader = null
        }
        // notches every quarter
        stroke(0x30FFFFFF, max(1f, 0.2f * u))
        for (k in 1..4) {
            val y = tt + 1.2f * u + travel * k / 4f
            c.drawLine(tl + 0.6f * u, y, tl + 1.8f * u, y, p)
            c.drawLine(tr - 1.8f * u, y, tr - 0.6f * u, y, p)
        }
        // the red notch is 120%: past the last white one the shot gets harder but less accurate
        stroke(0xA0E5533F.toInt(), max(1f, 0.3f * u))
        val yMax = tt + 1.2f * u + travel * MAX_POWER
        c.drawLine(tl + 0.6f * u, yMax, tl + 2.4f * u, yMax, p)
        c.drawLine(tr - 2.4f * u, yMax, tr - 0.6f * u, yMax, p)
        val active = human && (phase == Phase.AIM || phase == Phase.STRIKE)
        CueArt.draw(c, shooterCue, cx, tipY, (PI / 2).toFloat(), (tb - tt) * 1.05f, if (active || aiTurn) 255 else 140, 1.02f)
        c.restore()
        // the lag is played by feel: no number to read the speed off
        if (lag < 0) txt(c, "${(power * 100).roundToInt()}", r.centerX(), r.bottom - 5f * u, 3.2f * u, if (power > 0.7f) Pal.RED else Pal.TEXT, Paint.Align.CENTER)
        txt(c, if (power > 1f) "WILD" else "POWER", r.centerX(), r.bottom - 2.2f * u, 1.7f * u, if (power > 1f) Pal.RED else Pal.DIM, Paint.Align.CENTER)
    }

    private fun drawWheel(c: Canvas, human: Boolean) {
        val r = wheelRect
        if (pullGlow > 0f && !spinOpen) {
            val g = pullGlow * (0.85f + 0.15f * sin(clock * 2.6f))
            for (k in GLOW_N downTo 1) {
                stroke(Pal.alpha(Pal.GOLD, (g * 26f * (1f - (k - 1f) / GLOW_N)).toInt()), k * 0.42f * u)
                c.drawRoundRect(r.left, r.top, r.right, r.bottom, 3f * u, 3f * u, p)
            }
        }
        panel(c, r.left, r.top, r.right, r.bottom, 3f * u)
        c.save()
        c.clipRect(r.left, r.top + 2f * u, r.right, r.bottom - 5.5f * u)
        val step = 2.4f * u
        var y = r.top + ((wheelOff % step) + step) % step
        stroke(if (human && phase == Phase.AIM || aiWheel) 0xFF5E7568.toInt() else Pal.LINE, 0.45f * u)
        p.strokeCap = Paint.Cap.ROUND
        while (y < r.bottom) {
            val k = abs((y - r.centerY()) / (r.height() / 2))
            val half = (r.width() / 2 - 1.8f * u) * (1f - 0.35f * k * k)
            c.drawLine(r.centerX() - half, y, r.centerX() + half, y, p)
            y += step
        }
        c.restore()
        txt(c, "FINE AIM", r.centerX(), r.bottom - 2.8f * u, 1.7f * u, Pal.DIM, Paint.Align.CENTER)
    }

    /** Potted balls roll into the rack and stack up from the bottom, first potted lowest. */
    private fun drawTray(c: Canvas, sk: BallSkin) {
        val t = trayRect
        panel(c, t.left, t.top, t.right, t.bottom, 3.3f * u, 0xFF0C1411.toInt())
        val tr = min(2.5f * u, (t.height() - 3.4f * u) / 30f)
        val scale = tr / (sk.size / 2f - 1f)
        val cx = t.centerX()
        for (k in tray.indices) {
            val b = world.balls[tray[k]]
            val age = world.time - b.potTime - POT_ANIM
            if (age < 0f) continue
            val target = t.bottom - 1.7f * u - tr - k * 2f * tr
            val y = min(target, t.top + u + tr + age * 110f * u)
            sk.draw(c, b, cx, y, scale)
        }
        if (tray.isEmpty()) {
            txt(c, "POTTED", cx, t.bottom - 2.8f * u, 1.5f * u, Pal.DIM, Paint.Align.CENTER)
        }
    }

    private fun drawSpinPicker(c: Canvas) {
        val l = colL()
        val rt = colR()
        val w = rt - l
        panel(c, l, 13.5f * u, rt, 98.5f * u, 2.4f * u, 0xFF14201B.toInt())
        val cx = spinCx()
        val cy = spinCy()
        val br = spinR()
        txt(c, "SPIN", cx, 17.2f * u, 3.4f * u, Pal.GOLD, Paint.Align.CENTER)
        p.style = Paint.Style.FILL
        p.shader = RadialGradient(cx - br * 0.3f, cy - br * 0.35f, br * 1.5f, intArrayOf(Color.WHITE, 0xFFE9E3D2.toInt(), 0xFF8F8A7C.toInt()), floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
        c.drawCircle(cx, cy, br, p)
        p.shader = null
        val lim = spinLimit()
        stroke(0x50000000, 0.3f * u)
        c.drawCircle(cx, cy, lim, p)
        c.drawLine(cx - lim, cy, cx + lim, cy, p)
        c.drawLine(cx, cy - lim, cx, cy + lim, p)
        fill(Pal.RED)
        c.drawCircle(cx + spinX * lim, cy - spinY * lim, br * 0.13f, p)

        // side view: touch the cue and drag it up to raise it
        val bx = elevBallX()
        val by = elevBallY()
        val sr = 3.2f * u
        val len = elevLen()
        val deg = Math.toDegrees(elev.toDouble()).roundToInt()
        val jump = elev > Phys.JUMP_ELEV
        val ty = cy + br + 5f * u
        txt(c, "CUE ANGLE  $deg°", cx, ty, 3f * u, Pal.GOLD, Paint.Align.CENTER, maxW = w - 3f * u)
        txt(c, if (jump) "JUMP when hit firmly" else if (elev > 0f) "Side spin curves the ball" else "Drag the cue up to raise it", cx, ty + 4f * u, 2.2f * u, if (jump) Pal.RED else Pal.DIM, Paint.Align.CENTER, false, w - 3f * u)
        fill(0xFF0C1411.toInt())
        c.drawRoundRect(l + 1.5f * u, by + sr, rt - 1.5f * u, by + sr + 1f * u, 0.5f * u, 0.5f * u, p)
        stroke(0x30FFFFFF, 0.3f * u)
        p.pathEffect = android.graphics.DashPathEffect(floatArrayOf(1.2f * u, 1.6f * u), 0f)
        c.drawArc(bx - len, by - len, bx + len, by + len, -Math.toDegrees(MAX_ELEV.toDouble()).toFloat(), Math.toDegrees(MAX_ELEV.toDouble()).toFloat(), false, p)
        p.pathEffect = null
        fill(Pal.IVORY)
        c.drawCircle(bx, by, sr, p)
        val tipX = bx + cos(elev) * (sr + 0.5f * u)
        val tipY = by - sin(elev) * (sr + 0.5f * u)
        CueArt.draw(c, woodCue, tipX, tipY, -elev, len - sr, 255, 1.4f)
        // grip handle at the butt
        val hx = bx + cos(elev) * len
        val hy = by - sin(elev) * len
        fill(if (touchMode == T_ELEV) Pal.GOLD else Pal.TEXT)
        c.drawCircle(hx, hy, 2.2f * u, p)
        stroke(0x80000000.toInt(), 0.4f * u)
        c.drawCircle(hx, hy, 2.2f * u, p)
        txt(c, "Tap the table to close", cx, 96.3f * u, 2f * u, Pal.DIM, Paint.Align.CENTER, false, w - 3f * u)
    }

    /** One of a player's specialities, drawn as a small glyph of radius [s] centred on ([x], [y]). */
    private fun drawPerk(c: Canvas, perk: Int, x: Float, y: Float, s: Float, color: Int) {
        val w = max(1.5f, s * 0.26f)
        iconPath.rewind()
        when (perk) {
            AiProfile.PERK_BANK -> { // a ball's path coming off a cushion
                stroke(color, w)
                c.drawLine(x - s, y + s * 0.85f, x + s, y + s * 0.85f, p)
                iconPath.moveTo(x - s * 0.9f, y - s * 0.8f)
                iconPath.lineTo(x, y + s * 0.7f)
                iconPath.lineTo(x + s * 0.9f, y - s * 0.8f)
                c.drawPath(iconPath, p)
            }
            AiProfile.PERK_COMBO -> { // three balls in a line
                fill(color)
                for (k in -1..1) c.drawCircle(x + k * s * 0.72f, y - k * s * 0.3f, s * 0.36f, p)
            }
            AiProfile.PERK_POWER -> { // lightning bolt
                fill(color)
                iconPath.moveTo(x + s * 0.25f, y - s)
                iconPath.lineTo(x - s * 0.65f, y + s * 0.15f)
                iconPath.lineTo(x - s * 0.05f, y + s * 0.15f)
                iconPath.lineTo(x - s * 0.25f, y + s)
                iconPath.lineTo(x + s * 0.65f, y - s * 0.2f)
                iconPath.lineTo(x + s * 0.05f, y - s * 0.2f)
                iconPath.close()
                c.drawPath(iconPath, p)
            }
            AiProfile.PERK_SAFE -> { // shield
                stroke(color, w)
                iconPath.moveTo(x - s * 0.8f, y - s * 0.85f)
                iconPath.lineTo(x + s * 0.8f, y - s * 0.85f)
                iconPath.lineTo(x + s * 0.8f, y + s * 0.1f)
                iconPath.lineTo(x, y + s)
                iconPath.lineTo(x - s * 0.8f, y + s * 0.1f)
                iconPath.close()
                c.drawPath(iconPath, p)
            }
            AiProfile.PERK_SHARP -> { // crosshair
                stroke(color, w)
                c.drawCircle(x, y, s * 0.7f, p)
                c.drawLine(x - s, y, x - s * 0.3f, y, p)
                c.drawLine(x + s * 0.3f, y, x + s, y, p)
                c.drawLine(x, y - s, x, y - s * 0.3f, p)
                c.drawLine(x, y + s * 0.3f, x, y + s, p)
            }
            AiProfile.PERK_CURVE -> { // a path bending round a ball
                fill(color)
                c.drawCircle(x, y + s * 0.1f, s * 0.3f, p)
                stroke(color, w)
                iconPath.moveTo(x - s * 0.9f, y + s * 0.8f)
                iconPath.quadTo(x - s * 0.1f, y - s * 1.5f, x + s * 0.9f, y + s * 0.6f)
                c.drawPath(iconPath, p)
            }
            else -> { // quick: two chevrons
                stroke(color, w)
                for (k in 0..1) {
                    val x0 = x - s * 0.8f + k * s * 0.85f
                    iconPath.moveTo(x0, y - s * 0.8f)
                    iconPath.lineTo(x0 + s * 0.75f, y)
                    iconPath.lineTo(x0, y + s * 0.8f)
                }
                c.drawPath(iconPath, p)
            }
        }
    }

    /** A player's perk icons in a row from ([x], [y]); with [labels] each is followed by its name. Returns the row's width. */
    private fun drawPerks(c: Canvas, o: AiProfile, x: Float, y: Float, s: Float, labels: Boolean, maxW: Float): Float {
        var cx = x
        val m = o.perks
        for (k in AiProfile.PERK_NAMES.indices) {
            if (m and (1 shl k) == 0) continue
            val name = AiProfile.PERK_NAMES[k]
            tp.typeface = Pal.regular
            tp.textSize = s * 1.75f
            val need = s * 2.6f + if (labels) tp.measureText(name) + s * 2.2f else 0f
            if (cx + need - x > maxW) break
            drawPerk(c, 1 shl k, cx + s, y, s, Pal.GOLD)
            cx += s * 2.6f
            if (labels) {
                txt(c, name, cx, y, s * 1.75f, Pal.TEXT, Paint.Align.LEFT, false)
                cx += tp.measureText(name) + s * 2.2f
            } else cx += s * 0.5f
        }
        return cx - x
    }

    private companion object {
        /** Gap between the perk chips of the player editor, in units. */
        const val PERK_GAP = 1.2f
        const val K_NORMAL = 0
        const val K_PRIMARY = 1
        const val K_SWATCH = 2
        const val K_PIP = 3
        const val K_GHOST = 4
        const val K_CHIP = 5
        const val K_LIST = 6
        const val T_BTN = 1
        const val T_AIM = 2
        const val T_POWER = 3
        const val T_WHEEL = 4
        const val LOOK_NEW = 2
        const val BUZZ_TICK = 0
        const val BUZZ_SHOT = 1
        const val BUZZ_TURN = 2
        const val T_CUE = 5
        const val T_SPIN = 6
        const val T_ELEV = 7
        const val T_CLOTH = 8
        /** Height of one settings row, in units. */
        const val SET_PITCH = 8.5f
        const val MAX_ELEV = 0.87f
        const val MAKER_NAME = "Sadik Hasan"
        const val MAKER_GITHUB = "https://github.com/sadikhasan1"
        const val MAKER_LINKEDIN = "https://www.linkedin.com/in/sadik-hasan/"
        const val MAKER_SITE = "https://sadikhasan.com"
        const val MAX_SAVED = 20
        /**
         * Thickness of the cue on the table, set to a real cue's proportions against the ball: a 13 mm tip
         * and a 30 mm butt beside a 57 mm ball, so the tip is a little under a quarter of the ball's width
         * and the butt a little over half. It stays the same as the cue is raised.
         */
        const val TABLE_CUE = 0.85f
        /** Seconds a replay shows the aim before the shot is played. */
        const val RP_AIM = 2.2f
        /** The power bar goes past 100%, at a cost in accuracy. */
        const val MAX_POWER = 1.2f
        /** The most an over-hit can stray off line, in radians (about 1.4 degrees). */
        const val WILD_MAX = 0.024f
        const val LAG_SWING = 4.6f
        /** How many speeds, soft to full, are traced to build the raised-cue beam. */
        const val FAN_N = 11
        /** Points each beam path is evened out to, and in-between strips drawn per pair of paths. */
        const val FAN_PTS = 48
        const val FAN_SUB = 5
        /** Layers in the glow round a raised-cue guide line. */
        const val GLOW_N = 9
        const val STRIKE_TIME = 0.09f
        const val OUT_HOLD = 0.5f
        const val LONG_PRESS = 1000L
        /** How long before the ball drops the applause starts. */
        const val CLAP_LEAD = 0.25f
        const val OUT_PULL = 0.8f
        const val POT_ANIM = 0.22f
        val TIMERS = intArrayOf(0, 20, 30, 45)
    }
}
