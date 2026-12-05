package personal.lgremote.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.util.zip.CRC32

class NetcastProtocolTest {
    @Test
    fun discoveryPacketMatchesThe2015RemoteLayout() {
        val mac = "02:11:22:33:44:55"
        val packet = Rodp.queryPacket(mac)
        val bodySize = 17 + 4 + "_lg_roap".length + 4 + "Android".length
        assertEquals(9 + bodySize, packet.size)

        val buffer = ByteBuffer.wrap(packet).order(ByteOrder.BIG_ENDIAN)
        val crc = buffer.int
        assertEquals(1, buffer.get().toInt())
        assertEquals(bodySize, buffer.int)
        val macBytes = ByteArray(17)
        buffer.get(macBytes)
        assertEquals(mac, String(macBytes, StandardCharsets.US_ASCII))
        val protoLength = buffer.int
        val proto = ByteArray(protoLength)
        buffer.get(proto)
        assertEquals("_lg_roap", String(proto, StandardCharsets.US_ASCII))
        val modelLength = buffer.int
        val model = ByteArray(modelLength)
        buffer.get(model)
        assertEquals("Android", String(model, StandardCharsets.US_ASCII))

        val check = CRC32()
        check.update(packet, 9, bodySize)
        assertEquals(check.value.toInt(), crc)
    }

    @Test
    fun discoveryResponseReadsTheHttpPort() {
        val mac = "AA:BB:CC:DD:EE:FF"
        val uuid = "0123456789ab"
        val protocol = "_lg_roap"
        val model = "LM8600"
        val body = ByteBuffer.allocate(17 + 12 + 4 + protocol.length + 4 + model.length + 3 + 5)
            .order(ByteOrder.BIG_ENDIAN)
        body.put(mac.toByteArray(StandardCharsets.US_ASCII))
        body.put(uuid.toByteArray(StandardCharsets.US_ASCII))
        body.putInt(protocol.length)
        body.put(protocol.toByteArray(StandardCharsets.US_ASCII))
        body.putInt(model.length)
        body.put(model.toByteArray(StandardCharsets.US_ASCII))
        body.put(0)
        body.put(0)
        body.put(1)
        body.put(2)
        body.putInt(8080)
        val rawBody = body.array()
        val check = CRC32()
        check.update(rawBody)
        val packet = ByteBuffer.allocate(9 + rawBody.size).order(ByteOrder.BIG_ENDIAN)
        packet.putInt(check.value.toInt())
        packet.put(1)
        packet.putInt(rawBody.size)
        packet.put(rawBody)

        val parsed = Rodp.parseResponse(packet.array(), packet.array().size, "192.168.0.20")
        assertNotNull(parsed)
        assertEquals("LM8600", parsed!!.model)
        assertEquals(8080, parsed.httpPort)
        assertEquals(mac, parsed.mac)
    }

    @Test
    fun touchMovePacketIsLittleEndianWithALeadingChecksum() {
        val packet = NetcastClient.touchMovePacket(sessionId = 42, dx = 3, dy = -4)
        assertEquals(22, packet.size)
        val view = ByteBuffer.wrap(packet).order(ByteOrder.LITTLE_ENDIAN)
        val crc = view.int
        assertEquals(42, view.int)
        assertEquals(2, view.short.toInt())
        assertEquals(8, view.int)
        assertEquals(3, view.int)
        assertEquals(-4, view.int)
        val zeroed = packet.copyOf()
        zeroed.fill(0, 0, 4)
        val check = CRC32()
        check.update(zeroed)
        assertEquals(check.value.toInt(), crc)
    }

    @Test
    fun keyboardEventUsesEitherTagTheTvSends() {
        val legacy = parseTvEvent(
            "<event><type>KeyboardVisible</type><value>true</value><mode>password</mode></event>",
        )
        assertNotNull(legacy)
        assertEquals("KeyboardVisible", legacy!!.name)
        assertEquals("true", legacy.fields["value"])
        assertEquals("password", legacy.fields["mode"])
        val named = parseTvEvent("<event><name>KeyboardVisible</name><value>false</value></event>")
        assertEquals("false", named!!.fields["value"])
    }

    @Test
    fun legacy2012CommandCarriesTheSessionAndTypeTag() {
        val body = NetcastClient.commandBody(NetcastClient.Dialect.LEGACY, 24, "445566")
        assertTrue(body.startsWith("<?xml"))
        assertTrue(body.contains("<type>HandleKeyInput</type>"))
        assertTrue(body.contains("<session>445566</session>"))
        assertTrue(body.contains("<value>24</value>"))
        assertFalse(body.contains("<name>"))
    }

    @Test
    fun nameDialectMatchesTheShippedApp() {
        val auth = NetcastClient.authBody(NetcastClient.Dialect.NAME, "AuthKeyReq")
        assertEquals("<auth><name>AuthKeyReq</name></auth>", auth)
        val command = NetcastClient.commandBody(NetcastClient.Dialect.NAME, 2, null)
        assertEquals("<command><name>HandleKeyInput</name><value>2</value></command>", command)
    }

    @Test
    fun real2012Lm6400ReplyIsAccepted() {
        val packet = "01ba056d010000004b35303a37653a35643a32303a34353a63374f474741414747454555554f000000085f6c675f726f61700000001174762e34374c4d363430302d54415f36380101020100001f900000001b9e"
            .chunked(2)
            .map { it.toInt(16).toByte() }
            .toByteArray()
        val parsed = Rodp.parseResponse(packet, packet.size, "192.168.0.104")
        assertNotNull(parsed)
        assertEquals("tv.47LM6400-TA_68", parsed!!.model)
        assertEquals(8080, parsed.httpPort)
        assertEquals("50:7e:5d:20:45:c7", parsed.mac)
    }

    @Test
    fun subnetListingStaysOnTheLocalBlock() {
        val address = java.net.InetAddress.getByName("192.168.0.100") as java.net.Inet4Address
        val hosts = Discovery.hostsOnSubnet(address, 24)
        assertTrue(hosts.contains("192.168.0.104"))
        assertFalse(hosts.contains("192.168.0.100"))
        assertFalse(hosts.contains("192.168.0.0"))
        assertFalse(hosts.contains("192.168.0.255"))
        assertEquals(253, hosts.size)
    }

    @Test
    fun onlyHomeNetworkAddressesAreAccepted() {
        assertTrue(LanAddress.isPrivateLan("192.168.0.20"))
        assertTrue(LanAddress.isPrivateLan("10.1.2.3"))
        assertTrue(LanAddress.isPrivateLan("172.16.5.5"))
        assertTrue(LanAddress.isPrivateLan("127.0.0.1"))
        assertFalse(LanAddress.isPrivateLan("8.8.8.8"))
        assertFalse(LanAddress.isPrivateLan("172.32.0.1"))
        assertFalse(LanAddress.isPrivateLan("tv.example.com"))
        assertFalse(LanAddress.isPrivateLan("192.168.000.1"))
    }
}
