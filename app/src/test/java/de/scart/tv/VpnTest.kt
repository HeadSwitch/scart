package de.scart.tv

import com.wireguard.config.Config
import com.wireguard.crypto.KeyPair
import de.scart.tv.data.MOVIE
import de.scart.tv.data.Playable
import de.scart.tv.data.Prefs
import de.scart.tv.data.SERIES
import de.scart.tv.data.GeoTable
import de.scart.tv.data.SourceException
import de.scart.tv.data.Spot
import de.scart.tv.net.Guard
import de.scart.tv.net.NoVpnException
import de.scart.tv.net.Vpn
import de.scart.tv.net.VpnException
import de.scart.tv.net.WireGuardEngine
import de.scart.tv.net.isNoVpn
import de.scart.tv.ui.Geo
import de.scart.tv.ui.Protection
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketAddress
import java.net.URI
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config as Setup

@RunWith(RobolectricTestRunner::class)
@Setup(sdk = [30], application = TestApp::class)
class VpnTest {
    private val server = MockWebServer().apply { start() }
    private val guard = Guard(required = false)
    private val route = CountingRoute()
    private val client = guard.protect(OkHttpClient.Builder()).readTimeout(8, TimeUnit.SECONDS).build()
    private var fake: Fake? = null

    @After fun close() {
        server.close()
        fake?.close()
    }

    private fun get() = client.newCall(Request.Builder().url(server.url("/")).build()).execute()
    private fun ok() = server.enqueue(MockResponse(body = "ja"))
    private fun blocked() = assertTrue(assertThrows(IOException::class.java) { get().close() }.isNoVpn())

    @Test fun ohneVpnKommtNichtsHinaus() {
        guard.setRequired(true)
        ok()
        blocked()
        assertEquals(0, server.requestCount)
        // Gegenprobe: Ohne Kill-Switch kommt dieselbe Anfrage an.
        guard.setRequired(false)
        assertEquals("ja", get().use { it.body.string() })
        assertEquals(1, server.requestCount)
    }

    @Test fun mitVpnGehtAllesUeberDessenWeg() {
        guard.setRequired(true)
        guard.setRoute(route)
        ok()
        get().close()
        // OkHttp versucht IPv4 und IPv6 gleichzeitig, es koennen also zwei sein.
        assertTrue(route.sockets.get() >= 1)
        assertEquals("auch die Namensabfrage", setOf(server.hostName), route.names.toSet())
    }

    @Test fun offeneVerbindungWirdNachDemEinschaltenNichtWeiterbenutzt() {
        ok()
        get().use { it.body.string() }
        assertEquals("wartet auf Wiederverwendung", 1, client.connectionPool.connectionCount())
        guard.setRequired(true)
        ok()
        blocked()
        assertEquals(1, server.requestCount)
    }

    /** Liest los, stoert mittendrin und meldet, ob der Rest noch ankam. */
    private fun survives(disturb: () -> Unit): Boolean {
        server.enqueue(MockResponse.Builder().body("x".repeat(60_000)).throttleBody(10_000, 200, TimeUnit.MILLISECONDS).build())
        get().use { r ->
            val source = r.body.source()
            source.readByteArray(5_000)
            disturb()
            return try {
                source.readByteArray(55_000)
                true
            } catch (e: IOException) {
                false
            }
        }
    }

    @Test fun laufendesVideoReisstMitDemVpnAb() {
        guard.setRequired(true)
        guard.setRoute(route)
        assertFalse(survives { guard.setRoute(null) })
        blocked()
        // Gegenprobe: Ohne Stoerung kommt alles an.
        guard.setRoute(route)
        assertTrue(survives { })
    }

    @Test fun einschaltenKapptLaufendeUngeschuetzteVerbindung() {
        assertFalse(survives { guard.setRequired(true) })
        guard.setRequired(false)
        assertTrue("Gegenprobe", survives { })
    }

