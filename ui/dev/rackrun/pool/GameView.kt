package dev.rackrun.pool

import android.app.Activity
import android.app.AlertDialog
import android.content.pm.ActivityInfo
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
import android.view.Surface
import android.view.View
import android.view.WindowInsets
import android.widget.EditText
import dev.rackrun.pool.core.BEHIND_BALL
import dev.rackrun.pool.core.Ai
import dev.rackrun.pool.core.AiJob
import dev.rackrun.pool.core.AiProfile
import dev.rackrun.pool.core.AiShot
import dev.rackrun.pool.core.BALLS
import dev.rackrun.pool.core.putAway
import dev.rackrun.pool.core.Ball
import dev.rackrun.pool.core.CueConfig
import dev.rackrun.pool.core.Drill
import dev.rackrun.pool.core.Drills
import dev.rackrun.pool.core.Link
import dev.rackrun.pool.core.Net
import dev.rackrun.pool.core.Tournament
import dev.rackrun.pool.core.EightBall
import dev.rackrun.pool.core.Face
import dev.rackrun.pool.core.Game
import dev.rackrun.pool.core.Group
import dev.rackrun.pool.core.Mode
import dev.rackrun.pool.core.Outcome
import dev.rackrun.pool.core.Phys
import dev.rackrun.pool.core.PlayerSpec
import dev.rackrun.pool.core.Sound
import dev.rackrun.pool.core.Table
import dev.rackrun.pool.core.Trace
import dev.rackrun.pool.core.World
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
    private enum class Screen { MENU, CUES, SETTINGS, OPPONENTS, PLAYER, LOOK, REPLAYS, CREDITS, GAME, DRILLS, NEARBY, TOURNEY, FRIENDS, WATCH, CALL, ONLINE }
    private enum class Phase { AIM, STRIKE, MOVING, AI_THINK, AI_AIM, OVER }

    private class Btn(val r: RectF, val label: String, val kind: Int, val sel: Boolean, val color: Int, val on: () -> Unit, val art: ((Canvas, Boolean) -> Unit)? = null)

    private val store = Store(act)

    /**
     * True when this build carries its owner's own names file (an untracked asset, see the Gradle
     * script), which is applied to the roster here. Such a build is for private use and has no
     * credits screen; the public one has none of this and shows it.
     */
    private val localBuild: Boolean = (localNames(act)?.let { AiProfile.applyNames(it) } ?: 0) > 0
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

        /** Whether [track] marks moved balls in an int (22 balls) rather than a short (16, saves before snooker). */
        var wide = true

        /** Whether the track holds each moving ball's orientation as well (saves from 1.7.2 on). */
        var turns = true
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
    private var rpBuf: DataIn? = null
    private var rpFrames = 0
    private var rpPlay = 0f
    private var rpAuto = false
    /** True while a saved game is being watched from the Replays screen, with its title. */
    private var viewing = false
    private var viewTitle = ""

    private class Saved(val folder: String, val file: String, val title: String)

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
    private val fanPts = Array(FAN_N) { FloatArray(Trace.CAP * 2) }
    private val fanN = IntArray(FAN_N)
    private val fanEven = Array(FAN_N) { FloatArray(FAN_PTS * 2) }
    private val lineEven = FloatArray(FAN_PTS * 2)
    /** Computer against computer: both seats are played by roster profiles and the user only watches. */
    private var watch = false
    /** On the opponents screen: 0 picks the user's opponent, 1 or 2 picks that seat of a watched match. */
    private var oppPick = 0
    private fun seatOpp(seat: Int): Int = tour?.let { t -> if (t.ai[seat] >= 0) t.ai[seat] else t.ai[1 - seat].coerceAtLeast(0) }
        ?: if (!watch) store.opp else if (seat == 0) store.watchA else store.watchB
    private val opponent: AiProfile get() = AiProfile.ROSTER[(if (watch) seatOpp(game.current) else seatOpp(1)).coerceIn(0, AiProfile.ROSTER.size - 1)]
    private val aiCue: CueConfig get() = net?.let { it.cues[game.current.coerceIn(0, 1)] } ?: opponent.cue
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

    /** The shot now running wins the frame: the applause is for that, and starts as the last ball drops. */
    private var clapFrame = false
    private var clapVol = 0.45f
    private var clapPraise = ""
    /** A word of praise for a good shot, which fades out. */
    private var praise = ""
    private var praiseT = 0f
    /** How long the praise, or the notice, was put up for: what is left of it gives its age. */
    private var praiseLen = 0f
    private var bannerLen = 0f
    private var praiseBig = false
    /** How far the cue tip carries on past where the cue ball was, in metres. */
    private var outFollow = 0f
    private var outCue: CueConfig = aiCue
    private var settleT = 0f
    private var paused = false
        set(v) {
            field = v
            if (v) rush = -1
        }

    /** The player whose turn at the table is being fast-forwarded, or -1. It ends with the turn, the frame, a touch or a pause. */
    private var rush = -1
        set(v) {
            field = v
            sfx.hush = v >= 0
        }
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

    /** The ball on, shown beside the clock in snooker. */
    private var onSkin: BallSkin? = null
    private val onIcons = Array(BALLS) { Ball(it) }
    private var onBefore: List<Int> = emptyList()

    /** The small balls of a break, on the snooker name cards. */
    private var potSkin: BallSkin? = null
    private val potIcons = Array(BALLS) { Ball(it) }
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

    /** Player 1's cue as they set it, within the points limit: the one that goes online. */
    private val myCue: CueConfig get() = store.cues[store.cueIdx]
    /** Each player's cue with every stat at 10, when they have asked for that in games on this device. */
    private val maxView = arrayOf(CueConfig.house(), CueConfig.house())
    /**
     * The cue of the player at the table on this device: in a two-player game here, player 2 has their
     * own; and off the internet and Wi-Fi, a player who switched it on plays with every stat at 10.
     */
    private val localCue: CueConfig get() {
        val p = if (net == null && mode == Mode.TWO_PLAYER && game.current == 1) 1 else 0
        val q = store.cues[if (p == 1) store.cueIdx2 else store.cueIdx]
        if (net != null || !store.maxOffline[p]) return q
        return maxView[p].also { m -> m.copyFrom(q); for (s in 0..3) m.setStat(s, 10) }
    }
    /** Whose cue the cue screen shows: 0 player 1, 1 player 2. */
    private var cueFor = 0
    private val editCue: CueConfig get() = store.cues[if (cueFor == 1) store.cueIdx2 else store.cueIdx]
    private val aiTurn: Boolean get() = (mode == Mode.VS_AI && (watch || game.current == 1)) || remoteTurn

    /** In a game with a friend's phone: it is their shot, which comes over the link. */
    private val remoteTurn: Boolean get() = net?.let { game.current != it.seat } ?: false

    /** The shot clock: off in a game between two phones, where each waits for the other. */
    private val shotClock: Int get() = if (net != null) NET_CLOCK else store.timer
    private val shooterCue: CueConfig get() = if (aiTurn) aiCue else localCue

    init {
        Phys.cloth = store.cloth
        isHapticFeedbackEnabled = true
    }

    // ------------------------------------------------------------------ host hooks

    fun onBack(): Boolean {
        if (controls) {
            controls = false
            invalidate()
            return true
        }
        when (screen) {
            Screen.MENU -> return false
            Screen.CREDITS -> screen = Screen.SETTINGS
            Screen.PLAYER -> closeEditor(-1)
            Screen.LOOK -> if (lookSeat == LOOK_NEW) screen = Screen.PLAYER else { store.save(); screen = Screen.SETTINGS }
            Screen.NEARBY -> closeNearby()
            Screen.ONLINE -> closeOnline()
            Screen.TOURNEY -> when {
                tourPick >= 0 -> tourPick = -1
                tourGuest != null -> leaveTourAsGuest()
                else -> { store.save(); screen = Screen.FRIENDS }
            }
            Screen.REPLAYS -> screen = Screen.WATCH
            Screen.CALL -> screen = callFrom
            Screen.OPPONENTS -> { store.save(); screen = if (oppPick > 0) Screen.WATCH else Screen.MENU }
            Screen.CUES, Screen.SETTINGS, Screen.DRILLS, Screen.FRIENDS, Screen.WATCH -> {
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
        // a game against someone on another device never stops itself: they would be left waiting
        if (screen == Screen.GAME && phase != Phase.OVER && net == null) paused = true
        // kept in case the phone closes the app while it is in the background
        if (screen == Screen.GAME) keepForLater()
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
        val rail = TableArt.RAIL
        if (tall) {
            // Snooker: the long table takes the whole height. The pause button sits over the power bar,
            // the players stand in a strip on the right, and the fine aim lies over the right cushion.
            val x0 = il + 13f * u
            val x1 = vw - ir - 21f * u
            val y0 = 1f * u
            val y1 = vh - 1f * u
            sc = min((x1 - x0) / (Table.W + 2 * rail), (y1 - y0) / (Table.H + 2 * rail))
            ox = (x0 + x1) / 2 - Table.W * sc / 2
            oy = (y0 + y1) / 2 - Table.H * sc / 2
            powerRect.set(il + 2.5f * u, 13f * u, il + 10.5f * u, vh - 2f * u)
            // the fine aim takes the place of the name cards, at the far right, while it is in use
            wheelRect.set(stripL(), 13f * u, stripR(), vh - 2f * u)
            trayRect.setEmpty()
            return
        }
        val hud = 13f * u
        val x0 = il + 13f * u
        val x1 = vw - ir - 21.5f * u
        val y0 = hud + 1f * u
        val y1 = vh - 2f * u
        sc = min((x1 - x0) / (Table.W + 2 * rail), (y1 - y0) / (Table.H + 2 * rail))
        ox = (x0 + x1) / 2 - Table.W * sc / 2
        oy = (y0 + y1) / 2 - Table.H * sc / 2
        val top = oy - rail * sc + 3f * u
        val bottom = oy + (Table.H + rail) * sc - 3f * u
        powerRect.set(il + 2.5f * u, top, il + 10.5f * u, bottom)
        wheelRect.set(vw - ir - 10.5f * u, top, vw - ir - 2.5f * u, bottom)
        trayRect.set(wheelRect.left - 8.2f * u, top, wheelRect.left - 1.6f * u, bottom)
    }

    /** Snooker is laid out with the table the full height of the screen and the players down the right. */
    private val tall: Boolean get() = Table.snooker

    /** The players' strip right of the snooker table. */
    private fun stripL(): Float = ox + (Table.W + TableArt.RAIL) * sc + 2f * u
    private fun stripR(): Float = vw - ir - 4.5f * u

    /** The right end of snooker's fine-aim lines, at the edge of the screen. */
    private fun aimEdge(): Float = vw - ir - 0.8f * u

    /** How far snooker's fine aim is drawn out over the name cards, 0 at rest to 1, eased. */
    private var aimOut = 0f

    /** Puts the pool or the snooker table on screen, laying out and redrawing it if it changed. */
    private fun useTable(snooker: Boolean) {
        if (Table.snooker == snooker) return
        Table.use(snooker)
        layoutTable()
        tableBmp?.recycle()
        tableBmp = null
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
        net != null -> net!!.names[i.coerceIn(0, 1)]
        tour != null -> tour!!.names[i.coerceIn(0, 1)]
        mode == Mode.VS_AI && (watch || i == 1) -> oppName(seatOpp(i))
        i == 0 -> store.p1
        else -> store.p2
    }

    private fun oppName(i: Int): String = store.oppNames[i] ?: AiProfile.ROSTER[i].name

    /** Calling the pocket in the match being played, as in [Store.call]. It stays with the match to its end. */
    private var matchCall = 0

    /** The screen the choice of rule was opened from. */
    private var callFrom = Screen.MENU

    /** Begins a new game of [kind] with [start]; 8-ball is played by the rule last chosen. */
    private fun newGame(kind: Int = store.kind, start: () -> Unit) {
        matchCall = if (kind == 0) store.call else 0
        start()
    }

    private fun callText(call: Int) = arrayOf("any pocket", "call the 8", "call every shot")[call.coerceIn(0, 2)]

    /** Starts a new match in the format chosen in settings. */
    private fun startGame(m: Mode) {
        lastByAi = false
        if (mouse && !webPrefs.getBoolean("controlsSeen", false)) {
            controls = true
            webPrefs.edit().putBoolean("controlsSeen", true).apply()
        }
        // a new game of the kind that can be continued replaces the one waiting; practice, a
        // tournament match or a game with a friend's phone leaves it where it is
        turnSave = null
        if (m != Mode.PRACTICE && net == null && tour == null && store.resume != null) { store.resume = null; store.save() }
        matchFormat = if (m == Mode.PRACTICE) 0 else net?.format ?: tour?.format ?: store.format
        frames[0] = 0
        frames[1] = 0
        streakOf = -1
        streak = 0
        matchOver = false
        breaker = net?.breaker ?: rng.nextInt(2) // the coin toss (the host's, in a game between phones)
        if (m == Mode.PRACTICE) sfx.stopIntro() else sfx.roomIntro()
        // with the lag chosen, the table is set up and the players lag before anyone breaks
        lag = if (m != Mode.PRACTICE && net == null && store.breakRule >= 2) 0 else -1
        lagT = 0f
        lagPos[0] = 0f
        lagPos[1] = 0f
        startFrame(m)
    }

    /** The next frame of the same match: the winner breaks, or the break alternates, as set. */
    private fun nextFrame() {
        breaker = if ((net?.breakRule ?: store.breakRule) and 1 != 0 && game.winner >= 0) game.winner else 1 - breaker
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
        lowTold = false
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
        toast(if (lagBoth) "Both roll for the break: down to the far cushion and back" else "${nameOf(seat)} rolls for the break: down to the far cushion and back")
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
        txt(c, "ROLL FOR THE BREAK", ox + Table.W * sc / 2, oy + 5f * u, 3.6f * u, Pal.GOLD, Paint.Align.CENTER)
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
            txt(c, if (win < 0) "Dead level: toss for the break" else "${nameOf(win)} was nearest and breaks", vw / 2, 49.5f * u, 4.4f * u, Pal.GOLD, Paint.Align.CENTER, maxW = w - 6f * u)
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
        rpBuf = sh.track?.let { DataIn(it) }
        rpFrames = 0
        rpPlay = 0f
        acc = 0f
        spinOpen = false
    }

    private fun rpMoving(): Boolean = rpBuf?.hasRemaining() ?: rpWorld.moving()

    private fun qx(v: Float) = (((v + 0.3f) / (Table.W + 0.6f)).coerceIn(0f, 1f) * 65535f).roundToInt()
    private fun qy(v: Float) = (((v + 0.3f) / (Table.H + 0.6f)).coerceIn(0f, 1f) * 65535f).roundToInt()
    private fun qz(v: Float) = (v * 400f).roundToInt().coerceIn(0, 255)
    private fun qq(v: Float) = ((v.coerceIn(-1f, 1f) + 1f) * 32767.5f).roundToInt()
    private fun uq(v: Int) = v / 32767.5f - 1f

    /**
     * Plays the shot once out of sight and writes down, for each sixtieth of a second, the balls that
     * moved (place, height, pocket) and the sounds made. Done in the version that played the shot, so
     * it is exactly what happened.
     */
    private fun buildTrack(sh: Shot): ByteArray {
        val w = World(true)
        for (k in w.balls.indices) w.balls[k].set(sh.before.balls[k])
        w.time = sh.before.time
        val lx = IntArray(BALLS) { qx(w.balls[it].x) }
        val ly = IntArray(BALLS) { qy(w.balls[it].y) }
        val lz = IntArray(BALLS) { qz(w.balls[it].z) }
        val lp = IntArray(BALLS) { if (w.balls[it].potted) w.balls[it].pocket + 1 else 0 }
        val q = FloatArray(4)
        val lq = Array(BALLS) { k -> w.balls[k].quat(q); IntArray(4) { qq(q[it]) } }
        val o = DataOut()
        w.strike(sh.angle, sh.speed, sh.side, sh.top, sh.elev)
        var frame = 0
        while (true) {
            var mask = 0
            for (k in 0 until BALLS) {
                val b = w.balls[k]
                val pk = if (b.potted) b.pocket + 1 else 0
                b.quat(q)
                val turned = (0..3).any { qq(q[it]) != lq[k][it] }
                if (qx(b.x) != lx[k] || qy(b.y) != ly[k] || qz(b.z) != lz[k] || pk != lp[k] || turned) mask = mask or (1 shl k)
            }
            o.writeInt(mask)
            for (k in 0 until BALLS) {
                if (mask and (1 shl k) == 0) continue
                val b = w.balls[k]
                lx[k] = qx(b.x); ly[k] = qy(b.y); lz[k] = qz(b.z)
                lp[k] = if (b.potted) b.pocket + 1 else 0
                o.writeShort(lx[k]); o.writeShort(ly[k]); o.writeByte(lz[k]); o.writeByte(lp[k])
                // the way it lies, so it turns in the replay exactly as it did: skidding, screwing back, spinning
                b.quat(q)
                for (j in 0..3) { lq[k][j] = qq(q[j]); o.writeShort(lq[k][j]) }
            }
            loudest.fill(0f)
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
        return o.toByteArray()
    }

    /** Shows the next recorded frame on the replay table. */
    private fun trackFrame(buf: DataIn) {
        val w = rpWorld
        w.time = shots[replay].before.time + rpFrames / 60f
        val wide = shots[replay].wide
        val turns = shots[replay].turns
        val mask = if (wide) buf.int else buf.short.toInt() and 0xFFFF
        for (k in 0 until (if (wide) BALLS else 16)) {
            if (mask and (1 shl k) == 0) continue
            val b = w.balls[k]
            val nx = (buf.short.toInt() and 0xFFFF) / 65535f * (Table.W + 0.6f) - 0.3f
            val ny = (buf.short.toInt() and 0xFFFF) / 65535f * (Table.H + 0.6f) - 0.3f
            val z = (buf.get().toInt() and 0xFF) / 400f
            val pk = (buf.get().toInt() and 0xFF) - 1
            if (turns) {
                val qw = uq(buf.short.toInt() and 0xFFFF); val qx0 = uq(buf.short.toInt() and 0xFFFF)
                val qy0 = uq(buf.short.toInt() and 0xFFFF); val qz0 = uq(buf.short.toInt() and 0xFFFF)
                b.setQuat(qw, qx0, qy0, qz0)
            } else if (!b.potted && z == 0f && b.z == 0f) {
                // older saves have no orientation: on the cloth the ball turns as if it rolled
                b.rotate(-(ny - b.y) / Table.R, (nx - b.x) / Table.R, 0f)
            }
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
        // how it was struck, beside the table so that nothing covers the cloth; the snooker table has
        // its replay buttons there, so the card sits just inside the right cushion
        if (tall) { drawReplayCardSmall(c, sh); return }
        val rgt = colR()
        val l = colL()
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

    /** Snooker's replay card: at the head of the strip right of the table, above the replay buttons. */
    private fun drawReplayCardSmall(c: Canvas, sh: Shot) {
        val l = stripL()
        val r = stripR()
        val cx = (l + r) / 2
        val mw = r - l - 1.6f * u
        val t = 1f * u
        panel(c, l, t, r, t + RP_CARD * u, 2f * u, 0xF214201B.toInt())
        txt(c, "REPLAY", cx, t + 3f * u, 2.3f * u, Pal.GOLD, Paint.Align.CENTER, maxW = mw)
        txt(c, "shot ${replay + 1} of ${shots.size}", cx, t + 6.6f * u, 2f * u, Pal.TEXT, Paint.Align.CENTER, maxW = mw)
        txt(c, sh.who, cx, t + 9.6f * u, 1.9f * u, Pal.DIM, Paint.Align.CENTER, maxW = mw)
        val br = 3.4f * u
        val by = t + 15f * u
        fill(Pal.IVORY)
        c.drawCircle(cx, by, br, p)
        stroke(0x50000000, 0.25f * u)
        c.drawLine(cx - br, by, cx + br, by, p)
        c.drawLine(cx, by - br, cx, by + br, p)
        fill(Pal.RED)
        c.drawCircle(cx + sh.spinX * br * 0.78f, by - sh.spinY * br * 0.78f, 0.8f * u, p)
        val deg = Math.toDegrees(sh.elev.toDouble()).roundToInt()
        val pct = (sliderOf(sh.power) * 100f).roundToInt()
        txt(c, "Power $pct%", cx, t + 21f * u, 1.9f * u, if (pct > 100) Pal.RED else Pal.TEXT, Paint.Align.CENTER, maxW = mw)
        txt(c, if (rpAuto) "playing all" else if (deg > 0) "cue $deg°" else "level cue", cx, t + 24f * u, 1.8f * u, if (rpAuto) Pal.GOLD else Pal.DIM, Paint.Align.CENTER, maxW = mw)
    }

    /** Saved games live in one folder and individually saved shots in another; each keeps its newest [MAX_SAVED]. */
    private fun replayDir(single: Boolean = false) = if (single) "replays/shots" else "replays"
    private val files = Files(act)

    /** Writes the frame just played to a file. */
    private fun saveGame(title: String) = saveShots(title, shots, false)

    private fun saveShots(title: String, shots: List<Shot>, single: Boolean): Boolean {
        if (shots.isEmpty()) return false
        try {
            val o = DataOut()
            val qs = FloatArray(4)
            run {
                o.writeInt(4)
                o.writeUTF(title)
                o.writeInt(if (Table.snooker) 1 else 0)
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
                        b.quat(qs)
                        for (v in qs) o.writeFloat(v)
                    }
                    // a shot opened from an older save is recorded afresh, with the way each ball lies
                    val tr = (if (sh.turns) sh.track else null) ?: buildTrack(sh).also { sh.track = it; sh.turns = true }
                    o.writeInt(tr.size)
                    o.write(tr)
                }
            }
            if (!files.write(replayDir(single), "${nowMillis()}.rr", o.toByteArray())) return false
            val all = files.list(replayDir(single)).filter { it.endsWith(".rr") }.sortedDescending()
            for (old in all.drop(MAX_SAVED)) files.delete(replayDir(single), old)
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
        val out = ArrayList<Saved>()
        val dir = replayDir(savedTab == 1)
        val all = files.list(dir).filter { it.endsWith(".rr") }.sortedDescending()
        for (f in all.take(MAX_SAVED)) {
            try {
                (files.read(dir, f) ?: continue).let { DataIn(it) }.let { i ->
                    val ver = i.readInt()
                    if (ver !in 1..4) return@let
                    val title = i.readUTF()
                    if (ver >= 3) i.readInt()
                    val n = i.readInt()
                    val time = f.removeSuffix(".rr").toLongOrNull() ?: 0L
                    out += Saved(dir, f, "${dateText(time)}   $title" + if (savedTab == 0) "   ($n shots)" else "")
                }
            } catch (e: Exception) {
            }
        }
        saved = out
    }

    /** Set while a saved game is read: whether it was played on the snooker table. */
    private var snookerSave = false

    /** Opens a saved game and plays it through from the first shot. */
    private fun watchSaved(sv: Saved) {
        val list = ArrayList<Shot>()
        try {
            DataIn(files.read(sv.folder, sv.file) ?: throw IllegalStateException("gone")).let { i ->
                val ver = i.readInt()
                i.readUTF()
                // saves before snooker are pool, with 16 balls
                snookerSave = ver >= 3 && i.readInt() == 1
                useTable(snookerSave)
                val n = i.readInt()
                for (k in 0 until n) {
                    val who = i.readUTF()
                    val v = FloatArray(9) { i.readFloat() }
                    val name = i.readUTF()
                    val q = IntArray(9) { i.readInt() }
                    val w = World(false)
                    w.time = v[8]
                    for (b in w.balls) {
                        if (ver < 3 && b.id >= 16) { putAway(b); continue }
                        b.x = i.readFloat()
                        b.y = i.readFloat()
                        b.potted = i.readBoolean()
                        b.pocket = i.readInt()
                        b.potTime = i.readFloat()
                        if (ver >= 4) b.setQuat(i.readFloat(), i.readFloat(), i.readFloat(), i.readFloat())
                    }
                    val sh = Shot(w, v[0], v[1], v[2], v[3], v[4], who, CueConfig(name, q[0], q[1], q[2], q[3], q[4], q[5], q[6], q[7], q[8]), v[5], v[6], v[7])
                    // saves from before paths were kept have none and are played by the physics
                    if (ver >= 2) sh.track = ByteArray(i.readInt()).also { i.readFully(it) }
                    sh.wide = ver >= 3
                    sh.turns = ver >= 4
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
        if (saved.isEmpty() && savedTab == 0) btn(vw / 2 - 20f * u, 66f * u, 40f * u, 10f * u, "Play a frame", K_PRIMARY) { newGame { watch = false; startGame(Mode.VS_AI) } }
    }

    private fun drawReplays(c: Canvas) {
        drawBackdrop(c)
        txt(c, "REPLAYS", il + 23f * u, 7f * u, 6f * u, Pal.GOLD)
        txt(c, "The newest $MAX_SAVED of each are kept", vw - ir - 3f * u, 7f * u, 2.8f * u, Pal.DIM, Paint.Align.RIGHT, false)
        if (saved.isEmpty()) {
            // an empty list: a card in the middle that says how to fill it
            val cx = vw / 2
            panel(c, cx - 40f * u, 24f * u, cx + 40f * u, (if (savedTab == 0) 82f else 66f) * u, 3f * u)
            stroke(Pal.DIM, 0.5f * u)
            c.drawCircle(cx, 36f * u, 5.5f * u, p)
            val tri = android.graphics.Path()
            tri.moveTo(cx - 1.8f * u, 33f * u); tri.lineTo(cx + 3f * u, 36f * u); tri.lineTo(cx - 1.8f * u, 39f * u); tri.close()
            fill(Pal.DIM)
            c.drawPath(tri, p)
            txt(c, if (savedTab == 0) "No saved games yet" else "No saved shots yet", cx, 48f * u, 4f * u, Pal.TEXT, Paint.Align.CENTER)
            txt(c, if (savedTab == 0) "When a frame ends, press Save game on its result card." else "Open a replay and press Save shot.",
                cx, 55f * u, 2.9f * u, Pal.DIM, Paint.Align.CENTER, false, 74f * u)
        }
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
                buf.skipToEnd()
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
            loudest.fill(0f)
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
        val d = if (m == Mode.PRACTICE) drill else null
        val kind = d?.game ?: Game.values()[(net?.kind ?: tour?.kind ?: store.kind).coerceIn(0, 2)]
        useTable(kind == Game.SNOOKER)
        // against a friend's phone both play on the host's cloth; otherwise this phone's own
        Phys.cloth = net?.cloth ?: store.cloth
        // both phones rack the same way from the host's seed
        world.rack(net?.let { Random(it.seed * 7919L + it.frame++ * 104729L) } ?: rng, kind)
        d?.place(world, rng)
        rackSound(lag < 0 && (d == null || d.fullRack))
        game = (net?.call ?: tour?.call ?: matchCall).let { EightBall(m, it >= 1, kind, it == 2) }
        game.missRule = net?.missRule ?: store.missRule
        game.respotColours = d?.key == "s-rack"
        drillShots = 0
        drillFouls = 0
        drillT = 0f
        drillGoing = false
        // a set position is played from where the cue ball lies; a full rack breaks from behind the line
        if (d != null) game.ballInHand = d.fullRack
        if (m != Mode.PRACTICE) game.current = breaker
        slipDone.fill(false)
        hinted.fill(false)
        giveUp = false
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
            for (i in 1 until BALLS) {
                world.balls[i].potted = true
                world.balls[i].potTime = -100f
            }
            lagTurn(0)
            return
        }
        toast(if (d != null) d.goal + (if (drillTimed) ": the clock starts with your first shot" else "") else if (m == Mode.PRACTICE) "Practice: drag the cue ball anywhere" else {
            // a match with pockets called says so as it starts; it is the only place some players can see it
            val rule = if (game.game == Game.EIGHT && game.callPocket && frames[0] + frames[1] == 0) "  ·  " + callText(if (game.callAll) 2 else 1) else ""
            "${nameOf(game.current)} breaks$rule"
        })
        startTurn()
    }

    // ------------------------------------------------------------------ practice drills

    /** The drill being played in practice, or null for a free table. */
    private var drill: Drill? = null

    /** Whether the drill is against the clock. */
    private var drillTimed = false
    private var drillShots = 0
    private var drillFouls = 0
    private var drillT = 0f

    /** The clock runs from the first shot of a drill. */
    private var drillGoing = false

    /** The last drill's result: total seconds (fouls counted in), and whether it beat the best. */
    private var drillResult = 0f
    private var drillRecord = false

    private fun clockText(t: Float): String {
        val m = (t / 60f).toInt()
        val sec = t - m * 60
        // as "%d:%04.1f": tenths, and the seconds two digits wide
        val tenths = (sec * 10f).roundToInt()
        val s = "${tenths / 10}.${tenths % 10}"
        return "$m:" + s.padStart(4, '0')
    }

    private fun ballName(id: Int): String = when {
        id in 1..15 && game.snooker -> "red"
        id in 1..15 -> id.toString()
        else -> arrayOf("yellow", "green", "brown", "blue", "pink", "black")[(id - 16).coerceIn(0, 5)]
    }

    /**
     * A drill's shot is over. A foul (the cue ball in, nothing hit, or the wrong ball first) puts
     * the balls back where they were for the shot to be tried again; in a timed run it costs
     * [DRILL_FOUL_SECONDS]. Clearing every ball ends the drill.
     */
    private fun endDrillShot(d: Drill) {
        val before = shots.lastOrNull()?.before
        drillShots++
        game.breakShot = false
        game.kitchen = false
        game.ballInHand = false
        letAt = -1f
        clapAt = -1f
        scratchAt = -1f
        val log = world.log
        val want = if (before != null) d.next(before) else -1
        val foul = when {
            world.balls[0].potted -> "Scratch"
            log.firstHit < 0 -> "No ball hit"
            want > 0 && log.firstHit != want -> "The ${ballName(want)} had to be hit first"
            else -> null
        }
        if (foul != null && before != null) {
            drillFouls++
            for (k in world.balls.indices) world.balls[k].set(before.balls[k])
            for (b in world.balls) b.dirty = true
            world.log.reset()
            tray.removeAll { !world.balls[it].potted }
            sfx.crowd(Sfx.SIGH, 0.25f)
            toast("$foul: try that shot again" + if (drillTimed) "  (+${DRILL_FOUL_SECONDS.toInt()} s)" else "")
            startTurn()
            return
        }
        val pots = log.potted.count { it != 0 }
        if (pots > 0) sfx.crowd(Sfx.CLAP, 0.35f)
        // the table cleared, or in 9-ball the 9 down off a fair hit, as in a game
        if ((1 until BALLS).all { world.balls[it].potted } || (d.game == Game.NINE && 9 in log.potted)) {
            phase = Phase.OVER
            drillResult = drillT + DRILL_FOUL_SECONDS * drillFouls
            drillRecord = false
            if (drillTimed) {
                val best = store.drillBest(d.key)
                if (best <= 0f || drillResult < best) {
                    store.setDrillBest(d.key, drillResult)
                    drillRecord = best > 0f
                }
            }
            store.drillCleared(d.key)
            sfx.crowd(Sfx.APPLAUSE, 0.7f)
            return
        }
        startTurn()
    }

    private fun drawDrillDone(c: Canvas, d: Drill) {
        fill(0xB4060A08.toInt())
        c.drawRect(0f, 0f, vw, vh, p)
        panel(c, vw / 2 - 48f * u, 24f * u, vw / 2 + 48f * u, 74f * u, 3f * u)
        txt(c, "CLEARED!", vw / 2, 33f * u, 7.4f * u, Pal.GOLD, Paint.Align.CENTER)
        val what = "$drillShots shot" + (if (drillShots == 1) "" else "s") + (if (drillFouls > 0) ", $drillFouls foul" + (if (drillFouls == 1) "" else "s") else "")
        if (drillTimed) {
            val stars = d.stars(drillResult)
            txt(c, "★".repeat(stars) + "☆".repeat(3 - stars), vw / 2, 42.5f * u, 5f * u, Pal.GOLD, Paint.Align.CENTER, false)
            val best = store.drillBest(d.key)
            txt(c, "${clockText(drillResult)}  ·  $what  ·  par ${clockText(d.par)}", vw / 2, 49f * u, 3.2f * u, Pal.TEXT, Paint.Align.CENTER, false, 88f * u)
            txt(c, if (drillRecord) "A new best!" else "Best ${clockText(best)}", vw / 2, 53.8f * u, 2.6f * u, if (drillRecord) Pal.GOLD else Pal.DIM, Paint.Align.CENTER, false)
        } else {
            txt(c, d.name, vw / 2, 44f * u, 4f * u, Pal.TEXT, Paint.Align.CENTER, false)
            txt(c, what, vw / 2, 50f * u, 3.2f * u, Pal.DIM, Paint.Align.CENTER, false)
        }
    }

    private fun startDrill(d: Drill?) {
        drill = d
        watch = false
        startGame(Mode.PRACTICE)
    }

    private fun drillKind(): Game = Game.values()[store.kind.coerceIn(0, 2)]

    private fun uiDrills() {
        btn(il + 3f * u, 3f * u, 16f * u, 8f * u, "‹ Back") { onBack() }
        for (k in 0..2) {
            btn(il + 62f * u + k * 19f * u, 3f * u, 18f * u, 8f * u, arrayOf("8-Ball", "9-Ball", "Snooker")[k], K_CHIP, store.kind == k) {
                store.kind = k
                store.save()
            }
        }
        btn(vw - ir - 33f * u, 3f * u, 30f * u, 8f * u, if (drillTimed) "Timed: on" else "Timed: off", K_CHIP, drillTimed) { drillTimed = !drillTimed }
        val list = listOf<Drill?>(null) + Drills.of(drillKind())
        drillGrid(list.size, dg)
        val cols = dg[0].toInt()
        val gap = 1.5f * u
        val w = dg[1]
        val h = dg[2]
        for (k in list.indices) {
            val x = il + 3f * u + (k % cols) * (w + gap)
            val y = 14f * u + (k / cols) * (h + gap)
            btn(x, y, w, h, "", K_GHOST) { startDrill(list[k]) }
        }
    }

    private val dg = FloatArray(3)

    /**
     * The practice cards: five across when there are nine or more, otherwise four, so a row is
     * never left with one; out = columns, card width, card height.
     */
    private fun drillGrid(n: Int, out: FloatArray) {
        val cols = if (n >= 9) 5 else 4
        val gap = 1.5f * u
        val w = (vw - il - ir - 6f * u - (cols - 1) * gap) / cols
        val tw = w - 6f * u
        out[0] = cols.toFloat()
        out[1] = w
        // the preview, its name and one line under it; the two rows never run past the bottom margin
        out[2] = min(tw / 2f + 17f * u, (vh - 14f * u - 3f * u - gap) / 2f)
    }

    private fun drawDrills(c: Canvas) {
        drawBackdrop(c)
        txt(c, "PRACTICE", il + 23f * u, 7f * u, 6f * u, Pal.GOLD)
        val kind = drillKind()
        val snookerBefore = Table.snooker
        // the little tables are drawn to the right shape, which needs the game's table for a moment
        Table.use(kind == Game.SNOOKER)
        val list = listOf<Drill?>(null) + Drills.of(kind)
        drillGrid(list.size, dg)
        val cols = dg[0].toInt()
        val gap = 1.5f * u
        val w = dg[1]
        val h = dg[2]
        val rail = 1f * u
        val tw = w - 4f * u - 2f * rail
        val th = tw / 2f
        for (k in list.indices) {
            val d = list[k]
            val x = il + 3f * u + (k % cols) * (w + gap)
            val y = 14f * u + (k / cols) * (h + gap)
            panel(c, x, y, x + w, y + h, 2f * u)
            val tx = x + 2f * u + rail
            val ty = y + 2f * u + rail
            // a little table: a wooden rail, the cloth, and the six pockets
            fill(0xFF5A3A22.toInt())
            c.drawRoundRect(tx - rail, ty - rail, tx + tw + rail, ty + th + rail, 1.2f * u, 1.2f * u, p)
            fill(Pal.shade(Pal.cloth(store.felt), 0.9f))
            c.drawRect(tx, ty, tx + tw, ty + th, p)
            fill(0xFF0A0A0A.toInt())
            for (px in 0..2) for (py in 0..1) c.drawCircle(tx + px * tw / 2f, ty + py * th, rail * 0.95f, p)
            val br = max(0.6f * u, Table.R / Table.W * tw * 1.25f)
            if (d == null) {
                // the free table: a cue ball with a ring, for "move it anywhere"
                fill(Pal.IVORY)
                c.drawCircle(tx + tw * 0.4f, ty + th / 2, br * 1.3f, p)
                stroke(Pal.alpha(Pal.TEXT, 140), 0.25f * u)
                c.drawCircle(tx + tw * 0.4f, ty + th / 2, br * 3.2f, p)
            } else if (d.fullRack) {
                // a full rack: the balls in their shape at the foot of the table
                val rx = tx + tw * 0.72f
                val step = br * 1.8f
                val rows = if (kind == Game.NINE) intArrayOf(1, 2, 3, 2, 1) else intArrayOf(1, 2, 3, 4, 5)
                var id = 1
                for ((col, n) in rows.withIndex()) for (j in 0 until n) {
                    val bx = rx + col * step * 0.87f
                    val by = ty + th / 2 + (j - (n - 1) / 2f) * step
                    BallSkin.flat(c, p, if (kind == Game.SNOOKER) 1 else id++, bx, by, br)
                }
                fill(Pal.IVORY)
                c.drawCircle(tx + tw * 0.25f, ty + th / 2, br, p)
            } else {
                for ((id, fx, fy) in d.balls) {
                    BallSkin.flat(c, p, id, tx + fx * tw, ty + fy * th, br)
                    if (id == 8 || id == 21) { stroke(0x70FFFFFF, max(1f, 0.15f * u)); c.drawCircle(tx + fx * tw, ty + fy * th, br, p) }
                }
                fill(Pal.IVORY)
                c.drawCircle(tx + d.cueX * tw, ty + d.cueY * th, br, p)
            }
            val ny = ty + th + rail + 4.4f * u
            txt(c, d?.name ?: "Free table", x + 2f * u, ny, 3.3f * u, Pal.TEXT, Paint.Align.LEFT, true, w - 4f * u)
            val sub = when {
                d == null -> "No rules: drag the cue ball anywhere"
                drillTimed -> {
                    val best = store.drillBest(d.key)
                    if (best > 0f) "${"★".repeat(d.stars(best))}  best ${clockText(best)}  ·  par ${clockText(d.par)}" else "par ${clockText(d.par)}"
                }
                else -> d.goal + if (store.drillClears(d.key) > 0) "  ✓" else ""
            }
            txt(c, sub, x + 2f * u, ny + 4.4f * u, 2.6f * u, Pal.DIM, Paint.Align.LEFT, false, w - 4f * u)
        }
        Table.use(snookerBefore)
    }

    // ------------------------------------------------------------------ a friend's phone

    /** A game against a friend's phone: the link, which seat is this phone's, and what each player brought. */
    private class NetGame(val link: Link, val host: Boolean, val random: Boolean = false) {
        val seat = if (host) 0 else 1
        val names = arrayOf("", "")
        val faces = arrayOf("1b100", "1b100")
        val bgs = intArrayOf(0, 0)
        val cues = arrayOf(CueConfig.house(), CueConfig.house())
        var heard = false
        var kind = 0
        var format = 0
        var seed = 0
        var frame = 0
        var breaker = 0
        /** Calling the pocket, as in [Store.call]. */
        var call = 0
        var missRule = false
        var breakRule = 0
        /** The host's table speed: both phones play on it, whatever their own setting. */
        var cloth = 0f
        /** Shots and tables that came in before this phone was ready for them, oldest first. */
        val shotQueue = ArrayDeque<Net.Shot>()
        val stateQueue = ArrayDeque<List<String>>()
        var waiting = false
        var aimSent = 0L
        /** The friend's aim has come in this turn, so their cue can be shown where they hold it. */
        var aimHeard = false
        /** Where the friend's cue is, by their latest word; the cue shown here glides to it. */
        var aimA = 0f
        var aimP = 0f
        var aimX = 0f
        var aimY = 0f
        var aimLast = ""
        /** Set when nobody else was waiting for a random game: the opponent is played here. */
        var stand: Stand? = null
        /** The other side's clock ran out before their turn began here: where their cue ball was. */
        var outQueued: Pair<Float, Float>? = null
        /** After a match: this side asked for another, the other side did, or the other side said no. */
        var asked = false
        var askedBy = false
        var declined = false
    }

    /**
     * The other player of a random game when nobody else was waiting: a computer player behind a
     * made-up name, playing at a person's pace. It speaks over a link like anyone online, through [say].
     */
    private class Stand(val prof: AiProfile, val cue: CueConfig, val say: (String) -> Unit) {
        var token = 0
        var plan: AiShot? = null
        var t = 0f
        var thinkFor = 0f
        var from = 0f
        var look = 0f
        var lastAim = 0f
        var sent = false
        /** After a match: when they act on it, and whether they ask for another themselves. */
        var overAt = -1f
        var overAsk = false
    }

    private var net: NetGame? = null
    private var nearby: Nearby? = null

    /** On the nearby screen: 0 Wi-Fi, 1 Bluetooth; and what is going on: 0 choosing, 1 hosting, 2 joining. */
    private var nbWay = 0
    private var nbState = 0
    private var nbFound: List<Nearby.Found> = emptyList()
    private var nbStatus = ""

    private fun openNearby() {
        if (nearby == null) nearby = Nearby(act).also { nb ->
            nb.onFound = { l -> post { nbFound = l; invalidate() } }
            nb.onError = { e -> post { nbStatus = e; nbState = 0; invalidate() } }
            nb.onConnected = { l -> post { connected(l, true) } }
        }
        nbState = 0
        nbFound = emptyList()
        nbStatus = ""
        screen = Screen.NEARBY
    }

    private fun closeNearby() {
        nearby?.stop()
        nbState = 0
        screen = Screen.FRIENDS
    }

    private fun me(): Net.Hello = Net.Hello(store.netName, store.faces[0], store.faceBg[0], myCue)

    /** A link is up: say who we are; the host then sets the game going once it knows who joined. */
    private fun connected(l: Link, host: Boolean, random: Boolean = false) {
        nearby?.stop()
        net?.link?.close()
        val n = NetGame(l, host, random)
        net = n
        val mine = me()
        n.names[n.seat] = mine.name
        n.faces[n.seat] = mine.face
        n.bgs[n.seat] = mine.bg
        n.cues[n.seat] = mine.cue
        l.onLine = { line -> post { if (net === n) onNet(n, line) } }
        l.onClose = { post { if (net === n) netGone("The connection to your friend's phone was lost") } }
        l.send(Net.hello(mine))
        nbStatus = "Connected. Setting up the game…"
        invalidate()
    }

    /** The friend's phone speaks another version of the game over the link: say so plainly, in a pop-up. */
    private fun versionMismatch(n: NetGame, theirs: Int, name: String) {
        net = null
        n.link.close()
        nearby?.stop()
        nbState = 0
        nbStatus = ""
        if (screen == Screen.GAME) leaveGame()
        screen = Screen.NEARBY
        val mine = appVersion(act)
        val who = name.trim().take(20).ifBlank { "Your friend" }
        val which = if (theirs < Net.VERSION) "an older" else "a newer"
        AlertDialog.Builder(act)
            .setTitle("Versions don't match")
            .setMessage(
                "$who is playing on $which version of Moonrack than this phone" +
                    (if (mine != null) ", which has $mine" else "") + ".\n\n" +
                    "Shots are worked out on both phones, so the two must run the same version. " +
                    "Install the same version on both phones, then connect again.",
            )
            .setPositiveButton("OK", null)
            .show()
        invalidate()
    }

    private fun netGone(why: String) {
        val n = net ?: return
        net = null
        n.link.close()
        if (screen == Screen.GAME) leaveGame()
        screen = Screen.MENU
        toast(why)
    }

    private fun remoteShot(s: Net.Shot) = AiShot(s.angle, s.speedFrac, s.side, s.top, s.place, s.cueX, s.cueY, s.pocket, s.elev)

    private fun onNet(n: NetGame, line: String) {
        val p = line.split("\t")
        when (p[0]) {
            "HI" -> {
                if (p.size < 6) return
                val theirs = p[1].toIntOrNull() ?: 0
                if (theirs != Net.VERSION) { versionMismatch(n, theirs, p[2]); return }
                val o = 1 - n.seat
                n.names[o] = p[2].ifBlank { "Friend" }.take(20)
                n.faces[o] = Face.valid(p[3], "1b100")
                n.bgs[o] = p[4].toIntOrNull() ?: CueConfig.COLORS[3]
                // every cue keeps to the points limit, whatever the other side sends
                n.cues[o] = (CueConfig.decode(p[5]) ?: CueConfig.house()).fitBudget()
                // two players with the same name are told apart
                if (n.names[o] == n.names[n.seat]) n.names[o] = n.names[o] + " (2)"
                n.heard = true
                if (n.host) {
                    n.kind = store.kind; n.format = store.format; n.seed = rng.nextInt(1_000_000)
                    n.breaker = rng.nextInt(2); n.call = matchCall; n.missRule = store.missRule; n.breakRule = store.breakRule and 1; n.cloth = store.cloth
                    // a random game online is always the same: one frame of 8-ball, any pocket
                    if (n.random) { n.kind = 0; n.format = 0; n.call = 0; n.missRule = false; n.breakRule = 0; n.cloth = 0f }
                    n.link.send(Net.go(Net.Go(n.kind, n.format, n.seed, n.breaker, n.call, n.breakRule, n.cloth, n.missRule)))
                    startNetGame(n)
                }
            }
            "GO" -> {
                if (n.host || p.size < 8) return
                n.kind = p[1].toInt(); n.format = p[2].toInt(); n.seed = p[3].toInt(); n.breaker = p[4].toInt()
                n.call = p[5].toInt().coerceIn(0, 2); n.breakRule = p[6].toInt(); n.cloth = Net.pf(p[7]).coerceIn(-1f, 1f)
                n.missRule = p.getOrNull(8) == "1"
                startNetGame(n)
            }
            "AIM" -> if (remoteTurn && phase == Phase.AI_THINK && aiShot == null && p.size >= 5) {
                n.aimA = Net.pf(p[1]); n.aimP = Net.pf(p[2]); n.aimX = Net.pf(p[3]); n.aimY = Net.pf(p[4])
                // the first word of a turn puts the cue straight there; later ones it glides to
                if (!n.aimHeard) { angle = n.aimA; power = n.aimP; spinX = n.aimX; spinY = n.aimY }
                n.aimHeard = true
            }
            "SHOT" -> {
                if (p.size < 10) return
                val sh = Net.Shot(Net.pf(p[1]), Net.pf(p[2]), Net.pf(p[3]), Net.pf(p[4]), Net.pf(p[5]), p[6] == "1", Net.pf(p[7]), Net.pf(p[8]), p[9].toInt())
                if (remoteTurn && phase == Phase.AI_THINK && aiShot == null && n.shotQueue.isEmpty()) aiShot = remoteShot(sh) else n.shotQueue.addLast(sh)
            }
            "OUT" -> if (p.size >= 3) {
                val at = Net.pf(p[1]) to Net.pf(p[2])
                if (remoteTurn && phase == Phase.AI_THINK && aiShot == null && n.shotQueue.isEmpty()) theirTimeOut(at) else n.outQueued = at
            }
            "PICK" -> if (remoteTurn && phase == Phase.AI_THINK && aiShot == null) choice(p.getOrNull(1)?.toIntOrNull() ?: 0)
            "STATE" -> {
                n.stateQueue.addLast(p)
                if (n.waiting) takeState()
            }
            "TJ" -> if (!n.host) joinTourAsGuest(n, p.getOrNull(1) ?: "Host")
            "NEXT" -> if (!n.host && phase == Phase.OVER) nextFrame()
            "ASK" -> if (phase == Phase.OVER && matchOver) {
                // both asked at once: that is a yes from each
                if (n.asked) { if (n.host) rematch(n) else n.link.send("YES") } else { n.askedBy = true; n.declined = false }
            }
            "YES" -> if (n.host && phase == Phase.OVER && n.asked) rematch(n)
            "NO" -> if (n.asked) { n.asked = false; n.declined = true; toast("${n.names[1 - n.seat]} doesn't want a rematch") }
            "AGAIN" -> if (!n.host) {
                if (p.size > 2) { n.seed = p[1].toInt(); n.breaker = p[2].toInt() }
                n.frame = 0
                n.asked = false; n.askedBy = false; n.declined = false
                startGame(Mode.TWO_PLAYER)
            }
            "BYE" -> netGone("${n.names[1 - n.seat]} has left the game")
        }
    }

    private fun startNetGame(n: NetGame) {
        nbState = 0
        n.asked = false; n.askedBy = false; n.declined = false
        n.frame = 0
        watch = false
        drill = null
        startGame(Mode.TWO_PLAYER)
    }

    /** The friend's table after their shot is in: put it on this phone's table and apply the rules. */
    private fun takeState() {
        val n = net ?: return
        val st = n.stateQueue.removeFirstOrNull() ?: return
        n.waiting = false
        // how far this phone's own run of the shot was from the shooter's: zero when the two agree
        val drift = Net.drift(world, st)
        if (drift > 0) android.util.Log.w("Moonrack", "net: $drift balls ended elsewhere than on the shooter's phone")
        else android.util.Log.i("Moonrack", "net: shot agreed")
        Net.applyState(world, st)
        tray.removeAll { !world.balls[it].potted }
        endShot()
    }

    /** While lining up a shot against a friend's phone, the aim goes over a few times a second. */
    private fun sendAim() {
        val n = net ?: return
        if (remoteTurn || phase != Phase.AIM) return
        val t = android.os.SystemClock.uptimeMillis()
        if (t - n.aimSent < 120) return
        val line = Net.aim(angle, power, spinX, spinY)
        if (line == n.aimLast) return
        n.aimSent = t
        n.aimLast = line
        n.link.send(line)
    }

    /** The two cards of the nearby screen, side by side: out = left x, card width, top, bottom. */
    // Playing online: a friend by a short code, any game; or a random opponent at 8-ball, any pocket.
    private var online: Online? = null
    /** 0 choosing, 1 asking for a code, 2 showing the code, 3 joining with a code, 4 looking for a random opponent. */
    private var onState = 0
    private var onCodeShown = ""
    private var onStatus = ""
    private var onCopied = 0f

    private fun openOnline() {
        if (online == null) online = Online(act).also { o ->
            o.onCode = { c -> post { if (onState == 1) { onCodeShown = c; onState = 2 }; invalidate() } }
            o.onWaiting = { post { invalidate() } }
            o.onPaired = { l, host -> post { val r = onState == 4; onState = 0; onStatus = ""; connected(l, host, r) } }
            o.onError = { e -> post { onState = 0; onStatus = e; invalidate() } }
        }
        onState = 0
        onStatus = ""
        screen = Screen.ONLINE
    }

    private fun closeOnline() {
        online?.stop()
        onState = 0
        screen = Screen.MENU
    }

    private fun uiOnline() {
        btn(il + 3f * u, 3f * u, 16f * u, 8f * u, "‹ Back") { onBack() }
        val o = online ?: return
        nbLayout(nbLay)
        val cw = nbLay[1]
        val pad = 3.5f * u
        val bottom = nbLay[3]
        val gap = 1.5f * u
        // a friend: the host chooses the game, the friend types the code
        run {
            val x = nbLay[0] + pad
            val w = cw - 2f * pad
            if (onState == 0 || onState == 1) {
                val kw = (w - 2f * gap) / 3f
                for (k in 0..2) btn(x + k * (kw + gap), 25f * u, kw, 7f * u, arrayOf("8-Ball", "9-Ball", "Snooker")[k], K_CHIP, store.kind == k) {
                    if (onState == 0 && !simBusy()) { store.kind = k; store.save() }
                }
                val names = listOf("Single", "Best of 3", "Best of 5", "Best of 7", "2 in a row")
                val fw = (w - 4f * gap) / 5f
                for (k in names.indices) btn(x + k * (fw + gap), 34.5f * u, fw, 7f * u, names[k], K_CHIP, store.format == k) {
                    if (onState == 0) { store.format = k; store.save() }
                }
                if (store.kind == 0) ruleButton(x, 44f * u, w) { onState == 0 }
            }
            when (onState) {
                0 -> {
                    btn(x, bottom - pad - 24f * u, w, 11f * u, "Host a game", K_PRIMARY) {
                        if (simBusy()) return@btn
                        onStatus = ""
                        newGame { onState = 1; o.host() }
                    }
                    btn(x, bottom - pad - 11f * u, w, 11f * u, "Have a code?  Join") {
                        if (simBusy()) return@btn
                        prompt("Your friend's code", "", 6, false) { code ->
                            val cd = code.trim().uppercase()
                            if (cd.length < 4) { onStatus = "A code has 4 letters and numbers"; return@prompt }
                            onStatus = ""
                            onState = 3
                            onCodeShown = cd
                            o.join(cd)
                        }
                    }
                }
                2 -> {
                    btn(x + w / 2f + 13f * u, 39f * u, 16f * u, 8f * u, if (onCopied > 0f) "Copied" else "Copy", K_CHIP, onCopied > 0f) {
                        copyText(act, onCodeShown)
                        onCopied = 2f
                    }
                    btn(x, bottom - pad - 11f * u, w, 11f * u, "Stop waiting") { o.stop(); onState = 0 }
                }
                1, 3 -> btn(x, bottom - pad - 11f * u, w, 11f * u, "Cancel") { o.stop(); onState = 0 }
            }
        }
        // a random opponent
        run {
            val x = nbLay[0] + cw + 4f * u + pad
            val w = cw - 2f * pad
            when (onState) {
                0 -> btn(x, bottom - pad - 11f * u, w, 11f * u, "Find an opponent", K_PRIMARY) {
                    if (simBusy()) return@btn
                    onStatus = ""
                    onState = 4
                    onWaitFrom = clock
                    onStandAfter = STAND_AFTER
                    o.random()
                }
                4 -> btn(x, bottom - pad - 11f * u, w, 11f * u, "Stop looking") { o.stop(); onState = 0 }
            }
            // the name others see: changed, or a new one made up, while nothing is going on
            if (onState == 0 && onNameY > 0f) {
                val y = onNameY
                btn(x + w - 33f * u, y + 1f * u, 16f * u, 7f * u, "Change", K_CHIP) { changeNetName() }
                btn(x + w - 16f * u, y + 1f * u, 16f * u, 7f * u, "Shuffle", K_CHIP) { setNetName(NetNames.random(), chosen = false) }
                if (store.netNameSet) toggle(x, y + 11f * u, w, 9f * u, y + 15.5f * u, store.netAsP1, { c ->
                    txt(c, "Player 1 goes by this name too", x, y + 15.5f * u, 2.7f * u, Pal.TEXT, maxW = w - 15f * u)
                }) {
                    store.netAsP1 = !store.netAsP1
                    if (store.netAsP1) store.p1 = store.netName
                    store.save()
                }
            }
        }
    }

    // a ball in hand being moved by a finger: where the finger was and when, how much of its movement goes to
    // the ball, whether it is pressed against a ball or a cushion, and how much the magnifier shows
    private var cueLX = 0f
    private var cueLY = 0f
    private var cueLT = 0L
    private var cueGain = 1f
    private var cueSlide = false
    private var cueWX = 0f
    private var cueWY = 0f
    private var loupeK = 0f

    /** Where the name row of the random card is, from the last drawing; 0 before it was drawn. */
    private var onNameY = 0f

    private fun changeNetName() = prompt("Your name online", store.netName) { setNetName(it, chosen = true) }

    private fun setNetName(name: String, chosen: Boolean) {
        store.netName = name
        if (chosen) store.netNameSet = true
        if (store.netAsP1) store.p1 = name
        store.save()
    }

    private fun drawOnline(c: Canvas) {
        drawBackdrop(c)
        txt(c, "PLAY ONLINE", il + 23f * u, 7f * u, 6f * u, Pal.GOLD)
        nbLayout(nbLay)
        val cw = nbLay[1]
        val top = nbLay[2]
        val bottom = nbLay[3]
        val pad = 3.5f * u
        if (onCopied > 0f) { onCopied -= 1f / 60f; invalidate() }
        if (onState == 4 && clock - onWaitFrom > onStandAfter) post { if (onState == 4) startStandIn() }
        for (k in 0..1) {
            val x = nbLay[0] + k * (cw + 4f * u)
            val idle = (onState in 1..3 && k == 1) || (onState == 4 && k == 0)
            panel(c, x, top, x + cw, bottom, 3f * u, if (idle) Pal.alpha(Pal.PANEL, 120) else Pal.PANEL)
            val tx = x + pad
            val tw = cw - 2f * pad
            txt(c, if (k == 0) "Play a friend" else "Random opponent", tx, top + 6.5f * u, 4.6f * u, if (idle) Pal.DIM else Pal.TEXT)
            if (k == 0) {
                when (onState) {
                    2 -> {
                        txt(c, "Your code. Send it to your friend any way you like.", tx, 26f * u, 2.8f * u, Pal.DIM, Paint.Align.LEFT, false, tw)
                        txt(c, onCodeShown, x + cw / 2f - 4f * u, 43.5f * u, 9f * u, Pal.GOLD, Paint.Align.CENTER)
                        waitDots(c, tx, 56f * u, "Waiting for your friend to join")
                    }
                    1 -> waitDots(c, tx, 58f * u, "Getting a code")
                    3 -> {
                        txt(c, onCodeShown, x + cw / 2f, 30f * u, 7f * u, Pal.GOLD, Paint.Align.CENTER)
                        waitDots(c, tx, 42f * u, "Joining your friend's game")
                    }
                }
            } else {
                txt(c, "8-Ball  ·  any pocket", tx, top + 12.5f * u, 3.2f * u, Pal.GOLD)
                var y = para(c, "Play anyone waiting right now, in the browser or the Android app. Random games are one frame of 8-ball, any pocket. Called pockets, 9-ball and snooker are for playing a friend.", tx, top + 19f * u, 2.7f * u, Pal.DIM, tw)
                humanAvatar(c, 0, tx + 4.2f * u, y + 4.5f * u, 4.2f * u)
                onNameY = y
                // with the buttons beside it while they show
                val nw = if (onState == 0) tw - 46f * u else tw - 12f * u
                txt(c, store.netName, tx + 10.5f * u, y + 3.5f * u, 3.4f * u, Pal.TEXT, maxW = nw)
                txt(c, "Your name online, shown with your portrait", tx + 10.5f * u, y + 7.6f * u, 2.3f * u, Pal.DIM, Paint.Align.LEFT, false, nw)
                if (onState == 4) waitDots(c, tx, y + 16f * u, "Looking for an opponent")
            }
        }
        if (onStatus.isNotEmpty()) txt(c, onStatus, vw / 2f, 10.5f * u, 2.8f * u, Pal.RED, Paint.Align.CENTER, false, vw / 2f - 30f * u)
    }

    /** A line of text with dots that come and go, while something is under way. */
    private fun waitDots(c: Canvas, x: Float, y: Float, text: String) {
        val n = ((clock * 2f).toInt() % 4)
        txt(c, text + ".".repeat(n), x, y, 3f * u, Pal.TEXT, Paint.Align.LEFT, false)
        invalidate()
    }

    private fun nbLayout(out: FloatArray) {
        val g = 4f * u
        out[0] = il + 3f * u
        out[1] = (vw - il - ir - 6f * u - g) / 2f
        out[2] = 14f * u
        out[3] = vh - 3f * u
    }

    private val nbLay = FloatArray(4)

    private fun uiNearby() {
        btn(il + 3f * u, 3f * u, 16f * u, 8f * u, "‹ Back") { onBack() }
        val nb = nearby ?: return
        // the way the phones talk, in the header: it can only change while nothing is going on
        val wx = vw - ir - 3f * u - 2f * 24f * u - 1.5f * u
        btn(wx, 3f * u, 24f * u, 8f * u, "Wi-Fi", K_CHIP, nbWay == 0) { if (nbState == 0) nbWay = 0 }
        btn(wx + 25.5f * u, 3f * u, 24f * u, 8f * u, "Bluetooth", K_CHIP, nbWay == 1) { if (nbState == 0) nbWay = 1 }
        // the name the other phone sees, beside them; tapped to change it
        btn(wx - 45.5f * u, 3f * u, 44f * u, 8f * u, "You: " + store.netName, K_CHIP) { if (nbState == 0) changeNetName() }
        nbLayout(nbLay)
        val cw = nbLay[1]
        val pad = 3.5f * u
        val bottom = nbLay[3]
        val gap = 1.5f * u
        // the host's card: what is played, then the button
        run {
            val x = nbLay[0] + pad
            val w = cw - 2f * pad
            if (nbState != 2) {
                val kw = (w - 2f * gap) / 3f
                for (k in 0..2) btn(x + k * (kw + gap), 37f * u, kw, 7f * u, arrayOf("8-Ball", "9-Ball", "Snooker")[k], K_CHIP, store.kind == k) {
                    if (nbState == 0 && !simBusy()) { store.kind = k; store.save() }
                }
                val names = listOf("Single", "Best of 3", "Best of 5", "Best of 7", "2 in a row")
                val fw = (w - 4f * gap) / 5f
                for (k in names.indices) btn(x + k * (fw + gap), 50.5f * u, fw, 7f * u, names[k], K_CHIP, store.format == k) {
                    if (nbState == 0) { store.format = k; store.save() }
                }
                if (store.kind == 0) ruleButton(x, 64f * u, w) { nbState == 0 }
            }
            when (nbState) {
                0 -> btn(x, bottom - pad - 11f * u, w, 11f * u, "Start hosting", K_PRIMARY) {
                    nbStatus = ""
                    if (nbWay == 1 && !nb.btAllowed()) { nbStatus = "Allow Moonrack to use nearby devices, then tap again"; return@btn }
                    newGame {
                        nbState = 1
                        if (nbWay == 0) nb.hostWifi(store.netName) else nb.hostBt()
                    }
                }
                1 -> btn(x, bottom - pad - 11f * u, w, 11f * u, "Stop waiting") { nb.stop(); nbState = 0; nbStatus = "" }
            }
        }
        // the joining card: the games found, then the button
        run {
            val x = nbLay[0] + cw + 4f * u + pad
            val w = cw - 2f * pad
            if (nbState == 2) {
                val rowH = 8f * u
                val shown = nbFound.take(4)
                for ((k, f) in shown.withIndex()) {
                    btn(x, 31f * u + k * (rowH + gap), w, rowH, f.name + "   ›", K_CHIP) {
                        nbStatus = "Connecting to ${f.name}…"
                        thread(isDaemon = true) {
                            try {
                                val l = f.connect()
                                post { connected(l, false) }
                            } catch (e: Exception) {
                                post { nbStatus = "Could not connect to ${f.name}" + if (nbWay == 1) ": is it hosting a game?" else "" }
                            }
                        }
                    }
                }
                if (nbWay == 0) btn(x, 31f * u + 4 * (rowH + gap), w, rowH, "Type an address…", K_CHIP) {
                    prompt("Address on the Wi-Fi", nb.address()?.substringBeforeLast('.')?.plus(".") ?: "", 21, false) { a ->
                        nbStatus = "Connecting to $a…"
                        thread(isDaemon = true) {
                            try {
                                val l = nb.tcp(a.trim())
                                post { connected(l, false) }
                            } catch (e: Exception) {
                                post { nbStatus = "Nothing answered at $a" }
                            }
                        }
                    }
                }
            }
            when (nbState) {
                0 -> btn(x, bottom - pad - 11f * u, w, 11f * u, "Look for games") {
                    nbStatus = ""
                    if (nbWay == 1 && !nb.btAllowed()) { nbStatus = "Allow Moonrack to use nearby devices, then tap again"; return@btn }
                    nbState = 2
                    if (nbWay == 0) nb.findWifi() else nb.findBt()
                }
                2 -> btn(x, bottom - pad - 11f * u, w, 11f * u, "Stop looking") { nb.stop(); nbState = 0; nbStatus = "" }
            }
        }
    }

    private fun drawNearby(c: Canvas) {
        drawBackdrop(c)
        txt(c, "PLAY NEARBY", il + 23f * u, 7f * u, 6f * u, Pal.GOLD)
        nbLayout(nbLay)
        val cw = nbLay[1]
        val top = nbLay[2]
        val bottom = nbLay[3]
        val pad = 3.5f * u
        for (k in 0..1) {
            val x = nbLay[0] + k * (cw + 4f * u)
            // the side not in use while the other is busy is dimmed
            val idle = (nbState == 1 && k == 1) || (nbState == 2 && k == 0)
            panel(c, x, top, x + cw, bottom, 3f * u, if (idle) Pal.alpha(Pal.PANEL, 120) else Pal.PANEL)
            val tx = x + pad
            val tw = cw - 2f * pad
            txt(c, if (k == 0) "Host a game" else "Join a game", tx, top + 7f * u, 4.6f * u, if (idle) Pal.DIM else Pal.TEXT)
            val help = if (k == 0) when {
                nbState == 1 && nbWay == 0 -> "Waiting for a friend on this Wi-Fi…" + (nearby?.address()?.let { "  This phone: $it" } ?: "")
                nbState == 1 -> "Waiting for a friend over Bluetooth…"
                nbWay == 0 -> "You choose the game. Your friend joins on the same Wi-Fi."
                else -> "You choose the game. Pair the two phones in Bluetooth settings first."
            } else when {
                nbState == 2 && nbWay == 0 -> if (nbFound.isEmpty()) "Looking for games on this Wi-Fi…" else "Games on this Wi-Fi: tap one to join"
                nbState == 2 -> if (nbFound.isEmpty()) "No phones paired with this one" else "Paired phones: tap the one hosting"
                else -> "Play your friend's game, on their table rules and match."
            }
            txt(c, help, tx, top + 13.5f * u, 2.8f * u, if (idle) Pal.DIM else Pal.TEXT, Paint.Align.LEFT, false, tw)
            if (k == 1 && (nbState != 2 || nbFound.isEmpty())) {
                // where the games found will be listed: a faint radar, with a ring going out while it looks
                val rx = x + cw / 2f
                val ry = 46f * u
                stroke(Pal.alpha(Pal.DIM, 110), 0.35f * u)
                for (r in 1..3) c.drawCircle(rx, ry, r * 4.2f * u, p)
                if (nbState == 2) {
                    val f = (clock * 0.6f) % 1f
                    stroke(Pal.alpha(Pal.GOLD, (200 * (1f - f)).toInt()), 0.4f * u)
                    c.drawCircle(rx, ry, f * 13f * u, p)
                }
                fill(Pal.alpha(Pal.DIM, 160))
                c.drawCircle(rx, ry, 1.2f * u, p)
                txt(c, if (nbState == 2) "Looking…" else "Games hosted nearby will appear here", rx, 64f * u, 2.8f * u, Pal.DIM, Paint.Align.CENTER, false, tw)
            }
            if (k == 0 && nbState != 2) {
                txt(c, "GAME", tx, 34.8f * u, 2.8f * u, Pal.DIM)
                txt(c, "MATCH", tx, 48.3f * u, 2.8f * u, Pal.DIM)
                if (store.kind == 0) txt(c, "POCKETS", tx, 61.8f * u, 2.8f * u, Pal.DIM)
                // what the friend will be joining, in one line where the card would be empty
                if (nbStatus.isEmpty()) {
                    val what = arrayOf("8-ball", "9-ball", "Snooker")[store.kind.coerceIn(0, 2)] + "  ·  " + formatName(store.format).lowercase()
                    txt(c, "$what  ·  played on this phone's table speed", x + cw / 2f, (if (store.kind == 0) 78.2f else 71f) * u, 2.8f * u, Pal.DIM, Paint.Align.CENTER, false, tw)
                }
            }
        }
        if (nbStatus.isNotEmpty()) {
            nbLayout(nbLay)
            val k = if (nbState == 2) 1 else 0
            val x = nbLay[0] + k * (nbLay[1] + 4f * u)
            txt(c, nbStatus, x + nbLay[1] / 2f, nbLay[3] - 19f * u, 2.6f * u, Pal.GOLD, Paint.Align.CENTER, false, nbLay[1] - 7f * u)
        }
    }

    // ------------------------------------------------------------------ tournament

    /** A tournament match being played on this phone: who sits where, and where the result goes. */
    private class TourPlay(
        val id: Int, val names: Array<String>, val ai: IntArray, val kind: Int, val format: Int, val call: Int,
        /** Seat 0 is the match's second player: a person always takes seat 0 against a computer. */
        val flip: Boolean,
        /** The host's link, when this phone plays a match sent by another phone. */
        val remote: Link?,
    ) {
        var reported = false
    }

    private class TourPhone(val link: Link) {
        var name = "Friend"
        var match = -1
    }

    private var tourney: Tournament? = Tournament.decode(store.tour)
    private var tour: TourPlay? = null
    private val tourPhones = ArrayList<TourPhone>()
    private var tourNb: Nearby? = null
    private var tourHosting = false
    private var tourPick = -1
    private var tourEndArm = false
    private var simsRunning = 0

    /** The players being put in a new tournament, and its game and match length. */
    private val tourSetup = ArrayList<Tournament.Entrant>()
    private var tourKind = 0
    private var tourFormat = 1

    /** On a friend's phone that joined: the host's link and name, and the bracket as the host last sent it. */
    private var tourGuest: Link? = null
    private var tourHostName = ""
    private var tourLines: List<String> = emptyList()

    private fun simBusy(): Boolean {
        if (simsRunning == 0) return false
        toast("A computer match of the tournament is being played: a moment")
        return true
    }

    private fun openTourney() {
        tourPick = -1
        tourEndArm = false
        if (tourney == null && tourSetup.isEmpty()) {
            tourSetup += Tournament.Entrant(store.p1, -1)
            tourSetup += Tournament.Entrant(store.p2, -1)
            for (k in 0..1) tourSetup += Tournament.Entrant(oppName(k), k)
            tourKind = store.kind
            tourFormat = if (store.format in 1..3) store.format else 1
        }
        screen = Screen.TOURNEY
    }

    private fun saveTour() {
        store.tour = tourney?.encode()
        store.save()
        tourBroadcast()
    }

    private fun tourBroadcast() {
        val t = tourney ?: return
        val line = "TB\t" + t.lines().joinToString("\t") { Net.clean(it) }
        for (ph in tourPhones) ph.link.send(line)
    }

    /** Lets friends' phones on the Wi-Fi join, to have matches sent to them. */
    private fun tourHost(on: Boolean) {
        if (!on) {
            tourNb?.stop()
            tourHosting = false
            return
        }
        val nb = tourNb ?: Nearby(act).also { tourNb = it }
        nb.onConnected = { l -> post { tourJoined(l) } }
        nb.onError = { e -> post { tourHosting = false; toast(e) } }
        nb.hostWifi(store.netName + "'s tournament", many = true)
        tourHosting = true
    }

    private fun tourJoined(l: Link) {
        val ph = TourPhone(l)
        tourPhones += ph
        l.onLine = { line -> post { onTourPhone(ph, line) } }
        l.onClose = { post { tourDropped(ph) } }
        l.send("TJ\t" + Net.clean(store.netName))
        tourBroadcast()
    }

    private fun onTourPhone(ph: TourPhone, line: String) {
        val p = line.split("\t")
        val t = tourney
        when (p[0]) {
            "HI" -> {
                if (p.size < 3) return
                if (p[1].toIntOrNull() != Net.VERSION) {
                    ph.link.send("BYE")
                    toast("A phone with a different Moonrack version tried to join")
                    return
                }
                var nm = p[2].ifBlank { "Friend" }.take(20)
                if (tourPhones.any { it !== ph && it.name == nm }) nm += " (${tourPhones.indexOf(ph) + 1})"
                ph.name = nm
                toast("$nm's phone joined the tournament")
            }
            "TR" -> {
                val id = p.getOrNull(1)?.toIntOrNull() ?: return
                if (t == null || ph.match != id || p.size < 5) return
                ph.match = -1
                val m = t.matches[id]
                t.report(id, p[2] == "1", p[3].toInt(), p[4].toInt())
                toast("On ${ph.name}'s phone: ${t.name(m.winner)} won ${maxOf(m.fa, m.fb)}-${minOf(m.fa, m.fb)}")
                tourDone(t)
                saveTour()
            }
            "TQ" -> {
                val id = p.getOrNull(1)?.toIntOrNull() ?: return
                if (ph.match == id) {
                    ph.match = -1
                    t?.matches?.getOrNull(id)?.let { if (it.winner < 0) it.where = "" }
                    toast("${ph.name}'s phone gave its match back")
                }
            }
            "BYE" -> ph.link.close()
        }
    }

    private fun tourDropped(ph: TourPhone) {
        if (!tourPhones.remove(ph)) return
        if (ph.match >= 0) tourney?.matches?.getOrNull(ph.match)?.let { if (it.winner < 0) it.where = "" }
        toast("${ph.name}'s phone left the tournament")
    }

    private fun tourDone(t: Tournament) {
        if (t.champion >= 0) {
            toast("${t.name(t.champion)} wins the tournament!")
            // a match just won on this phone is being applauded already
            if (screen != Screen.GAME) sfx.crowd(Sfx.APPLAUSE, 0.8f)
        }
    }

    /** Plays match [m] on this phone; [remote] is the host's link when the host sent it. */
    private fun playTourMatch(id: Int, names: Array<String>, ai: IntArray, kind: Int, format: Int, call: Int, remote: Link?) {
        // a person sits in the first seat against a computer
        val flip = ai[0] >= 0 && ai[1] < 0
        val n = if (flip) arrayOf(names[1], names[0]) else names
        val a = if (flip) intArrayOf(ai[1], ai[0]) else ai
        tour = TourPlay(id, n, a, kind, format, call, flip, remote)
        drill = null
        watch = a[0] >= 0 && a[1] >= 0
        startGame(if (a[0] >= 0 || a[1] >= 0) Mode.VS_AI else Mode.TWO_PLAYER)
    }

    private fun reportTour() {
        val tp = tour ?: return
        if (tp.reported || game.winner < 0) return
        tp.reported = true
        // back from seats to the match's own order
        val fa = frames[if (tp.flip) 1 else 0]
        val fb = frames[if (tp.flip) 0 else 1]
        val aWon = (game.winner == 0) != tp.flip
        if (tp.remote != null) {
            tp.remote.send("TR\t${tp.id}\t${if (aWon) 1 else 0}\t$fa\t$fb")
            return
        }
        val t = tourney ?: return
        t.report(tp.id, aWon, fa, fb)
        tourDone(t)
        saveTour()
    }

    private fun simulateTour(t: Tournament, m: Tournament.Match) {
        val a = t.entrants[m.a].ai
        val b = t.entrants[m.b].ai
        m.where = "sim"
        simsRunning++
        // the table the match is played on: the tournament's, while it is worked out
        store.kind = t.kind
        if (Table.snooker != (t.kind == 2)) useTable(t.kind == 2)
        val seed = rng.nextInt()
        thread(isDaemon = true) {
            val f = try {
                Tournament.simulate(Game.values()[t.kind], t.format, AiProfile.ROSTER[a], AiProfile.ROSTER[b], Random(seed), t.call) { tourney !== t }
            } catch (e: Exception) {
                null
            }
            post {
                simsRunning--
                if (tourney === t && f != null && m.winner < 0) {
                    t.report(m.id, f[0] > f[1], f[0], f[1])
                    toast("${t.name(m.winner)} won ${maxOf(f[0], f[1])}-${minOf(f[0], f[1])}")
                    tourDone(t)
                    saveTour()
                } else if (m.winner < 0) m.where = ""
            }
        }
    }

    private fun startTourney() {
        val t = Tournament(tourSetup.toList(), tourKind, tourFormat, rng.nextInt(), matchCall)
        tourney = t
        tourSetup.clear()
        tourPick = -1
        saveTour()
    }

    private fun endTourney() {
        for (ph in tourPhones) { ph.link.send("BYE"); val l = ph.link; postDelayed({ l.close() }, 300) }
        tourPhones.clear()
        tourHost(false)
        tourney = null
        tourPick = -1
        tourEndArm = false
        store.tour = null
        store.save()
        openTourney()
    }

    // ---- on a friend's phone

    private fun joinTourAsGuest(n: NetGame, host: String) {
        net = null
        val l = n.link
        tourGuest = l
        tourHostName = host
        tourLines = emptyList()
        l.onLine = { line -> post { if (tourGuest === l) onTourGuest(l, line) } }
        l.onClose = { post { if (tourGuest === l) tourGuestGone("The tournament's phone is out of reach") } }
        screen = Screen.TOURNEY
    }

    private fun onTourGuest(l: Link, line: String) {
        val p = line.split("\t")
        when (p[0]) {
            "TB" -> tourLines = p.drop(1)
            "TM" -> {
                if (p.size < 8 || tour != null) return
                val id = p[1].toInt()
                playTourMatch(id, arrayOf(p[4], p[6]), intArrayOf(p[5].toInt(), p[7].toInt()), p[2].toInt(), p[3].toInt(), p.getOrNull(8)?.toIntOrNull()?.coerceIn(0, 2) ?: 0, l)
                toast("A match from $tourHostName: ${p[4]} v ${p[6]}")
            }
            "BYE" -> tourGuestGone("$tourHostName ended the tournament")
        }
    }

    private fun tourGuestGone(why: String) {
        val l = tourGuest ?: return
        tourGuest = null
        l.close()
        if (tour?.remote === l) {
            tour = null
            if (screen == Screen.GAME) leaveGame()
        }
        screen = Screen.MENU
        toast(why)
    }

    private fun leaveTourAsGuest() {
        val l = tourGuest ?: return
        l.send("BYE")
        postDelayed({ l.close() }, 300)
        tourGuest = null
        screen = Screen.FRIENDS
    }

    // ---- the screen

    /** The bracket's columns share the width between the margins; the bar along the bottom is always kept free. */
    private fun matchBox(t: Tournament, m: Tournament.Match, out: RectF) {
        val top = 18.5f * u
        val bottom = 82f * u
        val gutter = 6f * u
        val room = vw - il - ir - 6f * u
        // cards no wider than names need, the whole bracket centred between the margins
        val colW = min(60f * u, (room - gutter * (t.rounds - 1)) / t.rounds)
        val left = il + 3f * u + (room - colW * t.rounds - gutter * (t.rounds - 1)) / 2f
        val count = t.size shr (m.round + 1)
        val cy = top + (m.slot + 0.5f) * (bottom - top) / count
        var bh = min(14f * u, (bottom - top) / (t.size / 2) - 2f * u)
        // a bye needs one line only
        if (m.where == "bye") bh = min(bh, 7.5f * u)
        val x = left + m.round * (colW + gutter)
        out.set(x, cy - bh / 2f, x + colW, cy + bh / 2f)
    }

    /** "QF2", "SF1", "F": what a match is called, for the "winner of" placeholders. */
    private fun matchCode(t: Tournament, m: Tournament.Match): String = when (t.rounds - m.round) {
        1 -> "the final"
        2 -> "SF${m.slot + 1}"
        else -> "QF${m.slot + 1}"
    }

    private val tmpBox = RectF()

    private fun barTop() = vh - 14f * u

    private fun uiTourney() {
        btn(il + 3f * u, 3f * u, 16f * u, 8f * u, "‹ Back") { onBack() }
        val right = vw - ir - 3f * u
        if (tourGuest != null) {
            btn(right - 30f * u, 3f * u, 30f * u, 8f * u, "Leave", K_CHIP) { leaveTourAsGuest() }
            return
        }
        val t = tourney
        if (t == null) { uiTourSetup(); return }
        btn(right - 24f * u, 3f * u, 24f * u, 8f * u, if (tourEndArm) "Tap to end" else "End", K_CHIP, tourEndArm) {
            if (tourEndArm) endTourney() else tourEndArm = true
        }
        btn(right - 24f * u - 1.5f * u - 44f * u, 3f * u, 44f * u, 8f * u, if (tourHosting) "Phones can join (${tourPhones.size})" else "Let phones join", K_CHIP, tourHosting) {
            tourHost(!tourHosting)
        }
        for (m in t.matches) if (m.ready && m.where.isEmpty()) {
            matchBox(t, m, tmpBox)
            btn(tmpBox.left, tmpBox.top, tmpBox.width(), tmpBox.height(), "", K_GHOST) { tourPick = if (tourPick == m.id) -1 else m.id; tourEndArm = false }
        }
        // the bar along the bottom: what can be done with the match picked, right-aligned
        val y = barTop() + 1.5f * u
        val h = 8f * u
        val m = t.matches.getOrNull(tourPick)
        var x = right - 1.5f * u
        fun go(label: String, kind: Int, on: () -> Unit) {
            val w = 30f * u
            if (x - w < il + 70f * u) return
            x -= w
            btn(x, y, w, h, label, kind) { tourPick = -1; on() }
            x -= 1.5f * u
        }
        if (m != null && m.ready && m.where.isEmpty()) {
            val bothAi = t.entrants[m.a].ai >= 0 && t.entrants[m.b].ai >= 0
            go(if (bothAi) "Watch here" else "Play here", K_PRIMARY) {
                if (simsRunning > 0 && t.kind != store.kind) { simBusy(); return@go }
                m.where = "here"
                val ea = t.entrants[m.a]
                val eb = t.entrants[m.b]
                playTourMatch(m.id, arrayOf(ea.name, eb.name), intArrayOf(ea.ai, eb.ai), t.kind, t.format, t.call, null)
            }
            if (bothAi) go("Play it out", 0) { simulateTour(t, m) }
            for (ph in tourPhones) if (ph.match < 0) go("On " + ph.name, 0) {
                ph.match = m.id
                m.where = ph.name
                val ea = t.entrants[m.a]
                val eb = t.entrants[m.b]
                ph.link.send(listOf("TM", m.id, t.kind, t.format, Net.clean(ea.name), ea.ai, Net.clean(eb.name), eb.ai, t.call).joinToString("\t"))
                tourBroadcast()
            }
        } else if (t.champion >= 0) go("New tournament", K_PRIMARY) { endTourney() }
    }

    private fun tourRowH() = 7.4f * u
    private fun tourRowY(k: Int) = 18f * u + k * (tourRowH() + 1.4f * u)

    private fun uiTourSetup() {
        val right = vw - ir - 3f * u
        btn(right - 30f * u, 3f * u, 30f * u, 8f * u, "Make the draw", if (tourSetup.size >= 2) K_PRIMARY else K_CHIP) {
            if (tourSetup.size >= 2) newGame(tourKind) { startTourney() } else toast("A tournament needs two players at least")
        }
        val x = il + 3f * u
        val colW = vw / 2f - 2f * u - x
        val rowH = tourRowH()
        val gap = 1.5f * u
        val kindW = 26f * u
        val nameW = colW - kindW - rowH - 2f * gap
        for ((k, e) in tourSetup.withIndex()) {
            val y = tourRowY(k)
            if (e.ai < 0) btn(x, y, nameW, rowH, e.name + "   ✎", K_CHIP) {
                prompt("Player's name", e.name, 16, false) { nm -> tourSetup[k] = Tournament.Entrant(nm.trim().ifEmpty { e.name }, -1) }
            } else btn(x, y, nameW, rowH, e.name + "   ›", K_CHIP) {
                // the next computer player in the roster
                val nx = (e.ai + 1) % AiProfile.ROSTER.size
                tourSetup[k] = Tournament.Entrant(oppName(nx), nx)
            }
            btn(x + nameW + gap, y, kindW, rowH, if (e.ai < 0) "Person" else "Computer", K_CHIP) {
                tourSetup[k] = if (e.ai < 0) Tournament.Entrant(oppName(k % AiProfile.ROSTER.size), k % AiProfile.ROSTER.size)
                else Tournament.Entrant(if (k == 0) store.p1 else if (k == 1) store.p2 else "Player ${k + 1}", -1)
            }
            btn(x + nameW + kindW + 2f * gap, y, rowH, rowH, "×", K_CHIP) { tourSetup.removeAt(k) }
        }
        if (tourSetup.size < 8) {
            val y = tourRowY(tourSetup.size)
            val hw = (colW - gap) / 2f
            btn(x, y, hw, rowH, "+ Person") { tourSetup += Tournament.Entrant("Player ${tourSetup.size + 1}", -1) }
            btn(x + hw + gap, y, hw, rowH, "+ Computer") {
                val used = tourSetup.map { it.ai }.toSet()
                val k = AiProfile.ROSTER.indices.firstOrNull { it !in used } ?: 0
                tourSetup += Tournament.Entrant(oppName(k), k)
            }
        }
        val rx = vw / 2f + 2f * u
        val rw = right - rx
        val kw = (rw - 2f * gap) / 3f
        for (k in 0..2) btn(rx + k * (kw + gap), 18f * u, kw, rowH, arrayOf("8-Ball", "9-Ball", "Snooker")[k], K_CHIP, tourKind == k) { tourKind = k }
        val fw = (rw - 3f * gap) / 4f
        for (f in 0..3) btn(rx + f * (fw + gap), 34f * u, fw, rowH, formatName(f), K_CHIP, tourFormat == f) { tourFormat = f }
        if (tourKind == 0) ruleButton(rx, 50f * u, rw) { true }
    }

    private fun drawTourney(c: Canvas) {
        drawBackdrop(c)
        txt(c, "TOURNAMENT", il + 23f * u, 7f * u, 6f * u, Pal.GOLD)
        val right = vw - ir - 3f * u
        val g = tourGuest
        if (g != null) {
            val x = il + 3f * u
            txt(c, "IN $tourHostName'S TOURNAMENT".uppercase(), x, 16f * u, 2.4f * u, Pal.DIM)
            panel(c, x, 18.5f * u, right, 94f * u, 3f * u)
            txt(c, "Waiting for $tourHostName to send this phone a match. Keep this screen open.", x + 3.5f * u, 24f * u, 3f * u, Pal.TEXT, bold = false, maxW = right - x - 7f * u)
            for ((k, l) in tourLines.take(10).withIndex()) txt(c, l, x + 3.5f * u, 32f * u + k * 6f * u, 3f * u, if (" beat " in l) Pal.DIM else Pal.GOLD, bold = false, maxW = right - x - 7f * u)
            return
        }
        val t = tourney
        if (t == null) {
            val x = il + 3f * u
            txt(c, "PLAYERS  ·  ${tourSetup.size} OF 8", x, 16f * u, 2.4f * u, Pal.DIM)
            val rx = vw / 2f + 2f * u
            txt(c, "GAME", rx, 15.8f * u, 2.8f * u, Pal.DIM)
            txt(c, "MATCHES", rx, 31.8f * u, 2.8f * u, Pal.DIM)
            val rule = tourKind == 0
            if (rule) txt(c, "POCKETS", rx, 47.8f * u, 2.8f * u, Pal.DIM)
            // what the draw will be, in a card filling the rest of the column
            val n = tourSetup.size
            val top = (if (rule) 63.5f else 48f) * u
            // as tall as it needs, and level with the add row once the list reaches past it
            val bottom = max(top + (if (rule) 30.5f else 34f) * u, tourRowY(min(n, 7)) + tourRowH())
            panel(c, rx, top, right, bottom, 3f * u)
            txt(c, "THE DRAW", rx + 3.5f * u, top + 5f * u, 2.4f * u, Pal.DIM)
            val size = if (n <= 2) 2 else if (n <= 4) 4 else 8
            val first = if (size == 2) "a final" else if (size == 4) "semi-finals" else "quarter-finals"
            val summary = if (n < 2) "Add at least two players" else "$n players  ·  starts with $first" + if (size - n > 0) "  ·  ${size - n} bye${if (size - n > 1) "s" else ""}" else ""
            txt(c, summary, rx + 3.5f * u, top + 11.5f * u, 3.6f * u, Pal.TEXT, maxW = right - rx - 7f * u)
            val tw = right - rx - 7f * u
            var yy = top + (if (rule) 18.5f else 19f) * u
            // with the pockets to choose there is room for the more useful of the two
            if (!rule) yy = para(c, "A random draw. Byes are spread across both halves, so nobody gets two.", rx + 3.5f * u, yy, 2.8f * u, Pal.DIM, tw) + 1f * u
            para(c, "Several matches can go on at once: play one here, send one to a friend's phone that joined over Wi-Fi, and let two computer players play theirs out.", rx + 3.5f * u, yy, 2.8f * u, Pal.DIM, tw)
            return
        }
        txt(c, arrayOf("8-ball", "9-ball", "Snooker")[t.kind.coerceIn(0, 2)] + "  ·  " + formatName(t.format).lowercase() + (if (t.kind == 0) "  ·  " + callText(t.call) else ""), il + 62f * u, 7f * u, 3f * u, Pal.DIM, bold = false)
        val box = RectF()
        val nb = RectF()
        for (r in 0 until t.rounds) {
            matchBox(t, t.match(r, 0), box)
            txt(c, t.roundName(r).uppercase(), box.left, 16f * u, 2.4f * u, Pal.DIM)
        }
        // the lines from each match to the one its winner goes on to
        stroke(Pal.LINE, max(1f, 0.3f * u))
        for (m in t.matches) if (m.round + 1 < t.rounds) {
            matchBox(t, m, box)
            matchBox(t, t.match(m.round + 1, m.slot / 2), nb)
            val mx = (box.right + nb.left) / 2f
            c.drawLine(box.right, box.centerY(), mx, box.centerY(), p)
            c.drawLine(mx, box.centerY(), mx, nb.centerY(), p)
            c.drawLine(mx, nb.centerY(), nb.left, nb.centerY(), p)
        }
        for (m in t.matches) {
            matchBox(t, m, box)
            val pick = m.id == tourPick
            val playable = m.ready && m.where.isEmpty()
            panel(c, box.left, box.top, box.right, box.bottom, 1.6f * u, if (pick) Pal.PANEL_HI else Pal.PANEL)
            if (pick) {
                stroke(Pal.GOLD, 0.5f * u)
                c.drawRoundRect(box, 1.6f * u, 1.6f * u, p)
            }
            val fs = min(2.9f * u, box.height() * 0.24f)
            if (m.where == "bye") {
                val fs = 2.9f * u
                txt(c, t.name(m.a), box.left + 2f * u, box.centerY(), fs, Pal.GOLD, maxW = box.width() - 14f * u)
                txt(c, "bye", box.right - 2f * u, box.centerY(), 2.4f * u, Pal.DIM, Paint.Align.RIGHT, false)
                continue
            }
            for (side in 0..1) {
                val e = if (side == 0) m.a else m.b
                val y = box.top + box.height() * (if (side == 0) 0.3f else 0.6f)
                val feeder = if (m.round > 0) t.match(m.round - 1, m.slot * 2 + side) else null
                val nm = when {
                    e >= 0 -> t.name(e) + if (t.entrants[e].ai >= 0) "  ·  cpu" else ""
                    feeder != null -> "Winner of ${matchCode(t, feeder)}"
                    else -> "bye"
                }
                val col = if (m.winner >= 0) (if (m.winner == e) Pal.GOLD else Pal.DIM) else if (e >= 0) Pal.TEXT else Pal.DIM
                txt(c, nm, box.left + 2f * u, y, fs, col, bold = e >= 0, maxW = box.width() - 14f * u)
                if (m.winner >= 0) txt(c, (if (side == 0) m.fa else m.fb).toString(), box.right - 2f * u, y, fs, col, Paint.Align.RIGHT)
            }
            val status = when {
                m.winner >= 0 -> ""
                m.where == "here" -> "playing on this phone"
                m.where == "sim" -> "being played out…"
                m.where.isNotEmpty() -> "on ${m.where}'s phone"
                else -> ""
            }
            val sy = box.top + box.height() * 0.86f
            if (status.isNotEmpty()) txt(c, status, box.left + 2f * u, sy, min(2.4f * u, box.height() * 0.2f), Pal.DIM, bold = false, maxW = box.width() - 4f * u)
            if (playable && !pick) {
                // a small tag says this one can be started
                val tw = 9f * u
                val th = 3.8f * u
                val ty = box.top + box.height() * 0.45f
                fill(Pal.GOLD)
                c.drawRoundRect(box.right - 1.5f * u - tw, ty - th / 2f, box.right - 1.5f * u, ty + th / 2f, th / 2f, th / 2f, p)
                txt(c, "PLAY", box.right - 1.5f * u - tw / 2f, ty, 2.2f * u, 0xFF1B1405.toInt(), Paint.Align.CENTER)
            }
        }
        // the bar along the bottom
        val bt = barTop()
        panel(c, il + 3f * u, bt, right, bt + 11f * u, 2.4f * u)
        val bx = il + 6f * u
        val by = bt + 5.5f * u
        val m = t.matches.getOrNull(tourPick)
        when {
            m != null && m.ready && m.where.isEmpty() ->
                txt(c, "${t.name(m.a)} v ${t.name(m.b)}", bx, by, 3.4f * u, Pal.TEXT, maxW = 60f * u)
            t.champion >= 0 ->
                txt(c, "CHAMPION: " + t.name(t.champion).uppercase(), bx, by, 4.2f * u, Pal.GOLD, maxW = vw - il - ir - 50f * u)
            tourHosting -> {
                val who = if (tourPhones.isEmpty()) "Friends join from Play nearby › Wi-Fi › Join a game" + (tourNb?.address()?.let { "   ·   this phone: $it" } ?: "")
                else "Phones: " + tourPhones.joinToString("   ") { ph -> ph.name + if (ph.match >= 0) " (playing)" else " (free)" }
                txt(c, who, bx, by, 2.8f * u, Pal.DIM, bold = false, maxW = right - bx - 4f * u)
            }
            else -> txt(c, "Tap a match marked PLAY to start it", bx, by, 2.8f * u, Pal.DIM, bold = false)
        }
    }

    private fun leaveGame() {
        keepForLater()
        // a game with a friend's phone ends for both
        net?.let { n -> net = null; n.link.send("BYE"); postDelayed({ n.link.close() }, 300) }
        // practice goes back to the list of drills it was chosen from
        val toDrills = mode == Mode.PRACTICE && !viewing
        // a tournament match goes back to the bracket; one left before the end can be played again
        val toTour = tour != null && !viewing
        tour?.let { t ->
            tour = null
            if (!t.reported) {
                if (t.remote != null) t.remote.send("TQ\t${t.id}") else tourney?.matches?.getOrNull(t.id)?.let { if (it.where == "here") it.where = "" }
            }
            watch = false
        }
        rackT = -1f
        viewing = false
        replay = -1
        rpAuto = false
        sfx.stopIntro()
        aiToken++
        paused = false
        screen = if (toDrills) Screen.DRILLS else if (toTour) Screen.TOURNEY else Screen.MENU
        store.save()
    }

    // ------------------------------------------------------------------ continue a game left unfinished

    /** The game as it stood at the start of the turn being played, ready to be kept. */
    private var turnSave: String? = null

    /** Only a game against the computer, pass and play, or one being watched comes back later. */
    private fun resumable() = screen == Screen.GAME && (mode == Mode.VS_AI || mode == Mode.TWO_PLAYER) &&
        net == null && tour == null && drill == null && lag < 0 && replay < 0 && !viewing

    /**
     * The game written out to be continued: the match, the rules' state and the table. With [fresh]
     * the frame just ended and the next one is to be racked, so only the match goes in.
     */
    private fun snapshot(fresh: Boolean): String {
        val g = game
        val f = listOf(
            "R1", mode.ordinal, if (watch) 1 else 0, g.game.ordinal, matchFormat, if (g.callAll) 2 else if (g.callPocket) 1 else 0,
            frames[0], frames[1], streakOf, streak, breaker, store.opp, store.watchA, store.watchB, if (fresh) 1 else 0,
            g.scores[0], g.scores[1], g.breakPts, if (g.colourOn) 1 else 0, g.current,
            g.groups[0]?.ordinal ?: -1, g.groups[1]?.ordinal ?: -1,
            if (g.breakShot) 1 else 0, if (g.ballInHand) 1 else 0, if (g.kitchen) 1 else 0, g.calledPocket,
        ).joinToString("\t")
        return if (fresh) f else f + "\t" + Net.state(world) + "\t" + g.saveFoul() + "\t" + g.saveVisits()
    }

    /** Called on leaving a game, or when the app goes to the background: keeps it if it can be continued. */
    private fun keepForLater() {
        val keep = when {
            !resumable() -> return
            // between frames of a match: the next frame is racked when it is continued
            phase == Phase.OVER -> if (matchOver) null else {
                val b = breaker
                breaker = if (store.breakRule and 1 != 0 && game.winner >= 0) game.winner else 1 - breaker
                snapshot(true).also { breaker = b }
            }
            else -> turnSave
        }
        if (keep != store.resume) { store.resume = keep; store.save() }
    }

    /** A game waiting for Continue: who is in it (the opponent alone, or both), its rule, and how to draw the faces. */
    private class Waiting(val names: List<String>, val rule: String, val faces: List<(Canvas, Float, Float, Float) -> Unit>) {
        fun line(most: Int): String {
            val n = names.map { if (it.length > most) it.take(most - 1).trimEnd() + "…" else it }
            return (if (n.size == 1) "v ${n[0]}" else "${n[0]} v ${n[1]}") + rule
        }
    }

    private fun waitingGame(): Waiting? {
        val p = store.resume?.split("\t") ?: return null
        if (p.size < 26 || p[0] != "R1") return null
        fun who(field: Int) = (p[field].toIntOrNull() ?: 0).coerceIn(0, AiProfile.ROSTER.size - 1)
        fun face(i: Int) = { c: Canvas, x: Float, y: Float, r: Float -> oppAvatar(c, i, x, y, r) }
        fun human(i: Int) = { c: Canvas, x: Float, y: Float, r: Float -> humanAvatar(c, i, x, y, r) }
        // 8-ball says how its pockets are called: it goes on by the rule it was started with
        val rule = if (p[3] == "0") "  ·  " + callText(p[5].toIntOrNull() ?: 0) else ""
        return when {
            p[2] == "1" -> Waiting(listOf(surname(who(12)), surname(who(13))), rule, listOf(face(who(12)), face(who(13))))
            p[1] == Mode.VS_AI.ordinal.toString() -> Waiting(listOf(oppName(who(11))), rule, listOf(face(who(11))))
            else -> Waiting(listOf(store.p1, store.p2), rule, listOf(human(0), human(1)))
        }
    }

    /** Puts the kept game back on the table, at the start of the turn it was left on. */
    private fun resumeGame() {
        val p = store.resume?.split("\t")
        store.resume = null
        store.save()
        if (p == null || p.size < 26 || p[0] != "R1") return
        try {
            val m = Mode.values()[p[1].toInt()]
            watch = p[2] == "1"
            val kind = p[3].toInt().coerceIn(0, 2)
            store.kind = kind
            store.opp = p[11].toInt().coerceIn(0, AiProfile.ROSTER.size - 1)
            store.watchA = p[12].toInt().coerceIn(0, AiProfile.ROSTER.size - 1)
            store.watchB = p[13].toInt().coerceIn(0, AiProfile.ROSTER.size - 1)
            net = null; tour = null; drill = null
            // the pocket is called as it was agreed for that match, in this frame and the ones after it
            matchCall = p[5].toInt().coerceIn(0, 2)
            startGame(m)
            // the match as it stood
            matchFormat = p[4].toInt()
            frames[0] = p[6].toInt(); frames[1] = p[7].toInt()
            streakOf = p[8].toInt(); streak = p[9].toInt()
            breaker = p[10].toInt()
            lag = -1
            if (p[14] == "1") {
                // the next frame of the match, racked afresh
                startFrame(m)
                return
            }
            startFrame(m)
            val g = EightBall(m, p[5] != "0", Game.values()[kind], p[5] == "2")
            g.scores[0] = p[15].toInt(); g.scores[1] = p[16].toInt()
            g.breakPts = p[17].toInt()
            g.colourOn = p[18] == "1"
            g.current = p[19].toInt()
            for (k in 0..1) g.groups[k] = p[20 + k].toInt().let { if (it < 0) null else Group.values()[it] }
            g.breakShot = p[22] == "1"
            g.ballInHand = p[23] == "1"
            g.kitchen = p[24] == "1"
            g.calledPocket = p[25].toInt()
            game = g
            g.missRule = store.missRule
            Net.applyState(world, p.drop(26).take(5 + BALLS))
            g.loadFoul(p.drop(26 + 5 + BALLS).filter { !it.startsWith("V") })
            g.loadVisits(p.last())
            world.log.reset()
            tray.clear()
            tray += (1 until BALLS).filter { world.balls[it].potted && world.balls[it].pocket != -2 }.sortedBy { world.balls[it].potTime }
            skin?.let { for (b in world.balls) b.dirty = true }
            startTurn()
            // the frame was set up afresh underneath: its "breaks" notice is not what is happening
            if (!hinted[game.current.coerceIn(0, 1)]) toast("${nameOf(game.current)} to shoot")
        } catch (e: Exception) {
            screen = Screen.MENU
            toast("That game could not be continued")
        }
    }

    private fun startTurn() {
        if (game.current != rush) rush = -1
        if (resumable()) {
            // kept straight away as well, so the game survives the app being closed or updated mid-turn
            turnSave = snapshot(false)
            if (store.resume != turnSave) { store.resume = turnSave; store.save() }
        }
        tapAimed = false
        giveUp = false
        power = restPower()
        spinX = 0f
        spinY = 0f
        lowTold = false
        elev = 0f
        timeLeft = shotClock + shooterCue.bonusTime()
        if (remoteTurn) {
            // the friend's shot arrives over the link; until then their cue follows their aim
            net?.aimHeard = false
            phase = Phase.AI_THINK
            aiShot = null
            aiT = 0f
            aiThinkFor = 0f
            net?.shotQueue?.removeFirstOrNull()?.let { aiShot = remoteShot(it) }
            net?.let { n -> if (n.shotQueue.isEmpty()) n.outQueued?.let { at -> n.outQueued = null; post { theirTimeOut(at) } } }
            net?.stand?.let { standTurn(it) }
        } else if (aiTurn && game.hopeless(world)) {
            // too far behind to win it: a moment to look the table over, then they give the frame up
            phase = Phase.AI_THINK
            aiShot = null
            aiT = 0f
            aiThinkFor = 1.6f
        } else if (aiTurn) {
            phase = Phase.AI_THINK
            aiShot = null
            aiT = 0f
            val token = ++aiToken
            val snap = world.copy()
            val g = game
            val prof = opponent
            // Each opponent takes their own time over a shot, but never runs the clock out.
            aiThinkFor = prof.thinkMin + rng.nextFloat() * (prof.thinkMax - prof.thinkMin)
            if (shotClock > 0) aiThinkFor = min(aiThinkFor, timeLeft - 4f)
            aiThinkFor = max(0.8f, aiThinkFor)
            // A hard shot can go slightly wrong, but for each player only once in a frame.
            val who = g.current.coerceIn(0, 1)
            val slips = !slipDone[who]
            planShot(snap, g, prof, slips) { s ->
                if (token == aiToken) {
                    aiShot = s
                    if (s.slipped) slipDone[who] = true
                }
            }
        } else {
            phase = Phase.AIM
            aimAtNearest()
            // The balls left are not enough to win: said once a frame, unless a foul was just called. The
            // button on the other player's card stays for every visit.
            val seat = game.current.coerceIn(0, 1)
            if (losing() && !game.breakShot && !game.canPlayAgain && !hinted[seat]) {
                hinted[seat] = true
                toast("${nameOf(seat)} is ${game.scores[1 - seat] - game.scores[seat]} behind with ${game.remainingPts(world)} on the table. Concede?")
            }
            // back to the table after the computer's turn: a long buzz and the sound of chalking
            // not on a break: a game or a frame starting needs no alert
            if (lastByAi && (mode == Mode.VS_AI || net != null) && !watch && !game.breakShot && screen == Screen.GAME) {
                buzz(BUZZ_TURN)
                sfx.chalk()
            }
        }
        lastByAi = false
    }

    /** Whether the last shot played was the computer's. */
    private var lastByAi = false

    private val buzzer = Buzzer(act)

    /** A vibration: [BUZZ_TICK] for a notch of the fine-aim wheel, [BUZZ_SHOT] for a shot, [BUZZ_TURN] when it is the player's turn. */
    private fun buzz(kind: Int) = when (kind) {
        BUZZ_TICK -> buzzer.tick()
        BUZZ_SHOT -> buzzer.shot()
        else -> buzzer.long()
    }


    private fun aimAtNearest() {
        val c = world.balls[0]
        var best = -1
        var bd = Float.MAX_VALUE
        // playing into a ball the cue ball rests against would be a push
        val resting = if (game.snooker) game.touching(world) else emptyList()
        for (i in 1 until BALLS) {
            val b = world.balls[i]
            if (b.potted || i in resting || !game.isLegalTarget(world, i)) continue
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
            toast(if (game.onEight(world)) "Tap a pocket to call the 8-ball" else "Tap the pocket you are playing for")
            if (!mouse) power = 0f
            return
        }
        val cue = localCue
        // Past 100% the cue trembles, and the shot goes wherever the tremble has it at the moment of release.
        val wild = wildness(power)
        if (wild > 0f) {
            angle += shakeNow()
            val k = wild / WILD_MAX * 0.15f
            spinX = (spinX + (rng.nextFloat() * 2f - 1f) * k).coerceIn(-1f, 1f)
            spinY = (spinY + (rng.nextFloat() * 2f - 1f) * k).coerceIn(-1f, 1f)
        }
        if (spinY < lowSpin() && !lowTold) {
            lowTold = true
            toast(if (world.cueBehind(angle) == BEHIND_BALL) "A ball behind: no screw from a level cue" else "Cushion behind: no screw from a level cue")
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
    /** A computer player's shot for the table [snap], thought over away from the screen and handed to [done] on it. */
    private fun planShot(snap: World, g: EightBall, prof: AiProfile, slips: Boolean, cue: CueConfig? = null, done: (AiShot) -> Unit) {
        val held = cue ?: prof.cue
        if (thinkElsewhere()) {
            // the browser: thought over in a worker, so the page goes on moving; without one, here
            val seed = rng.nextLong()
            aiElsewhere(AiJob.encode(snap, g, playerKey(prof), slips, seed, cue)) { line ->
                val planned = line?.let { runCatching { AiJob.shot(it) }.getOrNull() } ?: Ai.think(snap, g, held, prof, Random(seed), slips)
                val s = dramatic(planned, prof, held, snap, g, Random(seed xor 0x5DEECE66DL))
                post { done(s) }
            }
        } else thread(isDaemon = true) {
            val r = Random(System.nanoTime())
            val s = dramatic(Ai.think(snap, g, held, prof, r, slips), prof, held, snap, g, r)
            post { done(s) }
        }
    }

    /** A random game's other player, when it is played here: their turn begins, see [Stand]. */
    private fun standTurn(st: Stand) {
        val token = ++aiToken
        st.token = token
        st.plan = null
        st.t = 0f
        st.sent = false
        st.lastAim = 0f
        st.from = angle
        st.look = angle + (rng.nextFloat() * 2f - 1f) * 0.8f
        // a person's while over the shot, and a quicker one for the break
        var think = if (game.breakShot) 1.5f + rng.nextFloat() * 2f else 2.2f + rng.nextFloat() * 4.5f
        if (shotClock > 0) think = min(think, timeLeft - 3f)
        st.thinkFor = max(1.2f, think)
        val who = game.current.coerceIn(0, 1)
        planShot(world.copy(), game, st.prof, !slipDone[who], st.cue) { s ->
            if (st.token == aiToken && net?.stand === st) {
                st.plan = s
                if (s.slipped) slipDone[who] = true
            }
        }
    }

    /** Their cue goes over as anyone's does online: it looks the table over, settles on the shot, and is drawn back. */
    private fun standTick(st: Stand, dt: Float) {
        if (st.sent) return
        st.t += dt
        val s = st.plan
        val k = st.t / st.thinkFor
        fun toward(a: Float, b: Float, f: Float) = a + wrap(b - a) * f
        val aim = if (k < 0.35f) toward(st.from, st.look, ease(k / 0.35f))
        else toward(st.look, s?.angle ?: st.look, ease(((k - 0.35f) / 0.45f).coerceIn(0f, 1f)))
        val pull = if (s == null || k < 0.7f) 0f else sliderOf(s.speedFrac) * ease(((k - 0.7f) / 0.2f).coerceIn(0f, 1f))
        val off = st.cue.maxOffset()
        val sx = if (s == null || k < 0.6f) 0f else s.side / off
        val sy = if (s == null || k < 0.6f) 0f else s.top / off
        if (clock - st.lastAim > 0.12f) {
            st.lastAim = clock
            st.say(Net.aim(aim, pull, sx, sy))
        }
        if (s != null && k >= 1f) {
            st.sent = true
            st.say(Net.shot(Net.Shot(s.angle, s.speedFrac, s.side, s.top, s.elev, s.place, s.cueX, s.cueY, s.pocket)))
        }
    }

    /** The host starts another match, on a new rack, and the other side is told to. */
    private fun rematch(n: NetGame) {
        n.seed = rng.nextInt(1_000_000); n.breaker = rng.nextInt(2); n.frame = 0
        n.asked = false; n.askedBy = false; n.declined = false
        n.link.send("AGAIN\t${n.seed}\t${n.breaker}")
        startGame(mode)
    }

    private fun acceptRematch(n: NetGame) {
        n.askedBy = false
        if (n.host) rematch(n) else { n.asked = true; n.link.send("YES") }
    }

    /** The other player of a random game, played here: what they say to a rematch, and whether they ask for one. */
    private fun standHeard(st: Stand, line: String) {
        if (net?.stand !== st || !line.startsWith("ASK")) return
        val yes = rng.nextFloat() < 0.85f
        postDelayed({
            if (net?.stand === st && phase == Phase.OVER) {
                if (yes) st.say("YES") else { st.say("NO"); postDelayed({ if (net?.stand === st) st.say("BYE") }, 2500) }
            }
        }, (1500 + rng.nextInt(2500)).toLong())
    }

    private fun standOver(st: Stand) {
        val n = net ?: return
        if (phase != Phase.OVER) { st.overAt = -1f; return }
        if (st.overAt < 0f) { st.overAt = clock + 3f + rng.nextFloat() * 5f; st.overAsk = rng.nextFloat() < 0.5f }
        if (clock > st.overAt && st.overAsk) {
            st.overAsk = false
            if (!n.asked && !n.askedBy) st.say("ASK")
        }
    }

    /** The other player's clock ran out on their side: the same foul here, with their cue ball where they left it. */
    private fun theirTimeOut(at: Pair<Float, Float>) {
        if (!remoteTurn || phase != Phase.AI_THINK || aiShot != null) return
        ++aiToken
        val b = world.balls[0]
        if (!b.potted) { b.x = at.first; b.y = at.second }
        val shooter = game.current
        val o = game.timeoutFoul(world)
        announce(o, shooter)
        carryOn(o, false)
    }

    /** Nobody else was waiting for a random game: a player is found here, and the game goes on as any online. */
    private fun startStandIn() {
        online?.stop()
        onState = 0
        onStatus = ""
        val pool = AiProfile.ROSTER.take(AiProfile.BUILT_IN).filter { it.overall in 78..92 }.ifEmpty { AiProfile.ROSTER.take(AiProfile.BUILT_IN) }
        val prof = pool[rng.nextInt(pool.size)]
        // a cue of their own: its look and its stats dealt at random
        val cue = CueConfig.random(rng, CueConfig.presets().random(rng).name, stats = true)
        val hello = Net.Hello(NetNames.random(rng), Face.random(rng), CueConfig.COLORS[rng.nextInt(CueConfig.COLORS.size)], cue)
        // what this side says is for nobody; what the other player says comes through say
        var st: Stand? = null
        val (l, say) = loopLink { line -> post { st?.let { standHeard(it, line) } } }
        connected(l, true, random = true)
        st = Stand(prof, cue, say)
        net?.stand = st
        say(Net.hello(hello))
    }

    /** When the search for a random opponent began, and how long it waits for someone before one is found here. */
    private var onWaitFrom = 0f
    private var onStandAfter = 0f

    /** A computer player as a job for [AiJob] carries them. */
    private fun playerKey(prof: AiProfile): String {
        val i = AiProfile.ROSTER.indexOf(prof)
        return if (i in 0 until AiProfile.BUILT_IN) AiJob.builtIn(i)
        else store.custom.getOrNull(i - AiProfile.BUILT_IN)?.let { AiJob.made(it) } ?: AiJob.builtIn(0)
    }

    private fun dramatic(s: AiShot, prof: AiProfile, cue: CueConfig, snap: World, g: EightBall, r: Random): AiShot {
        val hitter = prof.has(AiProfile.PERK_POWER)
        val breaking = g.breakShot
        // snooker is a game of touch: nobody winds up for a shot, the break included, a big hitter neither
        if (g.snooker) return s
        val chance = when {
            breaking -> if (hitter) 0.9f else 0.2f
            s.speedFrac >= 0.7f -> if (hitter) 0.75f else 0.08f
            else -> 0f
        }
        if (r.nextFloat() >= chance) return s
        val f = (if (hitter) 1.1f else 1.04f) + r.nextFloat() * (MAX_POWER - 1.1f)
        if (!breaking) {
            val top = cue.maxSpeed()
            val plan = playOut(snap, s, s.speedFrac * top)
            val hard = playOut(snap, s, f * top)
            if (hard.balls[0].potted) return s
            for (i in 1 until BALLS) if (plan.balls[i].potted != hard.balls[i].potted) return s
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
        for (i in 1 until BALLS) {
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
        for (i in 1 until BALLS) {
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
        var mine = if (game.snooker) game.onNext(w) else if (game.nine) listOf(game.lowest(w)).filter { it > 0 }
        else (1..15).filter { !w.balls[it].potted && (if (g == null) it != 8 else game.groupOf(it) == g) }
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

    /** Distances on the snooker table read as on a pool table of the same proportions. */
    private fun tableScale(): Float = Table.W / 2.54f

    /**
     * How easy the pot of [ball] into [pocket] was, from the table [w] before the shot: the cut and
     * the distances, as the computer reckons it. Under about 0.4 is a hard pot.
     */
    private fun potEase(w: World, ball: Int, pocket: Int): Float {
        if (pocket !in 0..5) return 10f
        val cb = w.balls[0]
        val b = w.balls[ball]
        val pk = Table.pockets[pocket]
        val d2 = hypot(pk.aimX - b.x, pk.aimY - b.y)
        if (d2 < 1e-4f) return 10f
        val ox = (pk.aimX - b.x) / d2
        val oy = (pk.aimY - b.y) / d2
        val gx = b.x - ox * 2f * Table.R
        val gy = b.y - oy * 2f * Table.R
        val d1 = hypot(gx - cb.x, gy - cb.y)
        if (d1 < 1e-4f) return 10f
        val cs = ((gx - cb.x) * ox + (gy - cb.y) * oy) / d1
        val k = tableScale()
        return cs * cs / (0.25f + (d1 / k) * (d2 / k)) * (if (pk.side) abs(oy) else 1f)
    }

    /** The easiest pot the shooter is left with after [sim], having just potted [potted]. */
    private fun nextEase(sim: World, potted: Int): Float {
        val cb = sim.balls[0]
        if (cb.potted) return 0f
        val g = game.groups[game.current] ?: game.groupOf(potted)
        var next = when {
            game.snooker -> if (potted in 1..15) (16..21).filter { !sim.balls[it].potted } else game.onNext(sim)
            game.nine -> listOf(game.lowest(sim)).filter { it > 0 }
            else -> (1..15).filter { !sim.balls[it].potted && it != 8 && game.groupOf(it) == g }
        }
        if (next.isEmpty()) next = listOf(8)
        var best = 0f
        for (i in next) for (pi in 0..5) {
            val b = sim.balls[i]
            if (b.potted) continue
            val pk = Table.pockets[pi]
            val d = hypot(pk.aimX - b.x, pk.aimY - b.y)
            if (d < 1e-4f) continue
            val gx = b.x - (pk.aimX - b.x) / d * 2f * Table.R
            val gy = b.y - (pk.aimY - b.y) / d * 2f * Table.R
            if (!pathClear(sim, b.x, b.y, pk.aimX, pk.aimY, i) || !pathClear(sim, cb.x, cb.y, gx, gy, i)) continue
            best = max(best, potEase(sim, i, pi))
        }
        return best
    }

    private fun planCrowd(angle: Float, speed: Float, side: Float, top: Float, lift: Float) {
        letAt = -1f
        letPlayed = false
        clapAt = -1f
        clapPlayed = false
        clapFrame = false
        scratchAt = -1f
        scratchPlayed = false
        groupAt = -1f
        groupSaid = false
        turnAt = -1f
        turnSaid = false
        if (mode == Mode.PRACTICE || lag >= 0) return
        val legal = BooleanArray(BALLS) { it >= 1 && !world.balls[it].potted && game.isLegalTarget(world, it) }
        // balls whose going in is the shooter's: their own (8-ball), or any ball after a good hit (9-ball)
        val counts = if (game.nine) BooleanArray(BALLS) { it in 1..9 && !world.balls[it].potted } else legal
        // in 8-ball the 8 going in out of turn is itself a foul
        val eightLoses = game.game == Game.EIGHT && !legal[8]
        val sim = world.copy()
        sim.log.reset()
        sim.strike(angle, speed, side, top, lift)
        var t = 0f
        var missT = -1f
        var best = 3.2f * Table.R
        val jaws = IntArray(BALLS)
        val down = BooleanArray(BALLS)
        var potT = -1f
        var scratchT = -1f
        var pots = 0
        var bank = false
        var combo = false
        // cushions the cue ball used before it reached a ball, and when it got there
        var kick = -1
        var kickT = 0f
        var firstPot = -1
        // how far the cue ball runs on after it reaches a ball: position play, or just a stun
        var run = 0f
        var px = sim.balls[0].x
        var py = sim.balls[0].y
        // what had happened in the shot when the rules were last asked
        var seen = 0
        // the shot was fair until the cue ball went in
        var inOff = false
        while (t < 25f) {
            sim.step(Phys.TICK)
            t += Phys.TICK
            if (kick < 0 && sim.log.firstHit >= 0) {
                kick = sim.balls[0].railHits
                kickT = t
            }
            val cb = sim.balls[0]
            if (sim.log.firstHit >= 0 && !cb.potted) run += hypot(cb.x - px, cb.y - py)
            px = cb.x
            py = cb.y
            for (i in 1 until BALLS) {
                if (!counts[i] || down[i]) continue
                val b = sim.balls[i]
                if (b.potted) {
                    down[i] = true
                    // with every shot called, a ball in another pocket earns nothing
                    if (game.callAll && b.pocket != game.calledPocket) continue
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
            if (game.snooker) {
                // Snooker has more ways to foul (a jump, a push, a wrong ball down with the right one), so
                // the rules themselves are asked, each time something has happened in the shot.
                val log = sim.log
                val now = (log.firstHit + 1) + 100 * log.potted.size + (if (log.jumped) 10000 else 0)
                if (scratchT < 0f && now != seen) {
                    seen = now
                    // a snooker left behind a free ball is only known once the balls have stopped
                    val settled = log.jumped || log.potted.isNotEmpty() || (log.firstHit >= 0 && !game.freeBall)
                    if (settled && game.judge(world, sim)[1] > 0) scratchT = t
                }
            } else if (scratchT < 0f) {
                val hit = sim.log.firstHit
                if (sim.balls[0].potted || (hit >= 0 && !legal[hit]) || (sim.balls[8].potted && eightLoses)) scratchT = t
            }
            if (scratchT == t && sim.balls[0].potted) inOff = true
            if (!sim.moving()) break
        }
        // Such a foul gets its groan the moment it happens, not when the balls stop. With the cue ball on
        // its way in, the room sees it coming a touch before it drops.
        if (scratchT >= 0f) scratchAt = world.time + max(0f, scratchT - if (inOff) 0.15f else 0f)
        val first = sim.log.firstHit
        val foul = if (game.snooker) game.judge(world, sim)[1] > 0 else sim.balls[0].potted || first < 0 || !legal[first] || (sim.balls[8].potted && eightLoses)
        // a ball potted well before the cue ball follows it down still gets its applause, and then the groan
        val spoiled = foul && inOff && pots > 0 && potT + 0.5f < scratchT
        if (foul && !spoiled) return
        if (!spoiled && pots > 0 && game.game == Game.EIGHT && !game.breakShot && game.groups[game.current] == null && firstPot != 8) {
            // the table was open: the first ball down decides the groups, and it is said as it drops
            groupAt = world.time + potT
            groupText = "${nameOf(game.current)} plays ${if (firstPot < 8) "solids" else "stripes"}"
        }
        if (pots > 0) {
            clapAt = world.time + max(0f, potT - CLAP_LEAD)
            clapFrame = !spoiled && when (game.game) {
                Game.EIGHT -> down[8]
                Game.NINE -> down[9]
                // the last black, unless it levels the scores and is put back on its spot
                else -> down[21] && (1..20).all { world.balls[it].potted } && game.scores[game.current] + 7 != game.scores[1 - game.current]
            }
            if (game.breakShot) {
                clapWow = 0
                clapVol = 0.5f + 0.1f * pots
                clapPraise = if (pots >= 2) "$pots ON THE BREAK!" else "Good break"
            } else {
                clapWow = (if (bank) 1 else 0) + (if (combo) 1 else 0) + (pots - 1)
                clapVol = 0.45f
                // an ordinary pot is not applauded every time: only a hard one, or one that brings the
                // cue ball round to an easy next ball
                val hard = clapWow == 0 && firstPot >= 0 && potEase(world, firstPot, sim.balls[firstPot].pocket) < 0.42f
                val shape = clapWow == 0 && !hard && !spoiled && run / tableScale() > 0.55f && nextEase(sim, firstPot) > 1.6f
                if (clapWow == 0 && !hard && !shape && !clapFrame) {
                    clapAt = -1f
                    return
                }
                clapPraise = when {
                    hard -> listOf("What a pot!", "Great pot", "Superb", "Brilliant pot")[rng.nextInt(4)]
                    shape -> listOf("Perfect position", "Lovely cue ball", "Right on the next one", "Great position")[rng.nextInt(4)]
                    bank && combo -> "UNBELIEVABLE!"
                    pots >= 3 -> "$pots BALLS IN ONE SHOT!"
                    bank && pots == 2 -> "BANK AND A DOUBLE!"
                    bank -> "BANK SHOT!"
                    combo && pots == 2 -> "COMBINATION DOUBLE!"
                    combo -> "COMBINATION!"
                    pots == 2 -> "TWO IN ONE!"
                    else -> ""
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
        net?.let {
            if (!remoteTurn) {
                val cb0 = world.balls[0]
                it.link.send(Net.shot(Net.Shot(pAngle, pSpeed, pSide, pTop, pElev, game.ballInHand, cb0.x, cb0.y, game.calledPocket)))
            }
        }
        world.log.reset()
        strikeTable = world.copy()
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
        if (drill != null && mode == Mode.PRACTICE) drillGoing = true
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

    private fun crowdReact(o: Outcome, shooter: Int, wasBreak: Boolean, pots: List<Int>, firstHit: Int) {
        if (mode == Mode.PRACTICE) return
        if (o.winner >= 0) return // the end of a frame has its own applause: see [carryOn]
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
            else -> ""
        }
        praiseT = if (praise.isEmpty()) 0f else if (wow > 0) 2.4f else 1.5f
        praiseLen = praiseT
        praiseBig = wow > 0
        when {
            wow >= 2 -> sfx.crowd(Sfx.APPLAUSE, 1f)
            wow == 1 -> sfx.crowd(Sfx.APPLAUSE, 0.8f)
            // a plain pot the crowd did not see coming as special is not applauded
        }
    }

    private fun endShot() {
        if (lag >= 0) {
            lagShotDone()
            lagBoth = lagBoth && lag == 2
            return
        }
        if (mode == Mode.PRACTICE && drill != null) {
            endDrillShot(drill!!)
            return
        }
        val shooter = game.current
        val wasBreak = game.breakShot
        val pots = world.log.potted.filter { it != 0 }
        val firstHit = world.log.firstHit
        val called = game.calledPocket
        val o = game.resolve(world, strikeTable)
        val astray = game.callAll && o.foul == null && o.winner < 0 && o.turnChanged && !wasBreak && called >= 0 && pots.any { it != 8 }
        letAt = -1f
        clapAt = -1f
        scratchAt = -1f
        crowdReact(o, shooter, wasBreak, pots, firstHit)
        if (o.rerack) {
            // against a friend's phone the new rack must be the same on both
            world.rack(net?.let { Random(it.seed * 7919L + it.frame++ * 104729L) } ?: rng, game.game)
            toast("Table cleared: new rack")
        }
        if (world.balls[0].potted) game.placeCueDefault(world)
        announce(o, shooter)
        if (astray) toast("Not the called pocket. ${nameOf(game.current)} to shoot")
        carryOn(o, wasBreak)
    }

    /** After the rules have spoken: the frame is over, or the next turn starts. */
    private fun carryOn(o: Outcome, wasBreak: Boolean) {
        if (o.winner >= 0) {
            // the end of a rack is applauded, unless that began as the winning ball dropped
            val heard = clapFrame && clapPlayed && rush < 0
            rush = -1
            if (mode != Mode.PRACTICE && !heard) sfx.crowd(Sfx.APPLAUSE, 1f)
            phase = Phase.OVER
            overReason = if (game.snooker) "${o.foul?.let { "$it  ·  " } ?: ""}${game.scores[o.winner]} to ${game.scores[1 - o.winner]}"
            else o.foul ?: if (!game.nine) "8-ball potted" else if (wasBreak) "Golden break: the 9 on the break" else "9-ball potted"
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
            if (matchOver && tour != null) reportTour()
            if (matchOver && mode == Mode.VS_AI && !watch && tour == null) {
                if (o.winner == 0) store.oppWins[store.opp]++ else store.oppLosses[store.opp]++
                store.oppLast[store.opp] = System.currentTimeMillis()
                store.save()
            }
            // a finished match is not waiting to be continued; between frames the next one is
            keepForLater()
        } else {
            startTurn()
        }
    }

    /** The table as the shot now running was struck. */
    private var strikeTable: World? = null

    /** The player here may ask for something after the other one's foul: the choices take the place of the offender's name. */
    private fun choosing(): Boolean = game.snooker && game.canPlayAgain && phase == Phase.AIM && !aiTurn && touchMode != T_POWER

    /** Whether each player has been told in this frame that they cannot win it without fouls. */
    private val hinted = BooleanArray(2)

    /** The concede button on the card was tapped once, and waits for a second tap. */
    private var giveUp = false

    /** The player here has come to the table with too few points left on it to win: they may well concede. */
    private fun losing(): Boolean = phase == Phase.AIM && !aiTurn && touchMode != T_POWER && game.breakPts == 0 && game.canConcede(world)

    /** The player at the table asks for a shot to be played again, or gives the frame up: see [EightBall.choose]. */
    private fun choice(what: Int) {
        val by = game.current
        if (!game.choose(world, what)) return
        if (net != null && by == net!!.seat) net!!.link.send("PICK\t$what")
        touchMode = 0
        aiToken++
        if (what == EightBall.CONCEDE) {
            paused = false
            toast("${nameOf(by)} concedes")
            carryOn(Outcome("${nameOf(by)} conceded", false, null, game.winner), false)
            return
        }
        tray.removeAll { !world.balls[it].potted }
        startTurn()
        toast(
            (if (what == EightBall.PUT_BACK) "Balls put back: ${nameOf(game.current)} plays the shot again" else "${nameOf(game.current)} is asked to play again") +
                if (what == EightBall.PUT_BACK && game.lastChance) ". Another miss loses the frame" else ""
        )
    }

    private fun announce(o: Outcome, shooter: Int) {
        if (o.winner >= 0 || mode == Mode.PRACTICE) {
            if (o.foul != null && mode == Mode.PRACTICE) toast("Scratch")
            return
        }
        val next = nameOf(game.current)
        if (game.snooker) {
            when {
                o.eightRespotted -> toast((if (o.foul != null) "${o.foul}. " else "") + "Scores level: black re-spotted, $next drawn to play")
                o.foul != null -> toast("${o.foul} to $next" + (if (game.ballInHand) ", ball in hand in the D" else "") + (if (game.freeBall) ". Free ball" else ""))
                o.turnChanged -> if (!turnSaid) toast("$next to play")
            }
            return
        }
        when {
            o.foul != null -> toast("Foul: ${o.foul}. $next has ball in hand")
            o.assigned != null -> if (!groupSaid) toast("${nameOf(shooter)} plays ${if (o.assigned == Group.SOLIDS) "solids" else "stripes"}")
            o.eightRespotted -> toast("${game.money}-ball re-spotted")
            o.turnChanged -> if (!turnSaid) toast("$next to shoot")
        }
    }

    private fun toast(s: String) {
        banner = s
        // over the board a short notice is gone quickly; a longer one, such as a foul, stays to be read
        bannerT = if (screen == Screen.GAME && tall && s.length <= 32) 1.7f else 2.6f
        bannerLen = bannerT
    }

    private fun update(dt: Float) {
        clock += dt
        val aimWant = if (screen == Screen.GAME && tall && !spinOpen && (touchMode == T_WHEEL || sideId >= 0 && sideMode == T_WHEEL || aiWheel || pullGlow > 0.05f)) 1f else 0f
        aimOut = if (aimWant > aimOut) min(aimWant, aimOut + dt * 5f) else max(aimWant, aimOut - dt * 4f)
        if (net != null && screen == Screen.GAME) sendAim()
        net?.let { n ->
            // the friend's aim comes a few times a second: their cue eases to each, rather than jumping
            if (n.aimHeard && remoteTurn && phase == Phase.AI_THINK && aiShot == null) {
                val k = min(1f, dt * 14f)
                angle += wrap(n.aimA - angle) * k
                power += (n.aimP - power) * k
                spinX += (n.aimX - spinX) * k
                spinY += (n.aimY - spinY) * k
            }
        }
        if (drillGoing && drillTimed && screen == Screen.GAME && !paused && phase != Phase.OVER && replay < 0) drillT += dt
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
            return
        }
        // with a friend on another device the game goes on under the pause menu, so their shots still play
        if ((paused || controls) && net == null) return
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
                clapFrame || clapWow >= 2 -> sfx.crowd(Sfx.APPLAUSE, 1f)
                clapWow == 1 -> sfx.crowd(Sfx.APPLAUSE, 0.8f)
                else -> sfx.crowd(Sfx.CLAP, clapVol)
            }
            praise = clapPraise
            praiseBig = clapWow > 0
            praiseT = if (praise.isEmpty() || rush >= 0) 0f else if (clapWow > 0) 2.4f else 1.5f
            praiseLen = praiseT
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
            loudest.fill(0f)
            for (s in world.sounds) if (s.vol > loudest[s.type]) loudest[s.type] = s.vol
            for (t in loudest.indices) if (loudest[t] > 0f) sfx.play(t, loudest[t])
            world.sounds.clear()
        }
        tray.removeAll { !world.balls[it].potted }
        if (lag < 0) for (i in 1 until BALLS) if (world.balls[i].potted && world.balls[i].pocket != -2 && i !in tray) tray += i

        net?.stand?.let { standOver(it) }
        when (phase) {
            // online the clock keeps going while the spin is being set: the other player is waiting
            Phase.AIM -> if (shotClock > 0 && mode != Mode.PRACTICE && (!spinOpen || net != null) && lag < 0) {
                timeLeft -= dt
                if (timeLeft <= 0f) {
                    // this side's clock is the one that counts; the other side is told, with the cue ball where it is
                    net?.link?.send(listOf("OUT", Net.f(world.balls[0].x), Net.f(world.balls[0].y)).joinToString("\t"))
                    val shooter = game.current
                    val o = game.timeoutFoul(world)
                    touchMode = 0
                    announce(o, shooter)
                    carryOn(o, false)
                }
            }
            Phase.STRIKE -> {
                strikeT += dt
                if (strikeT >= STRIKE_TIME) fire()
            }
            Phase.MOVING -> if (world.moving()) settleT = 0f else {
                settleT += dt
                if (settleT > 0.4f) {
                    val n = net
                    when {
                        n == null || lag >= 0 -> endShot()
                        // my shot: the table as my phone has it goes to the friend's, then the rules
                        !remoteTurn -> {
                            // the shooter takes its own table through the same message, so both phones
                            // start the next shot from the very same numbers (no spin left on a still ball)
                            val st = Net.state(world)
                            n.link.send(st)
                            Net.applyState(world, st.split("\t"))
                            endShot()
                        }
                        // theirs: wait for their phone's table, and take it as it is
                        n.stateQueue.isNotEmpty() -> takeState()
                        else -> {
                            // played here: their table is this one
                            if (!n.waiting) n.stand?.let { it.say(Net.state(world)) }
                            n.waiting = true
                        }
                    }
                }
            }
            Phase.AI_THINK -> {
                net?.stand?.let { if (remoteTurn) standTick(it, dt) }
                aiT += dt
                timeLeft -= dt
                val s = aiShot
                if (s == null && !remoteTurn && aiT > aiThinkFor && game.hopeless(world)) {
                    choice(EightBall.CONCEDE)
                    return
                }
                if (s != null && aiT > aiThinkFor) {
                    // after a foul they may rather have the other player play again
                    val ask = if (remoteTurn) 0 else Ai.ask(game, s, opponent)
                    if (ask != 0) {
                        choice(ask)
                        return
                    }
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
                // a cushion or ball behind the cue ball keeps the cue up, whatever was planned
                val top = if (s.place) s.top else max(s.top, world.lowestTop(s.angle, s.elev))
                spinY = (top / mo).coerceIn(-1f, 1f) * k
                // a curve shot: the butt of the cue comes up as the aim settles
                elev = s.elev * k
                power = ((aiT - 1.25f) / 0.45f).coerceIn(0f, 1f) * sliderOf(s.speedFrac)
                // the pocket is named while the shot is being lined up
                if (game.needsCall(world)) {
                    // with every shot called, a safety names no pocket
                    game.calledPocket = if (game.callAll && !game.onEight(world)) s.pocket.coerceIn(-1, 5) else s.pocket.coerceIn(0, 5)
                }
                // an over-hit is held a little longer, so the tremble is seen before the cue goes through
                if (aiT > (if (s.speedFrac > 1f) 2.5f else 1.8f)) {
                    beginStrike(s.angle + (if (net != null) 0f else shakeNow()), s.speedFrac, s.side, s.top, s.elev)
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
            Screen.FRIENDS -> uiFriends()
            Screen.WATCH -> uiWatch()
            Screen.CALL -> uiCall()
            Screen.SETTINGS -> uiSettings()
            Screen.OPPONENTS -> uiOpponents()
            Screen.PLAYER -> uiPlayer()
            Screen.LOOK -> uiLook()
            Screen.REPLAYS -> uiReplays()
            Screen.DRILLS -> uiDrills()
            Screen.NEARBY -> uiNearby()
            Screen.ONLINE -> uiOnline()
            Screen.TOURNEY -> uiTourney()
            Screen.CREDITS -> btn(il + 3f * u, 3f * u, 16f * u, 8f * u, "‹ Back") { onBack() }
            Screen.GAME -> uiGame()
        }
    }

    // ------------------------------------------------------------------ the home screen

    /** The margins shared by the home screen, its two sub-screens and the settings. */
    private fun frameX(): Float = il + 8f * u
    private fun frameW(): Float = vw - il - ir - 16f * u

    /** A button that draws itself with [art], told whether it is held down. */
    private fun art(x: Float, y: Float, w: Float, h: Float, art: (Canvas, Boolean) -> Unit, on: () -> Unit) {
        btns += Btn(RectF(x, y, x + w, y + h), "", K_ART, false, 0, on, art)
    }

    /** The ground of a card or a button; the chosen one of a group is lit from above and ringed in gold. */
    private fun card(c: Canvas, x: Float, y: Float, w: Float, h: Float, held: Boolean, sel: Boolean = false, color: Int = Pal.PANEL_HI, rad: Float = 2.4f * u) {
        if (!sel) {
            panel(c, x, y, x + w, y + h, rad, if (held) Pal.shade(color, 1.35f) else color)
            return
        }
        fill(0xFF000000.toInt())
        p.shader = LinearGradient(0f, y, 0f, y + h, 0xFF3E381A.toInt(), 0xFF222A1C.toInt(), Shader.TileMode.CLAMP)
        c.drawRoundRect(x, y, x + w, y + h, rad, rad, p)
        stroke(Pal.GOLD, 0.6f * u)
        c.drawRoundRect(x, y, x + w, y + h, rad, rad, p)
    }

    private fun goldCard(c: Canvas, x: Float, y: Float, w: Float, h: Float, held: Boolean, rad: Float = 2.4f * u) {
        fill(if (held) Pal.shade(Pal.GOLD, 0.85f) else Pal.GOLD)
        c.drawRoundRect(x, y, x + w, y + h, rad, rad, p)
    }

    /** The largest size up to [most] at which every one of [words] fits in [room]. */
    private fun oneSize(words: List<String>, most: Float, room: Float): Float {
        tp.typeface = Pal.bold
        tp.textSize = most
        return words.minOf { min(most, most * room / max(1f, tp.measureText(it))) }
    }

    private val stillBalls = Array(BALLS) { Ball(it).also { b -> b.rotate(0f, 0f, -0.24f) } }
    private val stillSkins = HashMap<Int, BallSkin>()

    /** A ball standing still with its number facing out, whichever table was last in use. [plain] for snooker's. */
    private fun stillBall(c: Canvas, id: Int, x: Float, y: Float, r: Float, plain: Boolean = false, shadow: Boolean = true) {
        if (shadow) {
            fill(0x50000000)
            c.drawOval(x - r * 0.8f, y + r * 0.74f, x + r * 0.95f, y + r * 1.14f, p)
        }
        val size = (2f * r).roundToInt().coerceAtLeast(4)
        val look = if (plain) BallSkin.PLAIN else BallSkin.NUMBERED
        if (stillSkins.size > 16) stillSkins.clear()
        stillSkins.getOrPut(size * 4 + look) { BallSkin(size, look) }.draw(c, stillBalls[id], x, y)
    }

    private fun playSign(c: Canvas, x: Float, y: Float, r: Float, color: Int) {
        fill(color)
        iconPath.rewind()
        iconPath.moveTo(x - r * 0.6f, y - r)
        iconPath.lineTo(x - r * 0.6f, y + r)
        iconPath.lineTo(x + r, y)
        iconPath.close()
        c.drawPath(iconPath, p)
    }

    private fun gear(c: Canvas, x: Float, y: Float, r: Float, color: Int, ground: Int) {
        fill(color)
        for (k in 0 until 8) {
            c.save()
            c.rotate(45f * k, x, y)
            iconPath.rewind()
            iconPath.moveTo(x + r * 0.6f, y - r * 0.24f)
            iconPath.lineTo(x + r, y - r * 0.17f)
            iconPath.lineTo(x + r, y + r * 0.17f)
            iconPath.lineTo(x + r * 0.6f, y + r * 0.24f)
            iconPath.close()
            c.drawPath(iconPath, p)
            c.restore()
        }
        c.drawCircle(x, y, r * 0.74f, p)
        fill(ground)
        c.drawCircle(x, y, r * 0.32f, p)
    }

    /** A cup of coffee on its saucer, steaming. */
    private fun coffee(c: Canvas, x: Float, y: Float, r: Float) {
        // the cup: wider at the rim, rounded at the foot
        fill(Pal.TEXT)
        iconPath.rewind()
        iconPath.moveTo(x - r * 0.85f, y - r * 0.35f)
        iconPath.lineTo(x + r * 0.55f, y - r * 0.35f)
        iconPath.lineTo(x + r * 0.42f, y + r * 0.5f)
        iconPath.quadTo(x + r * 0.38f, y + r * 0.72f, x + r * 0.12f, y + r * 0.72f)
        iconPath.lineTo(x - r * 0.42f, y + r * 0.72f)
        iconPath.quadTo(x - r * 0.68f, y + r * 0.72f, x - r * 0.72f, y + r * 0.5f)
        iconPath.close()
        c.drawPath(iconPath, p)
        // the handle
        stroke(Pal.TEXT, r * 0.18f)
        c.drawArc(x + r * 0.28f, y - r * 0.2f, x + r * 0.98f, y + r * 0.45f, -80f, 160f, false, p)
        // the saucer
        p.strokeCap = Paint.Cap.ROUND
        c.drawLine(x - r * 1.05f, y + r * 0.95f, x + r * 0.75f, y + r * 0.95f, p)
        // steam, in gold
        stroke(Pal.GOLD, r * 0.14f)
        p.strokeCap = Paint.Cap.ROUND
        for (k in 0..2) {
            val sx = x - r * 0.5f + k * r * 0.38f
            iconPath.rewind()
            iconPath.moveTo(sx, y - r * 0.55f)
            iconPath.quadTo(sx - r * 0.2f, y - r * 0.8f, sx, y - r * 1.0f)
            iconPath.quadTo(sx + r * 0.2f, y - r * 1.2f, sx, y - r * 1.4f)
            c.drawPath(iconPath, p)
        }
        p.strokeCap = Paint.Cap.BUTT
        p.style = Paint.Style.FILL
    }

    private fun eye(c: Canvas, x: Float, y: Float, r: Float, ground: Int) {
        fill(Pal.TEXT)
        iconPath.rewind()
        iconPath.moveTo(x - r, y)
        iconPath.quadTo(x, y - r * 1.24f, x + r, y)
        iconPath.quadTo(x, y + r * 1.24f, x - r, y)
        iconPath.close()
        c.drawPath(iconPath, p)
        fill(ground)
        c.drawCircle(x, y, r * 0.4f, p)
        fill(Pal.TEXT)
        c.drawCircle(x, y, r * 0.18f, p)
    }

    private fun gameName(): String = arrayOf("8-Ball", "9-Ball", "Snooker")[store.kind.coerceIn(0, 2)]

    private fun surname(i: Int) = oppName(i).substringAfterLast(' ')

    private fun uiMenu() {
        val x = frameX()
        val w = frameW()
        val gap = 2.5f * u
        art(x + w - 11f * u, 5f * u, 11f * u, 11f * u, { c, held ->
            card(c, x + w - 11f * u, 5f * u, 11f * u, 11f * u, held)
            gear(c, x + w - 5.5f * u, 10.5f * u, 3.4f * u, Pal.TEXT, Pal.PANEL_HI)
        }) { setTab = TAB_MATCH; screen = Screen.SETTINGS }
        // a coffee for the maker: support the game, if you would like to
        val cx0 = x + w - 22f * u - gap
        art(cx0, 5f * u, 11f * u, 11f * u, { c, held ->
            card(c, cx0, 5f * u, 11f * u, 11f * u, held)
            coffee(c, cx0 + 5.5f * u, 10.8f * u, 3.4f * u)
        }) { openLink(SUPPORT_URL) }
        if (apkLink != null) {
            // the browser on an Android phone: the app itself is a download away
            tp.typeface = Pal.bold
            tp.textSize = 3.4f * u
            val label = "Get the app"
            val bw = tp.measureText(label) + 12f * u
            val bx = cx0 - gap - bw
            art(bx, 5f * u, bw, 11f * u, { c, held ->
                card(c, bx, 5f * u, bw, 11f * u, held)
                // a down arrow into a tray
                val ax = bx + 4.6f * u
                stroke(Pal.GOLD, 0.55f * u)
                p.strokeCap = Paint.Cap.ROUND
                c.drawLine(ax, 7.6f * u, ax, 12f * u, p)
                c.drawLine(ax - 1.7f * u, 10.3f * u, ax, 12f * u, p)
                c.drawLine(ax + 1.7f * u, 10.3f * u, ax, 12f * u, p)
                c.drawLine(ax - 2.2f * u, 13.4f * u, ax + 2.2f * u, 13.4f * u, p)
                p.strokeCap = Paint.Cap.BUTT
                txt(c, label, bx + 8.4f * u, 11.7f * u, 3.4f * u, Pal.TEXT)
            }) { openApp() }
        }

        // the game for everything below: tap to switch
        val gw = (w - 2f * gap) / 3f
        for (k in 0..2) {
            val a = x + k * (gw + gap)
            val on = store.kind == k
            art(a, 19.5f * u, gw, 28.5f * u, { c, held ->
                card(c, a, 19.5f * u, gw, 28.5f * u, held, on, Pal.PANEL)
                val m = a + gw / 2f
                val ids = arrayOf(intArrayOf(11, 8, 3), intArrayOf(1, 9, 2), intArrayOf(1, 21, 20))[k]
                if (on && k == 0) {
                    // 8-ball chosen: the balls and the name share a line, to leave room for its rule below
                    tp.typeface = Pal.bold
                    tp.textSize = 5.4f * u
                    val l = m - (27.5f * u + tp.measureText("8-Ball")) / 2f
                    stillBall(c, ids[0], l + 4.1f * u, 28.5f * u, 3.9f * u)
                    stillBall(c, ids[2], l + 20.3f * u, 28.5f * u, 3.9f * u)
                    stillBall(c, ids[1], l + 12.2f * u, 27.4f * u, 5f * u)
                    txt(c, "8-Ball", l + 27.5f * u, 28.2f * u, 5.4f * u, Pal.GOLD)
                    return@art
                }
                stillBall(c, ids[0], m - 10.4f * u, 31.6f * u, 5f * u, k == 2)
                stillBall(c, ids[2], m + 10.4f * u, 31.6f * u, 5f * u, k == 2)
                stillBall(c, ids[1], m, 30.2f * u, 6.4f * u, k == 2)
                txt(c, arrayOf("8-Ball", "9-Ball", "Snooker")[k], m, 42.6f * u, 5.4f * u, if (on) Pal.GOLD else Pal.TEXT, Paint.Align.CENTER)
            }) {
                if (simBusy()) return@art
                store.kind = k
                store.save()
            }
            // over the card, so it gets the taps that land on it
            if (on && k == 0) ruleButton(a + 2.5f * u, 35.5f * u, gw - 5f * u) { true }
        }

        // Play or Continue, and who against
        val y = 51f * u
        val h = 21f * u
        val mid = 61.5f * u
        val aw = w * 0.31f
        val pw = w - aw - gap
        val play = { newGame { watch = false; startGame(Mode.VS_AI) } }
        val waiting = waitingGame()
        if (waiting != null) {
            val nw = w * 0.19f
            val cw = pw - nw - gap
            val faces = waiting.faces
            art(x, y, cw, h, { c, held ->
                goldCard(c, x, y, cw, h, held)
                val fx = x + cw - 9.6f * u
                for (k in faces.indices) faces[k](c, fx - (faces.size - 1 - k) * 8.6f * u, mid, 5.6f * u)
                val room = cw - 5f * u - 9.6f * u - (faces.size - 1) * 8.6f * u - 5.6f * u - 2f * u
                txt(c, "Continue", x + 5f * u, 58.9f * u, 7.6f * u, INK, maxW = room)
                // long names are cut before the line gets too small to read, the rule never
                var line = waiting.line(99)
                var n = 20
                while (n > 4 && oneSize(listOf(line), 3.7f * u, room) < 2.9f * u) line = waiting.line(n--)
                txt(c, line, x + 5f * u, 66.4f * u, 3.7f * u, INK_SOFT, maxW = room)
            }) { if (!simBusy()) resumeGame() }
            val nx = x + cw + gap
            art(nx, y, nw, h, { c, held ->
                card(c, nx, y, nw, h, held)
                txt(c, "New game", nx + nw / 2f, mid, 5.2f * u, Pal.TEXT, Paint.Align.CENTER, maxW = nw - 5f * u)
            }) { play() }
        } else art(x, y, pw, h, { c, held ->
            goldCard(c, x, y, pw, h, held)
            val line = store.format != 0
            val cy = if (line) mid - 2.6f * u else mid
            tp.typeface = Pal.bold
            tp.textSize = 10f * u
            val tw = tp.measureText("Play")
            val l = x + (pw - tw - 9f * u) / 2f
            playSign(c, l + 2f * u, cy, 3.4f * u, INK)
            txt(c, "Play", l + 9f * u, cy, 10f * u, INK)
            if (line) txt(c, formatName(store.format), x + pw / 2f, 67.8f * u, 3.7f * u, INK_SOFT, Paint.Align.CENTER)
        }) { play() }
        val ax = x + pw + gap
        art(ax, y, aw, h, { c, held ->
            card(c, ax, y, aw, h, held)
            oppAvatar(c, store.opp, ax + 10f * u, mid, 7f * u)
            val tx = ax + 19.5f * u
            val room = aw - 25.7f * u
            val name = oppName(store.opp)
            val size = oneSize(listOf(name), 4.8f * u, room)
            if (size >= 3.9f * u || ' ' !in name) {
                txt(c, "AGAINST", tx, 57.8f * u, 2.8f * u, Pal.DIM)
                txt(c, name, tx, 63.8f * u, size, Pal.TEXT)
            } else {
                // too long for one line at a size that reads well: two lines
                txt(c, "AGAINST", tx, 56.6f * u, 2.8f * u, Pal.DIM)
                txt(c, name.substringBeforeLast(' '), tx, 62.3f * u, 4f * u, Pal.TEXT, maxW = room)
                txt(c, name.substringAfterLast(' '), tx, 66.8f * u, 4f * u, Pal.TEXT, maxW = room)
            }
            txt(c, "›", ax + aw - 2.4f * u, mid - 0.4f * u, 6.4f * u, Pal.DIM, Paint.Align.RIGHT)
        }) { openOpponents(0) }

        // everything else
        val labels = listOf("With friends", "Play online", "Practice", "Watch", "Cues")
        val tw = (w - 4f * gap) / 5f
        val size = oneSize(labels, 4.6f * u, tw - 20.5f * u)
        val ty = 75f * u
        val th = 17f * u
        val cy = ty + th / 2f
        for (k in labels.indices) {
            val a = x + k * (tw + gap)
            val px = a + 9f * u
            art(a, ty, tw, th, { c, held ->
                card(c, a, ty, tw, th, held)
                when (k) {
                    0 -> { humanAvatar(c, 0, px - 3f * u, cy, 3.7f * u); humanAvatar(c, 1, px + 3f * u, cy, 3.7f * u) }
                    1 -> {
                        // a globe, and a little tag saying it is new
                        val r = 4.6f * u
                        stroke(Pal.TEXT, 0.45f * u)
                        c.drawCircle(px, cy, r, p)
                        c.drawLine(px - r, cy, px + r, cy, p)
                        c.drawOval(px - r * 0.45f, cy - r, px + r * 0.45f, cy + r, p)
                        c.drawLine(px - r * 0.87f, cy - r * 0.5f, px + r * 0.87f, cy - r * 0.5f, p)
                        c.drawLine(px - r * 0.87f, cy + r * 0.5f, px + r * 0.87f, cy + r * 0.5f, p)
                        fill(Pal.GOLD)
                        c.drawRoundRect(a + tw - 9.5f * u, ty + 1.6f * u, a + tw - 1.6f * u, ty + 5.4f * u, 1.9f * u, 1.9f * u, p)
                        txt(c, "NEW", a + tw - 5.55f * u, ty + 3.5f * u, 2.2f * u, INK, Paint.Align.CENTER)
                    }
                    2 -> {
                        fill(Pal.TEXT)
                        for (j in 0..2) c.drawCircle(px - 1.1f * u + j * 1.7f * u, cy + u - j * 1.05f * u, 0.34f * u, p)
                        stillBall(c, 0, px - 4.2f * u, cy + 2.6f * u, 2.3f * u, shadow = false)
                        stillBall(c, 3, px + 4.2f * u, cy - 2.4f * u, 2.3f * u, shadow = false)
                    }
                    3 -> eye(c, px, cy, 5.6f * u, Pal.PANEL_HI)
                    else -> {
                        val ang = -0.489f
                        val len = 15f * u
                        CueArt.draw(c, myCue, px - cos(ang) * len / 2f, cy - sin(ang) * len / 2f, ang, len, 255, 2.4f)
                    }
                }
                txt(c, labels[k], a + 18f * u, cy, size, Pal.TEXT)
            }) {
                when (k) {
                    0 -> screen = Screen.FRIENDS
                    1 -> if (!simBusy()) { watch = false; openOnline() }
                    2 -> if (!simBusy()) { watch = false; screen = Screen.DRILLS }
                    3 -> screen = Screen.WATCH
                    else -> screen = Screen.CUES
                }
            }
        }
    }

    /** The ways to play with other people: on this phone, on two, or a tournament. */
    private fun uiFriends() {
        btn(il + 3f * u, 3f * u, 16f * u, 8f * u, "‹ Back") { onBack() }
        val x = frameX()
        val w = frameW()
        val gw3 = (w - 6f * u) / 3f
        val names = arrayOf("One phone", "Two phones", "Tournament")
        val subs = arrayOf("Take turns", if (!inBrowser) "Wi-Fi or Bluetooth" else if (apkLink != null) "Open the app" else "In the Android app", "Knockout")
        // a phone that cannot run the app (an iPhone) is not offered two phones at all
        val shown = if (inBrowser && noApp) listOf(0, 2) else listOf(0, 1, 2)
        val gw = if (shown.size == 3) gw3 else (w - 3f * u) / 2f
        for ((slot, k) in shown.withIndex()) {
            val a = x + slot * (gw + 3f * u)
            val m = a + gw / 2f
            val y = 35f * u
            art(a, 17f * u, gw, 53f * u, { c, held ->
                card(c, a, 17f * u, gw, 53f * u, held, color = Pal.PANEL, rad = 3f * u)
                when (k) {
                    0 -> { humanAvatar(c, 0, m - 7.8f * u, y, 9f * u); humanAvatar(c, 1, m + 7.8f * u, y, 9f * u) }
                    1 -> {
                        for (s in 0..1) {
                            val px = m + (if (s == 0) -14.5f else 14.5f) * u
                            fill(0xFF0C1613.toInt())
                            c.drawRoundRect(px - 11.5f * u, y - 5.75f * u, px + 11.5f * u, y + 5.75f * u, 1.1f * u, 1.1f * u, p)
                            fill(Pal.felt[store.felt])
                            c.drawRoundRect(px - 10.4f * u, y - 4.65f * u, px + 10.4f * u, y + 4.65f * u, 0.5f * u, 0.5f * u, p)
                            stroke(Pal.TEXT, 0.4f * u)
                            c.drawRoundRect(px - 11.5f * u, y - 5.75f * u, px + 11.5f * u, y + 5.75f * u, 1.1f * u, 1.1f * u, p)
                            humanAvatar(c, s, px, y, 3.8f * u)
                        }
                        fill(Pal.GOLD)
                        for (j in -1..1) c.drawCircle(m + j * 1.5f * u, y, 0.45f * u, p)
                    }
                    else -> {
                        stroke(0xFF78877E.toInt(), 0.5f * u)
                        for (s in intArrayOf(-1, 1)) {
                            iconPath.rewind()
                            iconPath.moveTo(m + s * 17f * u, y - 7f * u)
                            iconPath.lineTo(m + s * 9f * u, y - 7f * u)
                            iconPath.lineTo(m + s * 9f * u, y + 7f * u)
                            iconPath.lineTo(m + s * 17f * u, y + 7f * u)
                            iconPath.moveTo(m + s * 9f * u, y)
                            iconPath.lineTo(m, y)
                            c.drawPath(iconPath, p)
                        }
                        humanAvatar(c, 0, m - 17f * u, y - 7f * u, 4.6f * u)
                        oppAvatar(c, store.opp, m - 17f * u, y + 7f * u, 4.6f * u)
                        humanAvatar(c, 1, m + 17f * u, y - 7f * u, 4.6f * u)
                        oppAvatar(c, if (store.watchA == store.opp) store.watchB else store.watchA, m + 17f * u, y + 7f * u, 4.6f * u)
                        fill(Pal.GOLD)
                        c.drawCircle(m, y, 4.4f * u, p)
                        txt(c, "1", m, y, 5.4f * u, INK, Paint.Align.CENTER)
                    }
                }
                txt(c, names[k], m, 55f * u, 6f * u, Pal.TEXT, Paint.Align.CENTER, maxW = gw - 4f * u)
                txt(c, subs[k], m, 62.5f * u, 3.4f * u, Pal.DIM, Paint.Align.CENTER, false, gw - 4f * u)
            }) {
                when (k) {
                    0 -> newGame { watch = false; startGame(Mode.TWO_PLAYER) }
                    1 -> if (inBrowser) twoPhonesInApp() else if (!simBusy()) { watch = false; openNearby() }
                    else -> openTourney()
                }
            }
        }
        if (store.kind == 0) ruleButton(x + w - 42f * u, 2f * u, 42f * u) { true }
        // the same match length as in the settings
        choices(x + 18f * u, 78f * u, w - 18f * u, 10f * u, listOf("Single", "Best of 3", "Best of 5", "Best of 7", "2 in a row"), store.format, 3.8f * u) { store.format = it }
    }

    private fun drawFriends(c: Canvas) {
        drawBackdrop(c)
        txt(c, "WITH FRIENDS", il + 23f * u, 7f * u, 6f * u, Pal.GOLD)
        tp.typeface = Pal.bold
        tp.textSize = 6f * u
        val tx = il + 26.5f * u + tp.measureText("WITH FRIENDS")
        txt(c, gameName(), tx, 7.4f * u, 3.4f * u, Pal.DIM, bold = false)
        txt(c, "Match", frameX(), 83f * u, 4.2f * u, Pal.TEXT)
    }

    /** What there is to watch: two computer players, or a saved replay. */
    private fun uiWatch() {
        btn(il + 3f * u, 3f * u, 16f * u, 8f * u, "‹ Back") { onBack() }
        val x = frameX()
        val w = (frameW() - 3f * u) / 2f
        for (k in 0..1) {
            val a = x + k * (w + 3f * u)
            val m = a + w / 2f
            val y = 41f * u
            art(a, 17f * u, w, 71f * u, { c, held ->
                card(c, a, 17f * u, w, 71f * u, held, color = Pal.PANEL, rad = 3f * u)
                if (k == 0) {
                    oppAvatar(c, store.watchA, m - 16f * u, y, 11.5f * u)
                    oppAvatar(c, store.watchB, m + 16f * u, y, 11.5f * u)
                    txt(c, "v", m, y, 7f * u, Pal.DIM, Paint.Align.CENTER)
                } else {
                    littleTable(c, m - 24f * u, y - 13f * u, 48f * u, 26f * u)
                    stillBall(c, 3, m - 14f * u, y + 5f * u, 2f * u)
                    stillBall(c, 8, m + 15f * u, y - 5f * u, 2f * u)
                    fill(Pal.TEXT)
                    c.drawCircle(m, y, 6.4f * u, p)
                    playSign(c, m - 0.2f * u, y, 3f * u, 0xFF14221C.toInt())
                }
                txt(c, if (k == 0) "Computer v computer" else "Replays", m, 67f * u, 6.4f * u, Pal.TEXT, Paint.Align.CENTER, maxW = w - 6f * u)
                txt(c, if (k == 0) "${surname(store.watchA)} v ${surname(store.watchB)}" else "Your saved games and shots", m, 75.5f * u, 3.6f * u, Pal.DIM, Paint.Align.CENTER, false, w - 10f * u)
            }) {
                if (k == 0) openOpponents(1) else if (!simBusy()) { loadSavedList(); screen = Screen.REPLAYS }
            }
        }
    }

    private val callNames = listOf("Any pocket", "Call the 8", "Call every shot")

    /** Shows how pockets are called in the next new game of 8-ball. A tap opens the choice, if it is [free] to be changed now. */
    private fun ruleButton(x: Float, y: Float, w: Float, free: () -> Boolean) {
        val size = oneSize(callNames, 4.4f * u, w - 11f * u)
        art(x, y, w, 10f * u, { c, held ->
            card(c, x, y, w, 10f * u, held)
            txt(c, callNames[store.call], x + 4f * u, y + 5f * u, size, Pal.TEXT)
            txt(c, "›", x + w - 3f * u, y + 4.6f * u, 6.4f * u, Pal.DIM, Paint.Align.RIGHT)
        }) {
            if (free() && !simBusy()) { callFrom = screen; screen = Screen.CALL }
        }
    }

    /** How pockets are called in new games of 8-ball. Tapping a card chooses it and goes back. */
    private fun uiCall() {
        btn(il + 3f * u, 3f * u, 16f * u, 8f * u, "‹ Back") { onBack() }
        val x = frameX()
        val w = (frameW() - 6f * u) / 3f
        val names = callNames
        val size = oneSize(names, 6f * u, w - 6f * u)
        // ball, where it lies and the pocket it is played to, as parts of the table
        val balls = arrayOf(intArrayOf(8, 60, 60, 2), intArrayOf(3, 30, 62, 3), intArrayOf(11, 40, 30, 0))
        for (k in 0..2) {
            val a = x + k * (w + 3f * u)
            val m = a + w / 2f
            art(a, 17f * u, w, 71f * u, { c, held ->
                // the one in force is marked
                card(c, a, 17f * u, w, 71f * u, held, k == store.call, Pal.PANEL, 3f * u)
                val tw = min(50f * u, w - 10f * u)
                val th = tw / 1.9f
                val l = m - tw / 2f
                val t = 41f * u - th / 2f
                littleTable(c, l, t, tw, th)
                val b = th * 0.055f
                for ((n, q) in balls.withIndex()) {
                    val bx = l + tw * q[1] / 100f
                    val by = t + th * q[2] / 100f
                    if (k == 2 || k == 1 && n == 0) {
                        // pockets along the top are 0 to 2, along the bottom 3 to 5
                        val px = l + b + (q[3] % 3) * (tw - 2f * b) / 2f
                        val py = t + b + (q[3] / 3) * (th - 2f * b)
                        stroke(0xB0FFFFFF.toInt(), 0.35f * u)
                        c.drawLine(bx, by, px + (bx - px) * 0.14f, py + (by - py) * 0.14f, p)
                        stroke(Pal.GOLD, 0.7f * u)
                        c.drawCircle(px, py, b * 1.5f, p)
                    }
                    stillBall(c, q[0], bx, by, 2.4f * u)
                }
                txt(c, names[k], m, 67f * u, size, if (k == store.call) Pal.GOLD else Pal.TEXT, Paint.Align.CENTER)
                txt(c, arrayOf("No need to call", "Name a pocket for the 8", "Name a pocket every time")[k], m, 75.5f * u, 3.6f * u, Pal.DIM, Paint.Align.CENTER, false, w - 6f * u)
            }) {
                store.call = k
                store.save()
                screen = callFrom
            }
        }
    }

    /** A table seen from above in the chosen cloth, without balls; [pockets] false for a very small one. */
    private fun littleTable(c: Canvas, x: Float, y: Float, w: Float, h: Float, pockets: Boolean = true) {
        val b = h * 0.055f
        fill(0xFF683C22.toInt())
        c.drawRoundRect(x, y, x + w, y + h, b * 1.2f, b * 1.2f, p)
        fill(Pal.felt[store.felt])
        c.drawRoundRect(x + b, y + b, x + w - b, y + h - b, b * 0.4f, b * 0.4f, p)
        if (!pockets) return
        fill(0xFF080A0A.toInt())
        for (i in 0..2) for (j in 0..1) c.drawCircle(x + b + i * (w - 2f * b) / 2f, y + b + j * (h - 2f * b), b * 0.95f, p)
    }

    /** A row of choices sharing the width [w] equally, the [current] one in gold. Choosing saves. */
    private fun choices(x: Float, y: Float, w: Float, h: Float, labels: List<String>, current: Int, most: Float, set: (Int) -> Unit) {
        val gap = 1.8f * u
        val cw = (w - gap * (labels.size - 1)) / labels.size
        val size = oneSize(labels, most, cw - 3f * u)
        for (k in labels.indices) {
            val a = x + k * (cw + gap)
            art(a, y, cw, h, { c, held ->
                if (k == current) goldCard(c, a, y, cw, h, held, 1.8f * u) else card(c, a, y, cw, h, held, rad = 1.8f * u)
                txt(c, labels[k], a + cw / 2f, y + h / 2f, size, if (k == current) INK else Pal.TEXT, Paint.Align.CENTER)
            }) {
                set(k)
                store.save()
            }
        }
    }

    /** A whole row that switches something on or off: [text] draws its words, the switch sits at the right end, centred on [cy]. */
    private fun toggle(x: Float, y: Float, w: Float, h: Float, cy: Float, on: Boolean, text: (Canvas) -> Unit, flip: () -> Unit) {
        art(x, y, w, h, { c, held ->
            text(c)
            val l = x + w - 12f * u
            fill(if (on) (if (held) Pal.shade(Pal.GOLD, 0.85f) else Pal.GOLD) else 0xFF0E1814.toInt())
            c.drawRoundRect(l, cy - 3.4f * u, l + 12f * u, cy + 3.4f * u, 3.4f * u, 3.4f * u, p)
            if (!on) {
                stroke(Pal.LINE, 0.3f * u)
                c.drawRoundRect(l, cy - 3.4f * u, l + 12f * u, cy + 3.4f * u, 3.4f * u, 3.4f * u, p)
            }
            fill(if (on) INK else Pal.DIM)
            c.drawCircle(if (on) l + 8.6f * u else l + 3.4f * u, cy, 2.5f * u, p)
        }, flip)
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
        val q = editCue
        btn(lay[0], 3f * u, 16f * u, 8f * u, "‹ Back") { onBack() }
        // each player of a two-player game here has a cue of their own
        for (k in 0..1) btn(lay[2] + lay[3] - (2 - k) * 22f * u + 1f * u, 3f * u, 21f * u, 8f * u, if (k == 0) store.p1 else store.p2, K_CHIP, cueFor == k) { cueFor = k }
        // the list ends on the same line as the inlay row beside it
        val listN = store.cues.size
        val rowH = (96.4f * u - 14f * u - (listN - 1) * 1.1f * u) / listN
        for (i in store.cues.indices) {
            btn(lay[0], 14f * u + i * (rowH + 1.1f * u), lay[1], rowH, store.cues[i].name, K_LIST, i == (if (cueFor == 1) store.cueIdx2 else store.cueIdx), i) {
                if (cueFor == 1) store.cueIdx2 = i else store.cueIdx = i
                store.save()
            }
        }
        val px = lay[2]
        val pw = lay[3]
        btn(px + pw - 37f * u, 15.5f * u, 17f * u, 6.5f * u, "Rename", K_CHIP) {
            prompt("Cue name", q.name) { q.name = it; store.save() }
        }
        btn(px + pw - 18.5f * u, 15.5f * u, 17f * u, 6.5f * u, "Reset", K_CHIP) {
            val i = if (cueFor == 1) store.cueIdx2 else store.cueIdx
            q.copyFrom(if (i == 0) store.mineBase else CueConfig.presets()[i - 1])
            store.save()
        }
        val sw = pw * 0.4f
        // every stat at 10 in games on this device; online and over Wi-Fi the cue plays as set
        val maxOn = store.maxOffline[cueFor]
        toggle(px, 84.5f * u, sw, 12f * u, 90.5f * u, maxOn, { c ->
            txt(c, "Max every stat", px, 88f * u, 3.8f * u, Pal.TEXT, maxW = sw - 14f * u)
            txt(c, if (maxOn) "Offline only: online it plays as set" else "${CueConfig.BUDGET - q.total()} of ${CueConfig.BUDGET} points left", px, 93.6f * u, 3f * u, Pal.DIM, bold = false, maxW = sw - 14f * u)
        }) {
            store.maxOffline[cueFor] = !maxOn
            store.save()
            if (!maxOn) {
                AlertDialog.Builder(act).setTitle("For offline games only")
                    .setMessage("Every stat goes to 10 in games on this device. Online and over Wi-Fi your cue plays as you set it, within ${CueConfig.BUDGET} points.")
                    .setPositiveButton("Got it", null)
                    .show()
            }
        }
        for (s in 0..3) {
            val y = 39f * u + s * 11.5f * u
            val pipW = sw / 10f
            for (k in 1..10) {
                btn(px + (k - 1) * pipW, y + 5f * u, pipW - 0.6f * u, 4.6f * u, "", K_PIP, k <= q.stat(s), if (maxOn) 1 else 0) { setStat(s, k) }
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
        val q = editCue
        val others = q.total() - q.stat(s)
        val cap = min(10, CueConfig.BUDGET - others)
        if (v > cap) toast("No points left. Lower another stat first")
        q.setStat(s, v.coerceIn(1, max(1, cap)))
        store.save()
    }

    /** Holds the screen one way up, or lets it turn over with the phone, as the player has chosen. */
    fun applyRotation() {
        (context as? Activity)?.requestedOrientation = when {
            store.autoRotate -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            store.flipped -> ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE
            else -> ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        }
    }

    /** The settings' open tab. It stays as it was while a face or the credits are looked at. */
    private var setTab = 0

    private fun setTabW(): Float = (frameW() * 0.22f).coerceIn(40f * u, 48f * u)
    private fun setPanelX(): Float = frameX() + setTabW() + 3f * u

    /** The left edge and the width of what stands in the settings' panel. */
    private fun setX(): Float = setPanelX() + 6f * u
    private fun setW(): Float = frameX() + frameW() - setPanelX() - 12f * u

    /** The table on the Table tab: its width, and its height. */
    private fun setTableH(): Float = min(45f * u, setW() * 0.6f / 1.9f)

    private fun uiSettings() {
        btn(il + 3f * u, 3f * u, 16f * u, 8f * u, "‹ Back") { onBack() }
        if (!localBuild) {
            btn(vw - ir - 27f * u, 3f * u, 24f * u, 8f * u, "Credits", K_CHIP) { screen = Screen.CREDITS }
            // for those who would like to give something back: in the room between the title and the credit
            tp.typeface = Pal.bold
            tp.textSize = 6f * u
            val from = il + 23f * u + tp.measureText("SETTINGS") + 3f * u
            tp.typeface = Pal.regular
            tp.textSize = 2.7f * u
            val to = makerX(vw - ir - 31f * u, 0) - 2.3f * u - 2f * u - tp.measureText("by $MAKER_NAME") - 3f * u
            val room = to - from
            if (room >= 20f * u) {
                val bw = min(36f * u, room)
                btn(to - bw, 3f * u, bw, 8f * u, if (bw >= 33f * u) "Support Moonrack" else "Support", K_PRIMARY) { openLink(SUPPORT_URL) }
            }
            // who made it, and where to find them: only in the public build
            for (k in 0..2) {
                val url = arrayOf(MAKER_SITE, MAKER_GITHUB, MAKER_LINKEDIN)[k]
                btn(makerX(vw - ir - 31f * u, k) - 3.4f * u, 3f * u, 6.8f * u, 8f * u, "", K_GHOST) { openLink(url) }
            }
        }
        val tabs = listOf("Match", "Rules", "Table", "Players", "Sound & screen")
        val tw = setTabW()
        val size = oneSize(tabs, 4.4f * u, tw - 18.5f * u)
        for (k in tabs.indices) {
            val tx = frameX()
            val ty = (17f + 15.5f * k) * u
            art(tx, ty, tw, 13f * u, { c, held ->
                val on = setTab == k
                card(c, tx, ty, tw, 13f * u, held, on)
                tabIcon(c, k, tx + 8f * u, ty + 6.5f * u, if (on) Pal.GOLD else Pal.TEXT)
                txt(c, tabs[k], tx + 16.5f * u, ty + 6.5f * u, size, if (on) Pal.GOLD else Pal.TEXT)
            }) { setTab = k }
        }
        val x = setX()
        val w = setW()
        when (setTab) {
            TAB_MATCH -> {
                choices(x, 27f * u, w, 11f * u, listOf("1 frame", "Best of 3", "Best of 5", "Best of 7", "2 in a row"), store.format, 4.2f * u) { store.format = it }
                choices(x, 56f * u, w, 11f * u, listOf("No limit", "20 seconds", "30 seconds", "45 seconds"), TIMERS.indexOf(store.timer).coerceAtLeast(0), 4.2f * u) { store.timer = TIMERS[it] }
                choices(x, 80f * u, w, 11f * u, listOf("Off", "Short", "Medium", "Long"), store.guide, 4.2f * u) { store.guide = it; store.save() }
            }
            TAB_RULES -> {
                val hw = (w - 6f * u) / 2f
                // two separate questions, kept together in one number
                choices(x, 30f * u, hw, 11f * u, listOf("Coin toss", "Roll for it"), store.breakRule shr 1, 4.2f * u) { store.breakRule = it * 2 + (store.breakRule and 1) }
                choices(x + hw + 6f * u, 30f * u, hw, 11f * u, listOf("Take turns", "Winner breaks"), store.breakRule and 1, 4.2f * u) { store.breakRule = (store.breakRule and 2) + it }
                toggle(x, 59f * u, w, 24f * u, 71.8f * u, store.missRule, { c ->
                    txt(c, "Snooker: foul and a miss", x, 69f * u, 4.6f * u, Pal.TEXT, maxW = w - 16f * u)
                    txt(c, "Miss the ball you had to hit, and the balls can go back", x, 75f * u, 3.3f * u, Pal.DIM, bold = false, maxW = w - 17f * u)
                }) { store.missRule = !store.missRule; store.save() }
            }
            TAB_TABLE -> {
                val sx = x + setTableH() * 1.9f + 6f * u
                val gap = 2.4f * u
                val sw = (x + w - sx - gap) / 2f
                for (k in Pal.felt.indices) btn(sx + (k % 2) * (sw + gap), 32f * u + (k / 2) * (10f * u + gap), sw, 10f * u, "", K_SWATCH, k == store.felt, Pal.felt[k]) {
                    store.felt = k
                    store.save()
                }
            }
            TAB_PLAYERS -> {
                val half = (w - 5f * u) / 2f
                val bw = (half - 6f * u) / 2f
                for (k in 0..1) {
                    val a = x + k * (half + 5f * u)
                    val look = { lookSeat = k; screen = Screen.LOOK }
                    btn(a + half / 2f - 15f * u, 24f * u, 30f * u, 30f * u, "", K_GHOST) { look() }
                    val labels = listOf("Rename", "Change face")
                    val ls = oneSize(labels, 4.2f * u, bw - 3f * u)
                    for (q in 0..1) {
                        val bx = a + 2f * u + q * (bw + 2f * u)
                        art(bx, 71f * u, bw, 12f * u, { c, held ->
                            card(c, bx, 71f * u, bw, 12f * u, held)
                            txt(c, labels[q], bx + bw / 2f, 77f * u, ls, Pal.TEXT, Paint.Align.CENTER)
                        }) {
                            if (q == 1) look()
                            else prompt("Player ${k + 1} name", if (k == 0) store.p1 else store.p2) {
                                if (k == 0) {
                                    store.p1 = it
                                    // tied together: the online name follows player 1
                                    if (store.netAsP1) store.netName = it
                                } else store.p2 = it
                                store.save()
                            }
                        }
                    }
                }
            }
            else -> {
                val now = if (!store.sound) 0 else if (store.crowd) 2 else 1
                val labels = listOf("Off", "Table", "Table and crowd")
                val cw = (w - 3.6f * u) / 3f
                val ls = oneSize(labels, 4.2f * u, cw - 4f * u)
                for (k in 0..2) {
                    val a = x + k * (cw + 1.8f * u)
                    art(a, 30f * u, cw, 22f * u, { c, held ->
                        val on = k == now
                        if (on) goldCard(c, a, 30f * u, cw, 22f * u, held) else card(c, a, 30f * u, cw, 22f * u, held)
                        speaker(c, a + cw / 2f - 0.5f * u, 38.4f * u, k, if (on) INK else Pal.TEXT)
                        txt(c, labels[k], a + cw / 2f, 47f * u, ls, if (on) INK else Pal.TEXT, Paint.Align.CENTER)
                    }) {
                        store.sound = k >= 1
                        store.crowd = k == 2
                        sfx.enabled = store.sound
                        sfx.crowdOn = store.crowd
                        // one ball against another, to hear what was chosen
                        if (store.sound) sfx.play(Sound.BALL, 0.5f)
                        store.save()
                    }
                }
                toggle(x, 64f * u, w, 19f * u, 73f * u, store.autoRotate, { c ->
                    txt(c, "Turn the screen with the phone", x, 70f * u, 5f * u, Pal.TEXT, maxW = w - 16f * u)
                    txt(c, "When you hold it the other way up", x, 77f * u, 3.3f * u, Pal.DIM, bold = false, maxW = w - 18f * u)
                }) {
                    // switched off, the screen stays the way up it is now
                    if (store.autoRotate) store.flipped = display?.rotation.let { r -> r == Surface.ROTATION_180 || r == Surface.ROTATION_270 }
                    store.autoRotate = !store.autoRotate
                    applyRotation()
                    store.save()
                }
            }
        }
    }

    private fun tabIcon(c: Canvas, k: Int, x: Float, y: Float, color: Int) {
        when (k) {
            TAB_MATCH -> for (j in 0..2) {
                if (j == 0) fill(color) else stroke(color, 0.45f * u)
                c.drawCircle(x + (j - 1) * 3.9f * u, y, (if (j == 0) 1.7f else 1.5f) * u, p)
            }
            TAB_RULES -> {
                fill(color)
                for (j in -1..1) {
                    c.drawCircle(x - 4.4f * u, y + j * 3f * u, 0.65f * u, p)
                    c.drawRoundRect(x - 2.4f * u, y + j * 3f * u - 0.5f * u, x + 4.6f * u, y + j * 3f * u + 0.5f * u, 0.5f * u, 0.5f * u, p)
                }
            }
            TAB_TABLE -> littleTable(c, x - 6f * u, y - 3.2f * u, 12f * u, 6.4f * u, false)
            TAB_PLAYERS -> { humanAvatar(c, 0, x - 2.7f * u, y, 3.3f * u); humanAvatar(c, 1, x + 2.7f * u, y, 3.3f * u) }
            else -> speaker(c, x, y, if (!store.sound) 0 else if (store.crowd) 2 else 1, color)
        }
    }

    /** A loudspeaker: a cross for no sound, one wave for the table, two with the crowd. */
    private fun speaker(c: Canvas, x: Float, y: Float, waves: Int, color: Int) {
        fill(color)
        iconPath.rewind()
        iconPath.moveTo(x - 4f * u, y - 1.4f * u)
        iconPath.lineTo(x - 2f * u, y - 1.4f * u)
        iconPath.lineTo(x + 0.6f * u, y - 3.6f * u)
        iconPath.lineTo(x + 0.6f * u, y + 3.6f * u)
        iconPath.lineTo(x - 2f * u, y + 1.4f * u)
        iconPath.lineTo(x - 4f * u, y + 1.4f * u)
        iconPath.close()
        c.drawPath(iconPath, p)
        stroke(color, 0.65f * u)
        for (k in 1..waves) {
            val r = (0.6f + 2f * k) * u
            c.drawArc(x + 0.8f * u - r, y - r, x + 0.8f * u + r, y + r, -48f, 96f, false, p)
        }
        if (waves == 0) {
            c.drawLine(x + 2f * u, y - 1.7f * u, x + 5.4f * u, y + 1.7f * u, p)
            c.drawLine(x + 2f * u, y + 1.7f * u, x + 5.4f * u, y - 1.7f * u, p)
        }
    }

    private fun setHead(c: Canvas, s: String, x: Float, y: Float) = txt(c, s, x, y * u, 5f * u, Pal.TEXT)
    private fun setHint(c: Canvas, s: String, x: Float, y: Float, w: Float) = txt(c, s, x, y * u, 3.3f * u, Pal.DIM, bold = false, maxW = w)

    private fun rule(c: Canvas, x: Float, y: Float, w: Float) {
        fill(Pal.LINE)
        c.drawRect(x, y, x + w, y + max(1f, 0.2f * u), p)
    }

    private fun drawSetMatch(c: Canvas, x: Float, w: Float) {
        setHead(c, "Match length", x, 21f)
        val hints = arrayOf("One frame decides it", "First to win 2 frames", "First to win 3 frames", "First to win 4 frames", "First to win 2 frames in a row")
        setHint(c, hints[store.format], x, 43f, w)
        setHead(c, "Time for each shot", x, 50f)
        setHead(c, "Aiming line", x, 74f)
        setHint(c, "Online games always show the medium line", x + w * 0.42f, 74f, w * 0.58f)
    }

    private fun drawSetRules(c: Canvas, x: Float, w: Float) {
        val hw = (w - 6f * u) / 2f
        setHead(c, "First break", x, 25f)
        setHint(c, if (store.breakRule >= 2) "Both roll a ball, nearest the cushion starts" else "A coin decides who starts", x, 46f, hw)
        setHead(c, "Next breaks", x + hw + 6f * u, 25f)
        setHint(c, if (store.breakRule and 1 == 1) "Win a frame, break the next" else "You break one, they break one", x + hw + 6f * u, 46f, hw)
        rule(c, x, 52.5f * u, w)
    }

    private fun drawSetTable(c: Canvas, x: Float, w: Float) {
        val th = setTableH()
        val tw = th * 1.9f
        val ty = 45.5f * u - th / 2f
        littleTable(c, x, ty, tw, th)
        // how far the same shot rolls: it changes as the slider moves
        val cy = ty + th * 0.5f
        val x0 = x + tw * 0.14f
        val x1 = x + tw * (0.56f + 0.27f * store.cloth)
        val light = 0x8CFFFFFF.toInt()
        val n = ((x1 - x0) / (2.3f * u)).toInt()
        fill(light)
        for (k in 1..n) c.drawCircle(x0 + k * (x1 - x0) / (n + 0.6f), cy, 0.38f * u, p)
        stroke(light, 0.35f * u)
        c.drawCircle(x0, cy, 1.9f * u, p)
        stillBall(c, 0, x1, cy, 2.1f * u)
        stillBall(c, 3, x + tw * 0.72f, ty + th * 0.24f, 2.1f * u)
        stillBall(c, 8, x + tw * 0.86f, ty + th * 0.74f, 2.1f * u)
        stillBall(c, 9, x + tw * 0.36f, ty + th * 0.8f, 2.1f * u)
        setHead(c, "Cloth", x + tw + 6f * u, 26f)
        setHead(c, "Speed", x, 81f)
        // the slider: grip and spin to the left, speed to the right
        val y = clothY()
        val a = clothX0()
        val b = clothX1()
        txt(c, "Slow", x + 20f * u, y, 3.8f * u, Pal.DIM)
        txt(c, "Fast", x + w, y, 3.8f * u, Pal.DIM, Paint.Align.RIGHT)
        fill(0xFF0E1814.toInt())
        c.drawRoundRect(a, y - 0.8f * u, b, y + 0.8f * u, 0.8f * u, 0.8f * u, p)
        val mid = (a + b) / 2f
        val kx = mid + store.cloth * (b - a) / 2f
        fill(Pal.GOLD)
        c.drawRoundRect(min(mid, kx), y - 0.8f * u, max(mid, kx), y + 0.8f * u, 0.8f * u, 0.8f * u, p)
        fill(Pal.DIM)
        for (k in 0..8) c.drawCircle(a + k * (b - a) / 8f, y, (if (k == 4) 0.8f else 0.45f) * u, p)
        fill(if (touchMode == T_CLOTH) Pal.GOLD else Pal.TEXT)
        c.drawCircle(kx, y, 3.2f * u, p)
    }

    private fun clothY(): Float = 81f * u
    private fun clothX0(): Float = setX() + 33f * u
    private fun clothX1(): Float = setX() + setW() - 12.5f * u

    private fun drawSetPlayers(c: Canvas, x: Float, w: Float) {
        val half = (w - 5f * u) / 2f
        for (k in 0..1) {
            val m = x + k * (half + 5f * u) + half / 2f
            humanAvatar(c, k, m, 39f * u, 14.5f * u)
            txt(c, if (k == 0) store.p1 else store.p2, m, 61.5f * u, 5.6f * u, Pal.TEXT, Paint.Align.CENTER, maxW = half - 2f * u)
        }
        fill(Pal.LINE)
        c.drawRect(x + w / 2f, 24f * u, x + w / 2f + max(1f, 0.2f * u), 85f * u, p)
    }

    private fun drawSetSound(c: Canvas, x: Float, w: Float) {
        setHead(c, "Sound", x, 25f)
        rule(c, x, 59f * u, w)
    }

    /** Lifts the cues' point limit, or puts it back, asking first when that would lower a cue. */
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

    /** Where each row of the face editor starts: a caption, then its swatches or choices; the hair styles take two lines. */
    private fun lookY(row: Int): Float {
        val heights = floatArrayOf(10.6f, 10.6f, 11.2f, 19.4f, 11.2f, 11.2f, 10.6f)
        var y = 14f * u
        for (k in 0 until row) y += heights[k] * u
        return y
    }

    private fun uiLook() {
        btn(il + 3f * u, 3f * u, 16f * u, 8f * u, "‹ Back") { onBack() }
        val t = lookTraits
        val x = lookX()
        val w = vw - ir - 3f * u - x
        fun put(pos: Int, ch: Char) {
            val full = t.padEnd(6, '0')
            lookTraits = full.substring(0, pos) + ch + full.substring(pos + 1)
        }
        // the choices sit on one grid of five columns, wrapping to a second line when there are more
        val gap = 1.5f * u
        val cw = (w - 4f * gap) / 5f
        fun chips(row: Int, labels: Array<String>, current: Int, set: (Int) -> Unit) {
            for (k in labels.indices) btn(x + (k % 5) * (cw + gap), lookY(row) + 3.6f * u + (k / 5) * 8.2f * u, cw, 6.8f * u, labels[k], K_CHIP, k == current) { set(k) }
        }
        // the swatches on a grid of twelve
        val sw = (w + 0.7f * u) / 12f
        swatchRow(x, lookY(0) + 3.6f * u, sw, Face.SKIN, Face.SKIN[t[0] - '0']) { put(0, '0' + Face.SKIN.indexOf(it)) }
        swatchRow(x, lookY(1) + 3.6f * u, sw, Face.HAIR, Face.HAIR[Face.HAIR_KEYS.indexOf(t[1])]) { put(1, Face.HAIR_KEYS[Face.HAIR.indexOf(it)]) }
        chips(2, Face.SHAPE_NAMES, if (t.length > 5) t[5] - '0' else 0) { put(5, '0' + it) }
        chips(3, Face.STYLE_NAMES, t[2] - '0') { put(2, '0' + it) }
        chips(4, Face.BEARD_NAMES, t[3] - '0') { put(3, '0' + it) }
        chips(5, arrayOf("No glasses", "Glasses"), t[4] - '0') { put(4, '0' + it) }
        swatchRow(x, lookY(6) + 3.6f * u, sw, CueConfig.COLORS, lookBg) { lookBg = it }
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
        for (i in names.indices) txt(c, names[i].uppercase(), lookX(), lookY(i) + 1.6f * u, 2.4f * u, Pal.DIM)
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
        if (!oppHinted) {
            oppHinted = true
            toast(if (pick > 0) "Tap a card to set a player  ·  hold for stats" else "Tap to choose  ·  hold for stats")
        }
    }

    private var oppHinted = false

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
        btn(oppIconsX() - 30f * u, 3f * u, 28.5f * u, 8f * u, "Sort: " + sortNames[store.oppSort], K_CHIP) {
            store.oppSort = (store.oppSort + 1) % 4
            store.save()
            sortOpponents()
            oppScroll = 0f
        }
        for (k in 0..2) btn(oppIconsX() + k * 8.4f * u, 3f * u, 7.6f * u, 8f * u, "", K_GHOST) {
            val keep = if (oppPick == 0) store.opp else store.watchA
            store.oppView = k
            store.save()
            oppScrollTo(keep)
        }
        if (oppPick > 0) {
            btn(right - 30f * u, 3f * u, 30f * u, 8f * u, "Watch", K_PRIMARY) { newGame { watch = true; startGame(Mode.VS_AI) } }
            btn(right - 68f * u, 3f * u, 36f * u, 8f * u, "2  " + oppName(store.watchB), if (oppPick == 2) K_PRIMARY else K_CHIP) { oppPick = 2 }
            btn(right - 106f * u, 3f * u, 36f * u, 8f * u, "1  " + oppName(store.watchA), if (oppPick == 1) K_PRIMARY else K_CHIP) { oppPick = 1 }
            return
        }
        btn(right - 30f * u, 3f * u, 30f * u, 8f * u, "Play", K_PRIMARY) { newGame { watch = false; startGame(Mode.VS_AI) } }
        btn(right - 50f * u, 3f * u, 18f * u, 8f * u, "Rename", K_CHIP) {
            val i = store.opp
            prompt("Opponent name", oppName(i)) { store.oppNames[i] = it; store.save(); sortOpponents() }
        }
        btn(right - 65.5f * u, 3f * u, 14f * u, 8f * u, "+ New", K_CHIP) {
            if (store.custom.size >= AiProfile.MAX_CUSTOM) toast("${AiProfile.MAX_CUSTOM} players is the limit. Delete one first") else openEditor()
        }
    }

    private val fadePaint = Paint().apply { xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.DST_IN) }

    /** In a layer: fades what was drawn to nothing at [top], to full over [h] below it. */
    private fun fadeTop(c: Canvas, top: Float, h: Float) {
        fadePaint.shader = LinearGradient(0f, top, 0f, top + h, 0x00000000, 0xFF000000.toInt(), Shader.TileMode.CLAMP)
        c.drawRect(0f, top, vw, top + h, fadePaint)
    }

    private fun drawOpponents(c: Canvas) {
        drawBackdrop(c)
        txt(c, if (oppPick > 0) "WATCH" else "OPPONENTS", il + 23f * u, 7f * u, 6f * u, Pal.GOLD)
        if (oppPick == 0) {
            // the record against all of them, where there is room for it
            tp.typeface = Pal.bold
            tp.textSize = 6f * u
            val rx = il + 26f * u + tp.measureText("OPPONENTS")
            if (oppIconsX() - 32f * u - rx >= 10f * u) {
                txt(c, "${store.wins} won", rx, 5.2f * u, 2.8f * u, Pal.TEXT)
                txt(c, "${store.losses} lost", rx, 9.1f * u, 2.8f * u, Pal.DIM)
            }
        }
        // layout icons: names, small cards, full cards
        for (k in 0..2) {
            val x = oppIconsX() + k * 8.4f * u
            val y = 3f * u
            val on = store.oppView == k
            panel(c, x, y, x + 7.6f * u, y + 8f * u, 1.6f * u, if (on) Pal.GOLD else Pal.PANEL)
            fill(if (on) 0xFF14100A.toInt() else Pal.TEXT)
            val l = x + 1.9f * u
            val t = y + 2.2f * u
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
        // the grid scrolls under the header and fades out just below it, so no card is cut off mid-name
        val layer = c.saveLayer(0f, 13f * u, vw, vh, null)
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
        fadeTop(c, 13f * u, 3f * u)
        c.restoreToCount(layer)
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

    /** When set, portraits are drawn mirrored, looking the other way. */
    private var mirrored = false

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
        val n = net
        if (n != null) portrait(c, "net:${n.faces[i]}:${n.bgs[i]}", Face.human(n.faces[i], n.bgs[i]), n.bgs[i], ax, ay, rad)
        else if (mode == Mode.VS_AI && (watch || i == 1)) oppAvatar(c, seatOpp(i), ax, ay, rad) else humanAvatar(c, i, ax, ay, rad)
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
        if (mirrored) c.scale(-1f, 1f, ax, ay)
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
            txt(c, labels[k], x + 0.4f * u, r.top + 16.9f * u, 2.4f * u, Pal.DIM)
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
        swatchRow(left, 76.5f * u, cardW / 12f, CueConfig.COLORS, e.color) { e.color = it; edited() }
        btn(left + cardW - 24f * u, 68.5f * u, 24f * u, 7f * u, "Change face", K_CHIP) { lookSeat = LOOK_NEW; screen = Screen.LOOK }
        // stats
        val sx = lay[0]
        val sw = lay[1]
        for (s in 1..4) {
            val y = editRowY(s) + 4.8f * u
            val pipW = sw / 10f
            val cur = editPip(s)
            for (k in 1..10) btn(sx + (k - 1) * pipW, y, pipW - 0.6f * u, 4.6f * u, "", K_PIP, k <= cur) { setEditPip(s, k) }
        }
        // the rating is a number from 40 to 99, not a scale of ten: a stepper, five at a time or one
        val ry = editRowY(0) + 4f * u
        val bw = (sw - 4f * 1.2f * u - 16f * u) / 4f
        val steps = intArrayOf(-5, -1, 1, 5)
        for ((k, d) in steps.withIndex()) {
            val bx = sx + k * (bw + 1.2f * u) + (if (k >= 2) 16f * u else 0f)
            btn(bx, ry, bw, 5.6f * u, (if (d < 0) "−" else "+") + kotlin.math.abs(d), K_CHIP) {
                e.rating = (e.rating + d).coerceIn(PlayerSpec.MIN_RATING, 99); edited()
            }
        }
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
            if (s > 0) txt(c, "${vals[s]}", sx + 15.5f * u, y, 3.3f * u, Pal.GOLD)
            txt(c, hints[s], sx + sw - 0.6f * u, y, 2.3f * u, Pal.DIM, Paint.Align.RIGHT, false, sw - 23f * u)
        }
        // the rating, between its steppers
        val bw = (sw - 4f * 1.2f * u - 16f * u) / 4f
        txt(c, "${e.rating}", sx + 2f * (bw + 1.2f * u) + 8f * u - 0.6f * u, editRowY(0) + 6.8f * u, 4.4f * u, Pal.GOLD, Paint.Align.CENTER)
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
            val x = ox + Table.W * sc / 2 - w / 2
            var y = pauseTop() + 16f * u
            // the rest of the computer's turn can be run through at speed
            val fast = aiTurn && !remoteTurn && phase != Phase.OVER && lag < 0
            btn(x, y, if (fast) w / 2f - 0.75f * u else w, 10f * u, "Resume", K_PRIMARY) { paused = false }
            if (fast) btn(x + w / 2f + 0.75f * u, y, w / 2f - 0.75f * u, 10f * u, "Fast forward") {
                paused = false
                rush = game.current
            }
            y += 12.5f * u
            // giving the frame up is only open to a player who needs the other to foul
            val give = !aiTurn && phase == Phase.AIM && game.canConcede(world)
            btn(x, y, if (give) w / 2f - 0.75f * u else w, 10f * u, "Restart", if (net != null) K_GHOST else 0) { if (net == null) startGame(mode) }
            if (give) btn(x + w / 2f + 0.75f * u, y, w / 2f - 0.75f * u, 10f * u, "Concede") { choice(EightBall.CONCEDE) }
            y += 12.5f * u
            btn(x, y, w, 10f * u, "Sound: " + soundName()) { cycleSound() }
            y += 12.5f * u
            if (mouse) {
                btn(x, y, w, 10f * u, "Mouse controls") { paused = false; controls = true }
                y += 12.5f * u
            }
            if (tall) {
                btn(x, y, w, 10f * u, "Replay last shot") {
                    if (shots.isEmpty()) toast("No shots to replay yet") else { paused = false; showReplay(shots.size - 1) }
                }
                y += 12.5f * u
            }
            btn(x, y, w, 10f * u, if (tour != null) "Tournament" else "Main menu") { leaveGame() }
            return
        }
        if (replay >= 0) {
            val gap = 1.5f * u
            // a saved single shot has nothing to step through or save again
            val single = viewing && shots.size == 1
            val labels = if (single) listOf("Again", "Close") else listOf("‹ Previous", "Again", "Next ›", if (rpAuto) "Stop" else "Play all", "Save shot", if (viewing) "Close" else "Back to game")
            // along the top bar, where the players' panels are during play; in snooker down the strip
            val x0 = il + 35f * u
            val bw = if (tall) stripR() - stripL() else min(30f * u, (vw - ir - 15f * u - x0 - (labels.size - 1) * gap) / labels.size)
            val y = 2f * u
            for (k in labels.indices) {
                val name = labels[k]
                val last = k == labels.size - 1
                val bx = if (tall) stripL() else x0 + k * (bw + gap)
                val by = if (tall) (RP_CARD + 2.5f) * u + k * (9f * u + gap) else y
                btn(bx, by, bw, 9f * u, name, if (last) K_PRIMARY else if (name == "Stop") K_CHIP else 0, name == "Stop") {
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
        if (phase == Phase.OVER && drill != null && mode == Mode.PRACTICE) {
            val d = drill!!
            val w = 21.8f * u
            val gap = 1.5f * u
            val x0 = vw / 2 - 2f * w - 1.5f * gap
            val list = Drills.of(d.game)
            val nextDrill = list.getOrNull(list.indexOf(d) + 1)
            btn(x0, 58f * u, w, 10f * u, "Try again", K_PRIMARY) { startGame(Mode.PRACTICE) }
            btn(x0 + (w + gap), 58f * u, w, 10f * u, if (nextDrill != null) "Next drill" else "All drills") {
                if (nextDrill != null) { drill = nextDrill; startGame(Mode.PRACTICE) } else leaveGame()
            }
            btn(x0 + 2 * (w + gap), 58f * u, w, 10f * u, "Watch replay") {
                if (shots.isEmpty()) toast("No shots to replay") else { rpAuto = true; showReplay(0) }
            }
            btn(x0 + 3 * (w + gap), 58f * u, w, 10f * u, "Practice") { leaveGame() }
            return
        }
        if (phase == Phase.OVER) {
            val w = 21.8f * u
            val gap = 1.5f * u
            val x0 = vw / 2 - 2f * w - 1.5f * gap
            val n = net
            if (tour != null && matchOver) btn(x0, 58f * u, w, 10f * u, "Tournament", K_PRIMARY) { leaveGame() }
            else if (n != null && matchOver) {
                // either player asks for another match, and the other is asked on their screen
                if (n.askedBy) {
                    val pw = 25f * u
                    btn(vw / 2 - pw - gap / 2, 55f * u, pw, 10f * u, "Play again", K_PRIMARY) { acceptRematch(n) }
                    btn(vw / 2 + gap / 2, 55f * u, pw, 10f * u, "No thanks") { n.askedBy = false; n.link.send("NO") }
                    return
                }
                when {
                    n.declined -> btn(x0, 58f * u, w, 10f * u, "No rematch", K_CHIP, true) {}
                    n.asked -> btn(x0, 58f * u, w, 10f * u, "Asked…", K_CHIP, true) {}
                    else -> btn(x0, 58f * u, w, 10f * u, "Rematch", K_PRIMARY) { n.asked = true; n.link.send("ASK") }
                }
            }
            else if (n != null && !n.host) btn(x0, 58f * u, w, 10f * u, "Host decides", K_GHOST) {}
            else if (matchOver) btn(x0, 58f * u, w, 10f * u, "Rematch", K_PRIMARY) { startGame(mode) }
            else btn(x0, 58f * u, w, 10f * u, "Next frame", K_PRIMARY) { n?.link?.send("NEXT"); nextFrame() }
            btn(x0 + (w + gap), 58f * u, w, 10f * u, "Watch replay") {
                if (shots.isEmpty()) toast("No shots to replay") else {
                    rpAuto = true
                    showReplay(0)
                }
            }
            // a game is kept only when asked for
            btn(x0 + 2 * (w + gap), 58f * u, w, 10f * u, if (frameSaved) "Saved" else "Save game", K_CHIP, frameSaved) {
                if (!frameSaved && shots.isNotEmpty() && game.winner >= 0) {
                    saveGame((if (game.nine) "9-Ball  ·  " else if (game.snooker) "Snooker  ·  " else "") + "${nameOf(0).substringAfterLast(' ')} v ${nameOf(1).substringAfterLast(' ')}  ·  ${nameOf(game.winner).substringAfterLast(' ')} won")
                    frameSaved = true
                }
            }
            btn(x0 + 3 * (w + gap), 58f * u, w, 10f * u, if (tour != null && !matchOver) "Tournament" else "Main menu") { leaveGame() }
            return
        }
        if (spinOpen) return
        btn(il + 2f * u, 2f * u, 9f * u, 9f * u, "", K_GHOST) { paused = true }
        if (lag >= 0) return
        if (tall && (choosing() || losing())) {
            // what can be asked for, one under the other on the other player's card
            val bw = stripR() - stripL() - 1.2f * u
            val n = stripButtons()
            // one or two are centred in the room at the foot of the card; three take the portrait's place too
            val card = if (game.current == 1) 13f * u else vh - 37f * u
            var y = card + if (n == 3) 10.2f * u else 18.6f * u + (15.2f * u - (n * 8f - 0.8f) * u) / 2
            fun pick(label: String, sel: Boolean = false, on: () -> Unit) {
                btn(stripL() + 0.6f * u, y, bw, 7.2f * u, label, if (sel) K_CHIP else 0, sel, 0, on)
                y += 8f * u
            }
            if (choosing()) pick("Play again") { choice(EightBall.PLAY_AGAIN) }
            if (choosing() && game.canPutBack) pick("Put back") { choice(EightBall.PUT_BACK) }
            // it ends the frame, so one stray tap beside the fine aim is not enough
            if (losing()) pick(if (giveUp) "Sure?" else "Concede", giveUp) { if (giveUp) choice(EightBall.CONCEDE) else giveUp = true }
        }
        if (!tall) {
            btn(il + 23f * u, 2f * u, 9f * u, 9f * u, "", K_GHOST) {
                if (shots.isEmpty()) toast("No shots to replay yet") else showReplay(shots.size - 1)
            }
            btn(il + 12.5f * u, 2f * u, 9f * u, 9f * u, "", K_GHOST) {
                cycleSound()
                toast("Sound: " + soundName())
            }
        }
        // no spin button, and so no click, while the computer plays and the icon is hidden
        if (!aiTurn) btn(if (tall) stripL() - 1f * u else vw - ir - 24f * u, 1f * u, if (tall) stripR() - stripL() + 2f * u else 23f * u, 11f * u, "", K_GHOST) {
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
                } else if (screen == Screen.SETTINGS && setTab == TAB_TABLE && abs(y - clothY()) < 4.5f * u && x > clothX0() - 4f * u && x < clothX1() + 4f * u) {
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
    private fun onWheel(x: Float): Boolean = if (tall) x > stripL() - 1.5f * u else x > ox + (Table.W + TableArt.RAIL) * sc

    /**
     * Set by the browser for a mouse, which plays differently from a finger: the right button aims, the
     * wheel is the fine aim, letting go of the power bar keeps the power, and a double click shoots.
     */
    var mouse = false

    /** The mouse controls, on a card over the game: shown at the first game played with a mouse, and from the pause menu. */
    private var controls = false
    private val webPrefs by lazy { act.getSharedPreferences("web", android.content.Context.MODE_PRIVATE) }

    /** Set by the browser: there is no Wi-Fi or Bluetooth link to other phones from a web page. */
    var inBrowser = false

    /** Set by the browser on a phone that cannot run the Android app. */
    var noApp = false

    /**
     * Where the browser on an Android phone sends "Open the app": Chrome opens Moonrack if it is
     * installed, and otherwise downloads it.
     */
    private fun appIntent(apk: String): String =
        "intent://open#Intent;scheme=moonrack;package=dev.rackrun.pool;S.browser_fallback_url=" + jsEscape(apk) + ";end"

    private fun jsEscape(s: String): String = s.replace(":", "%3A").replace("/", "%2F")

    private fun openApp() {
        val url = apkLink ?: return
        act.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(appIntent(url))))
    }

    /** Two phones play over Wi-Fi or Bluetooth, which only the app can reach: say so, with the app a tap away. */
    private fun twoPhonesInApp() {
        if (apkLink != null) {
            AlertDialog.Builder(act)
                .setTitle("Play on two phones in the app")
                .setMessage("Two phones connect over Wi-Fi or Bluetooth in the Moonrack Android app. Open it, or get it if it isn't on this phone yet.")
                .setPositiveButton("Open the app") { _, _ -> openApp() }
                .setNegativeButton("Close", null)
                .show()
            return
        }
        val b = AlertDialog.Builder(act)
            .setTitle("Two phones need the app")
            .setMessage("A web page can't connect to another phone over Wi-Fi or Bluetooth, so playing on two phones works in the Moonrack Android app. Here you can take turns on one device, or play the computer.\n\nPlaying online from the browser is coming.")
        val url = apkLink
        if (url != null) {
            b.setPositiveButton("Get the app") { _, _ -> act.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url))) }
            b.setNegativeButton("Close", null)
        } else b.setPositiveButton("OK", null)
        b.show()
    }

    /** Set by the browser on an Android phone: where the app's APK downloads from. */
    var apkLink: String? = null

    /** With a mouse the power bar is a slider: the cue's tip goes to where it is clicked or dragged. */
    private fun powerAtY(y: Float): Float {
        val r = powerRect
        val tt = r.top + 2.2f * u
        val tb = r.bottom - 8f * u
        return ((y - tt - 1.2f * u) / ((tb - tt) * 0.56f)).coerceIn(0f, MAX_POWER)
    }

    /** With a mouse each player's cue keeps the power they last shot with, from halfway at the start. */
    private val keptPower = floatArrayOf(0.5f, 0.5f)

    /** Where the cue rests at the start of a turn: with a mouse, where that player last left it. */
    private fun restPower(): Float = if (mouse && !aiTurn && lag < 0) keptPower[game.current.coerceIn(0, 1)] else 0f

    private fun mouseCanAim(): Boolean =
        screen == Screen.GAME && !paused && !controls && phase == Phase.AIM && !aiTurn && replay < 0 && lag < 0 && rush < 0 && !spinOpen

    /** The right button, pressed or dragged: points the cue at the mouse. */
    fun mouseAim(x: Float, y: Float) {
        if (!mouseCanAim() || touchMode == T_CUE) return
        val c = world.balls[0]
        angle = atan2(y - (oy + c.y * sc), x - (ox + c.x * sc))
        tapAimed = true
        invalidate()
    }

    /** The mouse pointer to show at ([x], [y]): 0 the arrow, 1 an open hand over a ball in hand, 2 a closed hand moving it. */
    fun mouseCursor(x: Float, y: Float): Int {
        if (touchMode == T_CUE) return 2
        if (!mouseCanAim() || !game.ballInHand) return 0
        val c = world.balls[0]
        if (c.potted) return 0
        return if (hypot(x - (ox + c.x * sc), y - (oy + c.y * sc)) < max(2.4f * Table.R * sc, 5f * u)) 1 else 0
    }

    /** The wheel: fine aim, by [notches] (one click of a wheel is about one). */
    fun mouseWheel(notches: Float) {
        if (screen == Screen.OPPONENTS && oppDetail < 0) {
            // the list of players scrolls, a card's height every few clicks
            oppScroll = (oppScroll + notches * 6f * u).coerceIn(0f, oppMaxScroll())
            invalidate()
            return
        }
        if (!mouseCanAim()) return
        val dy = notches * 1.2f * u
        angle += dy / u * 0.0012f
        turnWheel(dy)
        invalidate()
    }

    /** A double click: takes the shot at the power set on the bar. */
    fun mouseShoot() {
        if (screen != Screen.GAME || paused || controls || phase != Phase.AIM || aiTurn || replay >= 0 || rush >= 0) return
        if (power <= 0.03f) {
            toast("Click the power bar to set the power, then double-click")
            return
        }
        if (lag < 0) keptPower[game.current.coerceIn(0, 1)] = power
        spinOpen = false
        shoot()
        invalidate()
    }

    private fun gameDown(x: Float, y: Float) {
        if (controls) {
            controls = false
            return
        }
        if (paused) {
            // a touch anywhere off the pause menu's buttons carries on with the game
            paused = false
            return
        }
        if (phase == Phase.OVER) return
        if (rush >= 0) {
            rush = -1
            return
        }
        if (replay >= 0) return
        if (lag >= 0) {
            // during the lag only the power bar is live: the shot is straight down the table
            if (lag == 2) lagDone() else if (phase == Phase.AIM && !aiTurn && x < powerRect.right + 2f * u) {
                touchMode = T_POWER
                power = if (mouse) powerAtY(y) else 0f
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
            } else if (tall || x < colL() || y < 13f * u) {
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
                power = if (mouse) powerAtY(y) else 0f
            }
            onWheel(x) -> touchMode = T_WHEEL
            // a finger takes the ball from a little way off, so it need not cover it; the ball stays where it is
            game.ballInHand && hypot(x - cx, y - cy) < (if (mouse) max(2.4f * Table.R * sc, 5f * u) else max(3f * Table.R * sc, 7f * u)) -> {
                touchMode = T_CUE
                cueLX = x
                cueLY = y
                cueLT = android.os.SystemClock.uptimeMillis()
                cueGain = 0.3f
                cueSlide = false
                cueWX = c.x
                cueWY = c.y
            }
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
                // with a mouse, the left button on the table does nothing: the right button aims
                if (mouse) return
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
            T_POWER -> power = if (mouse) powerAtY(y) else ((y - downY) / (vh * 0.5f)).coerceIn(0f, MAX_POWER)
            T_WHEEL -> {
                angle += (y - lastY) / u * 0.0012f
                turnWheel(y - lastY)
            }
            T_CUE -> {
                val nx: Float
                val ny: Float
                if (mouse) {
                    // the pointer is small: the ball goes where it is
                    nx = (x - ox) / sc
                    ny = (y - oy) / sc
                } else {
                    // a finger moves the ball by its own movement, slowly for a slow finger, for placing it exactly
                    val t = android.os.SystemClock.uptimeMillis()
                    val dt = max(1L, t - cueLT) / 1000f
                    val speed = hypot(x - cueLX, y - cueLY) / u / dt
                    val want = 0.3f + 0.7f * ((speed - 15f) / 45f).coerceIn(0f, 1f)
                    cueGain += (want - cueGain) * 0.35f
                    // the spot the finger asks for moves freely, over other balls as a ball lifted from the
                    // table would; the ball shows at the free spot nearest to it, so it can be put in a gap
                    val w = game.keepPlace(cueWX + (x - cueLX) * cueGain / sc, cueWY + (y - cueLY) * cueGain / sc)
                    cueWX = w[0]
                    cueWY = w[1]
                    nx = cueWX
                    ny = cueWY
                    cueLX = x
                    cueLY = y
                    cueLT = t
                }
                val at = game.resolvePlace(world, c.x, c.y, nx, ny)
                if (at != null) {
                    // past the balls in the way and into a gap: it lands there with a click
                    if (!mouse && hypot(at[0] - c.x, at[1] - c.y) > 1.2f * Table.R) sfx.click()
                    cueSlide = abs(at[0] - nx) + abs(at[1] - ny) > 0.02f * Table.R
                    c.x = at[0]
                    c.y = at[1]
                } else cueSlide = true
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
            // a mouse keeps the power it set: the shot waits for a double click
            T_POWER -> if (mouse) Unit else if (power > 0.03f) {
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

    private fun colL(): Float = if (tall) vw - ir - 46f * u else ox + (Table.W + TableArt.RAIL) * sc + 0.8f * u

    private fun colR(): Float = vw - ir - 1f * u

    private fun spinR(): Float = if (tall) 25f * u else min(15f * u, (colR() - colL()) / 2 - 2.5f * u)

    private fun spinLimit(): Float = spinR() * 0.82f * (localCue.maxOffset() / 0.55f)

    private fun spinCx(): Float = if (tall) vw / 2 - 38f * u else (colL() + colR()) / 2

    private fun spinCy(): Float = if (tall) 50f * u else 21f * u + spinR()

    /** Centre of the side-view cue ball that the raised cue pivots on. */
    private fun elevBallX(): Float = if (tall) vw / 2 + 8f * u else colL() + 5f * u

    private fun elevBallY(): Float = if (tall) 72f * u else 91f * u

    private fun elevLen(): Float = if (tall) 46f * u else min(colR() - colL() - 8.5f * u, 32f * u)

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
        val low = lowSpin()
        if (spinY < low) {
            spinY = low
            if (!lowTold) {
                lowTold = true
                toast(if (world.cueBehind(angle) == BEHIND_BALL) "A ball behind: raise the cue to screw" else "Cushion behind: raise the cue to screw")
            }
        }
    }

    /**
     * The lowest point on the cue ball, on the spin dial's scale, that the cue can reach as it is aimed and
     * raised: with a cushion or a ball right behind the cue ball, a level cue cannot screw it.
     */
    private fun lowSpin(): Float = (world.lowestTop(angle, elev) / localCue.maxOffset()).coerceIn(-1f, 0f)

    /** The notice that the cue cannot get down to screw has been given this turn. */
    private var lowTold = false

    // ------------------------------------------------------------------ drawing

    override fun onDraw(c: Canvas) {
        val now = System.nanoTime()
        val dt = if (lastNs == 0L) 0f else min(0.05f, (now - lastNs) / 1e9f)
        lastNs = now
        if (rush >= 0 && screen == Screen.GAME) {
            // Fast forward: the screen stands still while the rest of the turn is worked out behind it,
            // and then shows the table as it is left for the next player.
            val pic = still ?: Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also {
                ui()
                drawScreen(Canvas(it))
                still = it
            }
            clock += dt
            runOn()
            if (rush >= 0) {
                c.drawBitmap(pic, 0f, 0f, null)
                drawBanner(c, "Fast forward: tap to stop", 1f, Pal.TEXT, 1f)
                postInvalidateOnAnimation()
                return
            }
        }
        still = null
        update(dt)
        ui()
        drawScreen(c)
        if (screen == Screen.OPPONENTS && oppDetail >= 0) drawOppDetail(c)
        if (screen == Screen.GAME && spinOpen) drawSpinPicker(c)
        // Messages sit in the top bar, over the clock; in snooker, which has no top bar, they pop up briefly
        // over the top middle of the board.
        // A notice (whose turn, a foul) takes the place before a word of praise.
        val quiet = screen == Screen.GAME && (paused || phase == Phase.OVER)
        if (bannerT > 0f && !quiet) drawBanner(c, banner, min(1f, bannerT / 0.4f), Pal.TEXT, bannerLen - bannerT)
        else if (screen == Screen.GAME && praiseT > 0f && !quiet) drawBanner(c, praise, min(1f, praiseT / 0.6f), if (praiseBig) Pal.GOLD else Pal.IVORY, praiseLen - praiseT)
        if (screen == Screen.GAME) drawLoupe(c)
        postInvalidateOnAnimation()
    }

    /** The screen as it was when fast forward was pressed. */
    private var still: Bitmap? = null

    /** Takes the fast-forwarded turn as far as it goes without waiting: every shot that is thought out is played to its end at once. */
    private fun runOn() {
        var steps = 0
        while (rush >= 0 && steps++ < 12) {
            when (phase) {
                Phase.AI_THINK -> {
                    aiT = max(aiT, aiThinkFor + 0.01f)
                    if (aiShot == null && !game.hopeless(world)) return
                }
                Phase.AI_AIM -> aiT = 10f
                Phase.STRIKE -> strikeT = STRIKE_TIME
                Phase.MOVING -> {
                    var t = 0f
                    while (world.moving() && t < 60f) {
                        world.step(Phys.TICK)
                        t += Phys.TICK
                    }
                    settleT = 1f
                }
                else -> { rush = -1; return }
            }
            update(0.0001f)
        }
        // no trace of the last stroke is left on the table
        if (rush < 0) outT = 9f
    }

    private fun drawScreen(c: Canvas) {
        when (screen) {
            Screen.MENU -> drawMenu(c)
            Screen.CUES -> drawCues(c)
            Screen.FRIENDS -> drawFriends(c)
            Screen.CALL -> {
                drawBackdrop(c)
                txt(c, "CALL THE POCKET", il + 23f * u, 7f * u, 6f * u, Pal.GOLD)
                tp.typeface = Pal.bold
                tp.textSize = 6f * u
                txt(c, "For new 8-ball games", il + 26.5f * u + tp.measureText("CALL THE POCKET"), 7.4f * u, 3.4f * u, Pal.DIM, bold = false)
            }
            Screen.WATCH -> { drawBackdrop(c); txt(c, "WATCH", il + 23f * u, 7f * u, 6f * u, Pal.GOLD) }
            Screen.SETTINGS -> drawSettings(c)
            Screen.OPPONENTS -> drawOpponents(c)
            Screen.PLAYER -> drawPlayer(c)
            Screen.LOOK -> drawLook(c)
            Screen.REPLAYS -> drawReplays(c)
            Screen.DRILLS -> drawDrills(c)
            Screen.NEARBY -> drawNearby(c)
            Screen.ONLINE -> drawOnline(c)
            Screen.TOURNEY -> drawTourney(c)
            Screen.CREDITS -> drawCredits(c)
            Screen.GAME -> {
                // while the bar is past 100% everything that shows the aim (cue, line, ghost ball) trembles with it
                aimTrue = angle
                // the friend's cue, shown live from their device, trembles the same when they pull past 100%
                val friendLive = remoteTurn && phase == Phase.AI_THINK && aiShot == null && net?.aimHeard == true
                val live = (phase == Phase.AIM || phase == Phase.AI_AIM || friendLive) && !paused && replay < 0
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
            K_ART -> b.art?.invoke(c, pressed)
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
                if (b.sel) {
                    // a dark gap, then a ring outside it: gold, or white on a gold or yellow swatch, so it always shows
                    stroke(0xE60B1512.toInt(), 0.45f * u)
                    c.drawRoundRect(r.left + 0.22f * u, r.top + 0.22f * u, r.right - 0.22f * u, r.bottom - 0.22f * u, 1f * u, 1f * u, p)
                    val hsv = FloatArray(3)
                    android.graphics.Color.colorToHSV(b.color, hsv)
                    val goldish = hsv[0] in 30f..70f && hsv[1] > 0.35f && hsv[2] > 0.45f
                    stroke(if (goldish) Pal.TEXT else Pal.GOLD, 0.5f * u)
                    c.drawRoundRect(r.left - 0.45f * u, r.top - 0.45f * u, r.right + 0.45f * u, r.bottom + 0.45f * u, 1.6f * u, 1.6f * u, p)
                } else {
                    stroke(0x60FFFFFF, max(1f, 0.15f * u))
                    c.drawRoundRect(r, 1.2f * u, 1.2f * u, p)
                }
            }
            K_PIP -> {
                // green: a point the cue gets only offline, with every stat maxed
                fill(if (b.sel) Pal.GOLD else if (b.color == 1) 0xFF3FB35E.toInt() else 0xFF263730.toInt())
                c.drawRoundRect(r, 0.9f * u, 0.9f * u, p)
            }
            K_LIST -> {
                panel(c, r.left, r.top, r.right, r.bottom, 2f * u, if (pressed) Pal.PANEL_HI else Pal.PANEL)
                if (b.sel) {
                    stroke(Pal.GOLD, 0.5f * u)
                    c.drawRoundRect(r, 2f * u, 2f * u, p)
                }
                val q = store.cues[b.color]
                txt(c, q.name, r.left + 2.5f * u, r.top + r.height() * 0.33f, 3.1f * u, if (b.sel) Pal.GOLD else Pal.TEXT, maxW = r.width() - 5f * u)
                CueArt.draw(c, q, r.left + 2.5f * u, r.top + r.height() * 0.72f, 0f, r.width() - 5f * u)
            }
        }
    }

    private fun drawBackdrop(c: Canvas) {
        p.style = Paint.Style.FILL
        // fully opaque: a colour left with some alpha by the last thing drawn would dim the whole screen
        p.color = 0xFF000000.toInt()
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

    /** Centre of the [k]th maker shortcut, counted from the left, of a row that ends at [right]. */
    private fun makerX(right: Float, k: Int) = right - 2.3f * u - (2 - k) * 6.8f * u

    /** A quiet credit in the corner: who made the game, and three small shortcuts: their photo (the website), GitHub and LinkedIn. */
    private fun drawMaker(c: Canvas, right: Float, cy: Float) {
        val r = 2.3f * u
        txt(c, "by $MAKER_NAME", makerX(right, 0) - r - 2f * u, cy, 2.7f * u, Pal.DIM, Paint.Align.RIGHT, false)
        val bmp = makerPhoto ?: android.graphics.BitmapFactory.decodeResource(resources, R.drawable.maker).also { makerPhoto = it }
        if (bmp != null) {
            val x = makerX(right, 0)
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
        val gx = makerX(right, 1)
        gh.setBounds((gx - r).roundToInt(), (cy - r).roundToInt(), (gx + r).roundToInt(), (cy + r).roundToInt())
        gh.alpha = 210
        gh.draw(c)
        val li = makerLinkedin ?: resources.getDrawable(R.drawable.ic_linkedin, null).also { makerLinkedin = it }
        val lx = makerX(right, 2)
        val h = r * 0.92f
        li.setBounds((lx - h).roundToInt(), (cy - h).roundToInt(), (lx + h).roundToInt(), (cy + h).roundToInt())
        li.draw(c)
    }

    private var makerGithub: android.graphics.drawable.Drawable? = null
    private var makerLinkedin: android.graphics.drawable.Drawable? = null

    private fun drawMenu(c: Canvas) {
        drawBackdrop(c)
        txt(c, "MOONRACK", frameX() - 0.3f * u, 10.5f * u, 11.4f * u, Pal.GOLD)
    }

    private fun drawCues(c: Canvas) {
        drawBackdrop(c)
        cuesLayout(lay)
        val q = editCue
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
        if (!localBuild) drawMaker(c, vw - ir - 31f * u, 7f * u)
        panel(c, setPanelX(), 17f * u, frameX() + frameW(), 92f * u, 3f * u)
        val x = setX()
        val w = setW()
        when (setTab) {
            TAB_MATCH -> drawSetMatch(c, x, w)
            TAB_RULES -> drawSetRules(c, x, w)
            TAB_TABLE -> drawSetTable(c, x, w)
            TAB_PLAYERS -> drawSetPlayers(c, x, w)
            else -> drawSetSound(c, x, w)
        }
    }

    /** Moves the cloth slider to the finger, in nine steps with a notch at the standard table. */
    private fun setCloth(x: Float) {
        val half = (clothX1() - clothX0()) / 2f
        val v = ((x - clothX0() - half) / half).coerceIn(-1f, 1f)
        store.cloth = (v * 4f).roundToInt() / 4f
        Phys.cloth = store.cloth
    }

    /** The pause panel: a title and four buttons, its middle level with the table's. */
    private fun pauseTop(): Float = oy + Table.H * sc / 2 - pauseH() / 2

    private fun pauseH(): Float = (PAUSE_H + (if (tall) 12.5f else 0f) + (if (mouse) 12.5f else 0f)) * u

    /**
     * A notice or a word of praise in snooker: it pops up over the top middle of the board and fades away.
     * [age] is how long it has been up, in seconds, and [k] its strength as it fades.
     */
    private fun drawBoardBanner(c: Canvas, text: String, k: Float, color: Int, age: Float) {
        val notice = color == Pal.TEXT
        val size = 3.4f * u
        tp.typeface = Pal.bold
        tp.textSize = size
        val w = min(tp.measureText(text) + 7f * u, Table.W * sc * 0.8f)
        val h = 3.5f * u
        val x = ox + Table.W * sc / 2
        val y = oy + 9f * u
        // springs up a little past its size and settles; drifts up as it goes
        val t = (age / 0.28f).coerceIn(0f, 1f) - 1f
        val grow = 0.6f + 0.4f * (1f + 2.7f * t * t * t + 1.7f * t * t)
        val a = (k * min(1f, age / 0.12f) * 255).toInt().coerceIn(0, 255)
        c.save()
        c.translate(0f, -(1f - k) * 2f * u)
        c.scale(grow, grow, x, y)
        fill(Pal.alpha(if (notice) 0xFFFFD866.toInt() else 0xFF0A120F.toInt(), a * 235 / 255))
        c.drawRoundRect(x - w / 2, y - h, x + w / 2, y + h, h, h, p)
        if (!notice) {
            stroke(Pal.alpha(Pal.GOLD, a * 160 / 255), max(1f, 0.25f * u))
            c.drawRoundRect(x - w / 2, y - h, x + w / 2, y + h, h, h, p)
        }
        txt(c, text, x, y, size, Pal.alpha(if (notice) 0xFF1A1405.toInt() else color, a), Paint.Align.CENTER, true, w - 4.5f * u)
        c.restore()
    }

    /**
     * While a finger holds the ball in hand it is shown twice the size, with the balls round it, in the notice
     * place at the top middle: above the table, and only for as long as the finger is down.
     */
    /** Where a ball in hand may go after a break or an in-off: behind the head string, or in the D. */
    private fun drawKitchen(c: Canvas, width: Float) {
        stroke(0x70FFFFFF, width)
        if (Table.snooker) {
            val dr = Table.D_R * sc
            c.drawArc(ox + Table.HEAD_X * sc - dr, oy + Table.H / 2 * sc - dr, ox + Table.HEAD_X * sc + dr, oy + Table.H / 2 * sc + dr, 90f, 180f, false, p)
            c.drawLine(ox + Table.HEAD_X * sc, oy + Table.H / 2 * sc - dr, ox + Table.HEAD_X * sc, oy + Table.H / 2 * sc + dr, p)
        } else {
            c.drawLine(ox + Table.HEAD_X * sc, oy, ox + Table.HEAD_X * sc, oy + Table.H * sc, p)
        }
    }

    private fun drawLoupe(c: Canvas) {
        val cb = world.balls[0]
        val bx = ox + cb.x * sc
        val by = oy + cb.y * sc
        // up the whole time the ball is held, whether or not the finger covers it
        val want = touchMode == T_CUE && !mouse && !cb.potted && !paused
        loupeK = if (want) min(1f, loupeK + 1f / 60f / 0.12f) else max(0f, loupeK - 1f / 60f / 0.15f)
        if (loupeK <= 0f) return
        val mid = ox + Table.W * sc / 2
        val w = 26f * u
        val l = mid - w / 2
        val t = 1f * u
        val b = 12f * u
        val cy = (t + b) / 2
        val layer = if (loupeK < 1f) c.saveLayerAlpha(l - u, 0f, l + w + u, b + u, (loupeK * 255).toInt()) else -1
        panel(c, l, t, l + w, b, 2f * u, 0xFF0C1411.toInt())
        c.save()
        c.clipRect(l + 0.3f * u, t + 0.3f * u, l + w - 0.3f * u, b - 0.3f * u)
        c.translate(mid, cy)
        c.scale(2f, 2f)
        c.translate(-bx, -by)
        val m = TableArt.RAIL * sc
        c.drawBitmap(tableBmp!!, ox - m, oy - m, bp)
        // the line or the D it must stay behind, at the same width on the screen as on the table
        if (game.kitchen) drawKitchen(c, max(1.5f, 0.3f * u) / 2f)
        val sk = skin!!
        for (ball in world.balls) if (!ball.potted) sk.draw(c, ball, ox + ball.x * sc, oy + ball.y * sc, 1f)
        c.restore()
        // the ring and four ticks on the ball, red while it is pressed against something
        val r = Table.R * sc * 2f
        val ink = if (cueSlide) Pal.RED else Pal.GOLD
        // kept inside the magnifier: nothing of it reaches the table
        c.save()
        c.clipRect(l + 0.3f * u, t + 0.3f * u, l + w - 0.3f * u, b - 0.3f * u)
        stroke(ink, 0.3f * u)
        c.drawCircle(mid, cy, r * 1.3f, p)
        for (k in 0..3) {
            val a = k * PI.toFloat() / 2
            c.drawLine(mid + cos(a) * r * 1.45f, cy + sin(a) * r * 1.45f, mid + cos(a) * r * 1.85f, cy + sin(a) * r * 1.85f, p)
        }
        c.restore()
        stroke(Pal.GOLD, 0.3f * u)
        c.drawRoundRect(l, t, l + w, b, 2f * u, 2f * u, p)
        txt(c, "×2", l + w - 1.2f * u, b - 1.4f * u, 1.9f * u, Pal.GOLD, Paint.Align.RIGHT)
        if (layer >= 0) c.restoreToCount(layer)
        invalidate()
    }

    private fun drawBanner(c: Canvas, text: String, k: Float, color: Int, age: Float) {
        val a = (k * 255).toInt()
        tp.typeface = Pal.bold
        tp.textSize = 3.6f * u
        val game = screen == Screen.GAME
        if (game && tall) { drawBoardBanner(c, text, k, color, age); return }
        val w = min(tp.measureText(text) + 8f * u, vw - il - ir - 60f * u)
        // in a game: in the top bar, centred where the clock is; elsewhere along the bottom
        val x = if (game) ox + Table.W * sc / 2 else vw / 2
        val wide = game && (w > barRoom() || (mode == Mode.PRACTICE && drill != null))
        val y = if (wide) 17f * u else if (game) 6.5f * u else 93f * u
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

        if (game.kitchen && game.ballInHand && aiming) drawKitchen(c, max(1.5f, 0.3f * u))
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

        // the friend lining up their shot on their own device: their cue and lines, as they move them
        val friendAims = remoteTurn && phase == Phase.AI_THINK && aiShot == null && net?.aimHeard == true && !paused && replay < 0
        if (guideScale() > 0f && (aiming && touchMode != T_CUE || (phase == Phase.AI_AIM || friendAims) && !paused && replay < 0)) {
            // the lines end at the table's edge, never over the name cards
            val m = TableArt.RAIL * sc
            c.save()
            c.clipRect(ox - m, oy - m, ox + Table.W * sc + m, oy + Table.H * sc + m)
            drawGuide(c, r)
            c.restore()
        }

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
            val bx = ox + cb.x * sc
            val by = oy + cb.y * sc
            if (touchMode == T_CUE) {
                // held: a steady ring, red while pressed against a ball or a cushion
                stroke(if (cueSlide) Pal.RED else Pal.GOLD, 0.35f * u)
                c.drawCircle(bx, by, r * 1.35f, p)
                if (!mouse && cueSlide) {
                    // where the finger is asking for it, while something is in the way
                    stroke(Pal.alpha(Color.WHITE, 120), 0.25f * u)
                    c.drawCircle(ox + cueWX * sc, oy + cueWY * sc, r, p)
                }
                if (!mouse) {
                    // a thread to the finger: the ball follows its movement, not its place
                    stroke(Pal.alpha(Pal.GOLD, 110), 0.2f * u)
                    c.drawLine(bx, by, cueLX, cueLY, p)
                }
            } else {
                stroke(Pal.GOLD, 0.35f * u)
                c.drawCircle(bx, by, r * (1.5f + 0.15f * sin(clock * 5f)), p)
            }
        }

        // the cue stays out of the band the score panels sit in: it would show through them
        c.save()
        if (tall) c.clipRect(0f, 0f, stripL() - 1f * u, vh) else c.clipRect(0f, 12f * u, vw, vh)
        if (replay >= 0) {
            // no cue in a replay
        } else if (!cb.potted && !paused && (phase == Phase.AIM || phase == Phase.STRIKE || phase == Phase.AI_AIM || friendAims)) {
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
        c.restore()

        // snooker keeps no rack of potted balls: the colours go back on their spots and the reds are just gone
        if (!Table.snooker) drawTray(c, sk)
        drawHud(c)
        drawPowerBar(c, human)
        drawWheel(c, human)

        if (paused) {
            fill(0xC4060A08.toInt())
            c.drawRect(0f, 0f, vw, vh, p)
            // the title and the buttons as one group, on a panel centred on the table
            val cx = ox + Table.W * sc / 2
            val top = pauseTop()
            panel(c, cx - 30f * u, top, cx + 30f * u, top + pauseH(), 3f * u)
            txt(c, "PAUSED", cx, top + 8f * u, 7f * u, Pal.GOLD, Paint.Align.CENTER)
        } else if (controls) {
            drawControls(c)
        } else if (lag >= 0) {
            drawLag(c)
        } else if (phase == Phase.OVER && replay < 0 && drill != null && mode == Mode.PRACTICE) {
            drawDrillDone(c, drill!!)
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
            net?.let { n -> if (n.askedBy && matchOver) drawRematchAsk(c, n) }
        }
    }

    /** The other player asks for another match: a card over the result, answered with its two buttons. */
    private fun drawRematchAsk(c: Canvas, n: NetGame) {
        fill(0xE0060A08.toInt())
        c.drawRect(0f, 0f, vw, vh, p)
        val w = 60f * u
        panel(c, vw / 2 - w / 2, 27f * u, vw / 2 + w / 2, 69f * u, 3f * u)
        txt(c, "REMATCH?", vw / 2, 36f * u, 5.4f * u, Pal.GOLD, Paint.Align.CENTER)
        txt(c, "${n.names[1 - n.seat]} wants to play again", vw / 2, 45.5f * u, 3.2f * u, Pal.TEXT, Paint.Align.CENTER, false, w - 8f * u)
        invalidate()
    }

    /** How the mouse plays, beside a sketch of the bar and the table each line is about. */
    private fun drawControls(c: Canvas) {
        fill(0xC4060A08.toInt())
        c.drawRect(0f, 0f, vw, vh, p)
        val cx = ox + Table.W * sc / 2
        val w = 104f * u
        val top = oy + Table.H * sc / 2 - 30f * u
        panel(c, cx - w / 2, top, cx + w / 2, top + 60f * u, 3f * u)
        txt(c, "MOUSE CONTROLS", cx, top + 9f * u, 5f * u, Pal.GOLD, Paint.Align.CENTER)
        val rows = arrayOf(
            "Right-click" to "point the cue there  ·  hold and drag to sweep the aim",
            "Wheel" to "fine aim, or the fine-aim bar on the right",
            "Power bar" to "click or drag to set the power  ·  it stays for your next shot",
            "Double-click" to "take the shot",
            "Esc" to "pause",
        )
        var y = top + 19f * u
        val kx = cx - w / 2 + 6f * u
        for ((k, v) in rows) {
            txt(c, k, kx, y, 3.2f * u, Pal.TEXT)
            txt(c, v, kx + 22f * u, y, 2.9f * u, Pal.DIM, Paint.Align.LEFT, false, w - 32f * u)
            y += 7f * u
        }
        txt(c, "click anywhere to play", cx, top + 56f * u, 2.6f * u, Pal.DIM, Paint.Align.CENTER, false)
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
        val len = cue.guideLen() * guideScale()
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
                fan.pts.copyInto(fanPts[k], 0, 0, fan.n * 2)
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

    /** The aiming line's length from the settings, 0 for none: online it is always the medium one, the same for both. */
    private fun guideScale(): Float = if (net != null) 1f else GUIDE_SCALE[store.guide.coerceIn(0, 3)]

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

        // in snooker the sound and the replay are in the pause menu
        if (!tall) drawBarIcons(c)
        drawSpinBall(c)
        if (tall) {
            val e = ease(aimOut)
            if (e > 0.01f) c.saveLayerAlpha(0f, 0f, vw, vh, (255 * (1f - 0.55f * e)).toInt())
            drawStrip(c)
            if (e > 0.01f) c.restore()
            return
        }
        drawBar(c)
    }

    private fun drawBarIcons(c: Canvas) {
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
    }

    private fun drawSpinBall(c: Canvas) {
        // The spin ball and the cue from the side. On the player's turn it is a button; on the computer's
        // it shows where the cue ball is being struck and how far the cue is raised.
        if (replay < 0) {
            // the ball sits a little in from the corner, with the side view of the cue on its right
            val sx = if (tall) stripL() + 5f * u else vw - ir - 18.5f * u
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
            val sy0 = if (aiTurn) spinY else max(spinY, lowSpin())
            c.drawCircle(sx + spinX * 3.2f * u, sy - sy0 * 3.2f * u, 1.1f * u, p)
        }
    }

    /** A player's panel; the player at the table gets a lit one with a bright, slowly pulsing gold edge and glow. */
    private fun seatPanel(c: Canvas, x0: Float, y0: Float, x1: Float, y1: Float, active: Boolean, plain: Boolean = false) {
        if (!active) { panel(c, x0, y0, x1, y1); return }
        val pulse = 0.5f + 0.5f * sin(clock * 3.2f)
        for (k in 3 downTo 1) {
            stroke(Pal.alpha(Pal.GOLD, (22 + 26 * pulse).toInt()), (0.6f + k * 0.75f) * u)
            c.drawRoundRect(x0, y0, x1, y1, 2.2f * u, 2.2f * u, p)
        }
        fill(0xFF141A11.toInt())
        if (!plain) p.shader = LinearGradient(0f, y0, 0f, y1, 0xFF4A3D14.toInt(), 0xFF2B2611.toInt(), Shader.TileMode.CLAMP)
        c.drawRoundRect(x0, y0, x1, y1, 2.2f * u, 2.2f * u, p)
        p.shader = null
        stroke(Pal.alpha(0xFFFFD866.toInt(), (200 + 55 * pulse).toInt()), 0.6f * u)
        c.drawRoundRect(x0, y0, x1, y1, 2.2f * u, 2.2f * u, p)
    }

    /** Lines of text turned to read down the screen, the first line rightmost, from ([x], [y]). */
    private fun sideways(c: Canvas, x: Float, y: Float, len: Float, lines: List<Triple<String, Float, Int>>, gap: Float) {
        c.save()
        c.translate(x, y)
        c.rotate(90f)
        var off = 0f
        for ((k, l) in lines.withIndex()) {
            if (k > 0) off += gap
            txt(c, l.first, 0f, off, l.second, l.third, Paint.Align.LEFT, k == 0, len)
        }
        c.restore()
    }

    /**
     * The ball the player at the table is on. When it is their choice, a colour after a red or a free
     * ball, each one that may be played pops up in turn over the one before it, which fades away.
     */
    private fun drawBallOn(c: Canvas, x: Float, y: Float, rad: Float) {
        val size = (2f * rad).roundToInt()
        if (onSkin?.size != size) {
            onSkin = BallSkin(size)
            for (b in onIcons) b.dirty = true
        }
        // While the balls run it stays what the shot was played at, whatever has dropped since; and where
        // there was a choice, the ball the cue ball met first is the one that was chosen.
        if (phase != Phase.MOVING) onBefore = game.on(world)
        val hit = world.log.firstHit
        val on = if (phase == Phase.MOVING && hit in onBefore) listOf(hit) else onBefore
        // one red stands for them all
        val ids = on.map { if (it <= 15) 1 else it }.distinct()
        if (ids.isEmpty()) return
        if (ids.size == 1) {
            ballIcon(c, ids[0], x, y, rad, 1f, 1f)
            return
        }
        val k = clock / ON_STEP
        val n = k.toInt()
        val t = k - n
        val gone = ((t - 0.15f) / 0.5f).coerceIn(0f, 1f)
        if (gone < 1f) ballIcon(c, ids[(n + ids.size - 1) % ids.size], x, y, rad, 1f - 0.15f * gone, 1f - gone)
        // it comes up a little past its size and settles
        val grow = if (t < 0.35f) 0.4f + 0.74f * ease(t / 0.35f) else 1.14f - 0.14f * ease(((t - 0.35f) / 0.25f).coerceAtMost(1f))
        ballIcon(c, ids[n % ids.size], x, y, rad, grow, (t / 0.25f).coerceAtMost(1f))
    }

    /** The balls of a break in rows of four around [x], the rows at [row]; of a long one, the last twenty. */
    private fun drawPots(c: Canvas, balls: List<Int>, x: Float, row: (Int) -> Float) {
        val size = (1.76f * u).roundToInt()
        if (potSkin?.size != size) {
            potSkin = BallSkin(size)
            for (b in potIcons) b.dirty = true
        }
        val from = max(0, balls.size - 20)
        for (k in from until balls.size) {
            val n = k - from
            // a row that is not full is centred as well
            val m = min(4, balls.size - from - n / 4 * 4)
            val bx = x + (n % 4 - (m - 1) / 2f) * 2f * u
            potSkin!!.draw(c, potIcons[balls[k].let { if (it <= 15) 1 else it }], bx, row(n / 4))
            stroke(0x5AFFFFFF, 0.14f * u)
            c.drawCircle(bx, row(n / 4), 0.88f * u, p)
        }
    }

    private fun ballIcon(c: Canvas, id: Int, x: Float, y: Float, rad: Float, k: Float, a: Float) {
        val r = rad * k
        val al = (255 * a).toInt()
        if (al < 255) c.saveLayerAlpha(x - r - u, y - r - u, x + r + u, y + r + u, al)
        onSkin!!.draw(c, onIcons[id], x, y, k)
        // a thin rim, so that the black shows on the dark card
        stroke(0x5AFFFFFF, 0.22f * u)
        c.drawCircle(x, y, r, p)
        if (al < 255) c.restore()
    }

    /** How many buttons the card of the player who is not at the table holds just now. */
    private fun stripButtons(): Int = (if (choosing()) 1 else 0) + (if (choosing() && game.canPutBack) 1 else 0) + (if (losing()) 1 else 0)

    /**
     * A name made to fit [room]: smaller, down to [least]; then without its first word; a single word
     * still too long is cut short. Returns what to write and its size.
     */
    private fun fitName(name: String, room: Float, most: Float, least: Float): Pair<String, Float> {
        fun size(t: String): Float {
            tp.typeface = Pal.bold
            tp.textSize = most
            return min(most, most * room / max(1f, tp.measureText(t)))
        }
        var t = name.trim()
        while (size(t) < least && ' ' in t) t = t.substringAfter(' ').trim()
        while (size(t) < least && t.length > 2) t = t.removeSuffix("…").dropLast(1).trimEnd() + "…"
        return t to size(t)
    }

    /**
     * A player's name turned to read down the screen, centred on ([x], [y]) within [len]. Too long a
     * name is set smaller, then loses its first word, then is cut short.
     */
    private fun nameDown(c: Canvas, name: String, x: Float, y: Float, len: Float, color: Int) {
        val (t, sz) = fitName(name, len, 3.2f * u, 2.6f * u)
        c.save()
        c.translate(x, y)
        c.rotate(90f)
        txt(c, t, 0f, 0f, sz, color, Paint.Align.CENTER)
        c.restore()
    }

    /**
     * Snooker's strip right of the table: a card for each player, the name turned on its side in a band
     * down its right edge and all else centred in the rest; between the two a panel with the ball on,
     * the clock and the points left. Three sizes of text do for all of it: 5.6, 3.2 and 2.8.
     */
    private fun drawStrip(c: Canvas) {
        if (replay >= 0) return
        val l = stripL()
        val r = stripR()
        val w = r - l
        val top = 13f * u
        val bot = vh - 2f * u
        val cx = (l + r) / 2
        if (mode == Mode.PRACTICE) {
            panel(c, l, top, r, bot)
            val left = (1 until BALLS).count { !world.balls[it].potted }
            val d = drill
            val lines = if (d != null) {
                val want = d.next(world)
                val stats = "$left left  ·  $drillShots shots" + if (drillFouls > 0) "  ·  $drillFouls fouls" else ""
                listOf(
                    Triple(d.name.uppercase(), 3.6f * u, Pal.GOLD),
                    Triple(if (want > 0) "next: the ${ballName(want)}" else d.goal, 2.4f * u, Pal.DIM),
                    Triple(if (drillTimed) clockText(drillT + DRILL_FOUL_SECONDS * drillFouls) + "   par ${clockText(d.par)}  ·  $stats" else stats, 2.6f * u, Pal.TEXT),
                )
            } else listOf(Triple("SNOOKER PRACTICE", 3.6f * u, Pal.GOLD), Triple("$left balls left", 2.6f * u, Pal.TEXT))
            sideways(c, cx + (lines.size - 1) * 2.6f * u, top + 3f * u, bot - top - 6f * u, lines, 5.2f * u)
            return
        }
        val midH = 15f * u
        val ph = (bot - top - midH) / 2
        val lit = 0xFFFFD866.toInt()
        val thinking = phase == Phase.AI_THINK
        val band = 4f * u
        val ax = l + (w - band) / 2
        for (i in 0..1) {
            val y0 = if (i == 0) top else bot - ph
            // a place in the card, from its top: both cards read in the same order
            fun at(d: Float) = y0 + d * u
            val active = game.current == i && phase != Phase.OVER
            // after a foul, or with the frame gone, buttons stand at the foot of the other player's card
            val buttons = if (i != game.current) stripButtons() else 0
            seatPanel(c, l, y0, r, y0 + ph, active, plain = true)
            if (buttons < 3) {
                // the band is the right edge of the card itself, cut short above the buttons
                val end = if (buttons == 0) 35f else 18f
                c.save()
                c.clipRect(r - band, y0, r, at(end))
                fill(if (active) Pal.GOLD else 0xFF24362F.toInt())
                c.drawRoundRect(l, y0, r, y0 + ph, 2.2f * u, 2.2f * u, p)
                c.restore()
                // the outline again, over the band
                if (active) stroke(Pal.alpha(lit, (200 + 55 * (0.5f + 0.5f * sin(clock * 3.2f))).toInt()), 0.6f * u) else stroke(Pal.LINE, 0.25f * u)
                c.drawRoundRect(l, y0, r, y0 + ph, 2.2f * u, 2.2f * u, p)
                nameDown(c, nameOf(i), r - band / 2, at(end / 2), if (buttons == 0) 32.6f * u else 15.6f * u, if (active) 0xFF1B1405.toInt() else Pal.alpha(Pal.TEXT, 200))
            }
            txt(c, game.scores[i].toString(), ax, at(4f), 5.6f * u, if (active) lit else Pal.TEXT, Paint.Align.CENTER, true, 9.4f * u)
            if (matchFormat != 0) {
                // a dot for each frame it takes to win the match, gold once won; for two in a row only the run counts
                val need = if (matchFormat == 4) 2 else (2 * matchFormat + 1) / 2 + 1
                val won = if (matchFormat == 4) (if (streakOf == i) streak else 0) else frames[i]
                for (k in 0 until need) {
                    val x = ax + (k - (need - 1) / 2f) * 2.2f * u
                    if (k < won) {
                        fill(lit)
                        c.drawCircle(x, at(8.1f), 0.7f * u, p)
                    } else {
                        stroke(0xFF78877E.toInt(), 0.24f * u)
                        c.drawCircle(x, at(8.1f), 0.58f * u, p)
                    }
                }
            }
            val q = 3.9f * u
            if (buttons < 3) seatAvatar(c, i, ax, at(14f), q)
            if (active && thinking) {
                // a gold arc goes round the portrait while the computer, or a friend, is thinking
                stroke(lit, 0.55f * u)
                p.strokeCap = Paint.Cap.ROUND
                c.drawArc(ax - q, at(14f) - q, ax + q, at(14f) + q, clock / 1.2f % 1f * 360f, 110f, false, p)
            }
            // the break being made and its balls, or else, faded, the last one that player made
            if (buttons == 0 && game.visitPts[i] > 0) {
                val dim = if (game.current == i && game.breakPts > 0) 255 else 120
                if (dim < 255) c.saveLayerAlpha(l, y0, r, y0 + ph, dim)
                txt(c, "+${game.visitPts[i]}", ax, at(20.9f), 3.2f * u, Pal.TEXT, Paint.Align.CENTER, true, 9f * u)
                drawPots(c, game.visit[i], ax) { at(24.4f + it * 2f) }
                if (dim < 255) c.restore()
            }
        }
        if (phase == Phase.OVER) return
        // between the two, always in the same place: the ball on, the clock, and the points left or a word on the turn
        val my = top + ph
        panel(c, l, my + 1.7f * u, r, my + 13.3f * u)
        if (shotClock > 0) {
            drawBallOn(c, l + 3.9f * u, my + 5.6f * u, 2.6f * u)
            // while the balls run the clock rests, dimmed, on the time the shot was played with
            val live = phase == Phase.AIM || thinking || phase == Phase.AI_AIM
            val t = max(0f, timeLeft)
            tp.typeface = Pal.bold
            tp.textSize = 5.6f * u
            val x = r - 1.2f * u - tp.measureText("00") / 2
            txt(c, kotlin.math.ceil(t).toInt().toString(), x, my + 5.6f * u, 5.6f * u, if (!live) Pal.DIM else if (t < 6f) Pal.RED else Pal.TEXT, Paint.Align.CENTER, true, 6.4f * u)
        } else drawBallOn(c, cx, my + 5.6f * u, 2.6f * u)
        val status = when {
            thinking -> ""
            game.freeBall -> "FREE BALL"
            game.ballInHand && phase == Phase.AIM -> "IN HAND"
            phase == Phase.AIM && game.touching(world).any { game.isLegalTarget(world, it) } -> "TOUCHING"
            else -> ""
        }
        val ly = my + 10.9f * u
        if (status.isNotEmpty()) {
            txt(c, status, cx, ly, 2.8f * u, Pal.GOLD, Paint.Align.CENTER, true, w - 1.6f * u)
            return
        }
        val n = game.remainingPts(world).toString()
        tp.typeface = Pal.bold
        tp.textSize = 2.8f * u
        val nw = tp.measureText(n)
        val x = cx - (nw + 0.7f * u + tp.measureText("LEFT")) / 2
        txt(c, n, x, ly, 2.8f * u, Pal.TEXT)
        txt(c, "LEFT", x + nw + 0.7f * u, ly, 2.8f * u, Pal.DIM)
    }

    /** The widest notice that stays in the top bar; a wider one goes below it. */
    private fun barRoom(): Float = if (this.game.nine && mode != Mode.PRACTICE) nineWidth(9, nineScale()) else 28f * u

    /** How much of each ball 1 to 9 is shown in the 9-ball bar: 1 on the table, shrinking to 0 as it is potted. */
    private val nineShown = FloatArray(10) { 1f }
    private var nineClock = 0f

    /** 0 on a narrow screen to 1 where there is room for the 9-ball bar's balls at full size. */
    private fun nineScale(): Float = ((nineHalf() / u - 58f) / 12f).coerceIn(0f, 1f)

    /** From the middle of the table to the outer edge of either player's card. */
    private fun nineHalf(): Float {
        val mid = ox + Table.W * sc / 2
        return min(mid - il - 35f * u, vw - ir - 24.5f * u - mid)
    }

    /** The width of the rack's pill with [n] balls in it; a part of a ball counts as that part. */
    private fun nineWidth(n: Int, k: Float, balls: Float = n.toFloat()): Float =
        u * (3.5f + 2f * (2.5f + 0.3f * k) + if (balls > 1f) min(1f, balls - 1f) * 0.6f + (balls - 1f) * (2f * (1.85f + 0.4f * k) + 0.4f + 0.25f * k) else 0f)

    /**
     * The 9-ball top bar. Both players shoot at the same balls, so those left are shown once, in a pill over
     * the middle of the table: the one to hit first on the left, larger and ringed. The clock runs in the
     * card of the player at the table, with what they are up to; frames won are dots under the names.
     */
    private fun drawNineBar(c: Canvas) {
        val mid = ox + Table.W * sc / 2
        val k = nineScale()
        val h = nineHalf()
        val lit = 0xFFFFD866.toInt()
        val cy = 6.5f * u
        drawNineRack(c, mid, cy, k, lit)

        // the cards keep the place a full rack leaves them, so they stand still as the balls go down
        val inner = nineWidth(9, k) / 2 + 2.4f * u
        val timed = shotClock > 0
        tp.typeface = Pal.bold
        tp.textSize = 5.4f * u
        val clockW = tp.measureText("00")
        // the same room in both, so that a name does not change size with the turn
        val room = h - inner - 11.2f * u - if (timed) clockW + 1.4f * u else 0f
        for (i in 0..1) {
            val s = if (i == 0) 1f else -1f
            val o = mid - s * h
            val q = mid - s * inner
            val active = game.current == i && phase != Phase.OVER
            seatPanel(c, min(o, q), 2f * u, max(o, q), 11f * u, active)
            // the right-hand player is mirrored, so that the two face each other across the bar
            mirrored = i == 1
            seatAvatar(c, i, o + s * 4.9f * u, cy, 3.3f * u)
            mirrored = false
            val align = if (i == 0) Paint.Align.LEFT else Paint.Align.RIGHT
            val nx = o + s * 9.4f * u
            val (name, size) = fitName(nameOf(i), room, 3.6f * u, 2.9f * u)
            txt(c, name, nx, if (active || matchFormat != 0) 4.6f * u else cy, size, if (active) lit else Pal.alpha(Pal.TEXT, 160), align)
            var used = 0f
            if (matchFormat != 0) {
                val need = if (matchFormat == 4) 2 else (2 * matchFormat + 1) / 2 + 1
                val won = if (matchFormat == 4) (if (streakOf == i) streak else 0) else frames[i]
                for (d in 0 until need) {
                    val dx = nx + s * (0.8f + d * 2f) * u
                    if (d < won) { fill(lit); c.drawCircle(dx, 8.6f * u, 0.8f * u, p) }
                    else { stroke(0xFF78877E.toInt(), 0.24f * u); c.drawCircle(dx, 8.6f * u, 0.68f * u, p) }
                }
                used = (need * 2f + 0.7f) * u
            }
            if (!active) continue
            var tag = when {
                game.breakShot -> "BREAKS"
                phase == Phase.AI_THINK && net == null -> "THINKING"
                game.ballInHand && phase == Phase.AIM -> "BALL IN HAND"
                else -> "TO SHOOT"
            }
            tp.typeface = Pal.bold
            tp.textSize = 2f * u
            if (tag == "BALL IN HAND" && tp.measureText(tag) + 2.4f * u > room - used) tag = "IN HAND"
            val tw = tp.measureText(tag)
            val ts = min(1f, (room - used - 2.4f * u) / tw)
            // with no room even for small letters the lit card says enough
            if (ts >= 0.85f) {
                val len = tw * ts + 2.4f * u
                val t0 = nx + s * used
                fill(lit)
                c.drawRoundRect(min(t0, t0 + s * len), 7.15f * u, max(t0, t0 + s * len), 10.05f * u, 1.45f * u, 1.45f * u, p)
                txt(c, tag, t0 + s * len / 2, 8.6f * u, 2f * u * ts, 0xFF1A1405.toInt(), Paint.Align.CENTER)
            }
            if (timed) {
                val t = max(0f, timeLeft)
                val running = phase == Phase.AIM || phase == Phase.AI_THINK || phase == Phase.AI_AIM
                txt(c, kotlin.math.ceil(t).toInt().toString(), q - s * (1.8f * u + clockW / 2), cy, 5.4f * u, if (!running) Pal.DIM else if (t < 6f) Pal.RED else Pal.TEXT, Paint.Align.CENTER)
            }
        }
    }

    private fun drawNineRack(c: Canvas, mid: Float, cy: Float, k: Float, lit: Int) {
        val dt = (clock - nineClock).coerceIn(0f, 0.1f)
        nineClock = clock
        for (id in 1..9) {
            val want = if (world.balls[id].potted) 0f else 1f
            // a new rack is simply there
            nineShown[id] = if (game.breakShot && want == 1f) 1f
            else if (want > nineShown[id]) min(want, nineShown[id] + dt / 0.25f) else max(want, nineShown[id] - dt / 0.25f)
        }
        // a notice in the same place takes turns with the rack; one too wide for the bar is below it
        var show = 1f
        val quiet = paused || phase == Phase.OVER
        val notice = if (quiet) "" else if (bannerT > 0f) banner else if (praiseT > 0f) praise else ""
        if (notice.isNotEmpty()) {
            tp.typeface = Pal.bold
            tp.textSize = 3.6f * u
            if (tp.measureText(notice) + 8f * u <= barRoom()) show = 1f - min(1f, 2.5f * if (bannerT > 0f) bannerT / 0.4f else praiseT / 0.6f)
        }
        // the fast forward notice stands here too
        if (show <= 0.02f || rush >= 0) return
        val layer = if (show < 1f) c.saveLayerAlpha(mid - 40f * u, 0f, mid + 40f * u, 13f * u, (show * 255).toInt()) else -1
        var sum = 0f
        for (id in 1..9) sum += ease(nineShown[id])
        if (sum <= 0f) return
        val w = max(9f * u, nineWidth(9, k, sum))
        panel(c, mid - w / 2, 2f * u, mid + w / 2, 11f * u, 4.5f * u, 0xFF0C1411.toInt())
        val r = (1.85f + 0.4f * k) * u
        val gap = (0.4f + 0.25f * k) * u
        val big = (2.5f + 0.3f * k) * u
        val first = (1..9).firstOrNull { !world.balls[it].potted } ?: 0
        // laid out by the share of each ball that shows, and kept in the middle of the pill
        val sizes = FloatArray(10)
        var len = 0f
        var lead = true
        for (id in 1..9) {
            val f = ease(nineShown[id])
            if (f <= 0f) continue
            // the ball to hit grows as the one before it goes
            var before = 0f
            for (j in 1 until id) before = max(before, ease(nineShown[j]))
            sizes[id] = f * (r + (big - r) * (1f - before))
            if (!lead) len += gap * f
            len += 2f * sizes[id]
            lead = false
        }
        if (first > 0 && sum > 1f) len += 0.6f * u
        var x = mid - len / 2
        lead = true
        for (id in 1..9) {
            val q = sizes[id]
            if (q <= 0f) continue
            if (!lead) x += gap * ease(nineShown[id])
            x += q
            BallSkin.flat(c, p, id, x, cy, q, number = true)
            p.textAlign = Paint.Align.LEFT
            if (id == first && phase != Phase.OVER) {
                stroke(Pal.alpha(lit, (255 * ((q - r) / (big - r)).coerceIn(0f, 1f)).toInt()), 0.5f * u)
                c.drawCircle(x, cy, q + 0.5f * u, p)
            } else if (id == 8) {
                // the black would vanish into the pill without a rim
                stroke(0x7DFFFFFF, 0.2f * u)
                c.drawCircle(x, cy, q, p)
            }
            x += q
            if (id == first) x += 0.6f * u
            lead = false
        }
        if (layer >= 0) c.restoreToCount(layer)
    }

    /** The pool top bar: the two players either side of the clock. */
    private fun drawBar(c: Canvas) {
        val l = il + 35f * u
        // room is kept left of the spin ball for the side view of the cue
        val rgt = vw - ir - 24.5f * u
        // the clock sits over the table's centre, and the two players' panels are the same width either side of it
        val mid = ox + Table.W * sc / 2
        val gap = 15f * u
        val half = min(mid - gap - l, rgt - mid - gap)
        // a replay's buttons take the place of the players' panels
        if (replay >= 0) return
        if (mode == Mode.PRACTICE && drill != null) {
            val d = drill!!
            panel(c, l, 2f * u, rgt, 11f * u)
            txt(c, d.name.uppercase(), l + 3f * u, 5.4f * u, 3.4f * u, Pal.GOLD, Paint.Align.LEFT, true, 60f * u)
            val want = d.next(world)
            txt(c, if (want > 0) "next: the ${ballName(want)}" else d.goal, l + 3f * u, 9.1f * u, 2.2f * u, Pal.DIM, Paint.Align.LEFT, false, 70f * u)
            val left = (1 until BALLS).count { !world.balls[it].potted }
            val stats = "$left left  ·  $drillShots shots" + if (drillFouls > 0) "  ·  $drillFouls fouls" else ""
            if (drillTimed) {
                txt(c, clockText(drillT + DRILL_FOUL_SECONDS * drillFouls), rgt - 3f * u, 6f * u, 4.4f * u, Pal.TEXT, Paint.Align.RIGHT)
                txt(c, "par ${clockText(d.par)}  ·  $stats", rgt - 3f * u, 9.6f * u, 2.4f * u, Pal.DIM, Paint.Align.RIGHT, false)
            } else {
                txt(c, stats, rgt - 3f * u, 6.5f * u, 3f * u, Pal.TEXT, Paint.Align.RIGHT)
            }
            return
        }
        if (mode == Mode.PRACTICE) {
            panel(c, l, 2f * u, rgt, 11f * u)
            val left = (1 until BALLS).count { !world.balls[it].potted }
            txt(c, if (game.nine) "9-BALL PRACTICE" else if (game.snooker) "SNOOKER PRACTICE" else "PRACTICE", l + 3f * u, 6.5f * u, 4f * u, Pal.GOLD)
            txt(c, "$left balls left", rgt - 3f * u, 6.5f * u, 3.4f * u, Pal.TEXT, Paint.Align.RIGHT)
            return
        }
        if (game.nine) { drawNineBar(c); return }
        if (matchFormat != 0) {
            // frames won, either side of the clock
            txt(c, "${frames[0]}", mid - 11.5f * u, 6.5f * u, 4.6f * u, Pal.GOLD, Paint.Align.CENTER)
            txt(c, "${frames[1]}", mid + 11.5f * u, 6.5f * u, 4.6f * u, Pal.GOLD, Paint.Align.CENTER)
        }
        for (i in 0..1) {
            val x0 = if (i == 0) mid - gap - half else mid + gap
            val x1 = if (i == 0) mid - gap else mid + gap + half
            val active = game.current == i && phase != Phase.OVER
            seatPanel(c, x0, 2f * u, x1, 11f * u, active)
            val nameW = (x1 - x0) * 0.4f
            val align = if (i == 0) Paint.Align.LEFT else Paint.Align.RIGHT
            // the player's portrait sits at the outer end, with the name beside it
            val av = 6.6f * u
            mirrored = i == 1 && !game.snooker
            seatAvatar(c, i, if (i == 0) x0 + 5.2f * u else x1 - 5.2f * u, 6.5f * u, 3.3f * u)
            mirrored = false
            val nx = if (i == 0) x0 + 2.5f * u + av else x1 - 2.5f * u - av
            txt(c, nameOf(i), nx, 5f * u, 3.5f * u, if (active) 0xFFFFD866.toInt() else Pal.alpha(Pal.TEXT, 150), align, true, nameW - 2f * u)
            val g = game.groups[i]
            val label = if (game.snooker) (if (active && phase != Phase.OVER) "on ${game.onText(world)}" else "")
            else when (g) {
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
            if (game.snooker) {
                // the score, and the break being made
                val sx = if (i == 0) x1 - 3f * u else x0 + 3f * u
                val sAlign = if (i == 0) Paint.Align.RIGHT else Paint.Align.LEFT
                txt(c, game.scores[i].toString(), sx, 6.2f * u, 5.2f * u, if (active) 0xFFFFD866.toInt() else Pal.TEXT, sAlign)
                if (active && game.breakPts > 0) txt(c, "break ${game.breakPts}", sx, 9.6f * u, 2f * u, Pal.DIM, sAlign, false)
                continue
            }
            // balls still to pot
            val slots = 7
            val br = min(1.7f * u, (x1 - x0 - av - nameW - 5f * u) / slots / 2.3f)
            val step = br * 2.3f
            val bx0 = if (i == 0) x1 - 2.5f * u - (slots - 1) * step - br else x0 + 2.5f * u + br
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
        // centre status: kept back while a notice is showing in the same place, so the two never overlap
        if (bannerT > 0f && banner.isNotEmpty()) return
        val status = when {
            phase == Phase.AI_THINK && net != null -> "THEIR SHOT"
            phase == Phase.AI_THINK -> "THINKING"
            phase == Phase.OVER -> ""
            game.breakShot -> "BREAK"
            game.ballInHand && phase == Phase.AIM -> "BALL IN HAND"
            game.needsCall(world) && game.calledPocket < 0 && phase == Phase.AIM -> "CALL POCKET"
            else -> ""
        }
        if (shotClock > 0 && (phase == Phase.AIM || phase == Phase.AI_THINK || phase == Phase.AI_AIM)) {
            val t = max(0f, timeLeft)
            txt(c, kotlin.math.ceil(t).toInt().toString(), mid, 5.2f * u, 5f * u, if (t < 6f) Pal.RED else Pal.TEXT, Paint.Align.CENTER)
            txt(c, status, mid, 9.4f * u, 2.1f * u, Pal.GOLD, Paint.Align.CENTER, true, gap * 1.8f)
        } else {
            if (game.snooker && status.isEmpty() && phase != Phase.OVER) {
                txt(c, game.remainingPts(world).toString(), mid, 5.6f * u, 3.6f * u, Pal.TEXT, Paint.Align.CENTER)
                txt(c, "ON THE TABLE", mid, 9.2f * u, 1.8f * u, Pal.DIM, Paint.Align.CENTER, true, gap * 1.8f)
            } else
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
        txt(c, if (power > 1f) "WILD" else "POWER", r.centerX(), r.bottom - 2.6f * u, 1.7f * u, if (power > 1f) Pal.RED else Pal.DIM, Paint.Align.CENTER)
    }

    private fun drawWheel(c: Canvas, human: Boolean) {
        val r = wheelRect
        if (tall) { drawAimLines(c, human); return }
        drawWheelBody(c, human, r)
    }

    private fun ease(k: Float): Float = k * k * (3f - 2f * k)

    /**
     * Snooker's fine aim: lines along the right edge of the screen, longest beside the clock in the
     * middle and shorter towards the ends. While it is in use they draw out to the left over the
     * name cards, which fade back behind them.
     */
    private fun drawAimLines(c: Canvas, human: Boolean) {
        val e = ease(aimOut)
        val r = wheelRect
        val right = aimEdge()
        val full = right - stripL()
        val mid = (r.top + r.bottom) / 2
        val half = (r.bottom - r.top) / 2
        val step = 1.3f * u
        val live = human && phase == Phase.AIM || aiWheel
        val col = if (live) (if (e > 0.5f) 0xFFB9CCC2.toInt() else 0xFF7E9488.toInt()) else Pal.LINE
        stroke(col, 0.3f * u)
        p.strokeCap = Paint.Cap.ROUND
        var y = r.top + ((wheelOff % step) + step) % step
        while (y < r.bottom) {
            val t = (y - mid) / half
            // a steep peak beside the clock that falls away soon either side of it
            val bell = exp(-t * t * 90f)
            val rest = 0.5f * u + 1.3f * u * bell
            val out = 1f * u + (full - 1.6f * u) * bell
            val len = rest + (out - rest) * e
            // the ends fade a little, as on the turning wheel
            p.alpha = (255 * (0.45f + 0.55f * bell)).toInt()
            c.drawLine(right - len, y, right, y, p)
            y += step
        }
        p.alpha = 255
    }


    private fun drawWheelBody(c: Canvas, human: Boolean, r: RectF, back: Int = Pal.PANEL) {
        if (pullGlow > 0f && !spinOpen) {
            val g = pullGlow * (0.85f + 0.15f * sin(clock * 2.6f))
            for (k in GLOW_N downTo 1) {
                stroke(Pal.alpha(Pal.GOLD, (g * 26f * (1f - (k - 1f) / GLOW_N)).toInt()), k * 0.42f * u)
                c.drawRoundRect(r.left, r.top, r.right, r.bottom, 3f * u, 3f * u, p)
            }
        }
        panel(c, r.left, r.top, r.right, r.bottom, 3f * u, back)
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
        txt(c, "FINE AIM", r.centerX(), r.bottom - 2.6f * u, 1.7f * u, Pal.DIM, Paint.Align.CENTER)
    }

    /** Potted balls roll into the rack and stack up from the bottom, first potted lowest. */
    private fun drawTray(c: Canvas, sk: BallSkin) {
        val t = trayRect
        panel(c, t.left, t.top, t.right, t.bottom, 3.3f * u, 0xFF0C1411.toInt())
        val tr = min(2.5f * u, (t.height() - 3.4f * u) / 30f)
        val scale = tr / (sk.size / 2f - 1f)
        val cx = t.centerX()
        // in a replay: only what was down at that point of the frame, from the replay's own table
        val w = if (replay >= 0) rpWorld else world
        val list = if (replay >= 0) (1 until BALLS).filter { w.balls[it].potted && w.balls[it].pocket != -2 }.sortedBy { w.balls[it].potTime } else tray
        for (k in list.indices) {
            val b = w.balls[list[k]]
            val age = w.time - b.potTime - POT_ANIM
            if (age < 0f) continue
            val target = t.bottom - 1.7f * u - tr - k * 2f * tr
            val y = min(target, t.top + u + tr + age * 110f * u)
            sk.draw(c, b, cx, y, scale)
        }
        if (list.isEmpty()) {
            txt(c, "POTTED", cx, t.bottom - 2.6f * u, 1.7f * u, Pal.DIM, Paint.Align.CENTER, maxW = t.width() - 0.8f * u)
        }
    }

    private fun drawSpinPicker(c: Canvas) {
        // in snooker: over the whole screen, the table showing faintly through
        val l = if (tall) elevBallX() - 6f * u else colL()
        val rt = if (tall) elevBallX() + elevLen() + 6f * u else colR()
        val w = rt - l
        val cx = spinCx()
        val cy = spinCy()
        val br = spinR()
        if (tall) {
            fill(0x33060A08)
            c.drawRect(0f, 0f, vw, vh, p)
            // a faint black backdrop under each control, so the ball and the raised cue stand apart from the cloth
            val back = 0x66000000
            panel(c, cx - br - 6f * u, cy - br - 10f * u, cx + br + 6f * u, cy + br + 6f * u, 3f * u, back)
            panel(c, l, cy - br - 10f * u, rt, elevBallY() + 9f * u, 3f * u, back)
            // the ball drawn over it stays see-through, as the backdrop is
            p.color = 0x99000000.toInt()
        } else panel(c, l, 13.5f * u, rt, 98.5f * u, 2.4f * u, 0xFF14201B.toInt())
        txt(c, "SPIN", cx, if (tall) cy - br - 5f * u else 17.2f * u, if (tall) 4f * u else 3.4f * u, Pal.GOLD, Paint.Align.CENTER)
        p.style = Paint.Style.FILL
        p.shader = RadialGradient(cx - br * 0.3f, cy - br * 0.35f, br * 1.5f, intArrayOf(Color.WHITE, 0xFFE9E3D2.toInt(), 0xFF8F8A7C.toInt()), floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
        c.drawCircle(cx, cy, br, p)
        p.shader = null
        val lim = spinLimit()
        // the part of the ball the cue cannot reach, with a cushion or ball behind, is shaded
        val low = lowSpin()
        if (low > -1f) {
            c.save()
            faceClip.rewind()
            faceClip.addCircle(cx, cy, br, android.graphics.Path.Direction.CW)
            c.clipPath(faceClip)
            fill(0x8C000000.toInt())
            c.drawRect(cx - br, cy - low * lim, cx + br, cy + br, p)
            c.restore()
        }
        stroke(0x50000000, 0.3f * u)
        c.drawCircle(cx, cy, lim, p)
        c.drawLine(cx - lim, cy, cx + lim, cy, p)
        c.drawLine(cx, cy - lim, cx, cy + lim, p)
        fill(Pal.RED)
        c.drawCircle(cx + spinX * lim, cy - max(spinY, low) * lim, br * 0.13f, p)

        // side view: touch the cue and drag it up to raise it
        val bx = elevBallX()
        val by = elevBallY()
        val sr = 3.2f * u
        val len = elevLen()
        val deg = Math.toDegrees(elev.toDouble()).roundToInt()
        val jump = elev > Phys.JUMP_ELEV
        val ty = if (tall) cy - br - 5f * u else cy + br + 5f * u
        val tx = if (tall) (l + rt) / 2 else cx
        txt(c, "CUE ANGLE  $deg°", tx, ty, if (tall) 4f * u else 3f * u, Pal.GOLD, Paint.Align.CENTER, maxW = w - 3f * u)
        txt(c, if (jump) (if (game.snooker) "JUMP when hit firmly: a foul in snooker" else "JUMP when hit firmly") else if (elev > 0f) "Side spin curves the ball, tighter the higher the cue" else "Drag the cue up to raise it", tx, ty + (if (tall) 5f else 4f) * u, if (tall) 2.6f * u else 2.2f * u, if (jump) Pal.RED else Pal.DIM, Paint.Align.CENTER, false, w - 3f * u)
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
        if (tall) txt(c, "Tap anywhere else to close", vw / 2, 94f * u, 2.4f * u, Pal.DIM, Paint.Align.CENTER, false)
        else txt(c, "Tap the table to close", cx, 96.3f * u, 2f * u, Pal.DIM, Paint.Align.CENTER, false, w - 3f * u)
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
        /** A button that draws itself. */
        const val K_ART = 7

        // the tabs of the settings
        const val TAB_MATCH = 0
        const val TAB_RULES = 1
        const val TAB_TABLE = 2
        const val TAB_PLAYERS = 3
        const val TAB_SOUND = 4
        const val INK = 0xFF1B1405.toInt()
        const val INK_SOFT = 0xFF544218.toInt()
        const val T_BTN = 1
        const val T_AIM = 2
        const val T_POWER = 3
        const val T_WHEEL = 4

        /** How long each ball on is shown while any of several may be played, in seconds. */
        const val ON_STEP = 0.45f
        const val LOOK_NEW = 2

        /** Seconds a foul adds to a timed drill. */
        const val DRILL_FOUL_SECONDS = 5f
        const val BUZZ_TICK = 0
        const val BUZZ_SHOT = 1
        const val BUZZ_TURN = 2
        const val T_CUE = 5
        const val T_SPIN = 6
        const val T_ELEV = 7
        const val T_CLOTH = 8
        const val PAUSE_H = 67.5f

        /** Height of snooker's replay card in the strip, in units. */
        const val RP_CARD = 26.5f
        const val MAX_ELEV = 0.87f
        const val MAKER_NAME = "Sadik Hasan"
        /** Seconds a random game waits for someone else before its other player is found here: see [Stand]. */
        const val STAND_AFTER = 90f
        /** Seconds for each shot in a game against another phone or browser, on top of the cue's own. */
        const val NET_CLOCK = 60
        /** The aiming line's length for each setting (off, short, medium, long), as a share of the cue's own. */
        val GUIDE_SCALE = floatArrayOf(0f, 0.55f, 1f, 1.6f)
        const val MAKER_GITHUB = "https://github.com/sadikhasan1"
        const val MAKER_LINKEDIN = "https://www.linkedin.com/in/sadik-hasan/"
        const val MAKER_SITE = "https://sadikhasan.com"
        /** Where players can pay something towards the game, if they would like to. */
        const val SUPPORT_URL = "https://www.supportkori.com/sadikhasan"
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
