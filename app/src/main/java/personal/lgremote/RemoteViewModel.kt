package personal.lgremote

import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import java.net.Inet4Address
import java.net.InetAddress
import java.nio.ByteBuffer
import java.nio.ByteOrder
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import personal.lgremote.protocol.Discovery
import personal.lgremote.protocol.LanAddress
import personal.lgremote.protocol.NetcastClient
import personal.lgremote.protocol.RemoteKey
import personal.lgremote.protocol.TvEventServer
import java.net.DatagramSocket
import java.util.concurrent.atomic.AtomicInteger

class RemoteViewModel(app: Application) : AndroidViewModel(app) {
    private val store = TvStore(app)
    private val sessionLock = Mutex()
    private var netcast: NetcastClient? = null
    private val keys = Channel<RemoteKey>(capacity = 8, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    private val pairingGeneration = AtomicInteger()
    private var pairingJob: Job? = null
    private val pointerContext = Dispatchers.IO.limitedParallelism(1)
    private var pointerShown = false
    private var eventServer: TvEventServer? = null
    private var draft = ""
    private var draftJob: Job? = null

    private val _state = MutableStateFlow(UiState(saved = store.saved(), darkTheme = store.darkTheme))
    val state: StateFlow<UiState> = _state

    init {
        viewModelScope.launch(Dispatchers.IO) {
            for (key in keys) sendNow(key)
        }
        viewModelScope.launch(Dispatchers.IO) { dismissLeftoverPairing() }
    }

    fun report(message: String) {
        _state.update { it.copy(scanning = false, message = message) }
    }

    fun setDarkTheme(enabled: Boolean) {
        store.darkTheme = enabled
        _state.update { it.copy(darkTheme = enabled) }
    }

    fun scan() {
        if (_state.value.scanning) return
        _state.update { it.copy(scanning = true, message = "Looking for the TV on this Wi-Fi…") }
        viewModelScope.launch {
            val lock = multicastLock()
            lock?.acquire()
            val route = wifiRoute()
            try {
                val devices = withContext(Dispatchers.IO) {
                    val announced = runCatching {
                        Discovery.scan(
                            macAddress = store.deviceMac,
                            localAddress = route.local,
                            targets = route.targets,
                            prepare = { socket -> route.network?.bindSocket(socket) },
                        )
                    }.getOrDefault(emptyList())
                    val fromBroadcast = announced.map { response ->
                        FoundTv(
                            name = friendlyModel(response.model),
                            host = response.host,
                            port = response.httpPort,
                        )
                    }
                    if (fromBroadcast.isNotEmpty() || route.local == null) {
                        fromBroadcast
                    } else {
                        _state.update { current ->
                            if (current.screen == Screen.Scan) {
                                current.copy(message = "Checking addresses on this Wi-Fi…")
                            } else {
                                current
                            }
                        }
                        val hosts = Discovery.findByNetcastPort(
                            Discovery.hostsOnSubnet(route.local, route.prefix),
                        ) { route.network?.bindSocket(it) }
                        hosts.map { host ->
                            val details = runCatching {
                                Discovery.probe(store.deviceMac, host) { route.network?.bindSocket(it) }
                            }.getOrNull()
                            FoundTv(
                                name = details?.let { friendlyModel(it.model) } ?: "LG TV",
                                host = host,
                                port = details?.httpPort ?: 8080,
                            )
                        }
                    }
                }
                _state.update { current ->
                    val message = if (current.screen != Screen.Scan) {
                        current.message
                    } else if (devices.isEmpty()) {
                        val where = route.local?.hostAddress?.let { " from $it" }.orEmpty()
                        "No TV answered$where. Turn the TV on, then search again, or type its address."
                    } else {
                        "Found ${devices.joinToString { tv -> "${tv.name} (${tv.host})" }}."
                    }
                    current.copy(scanning = false, devices = devices, message = message)
                }
            } finally {
                if (lock?.isHeld == true) lock.release()
            }
        }
    }

    fun addManual(host: String) {
        val address = host.trim()
        if (!LanAddress.isPrivateLan(address)) {
            _state.update { it.copy(message = "Enter the TV's address on your home network, such as 192.168.0.20.") }
            return
        }
        _state.update { it.copy(scanning = true, message = "Checking $address…") }
        viewModelScope.launch {
            val route = wifiRoute()
            val tv = try {
                withContext(Dispatchers.IO) {
                    val announced = Discovery.probe(store.deviceMac, address) { route.network?.bindSocket(it) }
                    when {
                        announced != null -> FoundTv(friendlyModel(announced.model), announced.host, announced.httpPort)
                        NetcastClient.probe(address, 8080) { route.network?.bindSocket(it) } ->
                            FoundTv("LG TV", address, 8080)
                        else -> null
                    }
                }
            } catch (_: Exception) {
                _state.update { current ->
                    current.copy(
                        scanning = false,
                        message = if (current.screen == Screen.Scan) {
                            "Could not reach $address. Allow local network access, then try again."
                        } else {
                            current.message
                        },
                    )
                }
                return@launch
            }
            _state.update { current ->
                val onScan = current.screen == Screen.Scan
                if (tv == null) {
                    current.copy(
                        scanning = false,
                        message = if (onScan) "Nothing answered at $address. Turn the TV on and try again." else current.message,
                    )
                } else {
                    current.copy(
                        scanning = false,
                        devices = listOf(tv) + current.devices.filterNot { known -> known.host == tv.host },
                        message = if (onScan) "This is a NetCast TV." else current.message,
                    )
                }
            }
        }
    }

    fun open(tv: FoundTv) {
        val saved = store.saved()
        val dialect = if (saved?.host == tv.host) saved.dialect else NetcastClient.Dialect.LEGACY
        val generation = pairingGeneration.incrementAndGet()
        store.pairingOutstanding = true
        _state.update {
            it.copy(screen = Screen.Pair(tv), code = "", message = "Asking the TV to show a pairing code…")
        }
        pairingJob?.cancel()
        pairingJob = viewModelScope.launch(Dispatchers.IO) {
            resetSessions()
            val client = NetcastClient(tv.host, tv.port, dialect)
            val result = runCatching { client.requestPairingCode() }.getOrNull()
            withContext(NonCancellable) {
                val keep = sessionLock.withLock {
                    val still = generation == pairingGeneration.get() && _state.value.screen is Screen.Pair
                    if (still) netcast = client
                    still
                }
                if (!keep) {
                    client.cancelPairingCode()
                    if (generation == pairingGeneration.get()) store.pairingOutstanding = false
                    return@withContext
                }
                _state.update { state ->
                    state.copy(
                        message = when {
                            result == null -> "Could not reach the TV."
                            result.ok || result.httpCode == 200 ->
                                "Enter the 6-digit code at the bottom of the TV. If it is not there, switch to live TV and tap Show code again."
                            else -> result.explain()
                        },
                    )
                }
            }
        }
    }

    fun showCodeAgain() {
        val screen = _state.value.screen as? Screen.Pair ?: return
        open(screen.tv)
    }

    fun typeCode(digit: String) {
        _state.update { state ->
            if (state.code.length >= 6) state else state.copy(code = state.code + digit)
        }
    }

    fun backspaceCode() {
        _state.update { it.copy(code = it.code.dropLast(1)) }
    }

    fun submitCode() {
        val screen = _state.value.screen as? Screen.Pair ?: return
        val code = _state.value.code
        if (code.length != 6) {
            _state.update { it.copy(message = "Enter all 6 digits from the TV.") }
            return
        }
        _state.update { it.copy(message = "Pairing…") }
        viewModelScope.launch(Dispatchers.IO) {
            val client = sessionLock.withLock { netcast } ?: NetcastClient(screen.tv.host, screen.tv.port)
            val result = runCatching { client.submitPairingCode(code) }.getOrElse {
                _state.update { state -> state.copy(message = it.message ?: "Could not reach the TV.") }
                return@launch
            }
            if (!result.ok) {
                _state.update { it.copy(message = result.explain(), code = "") }
                return@launch
            }
            sessionLock.withLock { netcast = client }
            store.pairingOutstanding = false
            store.saveNetcast(screen.tv.host, screen.tv.port, screen.tv.name, client.dialect, client.session)
            watchKeyboard()
            _state.update {
                it.copy(
                    screen = Screen.Remote(screen.tv),
                    saved = store.saved(),
                    code = "",
                    message = "Paired. The TV will remember this phone until it is reset.",
                )
            }
        }
    }

    fun press(key: RemoteKey) {
        keys.trySend(key)
    }

    fun showPointer() {
        if (pointerShown) return
        pointerShown = true
        viewModelScope.launch(pointerContext) { netcast?.cursorVisible(true) }
    }

    fun hidePointer() {
        if (!pointerShown) return
        pointerShown = false
        val client = netcast
        viewModelScope.launch(pointerContext) { client?.cursorVisible(false) }
    }

    fun movePointer(dx: Float, dy: Float) {
        val ix = dx.toInt()
        val iy = dy.toInt()
        if (ix == 0 && iy == 0) return
        viewModelScope.launch(pointerContext) {
            val prepare = wifiPrepare()
            netcast?.touchMove(ix, iy, prepare)
        }
    }

    fun clickPointer() {
        viewModelScope.launch(pointerContext) {
            netcast?.touchClick()
        }
    }

    fun editText(value: String) {
        draft = value
        draftJob?.cancel()
        val legacy = netcast
        draftJob = viewModelScope.launch(Dispatchers.IO) {
            delay(80)
            runCatching { legacy?.text(value, "Editing") }
        }
    }

    fun finishText() {
        draftJob?.cancel()
        val value = draft
        val legacy = netcast
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { legacy?.text(value, "EditEnd") }
        }
    }

