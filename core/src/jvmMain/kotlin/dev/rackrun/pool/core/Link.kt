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
