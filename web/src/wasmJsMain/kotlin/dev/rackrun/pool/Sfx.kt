package dev.rackrun.pool

import android.content.Context
import dev.rackrun.pool.core.Sound
import kotlin.random.Random

private fun jsLoad(n: String) { js("window.moonAudio.load(n)") }
private fun jsPlay(n: String, l: Double, r: Double, loop: Boolean, rate: Double): Int = js("window.moonAudio.play(n, l, r, loop, rate)")
private fun jsPause(id: Int) { js("window.moonAudio.pause(id)") }
private fun jsResume(id: Int) { js("window.moonAudio.resume(id)") }
private fun jsIntroNew(n: String, v: Double) { js("window.moonAudio.introNew(n, v)") }
private fun jsIntroStart() { js("window.moonAudio.introStart()") }
private fun jsIntroPause() { js("window.moonAudio.introPause()") }
private fun jsIntroPlaying(): Boolean = js("window.moonAudio.introPlaying()")
private fun jsIntroPos(): Double = js("window.moonAudio.introPos()")
private fun jsIntroDur(): Double = js("window.moonAudio.introDur()")
private fun jsIntroDone(): Boolean = js("window.moonAudio.introDone()")
private fun jsIntroRelease() { js("window.moonAudio.introRelease()") }

/**
 * Sound effects in the browser, played as the app plays them (same clips, levels, pitch spread and
 * timing; see the app's Sfx.kt). Only the menu click differs: the page has no synthesized click.
 */
class Sfx(ctx: Context) {
    private val names = arrayOfNulls<String>(5)
    private val lastAt = LongArray(5)
    private val rng = Random(System.nanoTime())
    var enabled = true
    var crowdOn = true
    var hush = false
    private val crowd = arrayOfNulls<String>(9)
    private var roomStream = 0
    private var room2Stream = 0
    private var room3Stream = 0
    private var roomOn = false
    private var intro = false
    private val chalks = Array(6) { "chalk_${it + 2}" }

    init {
        names[Sound.BALL] = "ball"
        names[Sound.CUSHION] = "cushion"
        names[Sound.POCKET] = "pocket"
        names[Sound.CUE] = "cue"
        crowd[CLAP] = "crowd_clap"
        crowd[APPLAUSE] = "crowd_applause"
        crowd[SIGH] = "crowd_sigh"
        for (n in names) if (n != null) jsLoad(n)
        for (n in crowd) if (n != null) jsLoad(n)
        for (n in listOf("crowd_room", "crowd_room2", "crowd_room3", "crowd_intro")) jsLoad(n)
        for (n in chalks) jsLoad(n)
    }

    fun chalk() {
        if (!enabled) return
        val r = rng.nextFloat()
        val k = when {
            r < 0.15f -> 0
            r < 0.45f -> 1
            r < 0.72f -> 2
            r < 0.87f -> 3
            r < 0.95f -> 4
            else -> 5
        }
        val v = 0.8f + rng.nextFloat() * 0.2f
        jsPlay(chalks[k], v * 0.9, v.toDouble(), false, 0.95 + rng.nextFloat() * 0.1)
    }

    fun play(type: Int, vol: Float, close: Boolean = false) {
        if (!enabled || hush && type != Sound.CLICK) return
        val n = names.getOrNull(type) ?: return
        val now = android.os.SystemClock.uptimeMillis()
        if (type != Sound.CLICK && !close) {
            if (now - lastAt[type] < 55L) return
            lastAt[type] = now
        }
        val v = (vol * TABLE_GAIN).coerceIn(0.05f, TABLE_GAIN).toDouble()
        val rate = if (type == Sound.CLICK) 1.0 else 0.94 + rng.nextFloat() * 0.12
        jsPlay(n, v, v, false, rate)
    }

    fun click() = play(Sound.CLICK, 0.5f)

    fun crowd(kind: Int, vol: Float) {
        if (!enabled || hush || !crowdOn) return
        val n = crowd.getOrNull(kind) ?: return
        val v = (vol * CROWD_GAIN).coerceIn(0.02f, 1f)
        val pan = rng.nextFloat() * 0.3f
        val rate = if (kind >= LETDOWN) 1.0 else 0.96 + rng.nextFloat() * 0.08
        jsPlay(n, (v * (1f - pan)).toDouble(), (v * (0.7f + pan)).toDouble(), false, rate)
    }

    fun roomIntro() {
        stopIntro()
        jsIntroNew("crowd_intro", INTRO_VOL.toDouble())
        intro = true
    }

    fun stopIntro() {
        if (!intro) return
        intro = false
        jsIntroRelease()
    }

    fun room(on: Boolean) {
        val all = on && enabled && crowdOn
        var opening = false
        if (intro) {
            if (jsIntroDone()) stopIntro()
            else {
                if (all && !jsIntroPlaying()) jsIntroStart() else if (!all && jsIntroPlaying()) jsIntroPause()
                opening = jsIntroPos() < jsIntroDur() - 3000
            }
        }
        val want = all && !opening
        if (want) {
            val rv = ROOM_VOL.toDouble()
            if (roomStream == 0) roomStream = jsPlay("crowd_room", rv, rv * 0.7, true, 1.0)
            if (room2Stream == 0) room2Stream = jsPlay("crowd_room2", rv * 0.7, rv, true, 1.0)
            if (room3Stream == 0) room3Stream = jsPlay("crowd_room3", rv, rv, true, 1.0)
            if (!roomOn) {
                if (roomStream != 0) jsResume(roomStream)
                if (room2Stream != 0) jsResume(room2Stream)
                if (room3Stream != 0) jsResume(room3Stream)
                roomOn = true
            }
        } else if (roomOn) {
            if (roomStream != 0) jsPause(roomStream)
            if (room2Stream != 0) jsPause(room2Stream)
            if (room3Stream != 0) jsPause(room3Stream)
            roomOn = false
        }
    }

    companion object {
        const val CROWD_GAIN = 0.3f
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
