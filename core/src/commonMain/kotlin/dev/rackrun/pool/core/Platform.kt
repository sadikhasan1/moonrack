package dev.rackrun.pool.core

/** A clock for timing how long the computer has been thinking, in nanoseconds. */
internal expect fun nanoTime(): Long

/**
 * Does the [jobs], side by side where the device can, and returns what they gave in their order,
 * so the result is the same as doing them one by one.
 */
internal expect fun <T> sideBySide(jobs: List<() -> T>): List<T>

/** A flag of the thread that is thinking: each of [sideBySide]'s jobs sees its own. */
internal expect class ThreadFlag() {
    fun get(): Boolean
    fun set(v: Boolean)
}

/** Java's String.hashCode, written out so names give the same looks on every platform. */
internal fun javaHash(s: String): Int {
    var h = 0
    for (c in s) h = 31 * h + c.code
    return h
}

/** The bits of [v] in reverse order, as Java's Integer.reverse. */
internal fun reverseBits(v: Int): Int {
    var x = v
    var r = 0
    repeat(32) { r = (r shl 1) or (x and 1); x = x ushr 1 }
    return r
}
