package de.scart.tv.data

import de.scart.tv.R
import de.scart.tv.msg
import de.scart.tv.net.NoVpnException
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.BufferedSink
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** Wo Google zu erreichen ist. Nur Tests geben etwas anderes an. */
data class GoogleSite(val login: HttpUrl = "https://oauth2.googleapis.com/".toHttpUrl(), val api: HttpUrl = "https://www.googleapis.com/".toHttpUrl())

/**
 * Zugang zu Google Drive. [client] und [secret] legt der Nutzer selbst bei Google an, in Scart steckt kein eigener Zugang. Das Recht dazu
 * ("drive.file") gilt nur fuer Dateien, die Scart selbst angelegt hat.
 */
data class DriveAccount(val client: String, val secret: String, val refresh: String, val site: GoogleSite = GoogleSite()) : OwnAccount {
    override val base get() = site.api
    override val service get() = "Google Drive"

    /** Der kurzlebige Schluessel, der an jeder Anfrage haengt, und wann er ablaeuft. */
    private var token: String? = null
    private var until = 0L

    override fun sign(r: Request) = r

    override fun proceed(chain: Interceptor.Chain, r: Request): Response {
        val first = chain.proceed(r.with(token(chain, null)))
        if (first.code != 401) return first
        // Google hat den Schluessel vorzeitig fuer ungueltig erklaert. Einmal neu, dann gilt die Antwort.
        first.close()
        return chain.proceed(r.with(token(chain, first.request.header("Authorization"))))
    }

    private fun Request.with(token: String) = newBuilder().header("Authorization", token).build()

    @Synchronized private fun token(chain: Interceptor.Chain, bad: String?): String {
        token?.let { if (it != bad && System.nanoTime() < until) return it }
        val body = FormBody.Builder().add("client_id", client).add("client_secret", secret).add("refresh_token", refresh).add("grant_type", "refresh_token").build()
        chain.proceed(Request.Builder().url(site.login.newBuilder().addPathSegment("token").build()).post(body).build()).use { r ->
            // Der Zugang wurde bei Google entfernt oder ist abgelaufen.
            if (r.code == 400 || r.code == 401) throw SourceException(msg(R.string.drive_expired))
            if (!r.isSuccessful) throw IOException()
            val j = json(r)
            until = System.nanoTime() + (j.optLong("expires_in", 3600) - 120) * 1_000_000_000
            return ("Bearer " + j.optString("access_token")).also { token = it }
        }
    }

    fun save() = JSONArray(listOf(client, secret, refresh, site.login.toString(), site.api.toString())).toString()

    // Damit Zugangsdaten nicht versehentlich in Protokollen landen.
    override fun toString() = "DriveAccount"

    companion object {
        fun load(text: String): DriveAccount = JSONArray(text).let {
            DriveAccount(it.getString(0), it.getString(1), it.getString(2), GoogleSite(it.getString(3).toHttpUrl(), it.getString(4).toHttpUrl()))
        }
    }
}

private fun json(r: Response): JSONObject = try {
    JSONObject(r.body.string())
} catch (e: JSONException) {
    JSONObject()
}

/** Macht aus Netzfehlern Meldungen, mit denen man etwas anfangen kann. */
private suspend fun <T> google(block: () -> T): T = try {
    runInterruptible(Dispatchers.IO, block)
} catch (e: SourceException) {
    throw e
} catch (e: NoVpnException) {
    throw SourceException(msg(R.string.no_vpn), e)
} catch (e: IOException) {
    throw SourceException(msg(R.string.drive_down), e)
}

/** Anmeldung wie am Fernseher ueblich: Google nennt einen Code, den man am Handy eingibt. */
class DriveLogin(private val http: OkHttpClient, private val client: String, private val secret: String, private val site: GoogleSite = GoogleSite()) {
    class Code(val text: String, val page: String, internal val device: String, val pause: Long, val rounds: Int)

