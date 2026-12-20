package dev.rackrun.pool.core

/**
 * A line-based connection to another device. In the browser there is none yet: playing over the
 * internet comes later, through the same messages (see [Net]).
 */
class Link {
    var onLine: ((String) -> Unit)? = null
    var onClose: (() -> Unit)? = null
    fun send(line: String) {}
    fun close() { onClose?.invoke() }
    val isOpen: Boolean get() = false
}
