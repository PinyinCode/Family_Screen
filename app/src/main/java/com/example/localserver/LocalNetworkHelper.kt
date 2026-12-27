package com.example.localserver

import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.Collections

/**
 * Finds the TV's LAN IPv4 address on home Wi-Fi or Ethernet (ignoring loopback and virtual interfaces).
 */
object LocalNetworkHelper {
    fun getLocalIpv4Address(): String? {
        val candidates = mutableListOf<Pair<Int, String>>()
        runCatching {
            val interfaces = Collections.list(NetworkInterface.getNetworkInterfaces())
            for (nif in interfaces) {
                if (!nif.isUp || nif.isLoopback || nif.isVirtual) continue
                val name = nif.name.orEmpty().lowercase()
                val priority = when {
                    name.startsWith("wlan") -> 1
                    name.startsWith("eth") -> 2
                    name.startsWith("ap") || name.startsWith("p2p") -> 4
                    else -> 3
                }
                for (addr in Collections.list(nif.inetAddresses)) {
                    if (addr is Inet4Address && !addr.isLoopbackAddress && addr.isSiteLocalAddress) {
                        val ip = addr.hostAddress ?: continue
                        candidates += priority to ip
                    }
                }
            }
        }
        return candidates.minByOrNull { it.first }?.second
    }
}