    suspend fun code(): Code = google {
        ask("device/code", "client_id" to client, "scope" to SCOPE).use { r ->
            val j = json(r)
            if (!r.isSuccessful) throw SourceException(msg(if (r.code in 400..499) R.string.drive_client_wrong else R.string.drive_down))
            val pause = j.optLong("interval", 5).coerceIn(1, 60)
            Code(j.optString("user_code"), j.optString("verification_url"), j.optString("device_code"), pause * 1000, (j.optLong("expires_in", 1800) / pause).toInt())
        }
    }

    /** null, solange der Code noch nicht eingegeben ist. */
    suspend fun account(code: Code): DriveAccount? = google {
        ask("token", "client_id" to client, "client_secret" to secret, "device_code" to code.device, "grant_type" to "urn:ietf:params:oauth:grant-type:device_code").use { r ->
            val j = json(r)
            if (r.isSuccessful) {
                // Das Haekchen bei Drive laesst sich beim Zustimmen weglassen.
                if (SCOPE !in j.optString("scope")) throw SourceException(msg(R.string.drive_no_right))
                return@google DriveAccount(client, secret, j.optString("refresh_token"), site)
            }
            when (j.optString("error")) {
                "authorization_pending", "slow_down" -> null
                "access_denied" -> throw SourceException(msg(R.string.drive_denied))
                "expired_token", "invalid_grant" -> throw SourceException(msg(R.string.drive_late))
                "invalid_client" -> throw SourceException(msg(R.string.drive_client_wrong))
                else -> throw IOException()
            }
        }
    }

    private fun ask(path: String, vararg fields: Pair<String, String>): Response {
        val body = FormBody.Builder().apply { fields.forEach { (k, v) -> add(k, v) } }.build()
        return http.newCall(Request.Builder().url(site.login.newBuilder().addPathSegments(path).build()).post(body).build()).execute()
    }

    private companion object {
        const val SCOPE = "https://www.googleapis.com/auth/drive.file"
    }
}

/** Die Filme, die Scart in Google Drive gelegt hat, und wie neue dorthin kommen. Die Anmeldung haengt [DavAuth] an. */
class Drive(private val http: OkHttpClient, private val account: DriveAccount) {
    private val files = account.site.api.newBuilder().addPathSegments("drive/v3/files").build()

    /** Fuer lange Uebertragungen auf langsamen Leitungen. */
    private val slow by lazy {
        http.newBuilder().writeTimeout(java.time.Duration.ofSeconds(60)).readTimeout(java.time.Duration.ofSeconds(120)).build()
    }

    /** Freier Platz, null, wenn er nicht begrenzt ist. */
    suspend fun free(): Long? = google {
        val at = account.site.api.newBuilder().addPathSegments("drive/v3/about").addQueryParameter("fields", "storageQuota(limit,usage)").build()
        val quota = get(at).optJSONObject("storageQuota") ?: JSONObject()
        if (quota.has("limit")) (quota.optLong("limit") - quota.optLong("usage")).coerceAtLeast(0) else null
    }

    suspend fun videos(): List<DavEntry> = google {
        list("trashed = false and mimeType contains 'video/'").map { f ->
            DavEntry(
                files.newBuilder().addPathSegment(f.getString("id")).addQueryParameter("alt", "media").build(), f.optString("name"), false, f.optLong("size"),
                runCatching { Instant.parse(f.optString("modifiedTime")).toEpochMilli() }.getOrDefault(0),
            )
        }.filter { it.size > 0 }
    }

    private fun list(what: String): List<JSONObject> {
        val out = ArrayList<JSONObject>()
        var next: String? = null
        do {
            val at = files.newBuilder().addQueryParameter("q", what).addQueryParameter("pageSize", "1000").addQueryParameter("spaces", "drive")
                .addQueryParameter("fields", "nextPageToken,files(id,name,size,modifiedTime)").apply { next?.let { addQueryParameter("pageToken", it) } }.build()
            val j = get(at)
            val some = j.optJSONArray("files") ?: JSONArray()
            for (i in 0 until some.length()) out += some.getJSONObject(i)
            next = j.optString("nextPageToken").ifEmpty { null }
        } while (next != null && out.size < 20_000)
        return out
    }

