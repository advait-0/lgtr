package personal.lgremote.protocol

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Finds 2012 NetCast TVs the same way LG TV Remote 5.4 does: UDP port 9740. */
object Discovery {
    fun scan(
        macAddress: String,
        listenMs: Int = 2_500,
        localAddress: InetAddress? = null,
        targets: List<InetAddress> = emptyList(),
        prepare: ((DatagramSocket) -> Unit)? = null,
    ): List<Rodp.Response> {
        val packet = Rodp.queryPacket(macAddress)
        val destinations = LinkedHashSet<InetAddress>()
        destinations.addAll(targets)
        destinations.addAll(broadcastTargets())
        DatagramSocket(null).use { socket ->
            socket.reuseAddress = true
            socket.broadcast = true
            if (localAddress != null) socket.bind(InetSocketAddress(localAddress, 0))
            else socket.bind(InetSocketAddress(0))
            runCatching { prepare?.invoke(socket) }
            repeat(3) {
                for (target in destinations) {
                    runCatching {
                        socket.send(DatagramPacket(packet, packet.size, target, Rodp.DISCOVERY_PORT))
                    }
                }
                Thread.sleep(60)
            }
            return collect(socket, listenMs)
        }
    }

    /** Used when the Wi-Fi broadcast never returns. 2012 sets keep port 8080 open. */
    fun findByNetcastPort(hosts: List<String>, prepare: ((Socket) -> Unit)? = null): List<String> {
        if (hosts.isEmpty()) return emptyList()
        val pool = Executors.newFixedThreadPool(48)
        val checks = hosts.map { host ->
            pool.submit<String?> {
                if (NetcastClient.probe(host, 8080, 250, prepare)) host else null
            }
        }
        pool.shutdown()
        pool.awaitTermination(8, TimeUnit.SECONDS)
        return checks.mapNotNull { future ->
            if (future.isDone) runCatching { future.get() }.getOrNull() else null
        }
    }

    fun hostsOnSubnet(address: Inet4Address, prefixLength: Int): List<String> {
        if (prefixLength !in 22..30) return emptyList()
        val ip = ByteBuffer.wrap(address.address).order(ByteOrder.BIG_ENDIAN).int
        val mask = -1 shl (32 - prefixLength)
        val network = ip and mask
        val broadcast = network or mask.inv()
        val hosts = ArrayList<String>(32)
        var cursor = network + 1
        while (cursor != broadcast && hosts.size < 1024) {
            if (cursor != ip) {
                val bytes = ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt(cursor).array()
                val text = InetAddress.getByAddress(bytes).hostAddress
                if (!text.isNullOrBlank()) hosts.add(text)
            }
            cursor++
        }
        return hosts
    }

    fun probe(
        macAddress: String,
        host: String,
        listenMs: Int = 1_200,
        prepare: ((DatagramSocket) -> Unit)? = null,
    ): Rodp.Response? {
        if (!LanAddress.isPrivateLan(host)) return null
        val packet = Rodp.queryPacket(macAddress)
        val address = InetAddress.getByName(host)
        DatagramSocket(null).use { socket ->
            socket.reuseAddress = true
            socket.broadcast = true
            socket.bind(InetSocketAddress(0))
            runCatching { prepare?.invoke(socket) }
            val sent = runCatching {
                socket.send(DatagramPacket(packet, packet.size, address, Rodp.DISCOVERY_PORT))
            }.isSuccess
            if (!sent) return null
            return collect(socket, listenMs).firstOrNull { it.host == host }
        }
    }

    private fun collect(socket: DatagramSocket, listenMs: Int): List<Rodp.Response> {
        val found = LinkedHashMap<String, Rodp.Response>()
        val deadline = System.nanoTime() + listenMs * 1_000_000L
        val buffer = ByteArray(1024)
        while (System.nanoTime() < deadline) {
            val remaining = ((deadline - System.nanoTime()) / 1_000_000L).toInt().coerceIn(1, 800)
            socket.soTimeout = remaining
            try {
                val incoming = DatagramPacket(buffer, buffer.size)
                socket.receive(incoming)
                val host = incoming.address?.hostAddress ?: continue
                if (!LanAddress.isPrivateLan(host)) continue
                val copy = buffer.copyOf(incoming.length)
                val parsed = Rodp.parseResponse(copy, incoming.length, host) ?: continue
                found[host] = parsed
            } catch (_: SocketTimeoutException) {
                // Keep listening until the deadline.
            }
        }
        return found.values.toList()
    }

    private fun broadcastTargets(): List<InetAddress> {
        val targets = LinkedHashSet<InetAddress>()
        targets.add(InetAddress.getByName("255.255.255.255"))
        val interfaces = NetworkInterface.getNetworkInterfaces() ?: return targets.toList()
        for (network in interfaces) {
            if (!network.isUp || network.isLoopback) continue
            for (address in network.interfaceAddresses) {
                val broadcast = address.broadcast
                if (broadcast is Inet4Address) targets.add(broadcast)
            }
        }
        return targets.toList()
    }
}
