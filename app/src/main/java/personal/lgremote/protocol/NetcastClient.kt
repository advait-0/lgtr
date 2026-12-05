package personal.lgremote.protocol

import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.util.zip.CRC32

/**
 * NetCast remote channel for 2012-era LG TVs, plus the tag style used by
 * LG TV Remote 5.4.
 *
 * 2012 sets expect `<type>` and the session id from pairing. The 5.4 app
 * sends `<name>` and no session. A set answers one of those and rejects the
 * other, so pairing picks the dialect and keys stay on it.
 */
class NetcastClient(
    private val host: String,
    private val port: Int,
    var dialect: Dialect = Dialect.LEGACY,
) {
    init {
        require(LanAddress.isPrivateLan(host)) { "TV address must be on the local network" }
    }

    enum class Dialect { LEGACY, NAME }

    data class Result(
        val httpCode: Int,
        val errorCode: String?,
        val detail: String?,
        val session: String?,
        val body: String,
    ) {
        val ok: Boolean get() = httpCode in 200..299 && (errorCode == null || errorCode == "200")
    }

    var session: String? = null
    private var pointerSocket: DatagramSocket? = null

    fun cancelPairingCode() {
        runCatching { post("/roap/api/auth", authBody(dialect, "CancelAuthKeyReq")) }
        runCatching { post("/roap/api/auth", authBody(dialect.other(), "CancelAuthKeyReq")) }
    }

    fun requestPairingCode(): Result {
        val first = post("/roap/api/auth", authBody(dialect, "AuthKeyReq"))
        if (first.ok || first.httpCode == 200) return first
        val other = dialect.other()
        val second = post("/roap/api/auth", authBody(other, "AuthKeyReq"))
        if (second.httpCode > 0 && (second.ok || second.httpCode == 200 || !first.reachable)) {
            dialect = other
            return second
        }
        return if (first.reachable) first else second
    }

    fun submitPairingCode(code: String): Result {
        val digits = code.trim()
        require(digits.length in 4..8 && digits.all { it.isDigit() }) {
            "Enter the code shown on the TV"
        }
        val result = post("/roap/api/auth", authBody(dialect, "AuthReq", digits, TvEventServer.PORT))
        if (result.ok && result.session != null) session = result.session
        if (result.ok) return result
        val other = dialect.other()
        val retry = post("/roap/api/auth", authBody(other, "AuthReq", digits, TvEventServer.PORT))
        if (retry.ok) {
            dialect = other
            if (retry.session != null) session = retry.session
        }
        return if (retry.ok || !result.reachable) retry else result
    }

    fun key(keyCode: Int): Result {
        val result = post("/roap/api/command", commandBody(dialect, keyCode, session))
        if (result.ok || result.httpCode == 401) return result
        val other = dialect.other()
        val retry = post("/roap/api/command", commandBody(other, keyCode, session))
        if (retry.ok) dialect = other
        return if (retry.ok) retry else result
    }

    fun text(value: String, state: String = "EditEnd"): Result {
        val body = eventBody(dialect, "TextEdited", extra = mapOf("state" to state, "value" to value))
        return post("/roap/api/event", body, connection = "Keep-Alive")
    }

    /** Shows or hides the on-screen pointer. `TouchDown` keeps it visible while a finger is down. */
    fun cursorVisible(visible: Boolean) {
        val mode = if (visible) "TouchDown" else "Auto"
        runCatching {
            post(
                "/roap/api/event",
                eventBody(dialect, "CursorVisible", mapOf("value" to visible.toString(), "mode" to mode)),
                connection = "Keep-Alive",
            )
        }
    }

    fun touchClick() {
        runCatching {
            post("/roap/api/command", commandNamed(dialect, "HandleTouchClick", session, "value" to "20"))
        }
    }

    /**
     * Finger movement is a UDP datagram on port 7070, not an HTTP command.
     * The 2012 set reads a little-endian packet: checksum, session, type 2, then dx and dy.
     */
    fun touchMove(dx: Int, dy: Int, prepare: ((DatagramSocket) -> Unit)? = null) {
        if (dx == 0 && dy == 0) return
        val sessionId = session?.toIntOrNull() ?: return
        val packet = touchMovePacket(sessionId, dx, dy)
        runCatching {
            val socket = pointerSocket ?: DatagramSocket().also { created ->
                runCatching { prepare?.invoke(created) }
                pointerSocket = created
            }
            socket.send(DatagramPacket(packet, packet.size, InetAddress.getByName(host), POINTER_PORT))
        }
    }

    fun bye() {
        runCatching {
            post("/roap/api/event", eventBody(dialect, "byebye"))
        }
    }

    private fun post(path: String, body: String, connection: String = "Close"): Result {
        val url = URL("http", host, port, path)
        val connectionHandle = url.openConnection() as HttpURLConnection
        return try {
            connectionHandle.requestMethod = "POST"
            connectionHandle.instanceFollowRedirects = false
            connectionHandle.connectTimeout = 6_000
            connectionHandle.readTimeout = 6_000
            connectionHandle.doOutput = true
            connectionHandle.setRequestProperty("Content-Type", "application/atom+xml")
            connectionHandle.setRequestProperty("Connection", connection)
            connectionHandle.outputStream.use { stream ->
                stream.write(body.toByteArray(StandardCharsets.UTF_8))
            }
            val code = connectionHandle.responseCode
            val stream = if (code >= 400) connectionHandle.errorStream else connectionHandle.inputStream
            val text = stream?.use { input ->
                BufferedReader(InputStreamReader(input, StandardCharsets.UTF_8)).readText()
            }.orEmpty()
            Result(
                httpCode = code,
                errorCode = tag(text, "ROAPError"),
                detail = tag(text, "ROAPErrorDetail"),
                session = tag(text, "session"),
                body = text,
            )
        } catch (_: Exception) {
            Result(0, null, null, null, "")
        } finally {
            connectionHandle.disconnect()
        }
    }

    companion object {
        fun probe(
            host: String,
            port: Int,
            timeoutMs: Int = 700,
            prepare: ((Socket) -> Unit)? = null,
        ): Boolean {
            if (!LanAddress.isPrivateLan(host)) return false
            return runCatching {
                Socket().use { socket ->
                    prepare?.invoke(socket)
                    socket.connect(InetSocketAddress(host, port), timeoutMs)
                    true
                }
            }.getOrDefault(false)
        }

        internal fun authBody(dialect: Dialect, name: String, value: String? = null, port: Int? = null): String {
            val valueNode = value?.let { "<value>${xmlEscape(it)}</value>" }.orEmpty()
            val portNode = port?.let { "<port>$it</port>" }.orEmpty()
            val inner = "<${dialect.tag}>$name</${dialect.tag}>$valueNode$portNode"
            return dialect.wrap("auth", inner)
        }

        internal fun commandBody(dialect: Dialect, keyCode: Int, session: String?): String =
            commandNamed(dialect, "HandleKeyInput", session, "value" to keyCode.toString())

        internal fun commandNamed(
            dialect: Dialect,
            name: String,
            session: String?,
            vararg fields: Pair<String, String>,
        ): String {
            val sessionNode = session?.let { "<session>${xmlEscape(it)}</session>" }.orEmpty()
            val extra = fields.joinToString("") { (key, value) -> "<$key>${xmlEscape(value)}</$key>" }
            return dialect.wrap("command", sessionNode + "<${dialect.tag}>$name</${dialect.tag}>$extra")
        }

        internal fun touchMovePacket(sessionId: Int, dx: Int, dy: Int): ByteArray {
            val dataSize = 8
            val buffer = ByteBuffer.allocate(14 + dataSize).order(ByteOrder.LITTLE_ENDIAN)
            buffer.putInt(0)
            buffer.putInt(sessionId)
            buffer.putShort(POINTER_MOVE.toShort())
            buffer.putInt(dataSize)
            buffer.putInt(dx)
            buffer.putInt(dy)
            val bytes = buffer.array()
            val crc = CRC32()
            crc.update(bytes)
            buffer.putInt(0, crc.value.toInt())
            return bytes
        }

        private const val POINTER_PORT = 7070
        private const val POINTER_MOVE = 2

        private fun eventBody(dialect: Dialect, name: String, extra: Map<String, String> = emptyMap()): String {
            val fields = buildString {
                append("<${dialect.tag}>$name</${dialect.tag}>")
                extra.forEach { (key, value) -> append("<$key>${xmlEscape(value)}</$key>") }
            }
            return dialect.wrap("event", fields)
        }

        internal fun xmlEscape(value: String): String = buildString(value.length) {
            value.forEach { char ->
                when (char) {
                    '&' -> append("&amp;")
                    '<' -> append("&lt;")
                    '>' -> append("&gt;")
                    '"' -> append("&quot;")
                    '\'' -> append("&apos;")
                    else -> append(char)
                }
            }
        }

        private fun tag(xml: String, name: String): String? {
            val match = Regex("<$name>([^<]*)</$name>").find(xml) ?: return null
            return match.groupValues[1].trim().ifEmpty { null }
        }
    }
}

private val NetcastClient.Result.reachable: Boolean get() = httpCode > 0

private fun NetcastClient.Dialect.other(): NetcastClient.Dialect = when (this) {
    NetcastClient.Dialect.LEGACY -> NetcastClient.Dialect.NAME
    NetcastClient.Dialect.NAME -> NetcastClient.Dialect.LEGACY
}

private val NetcastClient.Dialect.tag: String
    get() = when (this) {
        NetcastClient.Dialect.LEGACY -> "type"
        NetcastClient.Dialect.NAME -> "name"
    }

private fun NetcastClient.Dialect.wrap(root: String, inner: String): String = when (this) {
    NetcastClient.Dialect.LEGACY ->
        "<?xml version=\"1.0\" encoding=\"utf-8\"?><$root>$inner</$root>"
    NetcastClient.Dialect.NAME -> "<$root>$inner</$root>"
}
