package de.scart.tv.data

import android.net.Uri
import android.util.JsonReader
import android.util.JsonToken
import de.scart.tv.Msg
import de.scart.tv.R
import de.scart.tv.msg
import de.scart.tv.net.NoVpnException
import java.io.IOException
import java.io.Reader
import java.io.StringReader
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

/** Fehler mit einem Text, der so angezeigt werden darf. Enthaelt nie Adresse oder Zugangsdaten. */
class SourceException(val text: Msg, cause: Throwable? = null) : IOException(null, cause) {
    override val message get() = text.toString()
}

data class Account(val base: HttpUrl, val user: String, val pass: String) {
    val encrypted get() = base.isHttps

    // Damit Zugangsdaten nicht versehentlich in Protokollen landen.
    override fun toString() = "Account(${base.host})"

    companion object {
        /**
         * Nimmt "host:port", eine volle Adresse oder einen kompletten get.php-Link mit Zugangsdaten.
         * Ohne Schema gilt https, auf http wechselt nur der Nutzer selbst.
         */
        fun parse(server: String, user: String, pass: String): Account? {
            val text = server.trim()
            if (text.isEmpty()) return null
            val url = (if ("://" in text) text else "https://$text").toHttpUrlOrNull() ?: return null
            val u = user.trim().ifEmpty { url.queryParameter("username").orEmpty() }
            val p = pass.trim().ifEmpty { url.queryParameter("password").orEmpty() }
            if (u.isEmpty() || p.isEmpty()) return null
            var path = url.encodedPath.trimEnd('/')
            if (path.endsWith(".php")) path = path.substringBeforeLast('/')
            val base = url.newBuilder().encodedPath("$path/").query(null).fragment(null)
                .username("").password("").build()
            return Account(base, u, p)
        }
    }
}

data class AccountInfo(val expires: Long?)

class Xtream(private val http: OkHttpClient, private val account: Account) {

    suspend fun login(): AccountInfo = call(null) { reader ->
        val info = try {
            JSONObject(reader.readText()).getJSONObject("user_info")
        } catch (e: org.json.JSONException) {
            throw SourceException(msg(R.string.source_not_xtream), e)
        }
        if (info.optString("auth") != "1") throw SourceException(msg(R.string.login_wrong))
        val status = info.optString("status", "Active")
        if (!status.equals("Active", true) && status.isNotEmpty() && status != "null") {
            throw SourceException(msg(R.string.account_inactive, status.take(20)))
        }
        AccountInfo(info.optString("exp_date").toLongOrNull()?.times(1000))
    }

    /** Liest eine Liste Eintrag fuer Eintrag, damit auch sehr grosse Listen in den Speicher passen. */
    suspend fun list(action: String, keys: Set<String>, onItem: (Map<String, String>) -> Unit) =
        call(action) { readList(it, keys, onItem) }

    suspend fun details(action: String, idName: String, id: Long): JSONObject =
        call(action, idName to id.toString()) { reader ->
            val text = reader.readText()
            try {
                JSONObject(text)
            } catch (e: org.json.JSONException) {
                // Manche Server liefern [] statt eines Objekts, wenn sie nichts wissen.
                JSONObject()
            }
        }

    fun streamUrl(kind: Int, id: Long, ext: String): String =
        account.base.newBuilder()
            .addPathSegment(when (kind) { MOVIE -> "movie"; SERIES -> "series"; else -> "live" })
            .addPathSegment(account.user).addPathSegment(account.pass)
            .addPathSegment("$id.${ext.ifEmpty { "mp4" }}")
            .build().toString()

    /** Eine vergangene Sendung. [start] steht in der Zeit des Servers, wie er sie im Programm angibt. */
    fun archiveUrl(id: Long, start: LocalDateTime, minutes: Long): String =
        account.base.newBuilder().addPathSegment("timeshift").addPathSegment(account.user).addPathSegment(account.pass)
            .addPathSegment("$minutes").addPathSegment(ARCHIVE_TIME.format(start)).addPathSegment("$id.ts").build().toString()

