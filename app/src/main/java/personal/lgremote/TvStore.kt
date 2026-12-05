package personal.lgremote

import android.content.Context
import personal.lgremote.protocol.NetcastClient
import java.security.SecureRandom

class TvStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("tv-remote", Context.MODE_PRIVATE)

    val deviceMac: String
        get() {
            prefs.getString(KEY_MAC, null)?.let { saved ->
                if (saved.length == 17) return saved
            }
            val bytes = ByteArray(6)
            SecureRandom().nextBytes(bytes)
            bytes[0] = ((bytes[0].toInt() and 0xFE) or 0x02).toByte()
            val mac = bytes.joinToString(":") { "%02X".format(it) }
            prefs.edit().putString(KEY_MAC, mac).apply()
            return mac
        }

    fun saveNetcast(host: String, port: Int, name: String, dialect: NetcastClient.Dialect, session: String?) {
        val editor = prefs.edit()
            .putString(KEY_HOST, host)
            .putInt(KEY_PORT, port)
            .putString(KEY_NAME, name)
            .putString(KEY_KIND, "netcast")
            .putString(KEY_DIALECT, dialect.name)
        if (session.isNullOrBlank()) editor.remove(KEY_SESSION) else editor.putString(KEY_SESSION, session)
        editor.apply()
    }

    fun clearSession() {
        prefs.edit().remove(KEY_SESSION).apply()
    }

    fun forget() {
        val host = prefs.getString(KEY_HOST, null)
        val editor = prefs.edit()
            .remove(KEY_HOST)
            .remove(KEY_PORT)
            .remove(KEY_NAME)
            .remove(KEY_KIND)
            .remove(KEY_DIALECT)
            .remove(KEY_SESSION)
        if (host != null) editor.remove("webos-$host")
        editor.remove(KEY_PAIRING).apply()
    }

    var pairingOutstanding: Boolean
        get() = prefs.getBoolean(KEY_PAIRING, false)
        set(value) {
            prefs.edit().putBoolean(KEY_PAIRING, value).apply()
        }

    /** True after the first launch has cleared a pairing prompt left on the TV. */
    var pairingPromptCleared: Boolean
        get() = prefs.getBoolean(KEY_PROMPT_CLEARED, false)
        set(value) {
            prefs.edit().putBoolean(KEY_PROMPT_CLEARED, value).apply()
        }

    var darkTheme: Boolean
        get() = prefs.getBoolean(KEY_DARK, false)
        set(value) {
            prefs.edit().putBoolean(KEY_DARK, value).apply()
        }

    fun saved(): SavedTv? {
        val host = prefs.getString(KEY_HOST, null) ?: return null
        if (prefs.getString(KEY_KIND, "netcast") != "netcast") return null
        return SavedTv(
            host = host,
            port = prefs.getInt(KEY_PORT, 8080),
            name = prefs.getString(KEY_NAME, "LG TV") ?: "LG TV",
            dialect = runCatching {
                NetcastClient.Dialect.valueOf(prefs.getString(KEY_DIALECT, "LEGACY") ?: "LEGACY")
            }.getOrDefault(NetcastClient.Dialect.LEGACY),
            session = prefs.getString(KEY_SESSION, null),
        )
    }

    data class SavedTv(
        val host: String,
        val port: Int,
        val name: String,
        val dialect: NetcastClient.Dialect,
        val session: String?,
    )

    private companion object {
        const val KEY_MAC = "mac"
        const val KEY_HOST = "host"
        const val KEY_PORT = "port"
        const val KEY_NAME = "name"
        const val KEY_KIND = "kind"
        const val KEY_DIALECT = "dialect"
        const val KEY_SESSION = "session"
        const val KEY_DARK = "dark"
        const val KEY_PAIRING = "pairing"
        const val KEY_PROMPT_CLEARED = "prompt-cleared"
    }
}
