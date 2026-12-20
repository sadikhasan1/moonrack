package dev.rackrun.pool

import android.app.Activity
import dev.rackrun.pool.core.Link
import dev.rackrun.pool.core.Net
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.InputStream
import java.io.OutputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.security.SecureRandom
import javax.net.ssl.SSLSocketFactory

/**
 * Playing online: a WebSocket to the matchmaker, which pairs two players and then passes their
 * game's lines between them (see relay/src/index.js). Its own notes start with "@". Callbacks come
 * on the connection's thread, so the screen must hand them to its own.
 *
 * The WebSocket is a small one of our own (text messages only), so the app needs no extra library.
 * Nothing connects until the player opens Play online.
 */
class Online(act: Activity) {
    var onCode: ((String) -> Unit)? = null
    var onWaiting: (() -> Unit)? = null
    var onPaired: ((Link, Boolean) -> Unit)? = null
    var onError: ((String) -> Unit)? = null

    @Volatile private var ws: Ws? = null

    fun host() = open("/ws/host")
    fun join(code: String) = open("/ws/join/" + code.uppercase().filter { it.isLetterOrDigit() })
    fun random() = open("/ws/random")

    private fun open(path: String) {
        stop()
        val w = Ws(RELAY + path + "?v=" + Net.VERSION)
        ws = w
        Thread({ run(w) }, "online").also { it.isDaemon = true }.start()
    }

    /** Stops looking; a game in progress keeps its link (it closes that itself). */
    fun stop() {
        val w = ws ?: return
        ws = null
        if (w.link == null) w.close()
    }

    private fun run(w: Ws) {
        try {
            w.connect()
            val pipeIn = PipedInputStream(64 * 1024)
            val pipeOut = PipedOutputStream(pipeIn)
            var gone = 1000
            while (true) {
                val msg = w.read() ?: break
                if (w.link != null) {
                    if (!msg.startsWith("@")) { pipeOut.write((msg + "\n").toByteArray(Charsets.UTF_8)); pipeOut.flush() }
                    continue
                }
                if (ws !== w) break
                when {
                    msg.startsWith("@CODE ") -> onCode?.invoke(msg.substring(6).trim())
                    msg == "@WAITING" -> onWaiting?.invoke()
                    msg.startsWith("@PAIRED") -> {
                        val l = Link(pipeIn, LineOut(w), Closeable { w.close() })
                        w.link = l
                        onPaired?.invoke(l, msg.endsWith("host"))
                    }
                    msg == "@NOROOM" -> { gone = 4004; break }
                }
            }
            try { pipeOut.close() } catch (e: Exception) {}
            w.close()
            if (w.link == null && ws === w) {
                ws = null
                onError?.invoke(if (gone == 4004) "There is no game waiting with that code" else "Lost the connection to Moonrack online")
            }
        } catch (e: Exception) {
            w.close()
            if (w.link == null && ws === w) {
                ws = null
                onError?.invoke("Couldn't reach Moonrack online. Check the internet connection.")
            }
        }
    }

    /** What the link writes: each line goes out as one message. */
    private class LineOut(private val w: Ws) : OutputStream() {
        private val buf = ByteArrayOutputStream()
        override fun write(b: Int) {
            if (b == '\n'.code) { w.send(buf.toString("UTF-8")); buf.reset() } else buf.write(b)
        }
        override fun write(b: ByteArray, off: Int, len: Int) { for (i in off until off + len) write(b[i].toInt()) }
    }

    /** A WebSocket client for text messages, over TLS for wss:// addresses. */
    private class Ws(url: String) {
        private val uri = URI(url)
        private lateinit var sock: Socket
        private lateinit var input: InputStream
        private lateinit var out: OutputStream
        private val rng = SecureRandom()
        @Volatile var link: Link? = null
        @Volatile private var closed = false
        private var pinger: Thread? = null

