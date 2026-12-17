package dev.rackrun.pool

import android.annotation.SuppressLint
import android.app.Activity
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothServerSocket
import android.content.Context
import android.content.pm.PackageManager
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import dev.rackrun.pool.core.Link
import dev.rackrun.pool.core.Net
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.util.UUID

/**
 * Finding a friend's phone in the same room and connecting to it: over the Wi-Fi both phones are
 * on (the host is announced on the network and found by name), or over Bluetooth between phones
 * already paired in the system settings. Nothing goes beyond the local network.
 *
 * Callbacks come on background threads; the screen moves them to its own.
 */
class Nearby(private val act: Activity) {
    /** A game that can be joined: its name and how to connect to it. */
    class Found(val name: String, val connect: () -> Link)

    var onFound: ((List<Found>) -> Unit)? = null
    var onConnected: ((Link) -> Unit)? = null
    var onError: ((String) -> Unit)? = null

    private val found = LinkedHashMap<String, Found>()
    private var server: ServerSocket? = null
    private var btServer: BluetoothServerSocket? = null
    private var nsd: NsdManager? = null
    private var registered: NsdManager.RegistrationListener? = null
    private var discovering: NsdManager.DiscoveryListener? = null
    private var lock: WifiManager.MulticastLock? = null
    @Volatile private var stopped = false

    /** This phone's address on the Wi-Fi, for a friend to type in if the game is not found by itself. */
    fun address(): String? {
        try {
            for (ni in NetworkInterface.getNetworkInterfaces()) {
                if (!ni.isUp || ni.isLoopback) continue
                for (a in ni.inetAddresses) if (a is Inet4Address && a.isSiteLocalAddress) return a.hostAddress
            }
        } catch (e: Exception) {
        }
        return null
    }

    // ---- Wi-Fi ----

    /** Waits for a friend on the Wi-Fi, announcing the game under [name]; with [many], keeps taking friends as they come. */
    fun hostWifi(name: String, many: Boolean = false) {
        stop()
        stopped = false
        Thread({
            try {
                val ss = ServerSocket()
                ss.reuseAddress = true
                ss.bind(InetSocketAddress(Net.PORT))
                server = ss
                announce(name, ss.localPort)
                do {
                    val s = ss.accept()
                    s.tcpNoDelay = true
                    if (stopped) { s.close(); return@Thread }
                    if (!many) unannounce()
                    onConnected?.invoke(Link(s.getInputStream(), s.getOutputStream(), s))
                } while (many && !stopped)
            } catch (e: Exception) {
                if (!stopped) onError?.invoke("Could not wait for a friend on the Wi-Fi: ${e.message ?: "unknown error"}")
            }
        }, "host-wifi").also { it.isDaemon = true }.start()
    }

