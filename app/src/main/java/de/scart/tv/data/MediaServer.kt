package de.scart.tv.data

import de.scart.tv.R
import de.scart.tv.msg
import de.scart.tv.net.HomeBlockedException
import de.scart.tv.net.NoVpnException
import java.io.IOException
import java.security.MessageDigest
import java.time.Instant
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

enum class ServerKind { Jellyfin, Emby, Plex }

/**
 * Anmeldung bei einem Medienserver. Das Passwort wird nicht aufgehoben, nur der Schluessel, den der Server dafuer ausgibt.
 * [device] hat Scart selbst ausgewuerfelt, der Server haelt damit die Geraete auseinander.
 */
data class ServerAccount(
    val kind: ServerKind, override val base: HttpUrl, val token: String,
    /** Nummer des Benutzers, bei Plex leer. */
    val user: String,
    /** Kennung des Servers. Titel zweier Server duerfen nie dieselbe Nummer tragen. */
    val server: String,
    val device: String,
    /** Nur bei Plex: der Schluessel fuers Konto. Damit laesst sich eine neue Adresse des Servers erfragen. */
    val login: String = "",
) : OwnAccount {
    override val service get() = kind.name

    val mark by lazy { "j" + MessageDigest.getInstance("SHA-256").digest(server.toByteArray()).take(3).joinToString("") { "%02x".format(it) } }

    override fun sign(r: Request): Request {
        if (kind != ServerKind.Plex) return r.newBuilder().header("Authorization", identity(kind, device, token)).build()
        // In der Adresse statt im Kopf: Dort liesse OkHttp den Schluessel auch bei einer Umleitung auf fremde Rechner stehen.
        val url = r.url.newBuilder().setQueryParameter("X-Plex-Client-Identifier", device).setQueryParameter("X-Plex-Product", "Scart")
        if (token.isNotEmpty()) url.setQueryParameter("X-Plex-Token", token)
        return r.newBuilder().url(url.build()).build()
    }

    fun save() = JSONArray(listOf(kind.name, base.toString(), token, user, server, device, login)).toString()

    // Damit Zugangsdaten nicht versehentlich in Protokollen landen.
    override fun toString() = "ServerAccount(${kind.name}, ${base.host})"

    companion object {
        fun load(text: String): ServerAccount? = JSONArray(text).let { a ->
            val kind = ServerKind.entries.find { it.name == a.getString(0) } ?: return null
            ServerAccount(kind, a.getString(1).toHttpUrlOrNull() ?: return null, a.getString(2), a.getString(3), a.getString(4), a.getString(5), a.getString(6))
        }

        fun identity(kind: ServerKind, device: String, token: String = "") =
            (if (kind == ServerKind.Emby) "Emby" else "MediaBrowser") + " Client=\"Scart\", Device=\"Fire TV\", DeviceId=\"$device\", Version=\"1\"" +
                if (token.isEmpty()) "" else ", Token=\"$token\""

        /**
         * Ohne Schema gilt https, nur im Heimnetz http: Dort haben Medienserver selten ein Zertifikat. Ohne Port ist es dann
         * der uebliche, 8096.
         */
        fun address(text: String): HttpUrl? {
            val t = text.trim()
            if (t.isEmpty()) return null
            if ("://" in t) return t.toHttpUrlOrNull()?.let(::folder)
            val url = "http://$t".toHttpUrlOrNull() ?: return null
            if (!atHome(url.host)) return "https://$t".toHttpUrlOrNull()?.let(::folder)
            val port = Regex("^[^/]*:\\d+").containsMatchIn(t)
            return folder(if (port) url else url.newBuilder().port(8096).build())
        }

        private fun folder(url: HttpUrl) = url.newBuilder().encodedPath(url.encodedPath.removeSuffix("/web/index.html").trimEnd('/').removeSuffix("/web") + "/")
            .query(null).fragment(null).username("").password("").build()

        internal fun atHome(host: String) = '.' !in host || host.endsWith(".local") || host.endsWith(".lan") || host.endsWith(".fritz.box") ||
            Regex("(?:10|127|192\\.168|172\\.(?:1[6-9]|2\\d|3[01]))\\.[\\d.]+").matches(host)
    }
}

/** Was der Server ueber das Schauen weiss. [at] fehlt, wenn er die Zeit nicht nennt. */
data class Seen(
    val key: String, val titleKey: String, val season: Int?, val number: Int?, val position: Long, val duration: Long, val finished: Boolean, val at: Long?,
)

enum class Watching { Start, Playing, Stop }

