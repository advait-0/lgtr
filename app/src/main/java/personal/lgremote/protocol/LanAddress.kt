package personal.lgremote.protocol

import java.net.Inet4Address
import java.net.InetAddress

/**
 * The TV protocols in this app are cleartext and meant for a home network.
 * Only literal private IPv4 addresses are accepted, so a typed name cannot
 * send the phone off the LAN.
 */
object LanAddress {
    fun isPrivateLan(host: String): Boolean {
        val text = host.trim()
        if (text.any { it !in '0'..'9' && it != '.' }) return false
        val parts = text.split('.')
        if (parts.size != 4) return false
        val octets = parts.map { part ->
            if (part.isEmpty() || (part.length > 1 && part.startsWith("0"))) return false
            part.toIntOrNull()?.takeIf { it in 0..255 } ?: return false
        }
        val address = InetAddress.getByAddress(byteArrayOf(
            octets[0].toByte(),
            octets[1].toByte(),
            octets[2].toByte(),
            octets[3].toByte(),
        ))
        if (address !is Inet4Address) return false
        return address.isSiteLocalAddress || address.isLinkLocalAddress || address.isLoopbackAddress
    }
}
