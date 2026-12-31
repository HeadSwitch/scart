package de.scart.tv.data

import android.util.Xml
import de.scart.tv.R
import de.scart.tv.msg
import de.scart.tv.net.NoVpnException
import java.io.IOException
import java.io.InputStream
import java.text.ParsePosition
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import okhttp3.Credentials
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserException

/** Zugang zu einem eigenen Speicher oder Server. */
sealed interface OwnAccount {
    val base: HttpUrl
    /** Name des Dienstes, null bei einem eigenen WebDAV-Speicher. */
    val service: String?
    /** So heisst der Speicher in Meldungen. */
    val name get() = service ?: base.host

    /** Liegt [url] in diesem Speicher? Nur dorthin gehen die Zugangsdaten. */
    fun covers(url: HttpUrl) = url.scheme == base.scheme && url.host == base.host && url.port == base.port &&
        url.encodedPath.startsWith(base.encodedPath)

    /** Die Anfrage samt Anmeldung. */
    fun sign(r: Request): Request

    /** Schickt sie ab. Nur Google Drive muss dafuer vorher manchmal einen neuen Schluessel holen. */
    fun proceed(chain: Interceptor.Chain, r: Request): Response = chain.proceed(sign(r))
}

/** Steht fuer die Sammlung aus Torrents. Diesen Rechner gibt es nicht, ".invalid" ist dafuer reserviert. */
object TorrentAccount : OwnAccount {
    override val base = "https://torrent.invalid/".toHttpUrl()
    override val service = "Torrents"
    override fun sign(r: Request) = r
}

/** Zugang zu einem WebDAV-Speicher. */
data class DavAccount(override val base: HttpUrl, val user: String, val pass: String) : OwnAccount {
    override val service get() = SERVICES[base.host]

    override fun sign(r: Request): Request =
        if (user.isEmpty()) r else r.newBuilder().header("Authorization", Credentials.basic(user, pass, Charsets.UTF_8)).build()

    // Damit Zugangsdaten nicht versehentlich in Protokollen landen.
    override fun toString() = "DavAccount(${base.host})"

    companion object {
        const val TORBOX = "https://webdav.torbox.app/"
        const val REAL_DEBRID = "https://dav.real-debrid.com/"
        const val ALL_DEBRID = "https://webdav.debrid.it/"
        const val PREMIUMIZE = "https://webdav.premiumize.me/"
        private val SERVICES = mapOf(TORBOX to "TorBox", REAL_DEBRID to "Real-Debrid", ALL_DEBRID to "AllDebrid", PREMIUMIZE to "Premiumize")
            .mapKeys { it.key.toHttpUrl().host }

        /** Ohne Schema gilt https, auf http wechselt nur der Nutzer selbst. */
        fun parse(server: String, user: String, pass: String): DavAccount? {
            val text = server.trim()
            if (text.isEmpty()) return null
            val url = (if ("://" in text) text else "https://$text").toHttpUrlOrNull() ?: return null
            val base = url.newBuilder().encodedPath(url.encodedPath.trimEnd('/') + "/").query(null).fragment(null).username("").password("").build()
            return DavAccount(base, user.trim(), pass.trim())
        }
    }
}

/**
 * Haengt die Anmeldung an Anfragen fuer die eigenen Speicher, auch an die des Players. Jeder bekommt nur seine eigene.
 * Leitet ein Speicher auf einen anderen Rechner um, laesst OkHttp sie dabei weg.
 */
class DavAuth : Interceptor {
    private val accounts = ConcurrentHashMap<Storage, OwnAccount>()

    operator fun set(storage: Storage, account: OwnAccount?) {
        if (account == null) accounts.remove(storage) else accounts[storage] = account
    }

    override fun intercept(chain: Interceptor.Chain): Response {
        val r = chain.request()
        if (r.header("Authorization") != null) return chain.proceed(r)
        return accounts.values.firstOrNull { it.covers(r.url) }?.proceed(chain, r) ?: chain.proceed(r)
    }
}

/** Eine Datei oder ein Ordner. [path] ist lesbar und beginnt unter dem Startordner. */
data class DavEntry(val url: HttpUrl, val path: String, val folder: Boolean, val size: Long, val modified: Long)

class Dav(private val http: OkHttpClient, private val account: DavAccount, private val storage: Storage = Storage.Own) {
    private val base = account.base

    suspend fun check() {
        list(base)
    }

    /** Alle Videos unter dem Startordner. [onCount] meldet, wie viele es bisher sind. */
    suspend fun videos(onCount: (Int) -> Unit): List<DavEntry> {
        val out = ArrayList<DavEntry>()
        val seen = hashSetOf(base.encodedPath)
        val open = ArrayDeque(listOf(base to 0))
        var folders = 0
        while (open.isNotEmpty() && folders < MAX_FOLDERS && out.size < MAX_FILES) {
            val (at, depth) = open.removeFirst()
            val entries = try {
                list(at)
            } catch (e: MissingFolder) {
                // Zwischen Auflisten und Oeffnen geloescht. Beim Startordner ist es ein echter Fehler.
                if (folders == 0) throw e
                continue
            }
            folders++
            for (e in entries) when {
                !e.folder -> if (OwnNames.isVideo(e.path)) out += e
                depth < MAX_DEPTH && !OwnNames.isExtra(e.path) && seen.add(e.url.encodedPath) -> open += e.url to depth + 1
            }
            onCount(out.size)
        }
        return out
    }