    fun openSaved() {
        val saved = store.saved() ?: return
        val tv = saved.asFound()
        viewModelScope.launch(Dispatchers.IO) {
            val client = NetcastClient(saved.host, saved.port, saved.dialect)
            client.session = saved.session
            sessionLock.withLock { netcast = client }
            val needsPairing = saved.session.isNullOrBlank()
            if (!needsPairing) watchKeyboard()
            _state.update {
                it.copy(
                    screen = Screen.Remote(tv),
                    needsReconnect = needsPairing,
                    message = if (needsPairing) "Tap Reconnect to show a pairing code on the TV." else "",
                )
            }
        }
    }

    fun reconnect() {
        val saved = store.saved() ?: return
        store.clearSession()
        _state.update { it.copy(needsReconnect = false, saved = store.saved()) }
        open(saved.asFound())
    }

    fun forget() {
        viewModelScope.launch(Dispatchers.IO) {
            resetSessions()
            store.forget()
            _state.update {
                it.copy(
                    screen = Screen.Scan,
                    saved = null,
                    needsReconnect = false,
                    message = "Forgot this TV. Search, or enter its address, to pair again.",
                )
            }
        }
    }

    fun closeRemote() {
        hidePointer()
        stopKeyboardWatch()
        val pairingTv = (_state.value.screen as? Screen.Pair)?.tv
        if (pairingTv != null) pairingGeneration.incrementAndGet()
        pairingJob?.cancel()
        viewModelScope.launch(Dispatchers.IO) {
            val client = sessionLock.withLock {
                val current = netcast
                netcast = null
                current
            }
            if (pairingTv != null) {
                (client ?: NetcastClient(pairingTv.host, pairingTv.port)).cancelPairingCode()
                store.pairingOutstanding = false
            }
        }
        _state.update { it.copy(screen = Screen.Scan, needsReconnect = false, message = "") }
    }

