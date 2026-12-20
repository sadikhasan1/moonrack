package android.os

object Build {
    object VERSION {
        const val SDK_INT = 36
    }
}

private fun jsNow(): Double = js("performance.now()")

object SystemClock {
    fun uptimeMillis(): Long = jsNow().toLong()
    fun elapsedRealtime(): Long = jsNow().toLong()
}
