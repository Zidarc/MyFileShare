package com.zidarc.myfileshare

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkCapabilities.NET_CAPABILITY_NOT_METERED
import android.net.NetworkCapabilities.TRANSPORT_WIFI
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.os.PowerManager
import android.os.SystemClock
import com.zidarc.myfileshare.core.Connection
import com.zidarc.myfileshare.core.Snapshot
import java.net.Inet4Address
import java.net.InetAddress

/** The phone lets go of a wake lock after this long, in case we ever forget to. Longer transfers ask again. */
const val AWAKE = 10 * 60_000L

/** Tells the engine what the phone is doing, and keeps the phone awake for it: as rarely and as briefly as possible. */
class Presence(private val app: App) {
    private val networks = app.getSystemService(ConnectivityManager::class.java)
    private val alarms = app.getSystemService(AlarmManager::class.java)
    private val awake = lock("busy")

    /** Its own, because a short time on the other one would replace the long time of a running transfer. */
    private val alarm = lock("alarm")
    private val broadcasts = app.getSystemService(WifiManager::class.java).createMulticastLock("MyFileShare").apply { setReferenceCounted(false) }

    /** The Wi-Fi we are in, even if it isn't what Android uses for the internet. */
    @Volatile var wifi: Network? = null
        private set
    private var awakeSince = 0L
    private var planned = false

    fun start() {
        networks.registerDefaultNetworkCallback(Default())
        // Also a Wi-Fi without internet, which never becomes the default network: the laptop may be on it.
        networks.registerNetworkCallback(NetworkRequest.Builder().addTransportType(TRANSPORT_WIFI).build(), Wifi())
        app.registerReceiver(object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) = app.engine.check()
        }, IntentFilter(Intent.ACTION_SCREEN_ON))
    }

    /** From the engine's thread, with everything that changes. */
    fun show(snapshot: Snapshot) {
        val paired = snapshot.computers.isNotEmpty()
        if (paired && !planned) plan()
        planned = paired
        // Without the relay, the laptop finds us by asking the whole Wi-Fi. A sleeping phone doesn't hear that, unless it asks to.
        val listen = wifi != null && snapshot.computers.any { it.link == Connection.OFFLINE }
        if (listen != broadcasts.isHeld) if (listen) broadcasts.acquire() else broadcasts.release()
        if (awake.isHeld && SystemClock.elapsedRealtime() - awakeSince > AWAKE / 2) busy(true)
    }

    /** Keeps the phone awake while it is held. */
    fun lock(what: String) = app.getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "MyFileShare:$what").apply { setReferenceCounted(false) }

    fun busy(busy: Boolean) {
        if (busy) {
            awakeSince = SystemClock.elapsedRealtime()
            awake.acquire(AWAKE)
        } else {
            awake.release()
        }
    }

    /** The alarm rang: is the connection still good? */
    fun checkIn() {
        alarm.acquire(5_000) // until the engine says whether it is busy
        app.engine.check()
        plan()
    }

    private fun plan() {
        val wake = PendingIntent.getBroadcast(app, 0, Intent(app, WakeReceiver::class.java), PendingIntent.FLAG_IMMUTABLE)
        alarms.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + app.engine.rest, wake)
    }

    private inner class Default : ConnectivityManager.NetworkCallback() {
        private var last: Pair<Network, Set<InetAddress>>? = null
        private var metered = false

        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
            val now = !capabilities.hasCapability(NET_CAPABILITY_NOT_METERED)
            if (now != metered) app.engine.network(available = true, metered = now, moved = false)
            metered = now
        }

        override fun onLinkPropertiesChanged(network: Network, link: LinkProperties) {
            val now = network to link.linkAddresses.map { it.address }.filterIsInstance<Inet4Address>().toSet<InetAddress>()
            if (now != last) app.engine.network(available = true, metered, moved = last != null)
            last = now
        }

        override fun onLost(network: Network) {
            last = null
            app.engine.network(available = false, metered, moved = false)
        }
    }

    private inner class Wifi : ConnectivityManager.NetworkCallback() {
        override fun onLinkPropertiesChanged(network: Network, link: LinkProperties) = changed(network)
        override fun onLost(network: Network) = changed(null)
        private fun changed(now: Network?) {
            wifi = now
            app.engine.addressesChanged()
        }
    }
}
