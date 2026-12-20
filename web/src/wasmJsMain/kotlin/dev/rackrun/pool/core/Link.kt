package dev.rackrun.pool.core

/**
 * A line-based connection to the other player, here over the internet (see [dev.rackrun.pool.Online]).
 * The same as the app's: lines that come before anyone listens are kept until [onLine] is set.
 */
class Link(private val sender: (String) -> Unit, private val closer: () -> Unit) {
    private val early = ArrayList<String>()
    var onLine: ((String) -> Unit)? = null
        set(v) {
            field = v
            if (v != null) { val held = early.toList(); early.clear(); for (l in held) v(l) }
        }
    var onClose: (() -> Unit)? = null
    private var closed = false

    fun send(line: String) { if (!closed) sender(line) }

    fun close() {
        if (closed) return
        closed = true
        closer()
        onClose?.invoke()
    }

    /** A line from the other player. */
    fun receive(line: String) { onLine?.invoke(line) ?: early.add(line) }

    val isOpen: Boolean get() = !closed
}
