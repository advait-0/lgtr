package personal.lgremote.protocol

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.util.zip.CRC32

/**
 * LG's 2015 remote discovers TVs with a binary UDP query to port 9740.
 * The packet layout is the one in `RODPQueryParam` / `RODPResponseParam`:
 * big-endian CRC32, version, length, then the body those classes describe.
 */
object Rodp {
    const val DISCOVERY_PORT = 9740
    const val PROTO_NAME = "_lg_roap"
    const val MODEL_NAME = "Android"
    private const val HEADER_SIZE = 9
    private const val MAC_SIZE = 17
    private const val UUID_SIZE = 12

    data class PortInfo(val type: Int, val number: Int)

    data class Response(
        val host: String,
        val mac: String,
        val uuid: String,
        val model: String,
        val protocol: String,
        val ports: List<PortInfo>,
    ) {
        val httpPort: Int
            get() = ports.firstOrNull { it.type != 0 }?.number
                ?: ports.firstOrNull()?.number
                ?: 8080
    }

    fun queryPacket(macAddress: String): ByteArray {
        val mac = macAddress.toByteArray(StandardCharsets.US_ASCII)
        require(mac.size == MAC_SIZE) { "Discovery id must be 17 ASCII characters" }
        val proto = PROTO_NAME.toByteArray(StandardCharsets.US_ASCII)
        val model = MODEL_NAME.toByteArray(StandardCharsets.US_ASCII)
        val bodySize = mac.size + 4 + proto.size + 4 + model.size
        val packet = ByteBuffer.allocate(HEADER_SIZE + bodySize).order(ByteOrder.BIG_ENDIAN)
        packet.putInt(0)
        packet.put(1)
        packet.putInt(bodySize)
        packet.put(mac)
        packet.putInt(proto.size)
        packet.put(proto)
        packet.putInt(model.size)
        packet.put(model)
        val raw = packet.array()
        val crc = crc32(raw, HEADER_SIZE, bodySize)
        ByteBuffer.wrap(raw).order(ByteOrder.BIG_ENDIAN).putInt(0, crc)
        return raw
    }

    fun parseResponse(packet: ByteArray, length: Int, host: String): Response? {
        if (length < HEADER_SIZE || length > packet.size) return null
        val buffer = ByteBuffer.wrap(packet, 0, length).order(ByteOrder.BIG_ENDIAN)
        val expectedCrc = buffer.int
        val version = buffer.get().toInt() and 0xff
        if (version !in 1..3) return null
        val dataLength = buffer.int
        if (dataLength < 0 || HEADER_SIZE + dataLength > length) return null
        val actual = crc32(packet, HEADER_SIZE, dataLength)
        if (actual != expectedCrc) return null

        if (buffer.remaining() < MAC_SIZE + UUID_SIZE) return null
        val mac = readFixed(buffer, MAC_SIZE)
        val uuid = readFixed(buffer, UUID_SIZE)
        val protocol = readPrefixed(buffer) ?: return null
        val model = readPrefixed(buffer) ?: return null
        if (buffer.remaining() < 3) return null
        buffer.get() // auth type
        buffer.get() // roap type
        val portCount = buffer.get().toInt() and 0xff
        val ports = ArrayList<PortInfo>(portCount)
        repeat(portCount) {
            if (buffer.remaining() < 5) return null
            val type = buffer.get().toInt() and 0xff
            val number = buffer.int
            if (number in 1..65535) ports.add(PortInfo(type, number))
        }
        if (ports.isEmpty()) return null
        return Response(
            host = host,
            mac = mac.trim(),
            uuid = uuid.trim(),
            model = model.ifBlank { "LG TV" },
            protocol = protocol,
            ports = ports,
        )
    }

    private fun readFixed(buffer: ByteBuffer, size: Int): String {
        val bytes = ByteArray(size)
        buffer.get(bytes)
        return String(bytes, StandardCharsets.UTF_8).trim { it <= ' ' || it == '\u0000' }
    }

    private fun readPrefixed(buffer: ByteBuffer): String? {
        if (buffer.remaining() < 4) return null
        val size = buffer.int
        if (size < 0 || size > buffer.remaining() || size > 256) return null
        val bytes = ByteArray(size)
        buffer.get(bytes)
        return String(bytes, StandardCharsets.UTF_8).trim { it <= ' ' || it == '\u0000' }
    }

    private fun crc32(data: ByteArray, offset: Int, length: Int): Int {
        val crc = CRC32()
        crc.update(data, offset, length)
        return crc.value.toInt()
    }
}
