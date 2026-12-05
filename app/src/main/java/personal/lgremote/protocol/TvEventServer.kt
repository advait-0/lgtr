package personal.lgremote.protocol

import java.io.BufferedInputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets

/**
 * The 2012 TV posts events, including KeyboardVisible, to port 8080 on the phone.
 * That is the port LG TV Remote 5.4 listens on after pairing.
 */
class TvEventServer(
    private val onEvent: (TvEvent) -> Unit,
) {
    private var socket: ServerSocket? = null
    private var thread: Thread? = null

    fun start(): Boolean {
        if (thread != null) return true
        val server = ServerSocket()
        server.reuseAddress = true
        val bound = runCatching { server.bind(InetSocketAddress(PORT)) }.isSuccess
        if (!bound) {
            runCatching { server.close() }
            return false
        }
        socket = server
        thread = Thread({ acceptLoop(server) }, "tv-events").also {
            it.isDaemon = true
            it.start()
        }
        return true
    }

    fun stop() {
        runCatching { socket?.close() }
        socket = null
        thread = null
    }

    private fun acceptLoop(server: ServerSocket) {
        while (!server.isClosed) {
            val client = runCatching { server.accept() }.getOrNull() ?: break
            if (!client.inetAddress.isPrivatePeer()) {
                runCatching { client.close() }
                continue
            }
            Thread({
                runCatching { handle(client) }
                runCatching { client.close() }
            }, "tv-event").also { it.isDaemon = true }.start()
        }
    }

    private fun handle(client: Socket) {
        client.soTimeout = 4_000
        val input = BufferedInputStream(client.getInputStream())
        val header = readUntil(input, "\r\n\r\n".toByteArray(), 8_192) ?: return
        val head = String(header, StandardCharsets.ISO_8859_1)
        val length = Regex("(?i)Content-Length:\\s*(\\d+)").find(head)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        if (length !in 0..65_536) return
        val body = ByteArray(length)
        var read = 0
        while (read < length) {
            val n = input.read(body, read, length - read)
            if (n < 0) break
            read += n
        }
        val xml = String(body, 0, read, StandardCharsets.UTF_8)
        parseTvEvent(xml)?.let(onEvent)
        val payload = RESPONSE.toByteArray(StandardCharsets.UTF_8)
        val response = buildString {
            append("HTTP/1.1 200 OK\r\n")
            append("Content-Type: application/atom+xml; charset=UTF-8\r\n")
            append("Content-Length: ${payload.size}\r\n")
            append("Connection: close\r\n\r\n")
        }.toByteArray(StandardCharsets.US_ASCII) + payload
        client.getOutputStream().write(response)
    }

    private fun readUntil(input: BufferedInputStream, marker: ByteArray, limit: Int): ByteArray? {
        val buffer = ByteArray(limit)
        var size = 0
        while (size < limit) {
            val next = input.read()
            if (next < 0) return null
            buffer[size++] = next.toByte()
            if (size >= marker.size && buffer.copyOfRange(size - marker.size, size).contentEquals(marker)) {
                return buffer.copyOf(size)
            }
        }
        return null
    }

    companion object {
        const val PORT = 8080
        private const val RESPONSE =
            "<envelope><ROAPError>200</ROAPError><ROAPErrorDetail>ok</ROAPErrorDetail></envelope>"
    }
}

data class TvEvent(val name: String, val fields: Map<String, String>)

internal fun parseTvEvent(xml: String): TvEvent? {
    val fields = Regex("<([A-Za-z0-9]+)>([^<]*)</\\1>")
        .findAll(xml)
        .associate { match -> match.groupValues[1] to match.groupValues[2].trim() }
    val name = fields["name"] ?: fields["type"] ?: return null
    return TvEvent(name, fields)
}

private fun InetAddress.isPrivatePeer(): Boolean {
    val host = hostAddress ?: return false
    return host == "127.0.0.1" || LanAddress.isPrivateLan(host)
}