    private fun announce(name: String, port: Int) {
        val m = act.getSystemService(Context.NSD_SERVICE) as? NsdManager ?: return
        nsd = m
        val info = NsdServiceInfo().apply {
            serviceName = "Moonrack: " + Net.clean(name).take(40)
            serviceType = Net.SERVICE
            setPort(port)
        }
        val l = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(i: NsdServiceInfo) {}
            override fun onRegistrationFailed(i: NsdServiceInfo, code: Int) {}
            override fun onServiceUnregistered(i: NsdServiceInfo) {}
            override fun onUnregistrationFailed(i: NsdServiceInfo, code: Int) {}
        }
        registered = l
        try { m.registerService(info, NsdManager.PROTOCOL_DNS_SD, l) } catch (e: Exception) {}
    }

    private fun unannounce() {
        val l = registered ?: return
        registered = null
        try { nsd?.unregisterService(l) } catch (e: Exception) {}
    }

    /** Looks for games announced on the Wi-Fi; each one found is passed to [onFound]. */
    fun findWifi() {
        stop()
        stopped = false
        found.clear()
        onFound?.invoke(emptyList())
        val m = act.getSystemService(Context.NSD_SERVICE) as? NsdManager ?: return
        nsd = m
        try {
            val wm = act.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            lock = wm.createMulticastLock("moonrack").also { it.setReferenceCounted(false); it.acquire() }
        } catch (e: Exception) {
        }
        val l = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(t: String) {}
            override fun onDiscoveryStopped(t: String) {}
            override fun onStartDiscoveryFailed(t: String, code: Int) { onError?.invoke("Could not look for games on the Wi-Fi") }
            override fun onStopDiscoveryFailed(t: String, code: Int) {}
            override fun onServiceLost(i: NsdServiceInfo) {
                synchronized(found) { found.remove(i.serviceName) }
                publish()
            }

            override fun onServiceFound(i: NsdServiceInfo) {
                if (!i.serviceType.startsWith(Net.SERVICE.trimEnd('.'))) return
                @Suppress("DEPRECATION")
                m.resolveService(i, object : NsdManager.ResolveListener {
                    override fun onResolveFailed(i: NsdServiceInfo, code: Int) {}
                    override fun onServiceResolved(r: NsdServiceInfo) {
                        @Suppress("DEPRECATION")
                        val host = r.host ?: return
                        val port = r.port
                        val label = r.serviceName.removePrefix("Moonrack: ")
                        synchronized(found) { found[r.serviceName] = Found(label) { tcp(host.hostAddress ?: "", port) } }
                        publish()
                    }
                })
            }
        }
        discovering = l
        try { m.discoverServices(Net.SERVICE, NsdManager.PROTOCOL_DNS_SD, l) } catch (e: Exception) {
            onError?.invoke("Could not look for games on the Wi-Fi")
        }
    }

    private fun publish() {
        val list = synchronized(found) { found.values.toList() }
        onFound?.invoke(list)
    }

    /** Connects to a game at [host] (and [port]); blocking, so call it off the screen's thread. */
    fun tcp(host: String, port: Int = Net.PORT): Link {
        val s = Socket()
        s.connect(InetSocketAddress(host, port), 6000)
        s.tcpNoDelay = true
        return Link(s.getInputStream(), s.getOutputStream(), s)
    }

    // ---- Bluetooth ----

    private fun adapter(): BluetoothAdapter? = (act.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter

    /** Bluetooth needs the nearby-devices permission from Android 12; asks for it and returns false if it is missing. */
    fun btAllowed(): Boolean {
        if (Build.VERSION.SDK_INT < 31) return true
        if (act.checkSelfPermission(android.Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED) return true
        act.requestPermissions(arrayOf(android.Manifest.permission.BLUETOOTH_CONNECT), 7)
        return false
    }

    @SuppressLint("MissingPermission")
    fun hostBt() {
        stop()
        stopped = false
        val a = adapter()
        if (a == null || !a.isEnabled) { onError?.invoke("Turn Bluetooth on first"); return }
        Thread({
            try {
                val ss = a.listenUsingInsecureRfcommWithServiceRecord("Moonrack", UUID.fromString(Net.BT_UUID))
                btServer = ss
                val s = ss.accept()
                try { ss.close() } catch (e: Exception) {}
                if (stopped) { s.close(); return@Thread }
                onConnected?.invoke(Link(s.inputStream, s.outputStream, s))
            } catch (e: Exception) {
                if (!stopped) onError?.invoke("Could not wait for a friend over Bluetooth")
            }
        }, "host-bt").also { it.isDaemon = true }.start()
    }

    /** The phones paired with this one, any of which may be hosting a game. */
    @SuppressLint("MissingPermission")
    fun findBt() {
        stop()
        stopped = false
        val a = adapter()
        if (a == null || !a.isEnabled) { onError?.invoke("Turn Bluetooth on first"); return }
        val list = try {
            a.bondedDevices.map { d ->
                Found(d.name ?: d.address) {
                    a.cancelDiscovery()
                    val s = d.createInsecureRfcommSocketToServiceRecord(UUID.fromString(Net.BT_UUID))
                    s.connect()
                    Link(s.inputStream, s.outputStream, s)
                }
            }
        } catch (e: SecurityException) {
            emptyList()
        }
        onFound?.invoke(list)
    }

    /** Stops waiting and looking; a connection already made is not touched. */
    fun stop() {
        stopped = true
        unannounce()
        discovering?.let { try { nsd?.stopServiceDiscovery(it) } catch (e: Exception) {} }
        discovering = null
        try { server?.close() } catch (e: Exception) {}
        server = null
        try { btServer?.close() } catch (e: Exception) {}
        btServer = null
        try { lock?.release() } catch (e: Exception) {}
        lock = null
    }
}
