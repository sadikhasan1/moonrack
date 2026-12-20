package android.util

private fun jsLog(s: String) { js("console.log(s)") }

object Log {
    fun d(tag: String, msg: String): Int { jsLog("$tag: $msg"); return 0 }
    fun i(tag: String, msg: String): Int { jsLog("$tag: $msg"); return 0 }
    fun w(tag: String, msg: String): Int { jsLog("$tag: $msg"); return 0 }
    fun e(tag: String, msg: String): Int { jsLog("$tag: $msg"); return 0 }
}
