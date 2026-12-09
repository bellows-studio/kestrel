package com.darksh3ep.kestrel

import java.net.Inet4Address
import java.net.NetworkInterface

object NetUtil {
    /** Best-guess LAN IPv4 address (Wi-Fi first, then hotspot / other interfaces). */
    fun localIp(): String? {
        val found = ArrayList<Pair<String, String>>()
        try {
            val ifaces = NetworkInterface.getNetworkInterfaces() ?: return null
            for (ni in ifaces) {
                if (!ni.isUp || ni.isLoopback) continue
                for (addr in ni.inetAddresses) {
                    if (addr is Inet4Address && !addr.isLoopbackAddress && addr.isSiteLocalAddress) {
                        val host = addr.hostAddress ?: continue
                        found.add(ni.name to host)
                    }
                }
            }
        } catch (e: Exception) {
            // ignore – fall through to null
        }
        return (found.firstOrNull { it.first.startsWith("wlan") } ?: found.firstOrNull())?.second
    }
}