/** Jellyfin, Emby oder Plex. Abgespielt wird immer die Originaldatei, umgerechnet wird nichts. */
class MediaServer(private val http: OkHttpClient, val account: ServerAccount) {
    private val plex = account.kind == ServerKind.Plex
    private val home = "Users/${account.user}"

    suspend fun check() {
        if (plex) ask("library/sections") else ask("$home/Items", "Limit" to "0")
    }

    /** Alle Filme und Serien, dazu, was der Server zu Filmen schon weiss. */
    suspend fun titles(storage: Storage, gen: Long, onCount: (Int) -> Unit): Pair<List<Title>, List<Seen>> {
        val out = ArrayList<Title>()
        val seen = ArrayList<Seen>()
        suspend fun pages(ask: suspend (Int) -> List<JSONObject>) {
            var from = 0
            while (from < MAX) {
                val page = ask(from)
                for (j in page) {
                    val t = title(j, storage, gen) ?: continue
                    out += t
                    if (!t.series) seen(j)?.let(seen::add)
                }
                from += page.size
                onCount(out.size)
                if (page.size < PAGE) break
            }
        }
        if (plex) for (s in sections()) pages { plexPage("library/sections/${s.text("key")}/all", it, "includeGuids" to "1") }
        else pages { from ->
            ask(
                "$home/Items", "Recursive" to "true", "IncludeItemTypes" to "Movie,Series", "Fields" to FIELDS, "SortBy" to "SortName",
                "EnableImageTypes" to "Primary,Backdrop", "StartIndex" to "$from", "Limit" to "$PAGE",
            ).optJSONArray("Items").objects()
        }
        return out to seen
    }

    suspend fun episodes(titleKey: String): Pair<List<Episode>, List<Seen>> {
        val id = id(titleKey)
        val all = if (plex) ask("library/metadata/$id/allLeaves").metadata()
        else ask("Shows/$id/Episodes", "UserId" to account.user, "Fields" to FIELDS).optJSONArray("Items").objects()
        return all.mapNotNull { episode(it, titleKey) } to all.mapNotNull(::seen)
    }

    /** Zuletzt angefangene und gesehene Folgen. Die uebrigen kommen, sobald jemand ihre Serie oeffnet. */
    suspend fun recent(): List<Seen> = when {
        plex -> sections().filter { it.text("type") == "show" }
            .flatMap { plexPage("library/sections/${it.text("key")}/all", 0, "type" to "4", "sort" to "lastViewedAt:desc", size = RECENT) }
        else -> ask("$home/Items/Resume", "Recursive" to "true", "MediaTypes" to "Video", "Limit" to "$RECENT", "Fields" to FIELDS).optJSONArray("Items").objects() +
            ask(
                "$home/Items", "Recursive" to "true", "IncludeItemTypes" to "Episode", "Filters" to "IsPlayed", "SortBy" to "DatePlayed", "SortOrder" to "Descending",
                "Limit" to "$RECENT", "Fields" to FIELDS,
            ).optJSONArray("Items").objects()
    }.mapNotNull(::seen).distinctBy { it.key }

    /** Meldet, was hier laeuft. [session] haelt eine Wiedergabe zusammen, Emby besteht darauf. */
    suspend fun report(key: String, position: Long, duration: Long, state: Watching, session: String) {
        val id = id(key)
        if (plex) {
            ask(
                ":/timeline", "ratingKey" to id, "key" to "/library/metadata/$id", "state" to if (state == Watching.Stop) "stopped" else "playing",
                "time" to "$position", "duration" to "$duration",
            )
            return
        }
        val path = when (state) { Watching.Start -> ""; Watching.Playing -> "/Progress"; Watching.Stop -> "/Stopped" }
        val body = JSONObject().put("ItemId", id).put("MediaSourceId", id).put("PlaySessionId", session).put("PositionTicks", position * TICKS)
            .put("CanSeek", true).put("PlayMethod", "DirectStream")
        ask("Sessions/Playing$path", body = body, method = "POST")
    }

    /** Gesehen oder nicht. "Nicht gesehen" nimmt auch die gemerkte Stelle weg. */
    suspend fun mark(key: String, on: Boolean) {
        val id = id(key)
        if (plex) ask(if (on) ":/scrobble" else ":/unscrobble", "key" to id, "identifier" to "com.plexapp.plugins.library")
        else ask("$home/PlayedItems/$id", method = if (on) "POST" else "DELETE")
    }

    /** Pfade stehen ohne Rechner in der Datenbank: Der Server kann umziehen, bei Plex tut er es oft. */
    fun url(path: String) = account.base.resolve(path.trimStart('/'))?.toString() ?: account.base.toString()

    private fun id(key: String) = key.drop(account.mark.length + 1)

