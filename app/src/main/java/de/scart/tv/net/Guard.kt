package de.scart.tv.net

import de.scart.tv.R
import de.scart.tv.data.ServerAccount
import de.scart.tv.tr
import java.io.IOException
import java.net.InetAddress
import java.net.Proxy
import java.net.Socket
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.Collections
import java.util.WeakHashMap
import javax.net.SocketFactory
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import okhttp3.Dns
import okhttp3.OkHttpClient

class NoVpnException : IOException() {
    override val message get() = tr(R.string.no_vpn)
}

/**
 * Etwas im Heimnetz war nicht zu erreichen, waehrend der Kill-Switch nur das VPN durchlaesst. Das ist fast immer der Grund, und wer ihn nicht
 * kennt, sucht den Fehler beim Server.
 */
class HomeBlockedException(cause: IOException) : IOException(cause) {
    override val message get() = tr(R.string.home_blocked)
}

fun Throwable.isHomeBlocked(): Boolean = generateSequence(this) { it.cause }.take(8).any { it is HomeBlockedException }

fun Throwable.isNoVpn(): Boolean = generateSequence(this) { it.cause }.take(8).any { it is NoVpnException }

/** Ein Weg ins Netz, an den jede Verbindung fest gebunden wird. */
interface Route {
    /** Ein noch nicht verbundener Socket, der nur diesen Weg nehmen kann. */
    fun socket(): Socket
    fun lookup(host: String): List<InetAddress>
}

/**
 * Kill-Switch. Ist er an, entstehen Verbindungen und DNS-Anfragen nur ueber das VPN-Netz. Ohne VPN
 * scheitern sie, einen Rueckfall auf das normale Netz gibt es nicht. Beim Einschalten und beim
 * Verlust des VPN werden alle offenen Verbindungen geschlossen, auch laufende Videos.
 *
 * Gilt fuer alles, was ueber einen mit [protect] erzeugten Client laeuft, also fuer die ganze App.
 * Andere Apps auf dem Geraet schuetzt er nicht.
 */
class Guard(required: Boolean) {
    data class State(val required: Boolean, val linked: Boolean) {
        val blocked get() = required && !linked
    }

    private val lock = Any()
    private var must = required
    private var route: Route? = null
    @Volatile private var since: Long? = null
    private val open = Collections.newSetFromMap(WeakHashMap<Socket, Boolean>())

    private val _state = MutableStateFlow(State(required, false))
    val state: StateFlow<State> = _state

    fun setRequired(on: Boolean) = change(cut = on) { must = on }

    /** null, sobald das VPN weg ist. */
    fun setRoute(new: Route?) = change(cut = true) {
        if (new == null) since = null else if (route == null) since = System.nanoTime()
        route = new
    }

    /** Wie lange das VPN schon laeuft, in Millisekunden, soweit Scart es mitbekommen hat. */
    fun linkedFor(): Long? = since?.let { (System.nanoTime() - it) / 1_000_000 }

    private fun change(cut: Boolean, block: () -> Unit) {
        val old = synchronized(lock) {
            block()
            _state.value = State(must, route != null)
            // Ohne Kill-Switch bleiben Verbindungen bestehen, da gibt es nichts zu schuetzen.
            if (cut && must) open.toList().also { open.clear() } else emptyList()
        }
        old.forEach { runCatching { it.close() } }
    }

    // Pruefen, Erzeugen und Merken gehoeren zusammen: Sonst koennte ein Socket dem Kappen entgehen.
    private fun newSocket(): Socket = synchronized(lock) {
        val socket = if (must) (route ?: throw NoVpnException()).socket() else Socket(Proxy.NO_PROXY)
        open += socket
        socket
    }

    private fun lookup(host: String): List<InetAddress> {
        val via = synchronized(lock) { if (must) route ?: throw NoVpnException() else null }
        return via?.lookup(host) ?: Dns.SYSTEM.lookup(host)
    }

    fun protect(builder: OkHttpClient.Builder): OkHttpClient.Builder = builder
        .socketFactory(Sockets())
        .dns(object : Dns {
            override fun lookup(hostname: String) = this@Guard.lookup(hostname)
        })
        // Aendert nichts daran, was hinausgeht, sondern sagt nur dazu, woran es liegt.
        .addInterceptor { chain ->
            try {
                chain.proceed(chain.request())
            } catch (e: IOException) {
                val unreached = e is SocketException || e is SocketTimeoutException || e is UnknownHostException
                throw if (unreached && state.value.required && ServerAccount.atHome(chain.request().url.host)) HomeBlockedException(e) else e
            }
        }
        // Einen SOCKS-Proxy des Systems wuerde OkHttp an der SocketFactory vorbei verbinden.
        .proxy(Proxy.NO_PROXY)

    private inner class Sockets : SocketFactory() {
        override fun createSocket(): Socket = newSocket()
        override fun createSocket(host: String, port: Int): Socket = refuse()
        override fun createSocket(host: String, port: Int, local: InetAddress, localPort: Int): Socket = refuse()
        override fun createSocket(host: InetAddress, port: Int): Socket = refuse()
        override fun createSocket(host: InetAddress, port: Int, local: InetAddress, localPort: Int): Socket = refuse()

        // OkHttp nutzt nur createSocket(). Die anderen wuerden vor dem Merken schon verbinden.
        private fun refuse(): Nothing = throw IOException("Nicht vorgesehen")
    }
}
