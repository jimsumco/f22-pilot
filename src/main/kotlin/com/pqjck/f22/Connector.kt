package com.pqjck.f22

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.net.wifi.WifiNetworkSpecifier
import android.os.Handler
import android.os.PatternMatcher
import java.net.Inet4Address
import java.net.InetAddress

/** The drone, once we're on its WiFi. */
class Target(val network: Network, val drone: InetAddress, val me: InetAddress)

/**
 * Finds the drone's WiFi and notices when it goes. The F22 hands out 172.16 addresses and has no internet, so
 * nothing is ever sent to a normal router.
 */
class Connector(context: Context, private val ui: Handler, private val log: (String) -> Unit, private val onChange: () -> Unit) {
    private class Net { var internet = false; var links: LinkProperties? = null; var strength = 0 }
    private val cm = context.getSystemService(ConnectivityManager::class.java)!!
    private val wifi = context.applicationContext.getSystemService(WifiManager::class.java)
    private val nets = LinkedHashMap<Network, Net>()
    private var watching: ConnectivityManager.NetworkCallback? = null
    private var joined: ConnectivityManager.NetworkCallback? = null
    private val viaJoin = HashSet<Network>()
    private var lock: WifiManager.WifiLock? = null
    var joining = false; private set
    var target: Target? = null; private set
    /** On some WiFi, just not the drone's. */
    val onOtherWifi get() = target == null && nets.isNotEmpty()

    private inner class Watcher(val fromJoin: Boolean) : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(n: Network) { nets.getOrPut(n) { Net() }; if (fromJoin) { viaJoin += n; joining = false; log("JOINED through the app") }; pick() }
        override fun onCapabilitiesChanged(n: Network, c: NetworkCapabilities) {
            val x = nets.getOrPut(n) { Net() }
            x.internet = c.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED); x.strength = c.signalStrength; pick()
        }
        override fun onLinkPropertiesChanged(n: Network, l: LinkProperties) { nets.getOrPut(n) { Net() }.links = l; pick() }
        override fun onLost(n: Network) { nets.remove(n); pick() }
        override fun onUnavailable() { if (fromJoin) { log("JOIN not completed"); joined = null; joining = false; onChange() } }
    }

    /** Asks for WiFi itself. Android otherwise prefers mobile data when WiFi has no internet. */
    fun start() {
        if (watching != null) return
        val w = Watcher(false); watching = w
        cm.requestNetwork(NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build(), w, ui)
    }

    fun stop() {
        watching?.let { cm.unregisterNetworkCallback(it) }; watching = null
        if (joined == null) nets.clear()
        pick()
    }

    /**
     * Shows Android's own list of open networks and joins the one picked, without leaving the app. The phone stays
     * on it until the app closes, instead of wandering back to a network with internet.
     */
    fun join() {
        leave()
        val spec = WifiNetworkSpecifier.Builder().setSsidPattern(PatternMatcher(ANY_NAME, PatternMatcher.PATTERN_ADVANCED_GLOB)).build()
        val r = NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).setNetworkSpecifier(spec).build()
        val w = Watcher(true)
        cm.requestNetwork(r, w, ui)
        joined = w; joining = true; log("JOIN asked"); onChange()
    }

    fun leave() { joined?.let { try { cm.unregisterNetworkCallback(it) } catch (_: IllegalArgumentException) { } }; joined = null; joining = false
        if (viaJoin.isNotEmpty()) { nets.keys.removeAll(viaJoin); viaJoin.clear(); pick() }
    }

    private fun pick() {
        val old = target
        val keep = old != null && nets[old.network]?.let { !it.internet && address(it) == old.me } == true
        if (!keep) {
            target = nets.entries.firstOrNull { !it.value.internet && address(it.value) != null }?.let { Target(it.key, DRONE, address(it.value)!!) }
            if (target?.network != old?.network) hold(target != null)
        }
        onChange()
    }

    private fun address(n: Net) = n.links?.linkAddresses?.map { it.address }?.firstOrNull { it is Inet4Address && it.hostAddress!!.startsWith("172.16.") }

    /** Stops the phone's WiFi dozing between packets while the drone is connected. */
    private fun hold(on: Boolean) {
        try {
            if (on) lock = (lock ?: wifi?.createWifiLock(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "f22")?.apply { setReferenceCounted(false) })?.also { it.acquire() }
            else lock?.release()
        } catch (e: Exception) { log("WIFI LOCK $e") }
    }

    /** dBm. Around -40 is right next to it, -80 is about to drop. */
    @Suppress("DEPRECATION")
    fun signal(): Int? {
        val t = target ?: return null
        val live = try { wifi?.connectionInfo?.rssi } catch (_: Exception) { null }
        return (live?.takeIf { it in -100..-5 }) ?: nets[t.network]?.strength?.takeIf { it in -100..-5 }
    }

    companion object {
        /** Any name. Only open networks can match, because no password is given, and the drone's is open. */
        const val ANY_NAME = "[A-Za-z0-9].*"
        val DRONE: InetAddress = InetAddress.getByAddress(byteArrayOf(172.toByte(), 16, 10, 1))
    }
}
