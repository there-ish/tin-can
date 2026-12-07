package com.mattgeorge.tincan

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import java.net.Inet4Address
import java.net.NetworkInterface

object NetUtils {

    /**
     * The phone's IPv4 address on Wi-Fi (or its own hotspot), or null if there is none.
     * Tries the active network first, then falls back to scanning wlan / ap interfaces, which
     * also covers "Wi-Fi connected but mobile data is the default network".
     */
    fun wifiIpv4(context: Context): String? {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val active = cm?.activeNetwork
        if (active != null) {
            val caps = cm.getNetworkCapabilities(active)
            // A VPN (e.g. Tailscale) also reports its underlying Wi-Fi transport, but its address
            // is the tunnel's (100.x), which a Cast device can't reach. Fall through to wlan then.
            if (caps != null &&
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
                !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
            ) {
                cm.getLinkProperties(active)?.linkAddresses
                    ?.map { it.address }
                    ?.firstOrNull { it is Inet4Address && !it.isLoopbackAddress }
                    ?.let { return it.hostAddress }
            }
        }
        return try {
            NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
                .filter { it.isUp && !it.isLoopback && (it.name.startsWith("wlan") || it.name.startsWith("ap")) }
                .flatMap { it.inetAddresses.toList() }
                .firstOrNull { it is Inet4Address && !it.isLoopbackAddress }
                ?.hostAddress
        } catch (_: Exception) {
            null
        }
    }

    fun streamUrl(context: Context, port: Int): String? =
        wifiIpv4(context)?.let { "http://$it:$port/live.aac" }
}
