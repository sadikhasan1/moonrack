package dev.rackrun.pool

import android.app.Activity
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

// The browser's side of what the shared screens (ui/) need; the app has its own versions of each.

private fun jsLater(f: () -> Unit) { js("setTimeout(f, 0)") }
private fun jsNowMs(): Double = js("Date.now()")
private fun jsPerf(): Double = js("performance.now()")
private fun jsDate(ms: Double): String =
    js("{ const d = new Date(ms); const m = ['Jan','Feb','Mar','Apr','May','Jun','Jul','Aug','Sep','Oct','Nov','Dec'][d.getMonth()]; return d.getDate() + ' ' + m + ' ' + String(d.getHours()).padStart(2, '0') + ':' + String(d.getMinutes()).padStart(2, '0'); }")
private fun jsVibrate(ms: Int) { js("{ try { if (navigator.vibrate) navigator.vibrate(ms); } catch (e) {} }") }
private fun jsGet(k: String): String? = js("localStorage.getItem(k)")
private fun jsSet(k: String, v: String): Boolean = js("{ try { localStorage.setItem(k, v); return true; } catch (e) { return false; } }")
private fun jsDel(k: String) { js("localStorage.removeItem(k)") }
private fun jsKeys(prefix: String): String = js("Object.keys(localStorage).filter(k => k.startsWith(prefix)).map(k => k.substring(prefix.length)).join('\\n')")

/**
 * The browser has one thread for the game: the work is done just after this frame, and the screen
 * waits for it. (The computer's thinking is quick enough for that; snooker's deepest is capped.)
 */
internal fun thread(isDaemon: Boolean = false, block: () -> Unit) = jsLater(block)

/**
 * A link whose far end is in this page: lines sent on it go to [heard], and the function given back
 * puts a line on it as if it had come from the other end.
 */
internal fun loopLink(heard: (String) -> Unit): Pair<dev.rackrun.pool.core.Link, (String) -> Unit> {
    val link = dev.rackrun.pool.core.Link({ line -> jsLater { heard(line) } }, {})
    return link to { line -> jsLater { link.receive(line) } }
}

/** In the browser the computer player thinks in a worker (ai.js), so the page keeps moving. */
internal fun thinkElsewhere(): Boolean = true
/** [done] gets the shot from the worker, or null when there is none and the page must think itself. */
internal fun aiElsewhere(job: String, done: (String?) -> Unit) = jsAi(job, done)
private fun jsAi(job: String, done: (String?) -> Unit): Unit = js("window.moonAi(job, done)")

internal fun nowMillis(): Long = jsNowMs().toLong()
internal fun dateText(ms: Long): String = jsDate(ms.toDouble())

/** The owner's player names travel only with their own app build, never on the web. */
internal fun localNames(act: Activity): String? = null
internal fun appVersion(act: Activity): String? = WEB_VERSION
const val WEB_VERSION = "1.7.1"

/** Files of the game's own, such as saved replays, kept in the browser's local storage. */
@OptIn(ExperimentalEncodingApi::class)
internal class Files(act: Activity) {
    private fun key(folder: String, name: String) = "files/$folder/$name"
    fun list(folder: String): List<String> = jsKeys("files/$folder/").split('\n').filter { it.isNotEmpty() && '/' !in it }
    fun read(folder: String, name: String): ByteArray? = jsGet(key(folder, name))?.let { try { Base64.decode(it) } catch (e: Exception) { null } }
    fun write(folder: String, name: String, bytes: ByteArray): Boolean = jsSet(key(folder, name), Base64.encode(bytes))
    fun delete(folder: String, name: String) = jsDel(key(folder, name))
}

/** The phone's vibration, where the browser has it. */
internal class Buzzer(act: Activity) {
    fun tick() = jsVibrate(8)
    fun shot() = jsVibrate(20)
    fun long() = jsVibrate(450)
}

/** The few java.lang.System calls the screens make. */
internal object System {
    fun nanoTime(): Long = (jsPerf() * 1e6).toLong()
    fun currentTimeMillis(): Long = nowMillis()
}

/** The few java.lang.Math calls the screens make. */
internal object Math {
    fun toDegrees(r: Double): Double = r * 180.0 / kotlin.math.PI
    fun toRadians(d: Double): Double = d * kotlin.math.PI / 180.0
    fun round(f: Float): Int = kotlin.math.floor(f + 0.5f).toInt()
    fun round(d: Double): Long = kotlin.math.floor(d + 0.5).toLong()
}

/** Kotlin's @Volatile is for the JVM; the browser has one thread, so here it means nothing. */
internal annotation class Volatile

private fun jsCopy(t: String) {
    js("""{
        const fallback = () => { const a = document.createElement('textarea'); a.value = t; document.body.appendChild(a); a.select();
            try { document.execCommand('copy'); } catch (e) {} a.remove(); };
        if (navigator.clipboard && isSecureContext) navigator.clipboard.writeText(t).catch(fallback); else fallback();
    }""")
}

/** Puts [text] on the clipboard, such as a code to send to a friend. */
internal fun copyText(act: android.app.Activity, text: String) = jsCopy(text)
