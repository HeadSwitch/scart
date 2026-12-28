package de.scart.tv.net

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.VpnService
import com.wireguard.android.backend.BackendException
import com.wireguard.android.backend.GoBackend
import com.wireguard.android.backend.Tunnel
import com.wireguard.config.BadConfigException
import com.wireguard.config.Config
import com.wireguard.config.Interface
import de.scart.tv.Msg
import de.scart.tv.R
import de.scart.tv.data.Prefs
import de.scart.tv.msg
import de.scart.tv.tr
import java.net.InetAddress
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Baut den Tunnel auf und ab. Getrennt, damit Tests und Vorschau ohne Android-VPN auskommen. */
interface Engine {
    /** Nicht null, wenn Android den Nutzer erst um Erlaubnis fragen muss. */
    fun permission(): Intent?
    fun onStopped(listener: () -> Unit) = Unit
    fun up(config: String)
    fun down()
}

/** Ein eingerichteter Server: Name fuer die Liste und der Inhalt der WireGuard-Datei. */
data class VpnServer(val name: String, val config: String) {
    /** Adresse des Servers, zum Anzeigen. */
    val host: String get() = runCatching { Vpn.checked(config) }.getOrDefault("")

    // Damit der private Schluessel nicht versehentlich in Protokollen landet.
    override fun toString() = "VpnServer($name)"

    companion object {
        /** Die Seite auf dem Handy schreibt den Dateinamen in die erste Zeile, etwa "# Scart: wg-DE-12.conf". */
        fun of(config: String): VpnServer {
            val file = Regex("^# (?:Scart|Lumen): (.+)").find(config)?.groupValues?.get(1)
            val name = file?.trim()?.removeSuffix(".conf")?.replace(Regex("[_-]+"), " ")?.replace(Regex("^(?:wg|wireguard) ", RegexOption.IGNORE_CASE), "")
                ?.filterNot(Char::isISOControl)?.trim()?.take(32)
            return VpnServer(name?.ifEmpty { null } ?: runCatching { Vpn.checked(config) }.getOrDefault("Server"), config)
        }
    }
}

class VpnApp(val id: String, val name: String, val intent: Intent)

class VpnException(val text: Msg, cause: Throwable? = null) : Exception(null, cause) {
    override val message get() = text.toString()
}

class Vpn(
    private val prefs: Prefs,
    val guard: Guard,
    private val engine: Engine,
    private val scope: CoroutineScope,
    /** Alle VPN-Apps auf dem Geraet, egal von welchem Anbieter. */
    val apps: () -> List<VpnApp> = { emptyList() },
    private val home: () -> InetAddress? = HomeServer::homeAddress,
) {
    sealed interface State {
        data object Off : State
        data object Connecting : State
        data object On : State
        data class Failed(val text: Msg) : State {
            val message get() = text.toString()
        }
    }

    private val _state = MutableStateFlow<State>(State.Off)
    val state: StateFlow<State> = _state

    /** Die eingerichteten Server und welcher davon gilt. */
    data class Setup(val tunnels: List<VpnServer>, val at: Int) {
        val active get() = tunnels.getOrNull(at) ?: tunnels.firstOrNull()
    }

    private val _setup = MutableStateFlow(Setup(prefs.tunnels, prefs.tunnelAt))
    val setup: StateFlow<Setup> = _setup

    private fun store(tunnels: List<VpnServer>, at: Int) {
        prefs.tunnels = tunnels
        prefs.tunnelAt = at
        _setup.value = Setup(tunnels, at)
    }

    private val turn = Mutex()

    init {
        engine.onStopped {
            scope.launch {
                // Ein absichtlicher Serverwechsel steht bereits auf Connecting.
                _state.compareAndSet(State.On, State.Off)
            }
        }
    }

    /** Nur wenn der Nutzer bewusst eine fremde App gewaehlt hat. Sonst ist das eingebaute VPN der Weg. */
    fun favorite(all: List<VpnApp>): VpnApp? = all.find { it.id == prefs.vpnApp }

    fun remember(app: VpnApp) {
        prefs.vpnApp = app.id
    }

    fun permission() = engine.permission()

    /** Beim Start der App: nur, wenn eingerichtet, eingeschaltet und schon erlaubt. */
    fun autoStart() {
        if (prefs.vpnOn && prefs.vpnConfig != null && engine.permission() == null) connect()
    }

    fun connect() {
        scope.launch {
            turn.withLock {
                val config = prefs.vpnConfig ?: return@withLock
                prefs.vpnOn = true
                // Beim Wechsel des Servers erst den alten Tunnel abbauen.
                val old = _state.value == State.On
                _state.value = State.Connecting
                _state.value = try {
                    withContext(Dispatchers.IO) {
                        if (old) runCatching { engine.down() }
                        engine.up(config)
                    }
                    State.On
                } catch (e: VpnException) {
                    State.Failed(e.text)
                }
            }
        }
    }

    /** Vom Nutzer getrennt. Der Kill-Switch bleibt, wie er ist. */
    fun disconnect() {
        prefs.vpnOn = false
        stop()
    }

    fun stop() {
        scope.launch {
            turn.withLock {
                withContext(Dispatchers.IO) { runCatching { engine.down() } }
                _state.value = State.Off
            }
        }
    }

    fun setKillSwitch(on: Boolean) {
        prefs.killSwitch = on
        guard.setRequired(on)
    }

    /**
     * Uebernimmt den Inhalt einer WireGuard-Datei, egal von welchem Anbieter, speichert ihn verschluesselt
     * und schaltet den Kill-Switch ein. Liefert die Serveradresse.
     */
    suspend fun adopt(text: String): String = withContext(Dispatchers.IO) {
        val server = checked(text)
        val new = VpnServer.of(text)
        // Dieselbe Datei noch einmal ersetzt den alten Eintrag.
        val all = (_setup.value.tunnels.filter { it.name != new.name } + new).takeLast(MAX)
        store(all, all.lastIndex)
        prefs.vpnApp = null
        setKillSwitch(true)
        server
    }

    /** Wechselt auf einen anderen eingerichteten Server. Verbunden wird erst mit [connect]. */
    fun use(at: Int) {
        store(_setup.value.tunnels, at)
        prefs.vpnApp = null
    }

    /** Offene Einrichtung per Handy, null, wenn gerade keine laeuft. */
    var pairing: Pairing? = null
        private set

    fun startPairing(page: ByteArray, onDone: () -> Unit): Pairing {
        pairing?.close()
        return Pairing(page, scope, home()) { text ->
            adopt(text)
            onDone()
            tr(R.string.phone_done)
        }.also { pairing = it }
    }

    fun stopPairing() {
        pairing?.close()
        pairing = null
    }

    /** Entfernt den Server, der gerade gilt. */
    fun forget() {
        disconnect()
        val s = _setup.value
        store(s.tunnels.filter { it != s.active }, 0)
    }

    companion object {
        private const val MAX = 20

        /** Prueft die Datei und liefert die Serveradresse. */
        fun checked(text: String): String {
            val config = try {
                Config.parse(text.byteInputStream())
            } catch (e: BadConfigException) {
                throw VpnException(msg(R.string.wg_invalid), e)
            } catch (e: IllegalArgumentException) {
                throw VpnException(msg(R.string.wg_invalid), e)
            }
            val peer = config.peers.singleOrNull() ?: throw VpnException(msg(R.string.wg_one_server))
            val endpoint = peer.endpoint.orElseThrow { VpnException(msg(R.string.wg_no_address)) }
            if (config.`interface`.dnsServers.isEmpty()) {
                throw VpnException(msg(R.string.wg_no_dns))
            }
            if (peer.allowedIps.none { it.mask == 0 && it.address is java.net.Inet4Address }) {
                throw VpnException(msg(R.string.wg_partial))
            }
            return endpoint.host
        }
    }
}

