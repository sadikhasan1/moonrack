package dev.rackrun.pool.core

import java.util.concurrent.Callable
import java.util.concurrent.Executors
import kotlin.math.min

internal actual fun nanoTime(): Long = System.nanoTime()

/** Threads for thinking, leaving some of the phone's cores to the screen. */
private val minds = min(4, Runtime.getRuntime().availableProcessors() - 2)
private val pool by lazy {
    Executors.newFixedThreadPool(minds) { r -> Thread(r, "think").also { it.isDaemon = true } }
}

internal actual fun <T> sideBySide(jobs: List<() -> T>): List<T> {
    if (minds < 2 || jobs.size < 2) return jobs.map { it() }
    return pool.invokeAll(jobs.map { job -> Callable { job() } }).map { it.get() }
}

internal actual class ThreadFlag actual constructor() {
    private val v = ThreadLocal.withInitial { false }
    actual fun get(): Boolean = v.get()
    actual fun set(v: Boolean) = this.v.set(v)
}
