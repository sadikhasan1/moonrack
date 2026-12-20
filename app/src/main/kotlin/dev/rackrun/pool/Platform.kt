package dev.rackrun.pool

import android.app.Activity
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import java.io.File

// What the shared screens (ui/) need from the phone. The browser build has its own versions of
// each of these, with the same names.

/** Runs [block] on a thread of its own. */
internal fun thread(isDaemon: Boolean = false, block: () -> Unit) = kotlin.concurrent.thread(isDaemon = isDaemon, block = block)

/**
 * A link whose far end is in this app: lines sent on it go to [heard], and the function given back
 * puts a line on it as if it had come from the other end.
 */
internal fun loopLink(heard: (String) -> Unit): Pair<dev.rackrun.pool.core.Link, (String) -> Unit> {
    val pin = java.io.PipedInputStream(1 shl 16)
    val pout = java.io.PipedOutputStream(pin)
    val out = object : java.io.OutputStream() {
        private val buf = java.io.ByteArrayOutputStream()
        override fun write(b: Int) {
            if (b == '\n'.code) { heard(buf.toString("UTF-8")); buf.reset() } else buf.write(b)
        }
    }
    // the far end writes from a thread that stays alive, as a pipe wants
    val writer = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "loop-link").also { it.isDaemon = true } }
    val link = dev.rackrun.pool.core.Link(pin, out, java.io.Closeable { writer.execute { try { pout.close() } catch (e: Exception) {} } })
    val say: (String) -> Unit = { line -> writer.execute { try { pout.write((line + "\n").toByteArray(Charsets.UTF_8)); pout.flush() } catch (e: Exception) {} } }
    return link to say
}

/** The app thinks for its computer players on a thread of its own: see [thread]. */
internal fun thinkElsewhere(): Boolean = false
internal fun aiElsewhere(job: String, done: (String?) -> Unit) = done(null)

internal fun nowMillis(): Long = System.currentTimeMillis()

/** A date and time as the replay list shows it, such as "18 Dec 14:05". */
internal fun dateText(ms: Long): String = java.text.SimpleDateFormat("d MMM HH:mm", java.util.Locale.getDefault()).format(java.util.Date(ms))

/** The owner's own player names, in a build that carries them (see the Gradle script). */
internal fun localNames(act: Activity): String? = try {
    act.assets.open("players.txt").bufferedReader().use { it.readText() }
} catch (e: java.io.IOException) {
    null
}

internal fun appVersion(act: Activity): String? = try {
    act.packageManager.getPackageInfo(act.packageName, 0).versionName
} catch (e: Exception) {
    null
}

/** Files of the game's own, such as saved replays, in folders under the app's storage. */
internal class Files(private val act: Activity) {
    private fun dir(folder: String) = File(act.filesDir, folder).also { it.mkdirs() }
    fun list(folder: String): List<String> = dir(folder).list()?.toList() ?: emptyList()
    fun read(folder: String, name: String): ByteArray? = try { File(dir(folder), name).readBytes() } catch (e: Exception) { null }
    fun write(folder: String, name: String, bytes: ByteArray): Boolean = try { File(dir(folder), name).writeBytes(bytes); true } catch (e: Exception) { false }
    fun delete(folder: String, name: String) { File(dir(folder), name).delete() }
}

/** The phone's vibration: a tick for a notch of the fine-aim wheel, a click for a shot, a long one for the player's turn. */
internal class Buzzer(act: Activity) {
    private val v: Vibrator? = try {
        if (Build.VERSION.SDK_INT >= 31) act.getSystemService(VibratorManager::class.java)?.defaultVibrator
        else @Suppress("DEPRECATION") act.getSystemService(Vibrator::class.java)
    } catch (e: Exception) {
        null
    }

    private fun go(e: () -> VibrationEffect) {
        val v = v ?: return
        if (!v.hasVibrator()) return
        try {
            v.vibrate(e())
        } catch (e: Exception) {
            // a phone that will not vibrate just stays still
        }
    }

    fun tick() = go {
        if (Build.VERSION.SDK_INT >= 29) VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK) else VibrationEffect.createOneShot(8, 60)
    }

    fun shot() = go {
        if (Build.VERSION.SDK_INT >= 29) VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK) else VibrationEffect.createOneShot(20, 150)
    }

    fun long() = go { VibrationEffect.createOneShot(450, VibrationEffect.DEFAULT_AMPLITUDE) }
}

/** Puts [text] on the clipboard, such as a code to send to a friend. */
internal fun copyText(act: Activity, text: String) {
    val cm = act.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager ?: return
    cm.setPrimaryClip(android.content.ClipData.newPlainText("Moonrack code", text))
}