    private suspend fun <T> call(action: String?, extra: Pair<String, String>? = null, read: (Reader) -> T): T {
        val url = account.base.newBuilder().addPathSegment("player_api.php")
            .addQueryParameter("username", account.user)
            .addQueryParameter("password", account.pass)
        if (action != null) url.addQueryParameter("action", action)
        if (extra != null) url.addQueryParameter(extra.first, extra.second)
        if (action == "get_short_epg") url.addQueryParameter("limit", "96")
        val request = Request.Builder().url(url.build()).build()
        return runInterruptible(Dispatchers.IO) {
            try {
                http.newCall(request).execute().use { r ->
                    when {
                        r.code == 401 || r.code == 403 ->
                            throw SourceException(msg(R.string.source_refused, r.code))
                        r.code == 404 -> throw SourceException(msg(R.string.source_none))
                        !r.isSuccessful -> throw SourceException(msg(R.string.source_error, r.code))
                    }
                    read(r.body.charStream())
                }
            } catch (e: SourceException) {
                throw e
            } catch (e: NoVpnException) {
                throw SourceException(msg(R.string.no_vpn), e)
            } catch (e: java.io.InterruptedIOException) {
                throw SourceException(msg(R.string.source_silent), e)
            } catch (e: java.net.UnknownHostException) {
                throw SourceException(msg(R.string.source_unknown), e)
            } catch (e: javax.net.ssl.SSLException) {
                throw SourceException(msg(R.string.source_no_https), e)
            } catch (e: java.net.ConnectException) {
                throw SourceException(msg(R.string.source_down), e)
            } catch (e: IOException) {
                throw SourceException(msg(R.string.source_lost), e)
            } catch (e: IllegalStateException) {
                throw SourceException(msg(R.string.source_unreadable), e)
            }
        }
    }

    companion object {
        private val ARCHIVE_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd:HH-mm", Locale.ROOT)

        fun readList(input: Reader, keys: Set<String>, onItem: (Map<String, String>) -> Unit) {
            val json = JsonReader(input).apply { isLenient = true }
            when (json.peek()) {
                JsonToken.BEGIN_ARRAY -> {
                    json.beginArray()
                    while (json.hasNext()) item(json, keys, onItem)
                    json.endArray()
                }
                // Einige Server liefern {"0":{...},"1":{...}}.
                JsonToken.BEGIN_OBJECT -> {
                    json.beginObject()
                    while (json.hasNext()) {
                        json.nextName()
                        item(json, keys, onItem)
                    }
                    json.endObject()
                }
                else -> Unit
            }
        }

        private fun item(json: JsonReader, keys: Set<String>, onItem: (Map<String, String>) -> Unit) {
            if (json.peek() != JsonToken.BEGIN_OBJECT) return json.skipValue()
            val out = HashMap<String, String>()
            json.beginObject()
            while (json.hasNext()) {
                val name = json.nextName()
                if (name !in keys) json.skipValue() else scalar(json)?.let { out[name] = it }
            }
            json.endObject()
            onItem(out)
        }

        /** Zahl, Text und Wahrheitswert als Text, von einer Liste der erste Eintrag. */
        private fun scalar(json: JsonReader): String? = when (json.peek()) {
            JsonToken.STRING, JsonToken.NUMBER -> json.nextString().trim().ifEmpty { null }
            JsonToken.BOOLEAN -> json.nextBoolean().toString()
            JsonToken.BEGIN_ARRAY -> {
                var first: String? = null
                json.beginArray()
                while (json.hasNext()) {
                    if (first == null && json.peek() == JsonToken.STRING) first = json.nextString().trim().ifEmpty { null }
                    else json.skipValue()
                }
                json.endArray()
                first
            }
            else -> {
                json.skipValue()
                null
            }
        }

        fun readList(text: String, keys: Set<String>) =
            buildList<Map<String, String>> { readList(StringReader(text), keys) { add(it) } }
    }
}

/** Laesst nur http(s)-Bilder zu, damit eine Quelle keine lokalen Dateien ansprechen kann. */
fun imageUrl(s: String?): String? =
    s?.trim()?.takeIf { it.startsWith("http://", true) || it.startsWith("https://", true) }
        ?.takeIf { Uri.parse(it).host?.isNotEmpty() == true }