/** Jede App mit eigenem VPN-Dienst. Auch Browser oder Werbeblocker koennen dabei sein, deshalb stehen echte VPN-Namen vorn. */
fun vpnApps(context: Context): List<VpnApp> = context.packageManager.run {
    queryIntentServices(Intent(VpnService.SERVICE_INTERFACE), 0).map { it.serviceInfo.packageName }.distinct().filter { it != context.packageName }
        .mapNotNull { id ->
            val start = getLeanbackLaunchIntentForPackage(id) ?: getLaunchIntentForPackage(id) ?: return@mapNotNull null
            val name = runCatching { getApplicationLabel(getApplicationInfo(id, 0)).toString() }.getOrNull() ?: return@mapNotNull null
            VpnApp(id, name, start)
        }.sortedWith(compareBy({ !it.name.contains("vpn", true) }, { it.name.lowercase() }))
}

/** WireGuard im Userspace. Der Tunnel gilt nur fuer Scart, andere Apps bleiben unberuehrt. */
class WireGuardEngine(private val context: Context) : Engine {
    private val backend by lazy { GoBackend(context) }
    @Volatile private var stopped: () -> Unit = {}
    override fun onStopped(listener: () -> Unit) { stopped = listener }
    private val tunnel = object : Tunnel {
        override fun getName() = "scart"
        override fun onStateChange(newState: Tunnel.State) {
            if (newState == Tunnel.State.DOWN) stopped()
        }
    }

    override fun permission(): Intent? = VpnService.prepare(context)

    override fun up(config: String) {
        try {
            backend.setState(tunnel, Tunnel.State.UP, onlyThisApp(Config.parse(config.byteInputStream()), context.packageName))
        } catch (e: BackendException) {
            throw VpnException(
                if (e.reason == BackendException.Reason.VPN_NOT_AUTHORIZED) msg(R.string.vpn_refused)
                else msg(R.string.tunnel_failed_why, e.reason), e,
            )
        } catch (e: BadConfigException) {
            throw VpnException(msg(R.string.wg_damaged), e)
        } catch (e: Exception) {
            throw VpnException(msg(R.string.tunnel_failed), e)
        }
    }

    override fun down() {
        backend.setState(tunnel, Tunnel.State.DOWN, null)
    }

    companion object {
        fun onlyThisApp(config: Config, app: String): Config {
            val i = config.`interface`
            val own = Interface.Builder().addAddresses(i.addresses).addDnsServers(i.dnsServers)
                .setKeyPair(i.keyPair).includeApplication(app)
            i.mtu.ifPresent { own.setMtu(it) }
            return Config.Builder().setInterface(own.build()).addPeers(config.peers).build()
        }
    }
}

/** Meldet dem [guard] jedes aktive VPN, das fuer diese App gilt: das eigene oder das einer VPN-App. */
class VpnWatch(context: Context, private val guard: Guard) {
    private val manager = context.getSystemService(ConnectivityManager::class.java)
    private var current: Network? = null

    init {
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_VPN)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()
        manager.registerNetworkCallback(request, object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                current = network
                guard.setRoute(NetworkRoute(network))
            }
            override fun onLost(network: Network) {
                if (network != current) return
                current = null
                guard.setRoute(null)
            }
        })
    }

    private class NetworkRoute(private val network: Network) : Route {
        override fun socket() = network.socketFactory.createSocket()!!
        override fun lookup(host: String): List<InetAddress> = network.getAllByName(host).toList()
    }
}
