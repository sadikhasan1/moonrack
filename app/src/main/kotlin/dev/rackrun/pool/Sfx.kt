package dev.rackrun.pool

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.SoundPool
import dev.rackrun.pool.core.Sound
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin
import kotlin.random.Random

/**
 * Sound effects. The ball, cushion, pocket and cue sounds are recordings from the pooltool
 * project (see NOTICE); only the menu click is synthesized.
 */
class Sfx(ctx: Context) {
    private val app = ctx.applicationContext
    /** The audience settling down at the start of a match; played once, over the quiet loops. */
    private var intro: MediaPlayer? = null
    private val pool = SoundPool.Builder().setMaxStreams(6).setAudioAttributes(
        AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_GAME)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
    ).build()
    /**
     * The audience has its own pool. In a shared one, the burst of ball clicks after a hard hit used up
     * every stream and cut the applause off the moment it started.
     */
    private val crowdPool = SoundPool.Builder().setMaxStreams(8).setAudioAttributes(
        AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_GAME)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
    ).build()
    private val ids = IntArray(5)
    private val lastAt = LongArray(5)
    private val rng = Random(System.nanoTime())
    var enabled = true
    /** Audience reactions, from public-domain and CC0 recordings (see NOTICE). */
    var crowdOn = true

    /** While a turn is fast-forwarded: the table and the crowd are not heard. */
    var hush = false
    private val crowd = IntArray(9)
    private var roomId = 0
    private var roomStream = 0
    private var room2Id = 0
    private var room2Stream = 0
    private var room3Id = 0
    private var room3Stream = 0
    private var roomOn = false
    /** The chalking recording, made up into clips of 2 to 7 twists. */
    private val chalkIds = IntArray(6)

    init {
        ids[Sound.BALL] = pool.load(ctx, R.raw.ball, 1)
        ids[Sound.CUSHION] = pool.load(ctx, R.raw.cushion, 1)
        ids[Sound.POCKET] = pool.load(ctx, R.raw.pocket, 1)
        ids[Sound.CUE] = pool.load(ctx, R.raw.cue, 1)
        crowd[CLAP] = crowdPool.load(ctx, R.raw.crowd_clap, 1)
        crowd[APPLAUSE] = crowdPool.load(ctx, R.raw.crowd_applause, 1)
        crowd[SIGH] = crowdPool.load(ctx, R.raw.crowd_sigh, 1)
        roomId = crowdPool.load(ctx, R.raw.crowd_room, 1)
        room2Id = crowdPool.load(ctx, R.raw.crowd_room2, 1)
        room3Id = crowdPool.load(ctx, R.raw.crowd_room3, 1)
        try {
            val f = File(ctx.cacheDir, "click.wav")
            writeClick(f)
            ids[Sound.CLICK] = pool.load(f.path, 1)
        } catch (e: Exception) {
            // The menu click is optional.
        }
        val chalks = intArrayOf(R.raw.chalk_2, R.raw.chalk_3, R.raw.chalk_4, R.raw.chalk_5, R.raw.chalk_6, R.raw.chalk_7)
        for (k in chalkIds.indices) chalkIds[k] = pool.load(ctx, chalks[k], 1)
    }

    /** Someone chalking their cue: the cue that it is the player's turn again. */
    fun chalk() {
        if (!enabled) return
        // a different number of twists each time, most often three or four
        val r = rng.nextFloat()
        val k = when {
            r < 0.15f -> 0
            r < 0.45f -> 1
            r < 0.72f -> 2
            r < 0.87f -> 3
            r < 0.95f -> 4
            else -> 5
        }
        val id = chalkIds[k]
        if (id == 0) return
        // the recording is already quiet, as if from the other side of the table;
        // each time a touch louder or softer, a touch higher or lower
        val v = 0.8f + rng.nextFloat() * 0.2f
        pool.play(id, v * 0.9f, v, 1, 0, 0.95f + rng.nextFloat() * 0.1f)
    }

    private fun writeClick(f: File) {
        val rate = 22050
        val n = rate * 40 / 1000
        val bb = ByteBuffer.allocate(44 + n * 2).order(ByteOrder.LITTLE_ENDIAN)
        bb.put("RIFF".toByteArray()).putInt(36 + n * 2).put("WAVE".toByteArray())
        bb.put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(1).putInt(rate).putInt(rate * 2).putShort(2).putShort(16)
        bb.put("data".toByteArray()).putInt(n * 2)
        for (i in 0 until n) {
            val t = i / rate.toFloat()
            val v = exp(-t / 0.005f) * sin(2.0 * PI * 1700.0 * t).toFloat() * 0.5f
            bb.putShort((v * 30000f).toInt().toShort())
        }
        f.writeBytes(bb.array())
    }

    /** Plays a sound; [vol] follows how hard the hit was, and the pitch varies a little so repeats don't sound identical. */
    /** [close] lets the same kind of sound follow itself at once, for the clatter of racking; keep those quiet. */
    fun play(type: Int, vol: Float, close: Boolean = false) {
        if (!enabled || hush && type != Sound.CLICK || ids[type] == 0) return
        // The same kind of sound is not restarted within 55 ms, and table sounds keep some headroom:
        // overlapping full-volume clicks are what made the break distort.
        val now = android.os.SystemClock.uptimeMillis()
        if (type != Sound.CLICK && !close) {
            if (now - lastAt[type] < 55L) return
            lastAt[type] = now
        }
        val v = (vol * TABLE_GAIN).coerceIn(0.05f, TABLE_GAIN)
        val rate = if (type == Sound.CLICK) 1f else 0.94f + rng.nextFloat() * 0.12f
        pool.play(ids[type], v, v, 1, 0, rate)
    }

    fun click() = play(Sound.CLICK, 0.5f)

    /** Plays an audience reaction, a little off-centre so it sits behind the table sounds. */
    fun crowd(kind: Int, vol: Float) {
        if (!enabled || hush || !crowdOn || crowd[kind] == 0) return
        val v = (vol * CROWD_GAIN).coerceIn(0.02f, 1f)
        val pan = rng.nextFloat() * 0.3f
        // the timed let-down keeps its natural speed so it lands on the miss
        val rate = if (kind >= LETDOWN) 1f else 0.96f + rng.nextFloat() * 0.08f
        crowdPool.play(crowd[kind], v * (1f - pan), v * (0.7f + pan), 1, 0, rate)
    }

    /**
     * The quiet tone of a hall with nobody talking, looped under the game so applause does not come out of silence.
     * Safe to call every frame: it only acts when the wanted state changes or the clip has just loaded.
     */
    /** Cues the audience settling down for a new match; [room] starts and pauses it with the loops. */
    fun roomIntro() {
        stopIntro()
        try {
            intro = MediaPlayer.create(app, R.raw.crowd_intro)?.also { mp ->
                mp.setVolume(INTRO_VOL, INTRO_VOL)
                mp.setOnCompletionListener { if (intro === it) stopIntro() }
            }
        } catch (e: Exception) {
            intro = null
        }
    }

    fun stopIntro() {
        val mp = intro ?: return
        intro = null
        try {
            mp.release()
        } catch (e: Exception) {
        }
    }

    fun room(on: Boolean) {
        val all = on && enabled && crowdOn
        // The loops wait for the opening recording to play through; they come in under its last few
        // seconds, as it fades, so there is no gap between the two.
        var opening = false
        try {
            val mp = intro
            if (mp != null) {
                if (all && !mp.isPlaying) mp.start() else if (!all && mp.isPlaying) mp.pause()
                opening = mp.currentPosition < mp.duration - 3000
            }
        } catch (e: Exception) {
            intro = null
        }
        val want = all && !opening
        // Two loops of different lengths (16 s and 19 s) run together, so the combined murmur only
        // repeats about every five minutes and does not sound like a loop.
        if (want) {
            // play returns 0 until the clip has finished loading, so this simply tries again next frame
            if (roomStream == 0) roomStream = crowdPool.play(roomId, ROOM_VOL, ROOM_VOL * 0.7f, 2, -1, 1f)
            if (room2Stream == 0) room2Stream = crowdPool.play(room2Id, ROOM_VOL * 0.7f, ROOM_VOL, 2, -1, 1f)
            // a third, longer layer from a different room, so the mix never lines up the same way twice in a match
            if (room3Stream == 0) room3Stream = crowdPool.play(room3Id, ROOM_VOL, ROOM_VOL, 2, -1, 1f)
            if (!roomOn) {
                if (roomStream != 0) crowdPool.resume(roomStream)
                if (room2Stream != 0) crowdPool.resume(room2Stream)
                if (room3Stream != 0) crowdPool.resume(room3Stream)
                roomOn = true
            }
        } else if (roomOn) {
            if (roomStream != 0) crowdPool.pause(roomStream)
            if (room2Stream != 0) crowdPool.pause(room2Stream)
            if (room3Stream != 0) crowdPool.pause(room3Stream)
            roomOn = false
        }
    }

    companion object {
        /** One level for every audience sound, applause included. */
        const val CROWD_GAIN = 0.3f
        /** Ceiling for ball, cushion, pocket and cue sounds. */
        const val TABLE_GAIN = 0.75f
        const val ROOM_VOL = 0.004f
        const val INTRO_VOL = 0.009f
        const val CLAP = 0
        const val APPLAUSE = 1
        const val CHEER = 2
        const val BOO = 3
        const val SIGH = 4
        const val COUGH = 5
        const val COUGH2 = 6
        const val LETDOWN = 7
        const val LETDOWN_SHORT = 8
    }
}