    private suspend fun sections() = ask("library/sections").optJSONObject("MediaContainer")?.optJSONArray("Directory").objects().filter { it.text("type") in setOf("movie", "show") }

    private suspend fun plexPage(path: String, from: Int, vararg query: Pair<String, String>, size: Int = PAGE) =
        ask(path, *query, "X-Plex-Container-Start" to "$from", "X-Plex-Container-Size" to "$size").metadata()

    private fun JSONObject.metadata() = optJSONObject("MediaContainer")?.optJSONArray("Metadata").objects()

    private fun title(j: JSONObject, storage: Storage, gen: Long): Title? {
        val series = (j.text("Type") ?: j.text("type"))?.lowercase().let { if (it == "series" || it == "show") true else if (it == "movie") false else return null }
        val id = j.text(if (plex) "ratingKey" else "Id") ?: return null
        val year = j.optInt(if (plex) "year" else "ProductionYear").takeIf { it > 0 }
        // Ohne eigene Angaben nehmen die Server den Ordnernamen, samt Jahr.
        val name = (j.text(if (plex) "title" else "Name") ?: return null).let { n -> if (year != null) n.removeSuffix(" ($year)") else n }
        val part = if (plex) part(j) else "Videos/$id/stream?static=true"
        if (!series && part == null) return null
        return Title(
            account.mark + (if (series) "s" else "m") + id, if (series) storage.series else storage.movie, 0, name, Names.fold(name), year,
            poster = if (plex) picture(j.text("thumb"), 342, 513) else if (j.optJSONObject("ImageTags")?.has("Primary") == true) url("Items/$id/Images/Primary?maxWidth=342&quality=90") else null,
            backdrop = if (plex) picture(j.text("art"), 1280, 720) else if (j.optJSONArray("BackdropImageTags").let { it != null && it.length() > 0 }) url("Items/$id/Images/Backdrop/0?maxWidth=1280&quality=90") else null,
            plot = j.text(if (plex) "summary" else "Overview"),
            genre = (if (plex) j.optJSONArray("Genre").objects().mapNotNull { it.text("tag") } else j.optJSONArray("Genres").let { a -> List(a?.length() ?: 0) { a!!.optString(it) } })
                .take(3).joinToString(", ").ifEmpty { null },
            rating = (if (plex) j.optDouble("audienceRating", j.optDouble("rating")) else j.optDouble("CommunityRating")).takeIf { it > 0 && it <= 10 },
            added = if (plex) j.optLong("addedAt") else (time(j.text("DateCreated")) ?: 0) / 1000,
            categoryId = "", ext = "",
            tmdbId = if (plex) j.optJSONArray("Guid").objects().firstNotNullOfOrNull { it.text("id")?.substringAfter("tmdb://", "")?.toIntOrNull() }
            else j.optJSONObject("ProviderIds")?.let { it.text("Tmdb") ?: it.text("tmdb") }?.toIntOrNull(),
            gen = gen, raw = name, path = if (series) "" else part!!,
        )
    }

    private fun episode(j: JSONObject, titleKey: String): Episode? {
        val id = j.text(if (plex) "ratingKey" else "Id") ?: return null
        // Fehlende Folgen fuehren Jellyfin und Emby als leere Eintraege.
        if (j.text("LocationType") == "Virtual") return null
        val number = j.optInt(if (plex) "index" else "IndexNumber", -1).takeIf { it >= 0 } ?: return null
        return Episode(
            account.mark + "e" + id, titleKey, 0, j.optInt(if (plex) "parentIndex" else "ParentIndexNumber", 1), number, name(j.text(if (plex) "title" else "Name")),
            j.text(if (plex) "summary" else "Overview"),
            if (plex) picture(j.text("thumb"), 432, 243) else if (j.optJSONObject("ImageTags")?.has("Primary") == true) url("Items/$id/Images/Primary?maxWidth=432&quality=90") else null,
            (length(j) / 60_000).toInt().takeIf { it > 0 }, "", if (plex) part(j) ?: return null else "Videos/$id/stream?static=true",
        )
    }

