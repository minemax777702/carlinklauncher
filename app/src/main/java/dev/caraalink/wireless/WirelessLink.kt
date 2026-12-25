// Adapted from AA-Bridge; GPL-3.0.
package dev.caraalink.wireless

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WpsInfo
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pDevice
import android.net.wifi.p2p.WifiP2pDeviceList
import android.net.wifi.p2p.WifiP2pInfo
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build
import android.os.Handler
import android.os.Looper

import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface

/**
 * Wi-Fi Direct to the car: scan, push-button connect, and the car's address once the group forms.
 * [close] never removes the group, so a scan-only user can't drop the service's connection.
 */
@SuppressLint("MissingPermission")
class WirelessLink(
    private val context: Context,

    private val listener: Listener,
) {
    interface Listener {
        fun onPeers(peers: List<NearbyDevice>)
        fun onCarReachable(host: String, local: InetAddress?)
        fun onGroupLost()
        fun onWifiOff()
    }

    private val main = Handler(Looper.getMainLooper())
    private val manager = context.getSystemService(WifiP2pManager::class.java)
    private val channel = manager.initialize(context, Looper.getMainLooper(), null)
    private val nsd = context.getSystemService(NsdManager::class.java)
    private var nsdListener: NsdManager.DiscoveryListener? = null
    private val seen = HashMap<String, WifiP2pDevice>()
    private var scanning = false
    private var closed = false
    private var groupFormed = false
    private var selected: String? = null

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, intent: Intent) {
            if (closed) return
            when (intent.action) {
                WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION ->
                    if (intent.getIntExtra(WifiP2pManager.EXTRA_WIFI_STATE, -1) != WifiP2pManager.WIFI_P2P_STATE_ENABLED) {

                        listener.onWifiOff()
                    }
                WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION -> manager.requestPeers(channel, ::onPeerList)
                WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION -> manager.requestConnectionInfo(channel, ::onConnectionInfo)
            }
        }
    }

    private val rescan = object : Runnable {
        override fun run() {
            if (!scanning || closed) return
            manager.discoverPeers(channel, logged("scan"))
            main.postDelayed(this, RESCAN_MS)
        }
    }

    init {
        val filter = IntentFilter().apply {
            addAction(WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION)
            addAction(WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION)
            addAction(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION)
        }
        if (Build.VERSION.SDK_INT >= 33) {
            context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            context.registerReceiver(receiver, filter)
        }
    }

    /** Scans now and again every 8 s until [connect] or [close]. */
    fun scan() {
        if (scanning || closed) return
        scanning = true
        rescan.run()
        manager.requestPeers(channel, ::onPeerList)
        manager.requestConnectionInfo(channel, ::onConnectionInfo)
    }

    fun connect(address: String) {
        selected = address
        stopScanning()
        val device = seen[address]
        val config = WifiP2pConfig().apply {
            deviceAddress = address
            groupOwnerIntent = -1
            if (device == null || device.wpsPbcSupported()) wps.setup = WpsInfo.PBC
        }

        manager.connect(channel, config, logged("connect"))
    }

    fun disconnect() {
        manager.cancelConnect(channel, logged("cancel"))
        manager.removeGroup(channel, logged("disconnect"))
        groupFormed = false
        stopNsd()
    }

    /** Recheck the selected peer before reusing a group after a transport failure. */
    fun hasSelectedGroup(callback: (Boolean) -> Unit) {
        if (closed || !groupFormed || selected == null) {
            callback(false)
            return
        }
        manager.requestConnectionInfo(channel) { info ->
            if (closed || !groupFormed || !info.groupFormed) {
                callback(false)
            } else {
                manager.requestGroupInfo(channel) { group ->
                    val target = selected
                    val matches = !closed && groupFormed && target != null && group != null &&
                        if (info.isGroupOwner) group.clientList.any { it.deviceAddress.equals(target, true) }
                        else group.owner?.deviceAddress.equals(target, true)
                    callback(matches)
                }
            }
        }
    }

    fun close() {
        if (closed) return
        closed = true
        stopScanning()
        stopNsd()
        runCatching { context.unregisterReceiver(receiver) }
        runCatching { channel.close() }
    }

    private fun stopScanning() {
        scanning = false
        main.removeCallbacks(rescan)
    }

    private fun onPeerList(list: WifiP2pDeviceList) {
        if (closed) return
        val peers = list.deviceList.filter { !it.deviceName.isNullOrBlank() }.map { d ->
            seen[d.deviceAddress] = d
            // Every drive's log shows whether the car's address changes after a restart.

            NearbyDevice(d.deviceName, d.deviceAddress, isCarType(d.primaryDeviceType))
        }
        listener.onPeers(peers)
    }

    private fun onConnectionInfo(info: WifiP2pInfo) {
        if (closed) return
        if (info.groupFormed) {
            if (groupFormed || selected == null) return
            manager.requestGroupInfo(channel) { group ->
                if (closed || groupFormed || group == null) return@requestGroupInfo
                val matching = if (info.isGroupOwner) group.clientList.any { it.deviceAddress.equals(selected, true) }
                    else group.owner?.deviceAddress.equals(selected, true)
                if (matching) established(info)
            }
        } else if (groupFormed) {
            groupFormed = false
            stopNsd()
            listener.onGroupLost()
        }
    }

    private fun established(info: WifiP2pInfo) {
            groupFormed = true

            val owner = info.groupOwnerAddress?.hostAddress
            if (!info.isGroupOwner && owner != null) listener.onCarReachable(owner, p2pAddress()) else findCarByMdns()
    }

    /** When the phone owns the group, the car's address only comes from its _EasyConn._tcp record. */
    private fun findCarByMdns() {
        stopNsd()
        var reported = false
        val l = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(type: String) = Unit
            override fun onDiscoveryStopped(type: String) {}
            override fun onStartDiscoveryFailed(type: String, code: Int) = Unit
            override fun onStopDiscoveryFailed(type: String, code: Int) {}
            override fun onServiceLost(s: NsdServiceInfo) {}
            override fun onServiceFound(s: NsdServiceInfo) {
                @Suppress("DEPRECATION")
                nsd.resolveService(s, object : NsdManager.ResolveListener {
                    override fun onResolveFailed(s: NsdServiceInfo, code: Int) = Unit
                    override fun onServiceResolved(s: NsdServiceInfo) {
                        @Suppress("DEPRECATION")
                        val host = s.host?.hostAddress ?: return

                        if (!reported && !closed && groupFormed) {
                            reported = true
                            main.post { if (!closed && groupFormed) listener.onCarReachable(host, p2pAddress()) }
                        }
                    }
                })
            }
        }
        nsd.discoverServices("_EasyConn._tcp.", NsdManager.PROTOCOL_DNS_SD, l)
        nsdListener = l
    }

    private fun stopNsd() {
        nsdListener?.let { runCatching { nsd.stopServiceDiscovery(it) } }
        nsdListener = null
    }

    private fun logged(what: String) = object : WifiP2pManager.ActionListener {
        override fun onSuccess() = Unit
        override fun onFailure(reason: Int) = Unit
    }

    companion object {
        private const val RESCAN_MS = 8_000L

        /** The phone's own address on the Wi-Fi Direct interface, so the hello leaves through it. */
        fun p2pAddress(): Inet4Address? = runCatching {
            NetworkInterface.getNetworkInterfaces().toList()
                .filter { it.name.startsWith("p2p") }
                .flatMap { it.inetAddresses.toList() }
                .filterIsInstance<Inet4Address>()
                .firstOrNull()
        }.getOrNull()
    }
}
