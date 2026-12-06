package de.ostlertekker.ultraiptv.core.diagnostics

import java.net.Inet4Address
import java.net.NetworkInterface
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Netzwerk-Hilfen. Der Speedtest liegt in den Netzwerk-Werkzeugen (M-Lab), Verbindungsinfos ebenfalls dort.
 */
@Singleton
class NetworkDiagnostics @Inject constructor() {
    /** Lokale IPv4-Adresse im Heimnetz (für die LAN-Kopplung). */
    fun localIpv4(): String? = runCatching {
        NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.toList() }.firstOrNull { it is Inet4Address && it.isSiteLocalAddress }?.hostAddress
    }.getOrNull()
}