    private suspend fun sendNow(key: RemoteKey) {
        sessionLock.withLock {
            val legacy = netcast ?: return@withLock
            try {
                val result = legacy.key(key.code)
                if (!result.ok && result.httpCode == 401) {
                    legacy.session = null
                    store.clearSession()
                    _state.update {
                        it.copy(
                            needsReconnect = true,
                            message = "This connection is no longer accepted. Reconnect to pair again.",
                        )
                    }
                } else if (result.ok) {
                    _state.update { state ->
                        if (state.needsReconnect) state.copy(needsReconnect = false, message = "") else state
                    }
                }
            } catch (_: Exception) {
                _state.update { it.copy(message = "The key did not reach the TV.") }
            }
        }
    }

    private fun dismissLeftoverPairing() {
        val saved = store.saved()
        val firstLaunch = !store.pairingPromptCleared
        if (firstLaunch) store.pairingPromptCleared = true
        if (pairingGeneration.get() != 0) return
        val leftover = store.pairingOutstanding || (firstLaunch && saved != null)
        if (!leftover || saved == null) {
            if (leftover) store.pairingOutstanding = false
            return
        }
        runCatching { NetcastClient(saved.host, saved.port, saved.dialect).cancelPairingCode() }
        if (pairingGeneration.get() == 0) store.pairingOutstanding = false
    }

    private suspend fun resetSessions() {
        val previousNetcast = sessionLock.withLock {
            val current = netcast
            netcast = null
            current
        }
        previousNetcast?.bye()
    }

