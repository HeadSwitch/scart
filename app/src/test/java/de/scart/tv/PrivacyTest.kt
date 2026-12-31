package de.scart.tv

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import androidx.test.core.app.ApplicationProvider
import de.scart.tv.data.GeoTable
import java.io.File
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Waechter: Nichts in Scart darf Nutzer verfolgbar machen. Schlaegt hier etwas an, gehoert es erst in docs/privacy.md oder wieder weg. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = TestApp::class)
class PrivacyTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val code = File("src/main").walk().filter { it.extension in setOf("kt", "xml", "html") }.toList()

    @Test fun nurBekannteAdressen() {
        val known = setOf(
            // Fragt die App selbst, jede davon nur, wenn der Nutzer sie einrichtet oder drueckt.
            "api.themoviedb.org", "image.tmdb.org", "api.protonvpn.ch", "webdav.torbox.app", "dav.real-debrid.com", "webdav.debrid.it", "webdav.premiumize.me", "plex.tv",
            // Updates. Das einzige, was von selbst fragt, und es laesst sich abschalten (ReleasesTest).
            "raw.githubusercontent.com",
            // Der Zusatz fuer Torrents, erst wenn jemand sie einschaltet. "torrent.invalid" gibt es nicht, so heissen Filme aus Torrents in der App.
            "repo1.maven.org", "torrent.invalid",
            // Google Drive, nur mit dem Zugang, den der Nutzer selbst angelegt hat. Der letzte ist ein Link auf der Seite fuers Handy.
            "oauth2.googleapis.com", "www.googleapis.com", "console.cloud.google.com",
            // Links auf den Seiten fuers Handy.
            "account.protonvpn.com", "mullvad.net", "www.themoviedb.org", "real-debrid.com", "alldebrid.com", "www.premiumize.me",
            // Beispiele in Eingabefeldern und Namensraeume.
            "nas.beispiel.de", "beispiel.de", "nas.example.com", "example.com", "schemas.android.com",
        )
        val found = code.flatMap { f -> Regex("https?://([A-Za-z0-9.-]+\\.[a-z]{2,})").findAll(f.readText()).map { it.groupValues[1] } }.toSet()
        assertEquals(emptySet<String>(), found - known)
    }

    @Test fun keineKennungUndKeineStatistik() {
        val bad = Regex("ANDROID_ID|Settings\\.Secure|Build\\.(SERIAL|MODEL|DEVICE|FINGERPRINT)|randomUUID|AdvertisingId|TelephonyManager|cookieJar|android\\.util\\.Log|println\\(", RegexOption.IGNORE_CASE)
        assertTrue("Gegenprobe", bad.containsMatchIn("Settings.Secure.ANDROID_ID"))
        assertEquals(emptyList<String>(), code.flatMap { f -> bad.findAll(f.readText()).map { "${f.name}: ${it.value}" } })
        val app = File("src/main/java/de/scart/tv/ScartApp.kt").readText()
        assertTrue("Der Player meldet nichts ans System", ".setUsePlatformDiagnostics(false)" in app)
        assertTrue("und protokolliert keine Adressen", "setLogLevel(androidx.media3.common.util.Log.LOG_LEVEL_OFF)" in app)
    }

    @Test fun nurBekannteBausteine() {
        val gradle = File("build.gradle.kts").readText()
        val known = listOf("androidx.compose", "androidx.activity", "androidx.media3", "androidx.room", "com.android.tools", "io.coil-kt.coil3", "com.squareup.okhttp3", "com.google.zxing", "com.wireguard.android", "org.libtorrent4j")
        val used = Regex("(?:^|\\s)(?:implementation|coreLibraryDesugaring|ksp)\\((?:platform\\()?\"([^\":]+):").findAll(gradle).map { it.groupValues[1] }.toSet()
        assertTrue(used.size >= 7)
        assertEquals(emptyList<String>(), used.filter { u -> known.none { u.startsWith(it) } })
        assertTrue("includeInApk = false" in gradle)
    }

    /** Der Torrent-Baustein geht am Kill-Switch vorbei. Deshalb darf er nur im eigenen Prozess laufen, und erst, wenn der am VPN haengt. */
    @Test fun torrentsNurGetrenntUndHinterDemVpn() {
        val uses = code.filter { it.extension == "kt" && Regex("TorrentCore\\(|SessionManager\\(|libtorrent4j\\.jni").containsMatchIn(it.readText()) }.map { it.name }.toSet()
        assertEquals(setOf("TorrentCore.kt", "TorrentService.kt"), uses)
        val service = File("src/main/java/de/scart/tv/torrent/TorrentService.kt").readText()
        val bind = service.indexOf("bindProcessToNetwork(network)")
        assertTrue(bind > 0 && bind < service.indexOf("libtorrent4j.jni.path") && bind < service.indexOf("core = TorrentCore("))
        assertFalse("nie wieder loesen", "bindProcessToNetwork(null)" in service)
        val info = context.packageManager.getServiceInfo(ComponentName(context, "de.scart.tv.torrent.TorrentService"), 0)
        assertTrue("eigener Prozess", info.processName.endsWith(":torrent"))
        assertFalse(info.exported)
        val core = File("src/main/java/de/scart/tv/torrent/TorrentCore.kt").readText()
        for (rule in listOf("unchoke_slots_limit, 0", "max_allowed_in_request_queue, -1", "enable_lsd, false", "enable_upnp, false", "enable_natpmp, false", "anonymous_mode, true")) assertTrue(rule, rule in core)
        assertFalse("kein Google", "google" in Regex("webtorrent_stun_server, \"([^\"]*)\"").find(core)!!.groupValues[1])
    }

    @Test fun nurNoetigeRechteUndKeineSchriftVonGoogle() {
        val pm = context.packageManager
        val rights = pm.getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS).requestedPermissions!!.filter { it.startsWith("android.") }.toSet()
        assertEquals(setOf("INTERNET", "ACCESS_NETWORK_STATE", "WAKE_LOCK", "REQUEST_INSTALL_PACKAGES").map { "android.permission.$it" }.toSet(), rights)
        val startup = pm.getProviderInfo(ComponentName(context, "androidx.startup.InitializationProvider"), PackageManager.GET_META_DATA).metaData
        assertTrue("Gegenprobe: die anderen sind noch da", startup.keySet().any { "Lifecycle" in it })
        assertFalse(startup.keySet().any { "Emoji" in it })
    }

    @Test fun anfragenVerratenNichtsUeberDasGeraet() = Fake().use { f ->
        MockWebServer().use { server ->
            server.enqueue(MockResponse.Builder().addHeader("Set-Cookie", "wer=du; Max-Age=99999").body("a").build())
            server.enqueue(MockResponse(body = "b"))
            server.start()
            repeat(2) { f.http.newCall(Request.Builder().url(server.url("/")).build()).execute().close() }
            server.takeRequest()
            val second = server.takeRequest().headers
            assertNull("ein Cookie kommt nie zurueck", second["Cookie"])
            assertEquals(setOf("host", "connection", "accept-encoding", "user-agent"), second.names().map { it.lowercase() }.toSet())
            assertTrue("bei allen gleich", second["User-Agent"]!!.matches(Regex("okhttp/[0-9.]+")))
        }
    }

    /** Das Land des eigenen VPN-Servers kommt aus der Tabelle, dafuer geht nichts ins Netz. */
    @Test fun landOhneNachfrage() {
        val geo = GeoTable(context.resources.openRawResource(R.raw.geo).use { it.readBytes() })
        assertEquals("NL", geo.country("193.0.6.139"))
    }

    @Test fun webseiteLaedtNichtsFremdes() {
        val pages = File("../web").walk().filter { it.extension in setOf("html", "css", "js") }.toList()
        assertTrue(pages.size >= 5)
        for (p in pages) {
            val text = p.readText()
            assertEquals(p.path, emptyList<String>(), Regex("(?:src|srcset|url\\(|import|fetch\\()[=\"' (]*(https?:)?//").findAll(text).map { it.value }.toList())
            assertFalse(p.path, Regex("document\\.cookie|localStorage|sessionStorage|sendBeacon|XMLHttpRequest").containsMatchIn(text))
        }
        assertTrue(File("../web/index.html").readText().contains("default-src 'none'"))
    }
}