    private fun get(at: HttpUrl): JSONObject = http.newCall(Request.Builder().url(at).build()).execute().use { r -> json(r.checked()) }

    private fun Response.checked(): Response = apply {
        if (isSuccessful) return@apply
        val j = json(this)
        throw refused(code, j) ?: IOException()
    }

    private fun refused(code: Int, j: JSONObject): SourceException? {
        val e = j.optJSONObject("error")
        val reason = e?.optJSONArray("errors")?.optJSONObject(0)?.optString("reason").orEmpty()
        return when {
            reason == "storageQuotaExceeded" -> SourceException(msg(R.string.drive_full))
            // Die Drive-Schnittstelle ist im Projekt des Nutzers noch nicht eingeschaltet.
            reason == "accessNotConfigured" || reason == "SERVICE_DISABLED" -> SourceException(msg(R.string.drive_api_off))
            code == 401 -> SourceException(msg(R.string.drive_expired))
            else -> null
        }
    }

    /** Woher das Hochladen seine Daten nimmt. [ready] wartet, bis ab einer Stelle so viele Bytes da sind. */
    interface Supply {
        val file: File
        val size: Long
        suspend fun ready(at: Long, count: Long)
    }

    /**
     * Laedt in Stuecken hoch, waehrend die Datei noch waechst. Bricht es ab, macht der naechste Aufruf mit derselben [session] dort weiter,
     * eine Woche lang. [keep] bekommt sie, sobald es sie gibt.
     */
    suspend fun upload(name: String, supply: Supply, session: String?, keep: (String) -> Unit, onProgress: (Long) -> Unit) = withContext(Dispatchers.IO) {
        if (session == null && google { list("trashed = false and name = '${name.replace("\\", "\\\\").replace("'", "\\'")}'") }.any { it.optLong("size") == supply.size }) return@withContext
        var where = session?.toHttpUrlOrNull()?.takeIf { it.host == account.site.api.host }
        // Wie viel Google davon schon hat. null heisst: erst fragen.
        var at: Long? = null
        var tries = 0
        while (true) {
            coroutineContext.ensureActive()
            try {
                val to = where ?: google { begin(name, supply.size) }.also { where = it; at = 0; keep(it.toString()) }
                val from = at ?: google { put(to, null, 0, 0, supply.size) }.also { at = it }
                if (from >= supply.size) return@withContext
                onProgress(from)
                val count = minOf(CHUNK, supply.size - from)
                supply.ready(from, count)
                val next = google { put(to, supply.file, from, count, supply.size) }
                if (next > from) tries = 0 else if (++tries > PATIENCE) throw SourceException(msg(R.string.drive_down))
                at = next
            } catch (e: Gone) {
                if (++tries > PATIENCE) throw SourceException(msg(R.string.drive_down))
                where = null
            } catch (e: SourceException) {
                // Nur Netzfehler lohnen einen neuen Versuch. Ohne VPN ist es vorbei.
                if (e.cause !is IOException || e.cause is NoVpnException || ++tries > PATIENCE) throw e
                delay(minOf(60_000L, pause shl tries))
                at = null
            }
        }
    }

    /** Nur Tests warten kuerzer. */
    internal var pause = 1_000L

    /** Diese Uebertragung kennt Google nicht mehr. */
    private class Gone : RuntimeException()

