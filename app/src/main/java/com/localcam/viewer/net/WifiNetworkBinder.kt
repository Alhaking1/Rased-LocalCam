package com.localcam.viewer.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import java.net.Inet4Address

/**
 * Binds the whole process to the Wi-Fi network, *including Wi-Fi without Internet*.
 * Without this, Android may route LAN traffic to mobile data when the camera Wi-Fi
 * (isolated network / camera AP mode) has no Internet access.
 */
class WifiNetworkBinder(ctx: Context) {
    private val cm = ctx.getSystemService(ConnectivityManager::class.java)

    @Volatile
    var wifiNetwork: Network? = null
        private set

    fun start() {
        val req = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        cm.registerNetworkCallback(req, object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                wifiNetwork = network
                cm.bindProcessToNetwork(network)
            }

            override fun onLost(network: Network) {
                if (wifiNetwork == network) {
                    wifiNetwork = null
                    cm.bindProcessToNetwork(null)
                }
            }
        })
    }

    /** Local IPv4 address and prefix length of the Wi-Fi interface. */
    fun localIpv4(): Pair<Inet4Address, Int>? {
        val n = wifiNetwork ?: cm.activeNetwork ?: return null
        val lp = cm.getLinkProperties(n) ?: return null
        val la = lp.linkAddresses.firstOrNull { it.address is Inet4Address } ?: return null
        return (la.address as Inet4Address) to la.prefixLength
    }

    /** IPv4 default gateway of the Wi-Fi interface (in camera AP mode, this is the camera itself). */
    fun gatewayIpv4(): Inet4Address? {
        val n = wifiNetwork ?: cm.activeNetwork ?: return null
        val lp = cm.getLinkProperties(n) ?: return null
        return lp.routes.firstOrNull { it.isDefaultRoute && it.gateway is Inet4Address }?.gateway as? Inet4Address
    }
}
