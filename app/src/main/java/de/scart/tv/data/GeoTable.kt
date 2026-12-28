package de.scart.tv.data

import java.net.Inet4Address
import java.util.TimeZone
import kotlin.math.abs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import okhttp3.Call
import okhttp3.Connection
import okhttp3.EventListener

/** Ort auf der Erde in Grad. */
data class Spot(val lat: Double, val lon: Double)

/**
 * Findet zu einer Adresse das Land, ganz ohne Anfrage ins Netz: Niemand erfaehrt, wonach gesucht wird. Die Tabelle
 * res/raw/geo.bin erzeugt tools/laender.js aus freien Daten von DB-IP.
 */
class GeoTable(private val raw: ByteArray) {
    private val count = raw[0].toInt() and 255
    private val codes = List(count) { i -> String(raw, 1 + i * 6, 2, Charsets.US_ASCII) }
    private val spots = codes.withIndex().associate { (i, code) ->
        val at = 1 + i * 6 + 2
        fun value(p: Int) = ((raw[p].toInt() shl 8) or (raw[p + 1].toInt() and 255)) / 100.0
        code to Spot(value(at), value(at + 2))
    }

    /** Die Mitte des Landes. */
    fun spot(country: String): Spot? = spots[country.uppercase()]

    /** Kuerzel wie "NL", null bei IPv6, privaten und unbekannten Adressen. */
    fun country(ip: String): String? {
        val want = number(ip) ?: return null
        var at = 1 + count * 6
        var start = 0L
        var land = 255
        while (at < raw.size) {
            var step = 0L
            var shift = 0
            while (raw[at] < 0) {
                step = step or ((raw[at++].toLong() and 127) shl shift)
                shift += 7
            }
            step = step or (raw[at++].toLong() shl shift)
            start += step
            if (start > want) break
            land = raw[at++].toInt() and 255
        }
        return codes.getOrNull(land)
    }

    /**
     * Ungefaehr, wo der Fernseher steht, nur aus seiner Zeitzone. In sehr breiten Laendern entscheidet deren
     * Laengengrad, sonst laege New York in Kansas.
     */
    fun home(zone: TimeZone = TimeZone.getDefault()): Pair<String?, Spot> {
        val lon = zone.rawOffset / 3_600_000.0 * 15
        val code = runCatching { android.icu.util.TimeZone.getRegion(zone.id) }.getOrNull()?.takeIf { it.length == 2 && it in spots }
        val middle = code?.let { spots[it] } ?: return null to Spot(40.0, lon)
        return code to if (code in WIDE && abs(middle.lon - lon) > 12) middle.copy(lon = lon) else middle
    }

    companion object {
        private val WIDE = setOf("US", "CA", "RU", "BR", "AU", "MX", "ID")

        fun number(ip: String): Long? {
            val parts = ip.split('.').map { it.toIntOrNull()?.takeIf { n -> n in 0..255 } ?: return null }
            return if (parts.size == 4) parts.fold(0L) { n, p -> n * 256 + p } else null
        }

        /** Von cloudflare.com/ips. Dahinter steht der echte Server irgendwo anders. */
        private val CLOUDFLARE = (
            "173.245.48.0/20 103.21.244.0/22 103.22.200.0/22 103.31.4.0/22 141.101.64.0/18 108.162.192.0/18 190.93.240.0/20 188.114.96.0/20 " +
                "197.234.240.0/22 198.41.128.0/17 162.158.0.0/15 104.16.0.0/13 104.24.0.0/14 172.64.0.0/13 131.0.72.0/22"
            ).split(' ').map { s -> s.split('/').let { (ip, bits) -> number(ip)!! to (32 - bits.toInt()) } }

        fun cloudflare(ip: String): Boolean = number(ip)?.let { n -> CLOUDFLARE.any { (net, free) -> n shr free == net shr free } } ?: (ip.startsWith("2606:4700") || ip.startsWith("2a06:98c"))
    }
}

/** Der Xtream-Server, bei dem man angemeldet ist, und seine Adresse. */
data class SourceServer(val host: String, val ip: String)

/**
 * Merkt sich, unter welcher Adresse der Xtream-Server erreicht wurde. Es entsteht dabei keine zusaetzliche Verbindung.
 * Wohin er Videos umleitet, zaehlt nicht: Auf der Karte steht immer der Server aus den Zugangsdaten.
 */
class SourceWatch : EventListener() {
    private val _server = MutableStateFlow<SourceServer?>(null)
    val server: StateFlow<SourceServer?> = _server
    @Volatile private var host: String? = null
    /** Zum Sichern, damit der Ort beim naechsten Start gleich da ist. */
    @Volatile var onSeen: (SourceServer) -> Unit = {}

    /** [known] ist die Adresse vom letzten Mal. */
    fun follow(host: String?, known: String?) {
        this.host = host
        _server.value = if (host != null && known != null) SourceServer(host, known) else null
    }

    override fun connectionAcquired(call: Call, connection: Connection) {
        val route = connection.route()
        val name = route.address.url.host
        if (name != host) return
        val used = route.socketAddress.address ?: return
        // Die Laendertabelle kennt nur IPv4. Gefragt wird ueber denselben, vom Kill-Switch geschuetzten Weg.
        val ip = if (used is Inet4Address) used else runCatching { route.address.dns.lookup(name).first { it is Inet4Address } }.getOrDefault(used)
        val new = SourceServer(name, ip.hostAddress ?: return)
        if (new == _server.value) return
        _server.value = new
        onSeen(new)
    }
}