    private fun begin(name: String, size: Long): HttpUrl {
        val type = TYPES[name.substringAfterLast('.').lowercase()] ?: "video/mp4"
        val about = JSONObject().put("name", name).put("mimeType", type).put("parents", JSONArray(listOf(folder())))
        val at = account.site.api.newBuilder().addPathSegments("upload/drive/v3/files").addQueryParameter("uploadType", "resumable").build()
        val r = Request.Builder().url(at).header("X-Upload-Content-Type", type).header("X-Upload-Content-Length", "$size").post(about.toString().toRequestBody(JSON)).build()
        return http.newCall(r).execute().use { it.checked().header("Location")?.toHttpUrlOrNull()?.takeIf { l -> l.host == account.site.api.host } ?: throw IOException() }
    }

    /** Alles liegt in einem Ordner "Scart". Legt der Nutzer ihn weg, entsteht ein neuer. */
    private fun folder(): String {
        val kind = "application/vnd.google-apps.folder"
        list("trashed = false and mimeType = '$kind' and name = 'Scart'").firstOrNull()?.let { return it.getString("id") }
        val body = JSONObject().put("name", "Scart").put("mimeType", kind).toString().toRequestBody(JSON)
        return http.newCall(Request.Builder().url(files).post(body).build()).execute().use { json(it.checked()).getString("id") }
    }

    /** Schickt ein Stueck, ohne [file] fragt es nur nach dem Stand. Liefert, wie viel Google insgesamt hat. */
    private fun put(to: HttpUrl, file: File?, from: Long, count: Long, size: Long): Long {
        val range = if (file == null) "bytes */$size" else "bytes $from-${from + count - 1}/$size"
        val body = if (file == null) ByteArray(0).toRequestBody() else Slice(file, from, count)
        return slow.newCall(Request.Builder().url(to).header("Content-Range", range).put(body).build()).execute().use { r ->
            when (r.code) {
                200, 201 -> size
                308 -> r.header("Range")?.substringAfterLast('-')?.toLongOrNull()?.plus(1) ?: 0
                404, 410 -> throw Gone()
                else -> throw refused(r.code, json(r)) ?: IOException()
            }
        }
    }

    private class Slice(private val file: File, private val from: Long, private val count: Long) : RequestBody() {
        override fun contentType() = null
        override fun contentLength() = count
        override fun writeTo(sink: BufferedSink) {
            RandomAccessFile(file, "r").use { f ->
                f.seek(from)
                val buffer = ByteArray(64 * 1024)
                var left = count
                while (left > 0) {
                    val n = f.read(buffer, 0, minOf(left, buffer.size.toLong()).toInt())
                    if (n < 0) throw IOException()
                    sink.write(buffer, 0, n)
                    left -= n
                }
            }
        }
    }

    companion object {
        /** Google verlangt Vielfache von 256 KB. */
        internal const val CHUNK = 8L * 1024 * 1024
        private const val PATIENCE = 8
        private val JSON = "application/json; charset=utf-8".toMediaType()
        private val TYPES = mapOf(
            "mkv" to "video/x-matroska", "mp4" to "video/mp4", "m4v" to "video/mp4", "avi" to "video/x-msvideo", "mov" to "video/quicktime", "webm" to "video/webm",
            "ts" to "video/mp2t", "m2ts" to "video/mp2t", "mpg" to "video/mpeg", "mpeg" to "video/mpeg", "wmv" to "video/x-ms-wmv", "ogv" to "video/ogg",
        )

        /** Ein Name, der auch in Drive gut aussieht und den Scart spaeter wieder versteht: "Metropolis (1927).mp4". */
        fun name(path: String): String {
            val n = OwnNames.parse(path)
            val year = n.year?.let { " ($it)" }.orEmpty()
            val part = n.season?.let { " S%02dE%02d".format(java.util.Locale.ROOT, it, n.number) + n.episode?.let { e -> " - $e" }.orEmpty() }.orEmpty()
            val tags = if (n.tags.isEmpty()) "" else " ${n.tags}"
            return (n.name + year + part + tags).replace(Regex("[/\\\\\\p{Cntrl}]"), " ").trim() + "." + path.substringAfterLast('.').lowercase()
        }
    }
}
