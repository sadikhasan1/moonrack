package dev.rackrun.pool

import android.app.Activity
import dev.rackrun.pool.core.Link

/** Playing nearby, over Wi-Fi or Bluetooth, needs the Android app: a browser cannot reach other phones directly. */
class Nearby(act: Activity) {
    class Found(val name: String, val connect: () -> Link)

    var onFound: ((List<Found>) -> Unit)? = null
    var onConnected: ((Link) -> Unit)? = null
    var onError: ((String) -> Unit)? = null

    private fun no() { onError?.invoke("Playing nearby needs the Moonrack Android app") }

    fun address(): String? = null
    fun hostWifi(name: String, many: Boolean = false) = no()
    fun findWifi() = no()
    fun tcp(host: String, port: Int = 0): Link = throw IllegalStateException("not in a browser")
    fun btAllowed(): Boolean = true
    fun hostBt() = no()
    fun findBt() = no()
    fun stop() {}
}