    private class MissingFolder : IOException()

    private suspend fun list(folder: HttpUrl): List<DavEntry> = runInterruptible(Dispatchers.IO) {
        val request = Request.Builder().url(folder).header("Depth", "1").method("PROPFIND", ASK.toRequestBody(XML)).build()
        try {
            http.newCall(request).execute().use { r ->
                when {
                    r.code == 401 -> throw SourceException(msg(storage.wrong, account.name))
                    r.code == 403 -> throw SourceException(msg(storage.refused, account.name))
                    r.code == 429 -> throw SourceException(msg(R.string.dav_busy))
                    r.code == 404 && folder != base -> throw MissingFolder()
                    r.code == 404 -> throw SourceException(msg(R.string.dav_no_folder))
                    r.code == 405 || r.code == 501 || r.isSuccessful && r.code != 207 -> throw SourceException(msg(R.string.dav_none))
                    !r.isSuccessful -> throw SourceException(msg(R.string.dav_error, r.code))
                }
                parse(r.body.byteStream(), base, folder)
            }
        } catch (e: SourceException) {
            throw e
        } catch (e: MissingFolder) {
            throw e
        } catch (e: XmlPullParserException) {
            throw SourceException(msg(R.string.dav_none), e)
        } catch (e: NoVpnException) {
            throw SourceException(msg(R.string.no_vpn), e)
        } catch (e: java.io.InterruptedIOException) {
            throw SourceException(msg(R.string.dav_silent), e)
        } catch (e: java.net.UnknownHostException) {
            throw SourceException(msg(R.string.dav_unknown), e)
        } catch (e: javax.net.ssl.SSLException) {
            throw SourceException(msg(R.string.dav_no_https), e)
        } catch (e: IOException) {
            // Bei laufendem Kill-Switch gehoert dazu auch das Heimnetz: Es liegt nicht hinter dem VPN.
            throw SourceException(msg(R.string.dav_down), e)
        }
    }

    companion object {
        private const val MAX_DEPTH = 8
        private const val MAX_FOLDERS = 5_000
        private const val MAX_FILES = 20_000
        private val XML = "application/xml; charset=utf-8".toMediaType()
        private const val ASK = """<?xml version="1.0" encoding="utf-8"?><propfind xmlns="DAV:"><prop><resourcetype/><getcontentlength/><getlastmodified/></prop></propfind>"""

        /**
         * Liest die Antwort auf PROPFIND. Von jeder Adresse zaehlt nur der Pfad: So kann ein Server nicht
         * auf fremde Rechner verweisen, und falsch angegebene Namen hinter einem Proxy stoeren nicht.
         */
        internal fun parse(input: InputStream, base: HttpUrl, folder: HttpUrl): List<DavEntry> {
            val out = ArrayList<DavEntry>()
            val xml = Xml.newPullParser().apply {
                setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
                setInput(input, null)
            }
            var href: String? = null
            var isFolder = false
            var size = 0L
            var modified = 0L
            var answered = false
            while (xml.next() != XmlPullParser.END_DOCUMENT) {
                val name = xml.name?.lowercase()
                if (xml.eventType == XmlPullParser.START_TAG) when (name) {
                    "multistatus" -> answered = true
                    "response" -> {
                        href = null
                        isFolder = false
                        size = 0
                        modified = 0
                    }
                    "href" -> if (href == null) href = xml.nextText().trim()
                    "collection" -> isFolder = true
                    "getcontentlength" -> xml.nextText().trim().toLongOrNull()?.let { size = it }
                    "getlastmodified" -> modified = time(xml.nextText())
                } else if (xml.eventType == XmlPullParser.END_TAG && name == "response") {
                    val url = href?.let { folder.resolve(it) }?.let { base.newBuilder().encodedPath(it.encodedPath).build() } ?: continue
                    val here = url.encodedPath.trimEnd('/')
                    if (!url.encodedPath.startsWith(base.encodedPath) || here == folder.encodedPath.trimEnd('/')) continue
                    val path = url.pathSegments.drop(base.pathSegments.count { it.isNotEmpty() }).filter { it.isNotEmpty() }.joinToString("/")
                    out += DavEntry(if (isFolder) url.newBuilder().encodedPath("$here/").build() else url, path, isFolder, size, modified)
                }
            }
            if (!answered) throw XmlPullParserException("kein multistatus")
            return out
        }

        private fun time(s: String): Long = SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US)
            .apply { timeZone = TimeZone.getTimeZone("GMT") }.parse(s.trim(), ParsePosition(0))?.time ?: 0
    }
}