    private fun seen(j: JSONObject): Seen? {
        val kind = (j.text("Type") ?: j.text("type"))?.lowercase()
        val id = j.text(if (plex) "ratingKey" else "Id") ?: return null
        val data = if (plex) j else j.optJSONObject("UserData") ?: return null
        val position = if (plex) j.optLong("viewOffset") else data.optLong("PlaybackPositionTicks") / TICKS
        // Wer noch einmal anfaengt, hat beides: gesehen und eine Stelle. Dann zaehlt die Stelle.
        val done = position == 0L && if (plex) j.optInt("viewCount") > 0 else data.optBoolean("Played")
        if (position == 0L && !done) return null
        val at = if (plex) j.optLong("lastViewedAt").takeIf { it > 0 }?.times(1000) else time(data.text("LastPlayedDate"))
        val length = length(j).takeIf { it > 0 } ?: 1
        if (kind == "movie") return (account.mark + "m" + id).let { Seen(it, it, null, null, if (done) length else position, length, done, at) }
        if (kind != "episode") return null
        val show = j.text(if (plex) "grandparentRatingKey" else "SeriesId") ?: return null
        val number = j.optInt(if (plex) "index" else "IndexNumber", -1).takeIf { it >= 0 } ?: return null
        return Seen(
            account.mark + "e" + id, account.mark + "s" + show, j.optInt(if (plex) "parentIndex" else "ParentIndexNumber", 1), number,
            if (done) length else position, length, done, at,
        )
    }

    private fun length(j: JSONObject) = if (plex) j.optLong("duration") else j.optLong("RunTimeTicks") / TICKS
    private fun part(j: JSONObject) = j.optJSONArray("Media").objects().firstNotNullOfOrNull { it.optJSONArray("Part").objects().firstOrNull()?.text("key") }

    /** Plex rechnet Bilder auf die gewuenschte Groesse herunter, die Originale sind oft riesig. */
    private fun picture(path: String?, w: Int, h: Int) = path?.let {
        account.base.newBuilder().addPathSegments("photo/:/transcode").addQueryParameter("width", "$w").addQueryParameter("height", "$h").addQueryParameter("minSize", "1").addQueryParameter("url", it).build().toString()
    }

    private suspend fun ask(path: String, vararg query: Pair<String, String>, method: String = "GET", body: JSONObject? = null): JSONObject {
        val url = account.base.resolve("./$path")!!.newBuilder().apply { query.forEach { (k, v) -> addQueryParameter(k, v) } }.build()
        return call(http, account.kind, account.sign(request(url, method, body)), R.string.server_expired)
    }

    companion object {
        private const val PAGE = 500
        private const val MAX = 50_000
        private const val RECENT = 60
        /** Jellyfin und Emby zaehlen in Zehntel Mikrosekunden. */
        private const val TICKS = 10_000L
        private const val FIELDS = "ProviderIds,Overview,Genres,DateCreated,UserDataLastPlayedDate"
        private val JSON = "application/json".toMediaType()

        private fun time(s: String?): Long? = s?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() }

        /** "Folge 3" schreibt Scart selbst, und "Serie - S01E03" ist nur der Dateiname. */
        internal fun name(raw: String?): String {
            val s = raw.orEmpty().trim()
            if (Regex("(?:Episode|Folge) \\d+", RegexOption.IGNORE_CASE).matches(s)) return ""
            return if (Regex("S\\d{1,3}\\s*E\\d{1,4}", RegexOption.IGNORE_CASE).containsMatchIn(s)) Library.episodeName(s) else s
        }

        private fun request(url: HttpUrl, method: String = "GET", body: JSONObject? = null) = Request.Builder().url(url).header("Accept", "application/json")
            .method(method, if (method == "POST") body?.toString().orEmpty().toRequestBody(JSON) else null).build()

        /** [refused] ist die Meldung, wenn der Server die Anmeldung nicht annimmt. */
        private suspend fun call(http: OkHttpClient, kind: ServerKind, request: Request, refused: Int): JSONObject = runInterruptible(Dispatchers.IO) {
            val name = kind.name
            try {
                http.newCall(request).execute().use { r ->
                    val text = r.body.string()
                    when {
                        r.code == 401 || r.code == 403 -> throw SourceException(msg(refused, name))
                        r.code == 404 -> throw SourceException(msg(R.string.server_none, name))
                        !r.isSuccessful -> throw SourceException(msg(R.string.server_error, name, r.code))
                        text.isBlank() -> JSONObject()
                        else -> try {
                            if (text.trimStart().startsWith("[")) JSONObject().put("list", JSONArray(text)) else JSONObject(text)
                        } catch (e: JSONException) {
                            throw SourceException(msg(R.string.server_none, name), e)
                        }
                    }
                }
            } catch (e: SourceException) {
                throw e
            } catch (e: NoVpnException) {
                throw SourceException(msg(R.string.no_vpn), e)
            } catch (e: HomeBlockedException) {
                throw SourceException(msg(R.string.server_blocked, name), e)
            } catch (e: javax.net.ssl.SSLException) {
                throw SourceException(msg(R.string.server_no_https, name), e)
            } catch (e: IOException) {
                throw SourceException(msg(R.string.server_down, name), e)
            }
        }