    private fun wifiRoute(): WifiRoute {
        val connectivity = getApplication<Application>().getSystemService(ConnectivityManager::class.java)
        val network = connectivity.allNetworks.firstOrNull { candidate ->
            connectivity.getNetworkCapabilities(candidate)
                ?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        } ?: return WifiRoute(null, null, 24, emptyList())
        val link = connectivity.getLinkProperties(network)?.linkAddresses?.firstOrNull { item ->
            val address = item.address
            address is Inet4Address && LanAddress.isPrivateLan(address.hostAddress.orEmpty())
        } ?: return WifiRoute(network, null, 24, emptyList())
        val local = link.address as Inet4Address
        val targets = mutableListOf<InetAddress>()
        ipv4Broadcast(local, link.prefixLength)?.let(targets::add)
        runCatching { targets.add(InetAddress.getByName("255.255.255.255")) }
        return WifiRoute(network, local, link.prefixLength, targets)
    }

    private fun wifiPrepare(): (DatagramSocket) -> Unit = { socket ->
        runCatching { wifiRoute().network?.bindSocket(socket) }
    }

    private fun multicastLock(): WifiManager.MulticastLock? {
        val wifi = getApplication<Application>().getSystemService(Context.WIFI_SERVICE) as? WifiManager
        return wifi?.createMulticastLock("tv-remote")?.apply { setReferenceCounted(false) }
    }

    override fun onCleared() {
        if (pointerShown) {
            pointerShown = false
            val pointing = netcast
            Thread { pointing?.cursorVisible(false) }.start()
        }
        val client = netcast
        if (_state.value.screen is Screen.Pair && client != null) {
            Thread {
                client.cancelPairingCode()
                store.pairingOutstanding = false
            }.start()
        }
        eventServer?.stop()
        eventServer = null
        keys.close()
        super.onCleared()
    }

    private fun watchKeyboard() {
        if (eventServer != null) return
        val server = TvEventServer { event ->
                if (!event.name.equals("KeyboardVisible", ignoreCase = true)) return@TvEventServer
                val visible = event.fields["value"].equals("true", ignoreCase = true)
                val password = event.fields["passWord"].equals("true", ignoreCase = true) ||
                    event.fields["mode"].equals("password", ignoreCase = true)
                val wasTyping = _state.value.typing
                _state.update { it.copy(typing = visible, typingPassword = visible && password) }
                if (wasTyping && !visible) finishText()
        }
        if (server.start()) eventServer = server
    }

    private fun stopKeyboardWatch() {
        if (_state.value.typing) finishText()
        eventServer?.stop()
        eventServer = null
        _state.update { it.copy(typing = false, typingPassword = false) }
    }
}

private data class WifiRoute(
    val network: android.net.Network?,
    val local: Inet4Address?,
    val prefix: Int,
    val targets: List<InetAddress>,
)

private fun ipv4Broadcast(address: Inet4Address, prefix: Int): InetAddress? {
    if (prefix !in 1..31) return null
    val ip = ByteBuffer.wrap(address.address).order(ByteOrder.BIG_ENDIAN).int
    val mask = -1 shl (32 - prefix)
    val broadcast = ip or mask.inv()
    val bytes = ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt(broadcast).array()
    return InetAddress.getByAddress(bytes)
}

private fun TvStore.SavedTv.asFound() = FoundTv(name, host, port)

private fun friendlyModel(model: String): String {
    val cleaned = model.removePrefix("tv.").substringBefore("_").trim()
    return cleaned.ifBlank { "LG TV" }
}

data class FoundTv(
    val name: String,
    val host: String,
    val port: Int,
)

sealed interface Screen {
    data object Scan : Screen
    data class Pair(val tv: FoundTv) : Screen
    data class Remote(val tv: FoundTv) : Screen
}

data class UiState(
    val devices: List<FoundTv> = emptyList(),
    val scanning: Boolean = false,
    val screen: Screen = Screen.Scan,
    val message: String = "The phone and the 2012 TV have to be on the same Wi-Fi.",
    val code: String = "",
    val saved: TvStore.SavedTv? = null,
    val needsReconnect: Boolean = false,
    val darkTheme: Boolean = false,
    val typing: Boolean = false,
    val typingPassword: Boolean = false,
)

private fun NetcastClient.Result.explain(): String = when {
    httpCode == 0 -> "The TV did not answer. Keep the phone on the same Wi-Fi."
    errorCode == "401" -> "That code did not match. Check the number on the TV and try again."
    !detail.isNullOrBlank() -> detail
    else -> "The TV rejected the request${errorCode?.let { " ($it)" } ?: ""}."
}
