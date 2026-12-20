package android.content

import android.content.res.Resources

private fun jsGet(k: String): String? = js("localStorage.getItem(k)")
private fun jsSet(k: String, v: String) { js("{ try { localStorage.setItem(k, v); } catch (e) {} }") }
private fun jsDel(k: String) { js("localStorage.removeItem(k)") }

open class Context {
    val resources = Resources()
    val applicationContext: Context get() = this
    val packageName = "dev.rackrun.pool"
    fun getSharedPreferences(name: String, mode: Int): SharedPreferences = SharedPreferences(name)
    companion object {
        const val MODE_PRIVATE = 0
    }
}

interface DialogInterface {
    fun dismiss()
    fun interface OnClickListener { fun onClick(d: DialogInterface, which: Int) }
}

/** Settings kept in the browser's local storage, one entry each, under the preferences' name. */
class SharedPreferences internal constructor(private val name: String) {
    private fun key(k: String) = "$name:$k"
    fun contains(k: String) = jsGet(key(k)) != null
    fun getInt(k: String, d: Int): Int = jsGet(key(k))?.toIntOrNull() ?: d
    fun getLong(k: String, d: Long): Long = jsGet(key(k))?.toLongOrNull() ?: d
    fun getFloat(k: String, d: Float): Float = jsGet(key(k))?.toFloatOrNull() ?: d
    fun getBoolean(k: String, d: Boolean): Boolean = jsGet(key(k))?.let { it == "true" } ?: d
    fun getString(k: String, d: String?): String? = jsGet(key(k))?.let { if (it.startsWith("s")) it.substring(1) else d } ?: d
    fun edit() = Editor()

    inner class Editor {
        fun putInt(k: String, v: Int) = also { jsSet(key(k), v.toString()) }
        fun putLong(k: String, v: Long) = also { jsSet(key(k), v.toString()) }
        fun putFloat(k: String, v: Float) = also { jsSet(key(k), v.toString()) }
        fun putBoolean(k: String, v: Boolean) = also { jsSet(key(k), v.toString()) }
        fun putString(k: String, v: String?) = also { if (v == null) jsDel(key(k)) else jsSet(key(k), "s$v") }
        fun remove(k: String) = also { jsDel(key(k)) }
        fun apply() {}
        fun commit() = true
    }
}

class Intent(val action: String, val data: android.net.Uri) {
    companion object {
        const val ACTION_VIEW = "view"
    }
}
