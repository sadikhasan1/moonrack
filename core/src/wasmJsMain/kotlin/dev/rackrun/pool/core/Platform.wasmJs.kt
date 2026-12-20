package dev.rackrun.pool.core

import kotlin.time.TimeSource

private val start = TimeSource.Monotonic.markNow()

internal actual fun nanoTime(): Long = start.elapsedNow().inWholeNanoseconds

// The browser runs the game on one thread: the jobs are done one after another.
internal actual fun <T> sideBySide(jobs: List<() -> T>): List<T> = jobs.map { it() }

internal actual class ThreadFlag actual constructor() {
    private var v = false
    actual fun get(): Boolean = v
    actual fun set(v: Boolean) { this.v = v }
}
