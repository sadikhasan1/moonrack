package dev.rackrun.pool

import android.app.Activity
import dev.rackrun.pool.core.Link
import dev.rackrun.pool.core.Net

private fun jsWsOpen(url: String, line: (String) -> Unit, gone: (Int) -> Unit): Int = js("window.moonWs.open(url, line, gone)")
private fun jsWsSend(id: Int, s: String) { js("window.moonWs.send(id, s)") }
private fun jsWsClose(id: Int) { js("window.moonWs.close(id)") }

/**
 * Playing online: a WebSocket to the matchmaker, which pairs two players and then passes their
 * game's lines between them (see relay/src/index.js). Its own notes start with "@".
 */
class Online(act: Activity) {
    var onCode: ((String) -> Unit)? = null
    var onWaiting: (() -> Unit)? = null
    var onPaired: ((Link, Boolean) -> Unit)? = null
    var onError: ((String) -> Unit)? = null

    private var id = 0
    private var link: Link? = null

    fun host() = open("/ws/host")
    fun join(code: String) = open("/ws/join/" + code.uppercase().filter { it.isLetterOrDigit() })
    fun random() = open("/ws/random")

    private fun open(path: String) {
        stop()
        var mine = 0
        mine = jsWsOpen(RELAY + path + "?v=" + Net.VERSION, { line ->
            if (mine == id) heard(mine, line)
        }) { code ->
            if (mine != id) return@jsWsOpen
            id = 0
            val l = link
            link = null
            if (l != null) l.close()
            else onError?.invoke(if (code == 4004) "There is no game waiting with that code" else "Couldn't reach Moonrack online. Check the internet connection.")
        }
        id = mine
    }

    private fun heard(ws: Int, line: String) {
        val l = link
        if (l != null) {
            if (!line.startsWith("@")) l.receive(line)
            return
        }
        when {
            line.startsWith("@CODE ") -> onCode?.invoke(line.substring(6).trim())
            line == "@WAITING" -> onWaiting?.invoke()
            line.startsWith("@PAIRED") -> {
                val nl = Link({ jsWsSend(ws, it) }, { jsWsClose(ws) })
                link = nl
                onPaired?.invoke(nl, line.endsWith("host"))
            }
            line == "@NOROOM" -> {
                id = 0
                jsWsClose(ws)
                onError?.invoke("There is no game waiting with that code")
            }
        }
    }

    /** Stops looking; a game in progress keeps its link (it closes that itself). */
    fun stop() {
        if (link == null && id != 0) jsWsClose(id)
        id = 0
        link = null
    }
}