        /** Anmeldung bei Jellyfin und Emby. Plex laeuft ueber [PlexLogin]. */
        suspend fun signIn(http: OkHttpClient, kind: ServerKind, base: HttpUrl, user: String, pass: String, device: String): ServerAccount {
            val request = request(base.resolve("Users/AuthenticateByName")!!, "POST", JSONObject().put("Username", user.trim()).put("Pw", pass))
                .newBuilder().header("Authorization", ServerAccount.identity(kind, device)).build()
            val j = call(http, kind, request, R.string.login_wrong)
            val id = j.optJSONObject("User")?.text("Id")
            val token = j.text("AccessToken")
            if (id == null || token == null) throw SourceException(msg(R.string.server_none, kind.name))
            return ServerAccount(kind, base, token, id, j.text("ServerId") ?: base.host, device)
        }

        internal suspend fun plain(http: OkHttpClient, url: HttpUrl, method: String = "GET") = call(http, ServerKind.Plex, request(url, method), R.string.server_expired)
    }
}

/** Ein Plex-Server des Kontos und wo er zu finden ist, das Naechste zuerst. */
data class PlexServer(val name: String, val id: String, val token: String, val places: List<HttpUrl>)

/** Anmeldung bei Plex: Scart zeigt einen Code, den man auf plex.tv eingibt. Das Passwort sieht nur Plex. */
class PlexLogin(private val http: OkHttpClient, private val device: String, private val site: HttpUrl = SITE) {
    /** Nummer und Code. Der Code gilt etwa eine Viertelstunde. */
    suspend fun code(): Pair<String, String> {
        val j = MediaServer.plain(http, at("api/v2/pins"), "POST")
        return (j.text("id") ?: throw none()) to (j.text("code") ?: throw none())
    }

    /** null, solange der Code noch nicht eingegeben ist. */
    suspend fun token(id: String): String? = MediaServer.plain(http, at("api/v2/pins/$id")).text("authToken")

    suspend fun servers(token: String): List<PlexServer> =
        MediaServer.plain(http, at("api/v2/resources", "includeHttps" to "1", "includeRelay" to "1", "X-Plex-Token" to token)).optJSONArray("list").objects()
            .filter { "server" in it.text("provides").orEmpty().split(',') }.mapNotNull { s ->
                val places = s.optJSONArray("connections").objects().flatMap { c ->
                    val near = c.optBoolean("local")
                    val rank = if (c.optBoolean("relay")) 3 else if (near) 0 else 2
                    listOfNotNull(
                        c.text("uri")?.toHttpUrlOrNull()?.let { rank to it },
                        // Manche Router loesen die Adressen von Plex im Heimnetz nicht auf.
                        if (near) "http://${c.text("address")}:${c.optInt("port", 32400)}/".toHttpUrlOrNull()?.takeIf { ServerAccount.atHome(it.host) }?.let { 1 to it } else null,
                    )
                }.sortedBy { it.first }.map { it.second }.distinct()
                PlexServer(s.text("name") ?: "Plex", s.text("clientIdentifier") ?: return@mapNotNull null, s.text("accessToken") ?: token, places)
            }

    /** Nimmt die erste Adresse, unter der wirklich dieser Server antwortet. */
    suspend fun reach(server: PlexServer, login: String): ServerAccount {
        val quick = http.newBuilder().callTimeout(5, TimeUnit.SECONDS).build()
        var blocked = false
        for (at in server.places) try {
            val id = MediaServer.plain(quick, at.newBuilder().addPathSegment("identity").build()).optJSONObject("MediaContainer")?.text("machineIdentifier")
            if (id == server.id) return ServerAccount(ServerKind.Plex, at, server.token, "", server.id, device, login)
        } catch (e: SourceException) {
            if (e.cause is NoVpnException) throw e
            blocked = blocked || e.cause is HomeBlockedException
        }
        throw SourceException(msg(if (blocked) R.string.server_blocked else R.string.server_down, server.name))
    }

    private fun at(path: String, vararg query: Pair<String, String>) = site.newBuilder().addPathSegments(path)
        .addQueryParameter("X-Plex-Client-Identifier", device).addQueryParameter("X-Plex-Product", "Scart").addQueryParameter("X-Plex-Device-Name", "Fire TV")
        .apply { query.forEach { (k, v) -> addQueryParameter(k, v) } }.build()

    private fun none() = SourceException(msg(R.string.server_none, "Plex"))

    companion object {
        internal val SITE = "https://plex.tv/".toHttpUrl()
        const val LINK = "https://plex.tv/link/?pin="
    }
}