    @Test fun systemProxyUmgehtDenSchutzNicht() {
        val old = ProxySelector.getDefault()
        var asked = 0
        ProxySelector.setDefault(object : ProxySelector() {
            override fun select(uri: URI?): List<Proxy> {
                asked++
                return listOf(Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", 1)))
            }
            override fun connectFailed(uri: URI?, sa: SocketAddress?, ioe: IOException?) = Unit
        })
        try {
            guard.setRequired(true)
            guard.setRoute(route)
            ok()
            get().close()
            assertEquals(0, asked)
            // Gegenprobe: Ein gewoehnlicher Client fragt den Proxy.
            runCatching { OkHttpClient().newCall(Request.Builder().url("http://beispiel.invalid/").build()).execute().close() }
            assertTrue(asked > 0)
        } finally {
            ProxySelector.setDefault(old)
        }
    }

    /** Jeder Netzzugang ausserhalb von net/ muss vom geschuetzten Client abstammen. */
    @Test fun keinZweiterWegInsNetz() {
        val rule = Regex("""OkHttpClient\(\)|OkHttpClient\.Builder\(|HttpURLConnection|openConnection|openStream\(|[^.\w]Socket\(|InetAddress\.|DefaultHttpDataSource|DefaultDataSource|WebView|DownloadManager|ImageLoader\.Builder\(""")
        fun finds(text: String) = text.lines().filterNot { it.trim().startsWith("import ") }.filter { rule.containsMatchIn(it) }
        val hits = File("src/main/java/de/scart/tv").walk().filter { it.extension == "kt" && it.parentFile!!.name != "net" }
            .flatMap { f -> finds(f.readText()).map { "${f.name}: ${it.trim()}" } }.toList()
        assertEquals(
            listOf("ScartApp.kt: guard.protect(OkHttpClient.Builder())", "ScartApp.kt: override fun newImageLoader(context: PlatformContext) = ImageLoader.Builder(context)",
                // Der Leak-Test. Er soll gerade zeigen, wohin der Torrent-Prozess von selbst geht, und der ist fest ans VPN gebunden (PrivacyTest).
                "TorrentService.kt: OkHttpClient.Builder().proxy(Proxy.NO_PROXY).callTimeout(15, TimeUnit.SECONDS).build()"),
            hits.sorted(),
        )
        assertTrue(".serviceLoaderEnabled(false)" in File("src/main/java/de/scart/tv/ScartApp.kt").readText())
        // Gegenprobe: Die Regel schlaegt an.
        assertEquals(1, finds("val x = OkHttpClient()").size)
    }

    @Test fun dateiWirdVerschluesseltGespeichert() = runBlocking {
        val f = Fake().also { fake = it }
        assertEquals("203.0.113.7", f.vpn.adopt(wireGuard()))
        assertTrue("Kill-Switch ist danach an", f.guard.state.value.required && f.library.prefs.killSwitch)
        val raw = f.context.getSharedPreferences("lumen", 0).all.values.joinToString()
        assertFalse("PrivateKey" in raw)
        assertTrue("PrivateKey" in f.library.prefs.vpnConfig!!)
    }

    @Test fun mehrereServerVonVerschiedenenAnbietern() = runBlocking {
        val f = Fake().also { fake = it }
        f.vpn.adopt("# Scart: wg-DE-12.conf\n" + wireGuard())
        f.vpn.adopt("# Lumen: mullvad_se_sto.conf\r\n" + wireGuard(endpoint = "Endpoint = 203.0.113.9:51820"))
        f.vpn.adopt(wireGuard(endpoint = "Endpoint = 203.0.113.11:51820"))
        fun names() = f.vpn.setup.value.tunnels.map { it.name }
        assertEquals("ohne Dateinamen steht die Adresse da", listOf("DE 12", "mullvad se sto", "203.0.113.11"), names())
        assertEquals("der neue gilt", "203.0.113.11", f.vpn.setup.value.active!!.name)

        f.vpn.use(1)
        f.vpn.connect()
        withTimeout(5000) { f.vpn.state.first { it == Vpn.State.On } }
        assertTrue("203.0.113.9" in f.engine.last!!)
        f.vpn.use(0)
        f.vpn.connect()
        withTimeout(5000) { while ("203.0.113.7" !in f.engine.last!!) kotlinx.coroutines.delay(10) }
        assertTrue("beim Wechsel erst der alte ab", f.engine.downs > 0)
        assertEquals("nach dem Neustart noch da", "DE 12", Vpn(Prefs(f.context, FlipCrypto), f.guard, f.engine, f.scope).setup.value.active!!.name)

        f.vpn.adopt("# Scart: wg-DE-12.conf\n" + wireGuard(endpoint = "Endpoint = 203.0.113.20:51820"))
        assertEquals("gleicher Name ersetzt", listOf("mullvad se sto", "203.0.113.11", "DE 12"), names())
        f.vpn.forget()
        assertEquals(listOf("mullvad se sto", "203.0.113.11"), names())
        assertFalse("Schluessel nicht in Protokollen", "PrivateKey" in f.vpn.setup.value.toString())
        val raw = f.context.getSharedPreferences("lumen", 0).all.values.joinToString()
        assertFalse(raw, "PrivateKey" in raw)
    }

    @Test fun serverAusAelterenVersionenBleibt() {
        val f = Fake().also { fake = it }
        val old = android.util.Base64.encodeToString(FlipCrypto.seal(wireGuard().toByteArray()), android.util.Base64.NO_WRAP)
        f.context.getSharedPreferences("lumen", 0).edit().putString("vpn", old).commit()
        val prefs = Prefs(f.context, FlipCrypto)
        assertEquals("203.0.113.7", prefs.tunnels.single().name)
        assertTrue("PrivateKey" in prefs.vpnConfig!!)
    }
    @Test fun unbrauchbareDateienWerdenAbgelehnt() = runBlocking {
        val f = Fake().also { fake = it }
        val cases = mapOf(
            "das ist keine Konfiguration" to "gültige",
            wireGuard(dns = "") to "DNS-Server",
            wireGuard(allowed = "10.0.0.0/8") to "nur einen Teil",
            wireGuard(endpoint = "") to "Serveradresse",
        )
        cases.forEach { (text, want) ->
            val e = assertThrows(VpnException::class.java) { runBlocking { f.vpn.adopt(text) } }
            assertTrue(e.message, want in e.message!!)
        }
        assertNull(f.library.prefs.vpnConfig)
        assertFalse(f.guard.state.value.required)
    }

    @Test fun tunnelGiltNurFuerDieseApp() {
        val c = WireGuardEngine.onlyThisApp(Config.parse(wireGuard().byteInputStream()), "de.scart.tv")
        assertEquals(setOf("de.scart.tv"), c.`interface`.includedApplications)
        assertEquals(1, c.`interface`.dnsServers.size)
        assertEquals(1, c.peers.size)
    }

    @Test fun trennenUndAbmeldenLassenDenKillSwitchAn() = runBlocking {
        val f = Fake().also { fake = it }
        f.connected()
        f.vpn.adopt(wireGuard())
        f.vpn.connect()
        withTimeout(5000) { f.vpn.state.first { it == Vpn.State.On } }
        assertFalse(f.guard.state.value.blocked)
        f.vpn.disconnect()
        withTimeout(5000) { f.guard.state.first { it.blocked } }
        val e = assertThrows(SourceException::class.java) { runBlocking { f.library.connect(f.account) } }
        assertEquals(NoVpnException().message, e.message)
        f.library.signOut()
        assertTrue(Prefs(f.context, FlipCrypto).killSwitch)
        assertNotNull(Prefs(f.context, FlipCrypto).vpnConfig)
    }

    @Test fun fehlgeschlagenerTunnelOeffnetNichts() = runBlocking {
        val f = Fake().also { fake = it }
        f.vpn.adopt(wireGuard())
        f.engine.problem = "geht nicht"
        f.vpn.connect()
        assertEquals("geht nicht", (withTimeout(5000) { f.vpn.state.first { it is Vpn.State.Failed } } as Vpn.State.Failed).message)
        assertTrue(f.guard.state.value.blocked)
    }

    @Test fun statusSagtNurDannGeschuetztWennBeidesStimmt() {
        assertEquals(Protection.Safe, Protection.of(required = true, linked = true, connecting = false))
        assertEquals("VPN ohne Kill-Switch", Protection.Open, Protection.of(false, true, false))
        assertEquals("Tunnel meldet sich an, traegt aber noch nichts", Protection.Connecting, Protection.of(true, false, true))
        assertEquals(Protection.Blocked, Protection.of(true, false, false))
        assertEquals(Protection.Off, Protection.of(false, false, false))
    }

    @Test fun wegeAufDerWeltkugel() {
        val berlin = Geo.vec(Spot(52.5, 13.4))
        val york = Geo.vec(Spot(40.7, -74.0))
        assertEquals("6385 Kilometer", 6385.0, Geo.apart(berlin, york) * 6371, 30.0)
        val middle = Geo.between(berlin, york, .5)
        assertEquals("beide Haelften gleich lang", Geo.apart(berlin, middle), Geo.apart(middle, york), 1e-9)
        assertTrue("der kuerzeste Weg fuehrt noerdlich vorbei", middle.lat > 52.5)
        assertEquals(.3, Geo.apart(berlin, Geo.away(berlin, 120.0, .3)), 1e-9)
        assertTrue("Norden ist oben", Geo.away(berlin, 0.0, .1).lat > 52.5)
        val (m, wide) = Geo.middle(listOf(berlin, york))
        assertEquals("Mitte zweier Orte", 0.0, Geo.apart(m, middle), 1e-6)
        assertEquals(Geo.apart(berlin, york) / 2, wide, 1e-6)
    }
    @Test fun landEinerAdresseOhneAnfrageInsNetz() {
        val geo = GeoTable(File("src/main/res/raw/geo.bin").readBytes())
        mapOf("8.8.8.8" to "US", "193.0.6.139" to "NL", "141.1.1.1" to "DE", "133.11.0.1" to "JP").forEach { (ip, want) -> assertEquals(ip, want, geo.country(ip)) }
        listOf("10.0.0.1", "127.0.0.1", "2a00:1450::1", "300.1.1.1", "x").forEach { assertNull(it, geo.country(it)) }
        assertEquals(51.0, geo.spot("DE")!!.lat, 1.5)
        assertEquals("Westen und Sueden sind negativ", true, geo.spot("BR")!!.let { it.lat < 0 && it.lon < 0 })

        assertEquals("DE", geo.home(java.util.TimeZone.getTimeZone("Europe/Berlin")).first)
        val york = geo.home(java.util.TimeZone.getTimeZone("America/New_York"))
        assertEquals("US", york.first)
        assertEquals("in breiten Laendern zaehlt die Zeitzone", -75.0, york.second.lon, .1)

        assertTrue(GeoTable.cloudflare("104.16.0.1") && GeoTable.cloudflare("172.67.1.1"))
        assertFalse("Gegenprobe", GeoTable.cloudflare("104.28.0.1") || GeoTable.cloudflare("172.72.0.1"))
    }

    @Test fun quelleIstImmerDerXtreamServer() = runBlocking {
        val f = Fake().also { fake = it }
        assertNull(f.library.sourceServer.value)
        f.connected()
        val server = f.library.sourceServer.value!!
        assertEquals(f.account.base.host to "127.0.0.1", server.host to server.ip)

        // Das Video wird auf einen anderen Rechner umgeleitet, das aendert nichts.
        val other = MockWebServer().apply { start() }
        other.enqueue(MockResponse(body = "video"))
        f.redirect = other.url("/film.mkv").newBuilder().host("127.0.0.2").build().toString()
        val film = Request.Builder().url(f.library.url(Playable(f.library.dao.title("m1")!!, null))).build()
        runCatching { f.http.newCall(film).execute().close() }
        assertEquals(server, f.library.sourceServer.value)

        val raw = f.context.getSharedPreferences("lumen", 0).all.values.joinToString()
        assertFalse("verschluesselt gemerkt", "127.0.0.1" in raw)
        assertEquals("nach dem Neustart noch bekannt", "127.0.0.1", Prefs(f.context, FlipCrypto).sourceIp)
        f.library.signOut()
        assertNull("nach dem Abmelden vergessen", f.library.sourceServer.value)
        assertNull(Prefs(f.context, FlipCrypto).sourceIp)
        other.close()
    }

    @Test fun topTenNurAusDerQuelle() = runBlocking {
        val f = Fake().also { fake = it }
        f.connected()
        f.library.refreshCharts()
        val films = f.library.dao.chart(MOVIE).first().map { it.name }
        assertEquals("Reihenfolge der Trends, nur Vorhandenes, hoechstens zehn", 10, films.size)
        assertEquals(listOf("Nosferatu", "Faust", "Metropolis"), films.take(3))
        assertEquals(films.distinct(), films)
        assertEquals(listOf("Fantômas"), f.library.dao.chart(SERIES).first().map { it.name })

        val before = f.requests.size
        f.library.refreshCharts()
        assertEquals("innerhalb von zwei Stunden keine neue Abfrage", before, f.requests.size)
        f.time += 3 * 60 * 60 * 1000L
        f.library.refreshCharts()
        assertTrue(f.requests.size > before)
    }

    @Test fun ohneTmdbSchluesselKeineTopTen() = runBlocking {
        val f = Fake().also { fake = it }
        f.connected(tmdb = false)
        f.library.refreshCharts(force = true)
        assertEquals(emptyList<Any>(), f.library.dao.chart(MOVIE).first())
        assertTrue(f.requests.none { "trending" in it })
    }
}

/** Gueltige Datei mit frisch erzeugten Schluesseln und einer Adresse, die es nur in Beispielen gibt. */
fun wireGuard(dns: String = "DNS = 10.2.0.1", allowed: String = "0.0.0.0/0, ::/0", endpoint: String = "Endpoint = 203.0.113.7:51820"): String = """
    [Interface]
    PrivateKey = ${KeyPair().privateKey.toBase64()}
    Address = 10.2.0.2/32
    $dns

    [Peer]
    PublicKey = ${KeyPair().publicKey.toBase64()}
    AllowedIPs = $allowed
    $endpoint
""".trimIndent()