        fun connect() {
            val tls = uri.scheme == "wss"
            val port = if (uri.port > 0) uri.port else if (tls) 443 else 80
            sock = if (tls) SSLSocketFactory.getDefault().createSocket(uri.host, port)
            else Socket().also { it.connect(InetSocketAddress(uri.host, port), 10000) }
            sock.soTimeout = 0
            input = sock.getInputStream().buffered()
            out = sock.getOutputStream()
            val key = ByteArray(16).also { rng.nextBytes(it) }
            val path = (uri.rawPath ?: "/") + (uri.rawQuery?.let { "?$it" } ?: "")
            val req = "GET $path HTTP/1.1\r\nHost: ${uri.host}\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n" +
                "Sec-WebSocket-Key: ${android.util.Base64.encodeToString(key, android.util.Base64.NO_WRAP)}\r\n" +
                "Sec-WebSocket-Version: 13\r\nUser-Agent: Moonrack\r\n\r\n"
            synchronized(this) { out.write(req.toByteArray(Charsets.US_ASCII)); out.flush() }
            // the answer's head, up to the blank line
            val head = StringBuilder()
            while (!head.endsWith("\r\n\r\n")) {
                val c = input.read()
                if (c < 0) throw java.io.IOException("closed")
                head.append(c.toChar())
                if (head.length > 8192) throw java.io.IOException("bad answer")
            }
            if (!head.startsWith("HTTP/1.1 101")) throw java.io.IOException("not a WebSocket")
            // a ping now and then keeps the connection open through routers that drop quiet ones
            pinger = Thread({
                try { while (!closed) { Thread.sleep(25000); send("@PING") } } catch (e: Exception) {}
            }, "online-ping").also { it.isDaemon = true; it.start() }
        }

        private fun readFully(n: Int): ByteArray {
            val b = ByteArray(n)
            var got = 0
            while (got < n) {
                val r = input.read(b, got, n - got)
                if (r < 0) throw java.io.IOException("closed")
                got += r
            }
            return b
        }

        /** The next text message, or null when the connection has closed. */
        fun read(): String? {
            val msg = ByteArrayOutputStream()
            while (true) {
                val b0 = input.read()
                if (b0 < 0) return null
                val b1 = input.read()
                if (b1 < 0) return null
                var len = (b1 and 0x7f).toLong()
                if (len == 126L) { val e = readFully(2); len = ((e[0].toLong() and 0xff) shl 8) or (e[1].toLong() and 0xff) }
                else if (len == 127L) { val e = readFully(8); len = 0; for (x in e) len = (len shl 8) or (x.toLong() and 0xff) }
                if (len > 1 shl 20) return null
                val mask = if (b1 and 0x80 != 0) readFully(4) else null
                val data = readFully(len.toInt())
                if (mask != null) for (i in data.indices) data[i] = (data[i].toInt() xor mask[i and 3].toInt()).toByte()
                when (b0 and 0x0f) {
                    0, 1 -> { msg.write(data); if (b0 and 0x80 != 0) return msg.toString("UTF-8") }
                    8 -> return null
                    9 -> frame(0xA, data)
                    else -> {}
                }
            }
        }

        fun send(text: String) { if (!closed) try { frame(0x1, text.toByteArray(Charsets.UTF_8)) } catch (e: Exception) { close() } }

        /** One frame, masked as a client's must be. */
        private fun frame(op: Int, data: ByteArray) {
            val head = ByteArrayOutputStream()
            head.write(0x80 or op)
            when {
                data.size < 126 -> head.write(0x80 or data.size)
                data.size < 65536 -> { head.write(0x80 or 126); head.write(data.size shr 8); head.write(data.size and 0xff) }
                else -> { head.write(0x80 or 127); for (s in 56 downTo 0 step 8) head.write(((data.size.toLong() shr s) and 0xff).toInt()) }
            }
            val mask = ByteArray(4).also { rng.nextBytes(it) }
            head.write(mask)
            val body = ByteArray(data.size) { (data[it].toInt() xor mask[it and 3].toInt()).toByte() }
            synchronized(this) { out.write(head.toByteArray()); out.write(body); out.flush() }
        }

        fun close() {
            if (closed) return
            closed = true
            pinger?.interrupt()
            try { synchronized(this) { frame(0x8, byteArrayOf(0x03, 0xE8.toByte())) } } catch (e: Exception) {}
            try { sock.close() } catch (e: Exception) {}
        }
    }
}
