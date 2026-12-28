package de.scart.tv.data

import de.scart.tv.Language
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** Ein Titel aus den Trends, noch ohne Bezug zur eigenen Quelle. */
data class Trend(val tmdbId: Int, val names: List<String>, val year: Int?)

/** Abfragen an themoviedb.org. Gesendet werden Titel, Jahr und Sprache, sonst nichts. */
class Tmdb(
    private val http: OkHttpClient,
    private val key: String,
    private val api: HttpUrl = "https://api.themoviedb.org/3/".toHttpUrl(),
    private val images: String = "https://image.tmdb.org/t/p/",
) {
    /** true, wenn der Schluessel gilt, false, wenn TMDB ihn ablehnt. */
    suspend fun check(): Boolean = get("configuration") != null

    /** Liefert null, wenn TMDB keinen sicher passenden Titel kennt. */
    suspend fun find(title: Title): Extra? {
        val type = if (title.series) "tv" else "movie"
        val id = title.tmdbId?.takeIf { it > 0 } ?: search(type, title) ?: return null
        val j = get(
            "$type/$id",
            "append_to_response" to "images,credits",
            "include_image_language" to listOf(Language.code, "en", "null").distinct().joinToString(","),
        ) ?: return null
        val date = j.text("release_date") ?: j.text("first_air_date")
        return Extra(
            titleKey = title.key,
            plot = j.text("overview"),
            genre = j.optJSONArray("genres").objects().mapNotNull { it.text("name") }.distinct().take(3).joinToString(", ").ifEmpty { null },
            cast = j.optJSONObject("credits")?.optJSONArray("cast").objects().take(16).mapNotNull { p ->
                p.text("name")?.let { Person(it, p.text("character"), image("w185", p.text("profile_path"))) }
            },
            logo = image("w500", logo(j.optJSONObject("images")?.optJSONArray("logos"))),
            backdrop = image("w1280", j.text("backdrop_path")),
            poster = image("w342", j.text("poster_path")),
            minutes = j.optInt("runtime").takeIf { it > 0 }
                ?: j.optJSONArray("episode_run_time")?.optInt(0)?.takeIf { it > 0 },
            year = Names.yearOf(date),
            rating = j.optDouble("vote_average").takeIf { it > 0 && j.optInt("vote_count") >= 5 },
            tmdbId = id,
        )
    }

    /** Was heute am meisten angesehen und gesucht wird, je Seite 20 Titel. */
    suspend fun trending(kind: Int, page: Int): List<Trend> {
        val type = if (kind == MOVIE) "movie" else "tv"
        return get("trending/$type/day", "page" to "$page")?.optJSONArray("results").objects().mapNotNull { j ->
            val id = j.optInt("id").takeIf { it > 0 } ?: return@mapNotNull null
            val names = listOfNotNull(j.text("title"), j.text("name"), j.text("original_title"), j.text("original_name"))
            Trend(id, names.map(Names::fold).filter { it.isNotEmpty() }.distinct(), Names.yearOf(j.text("release_date") ?: j.text("first_air_date")))
        }
    }

    /** Lieber kein Treffer als ein falsches Bild: Der Name muss passen, nicht nur aehnlich sein. */
    private suspend fun search(type: String, title: Title): Int? {
        val want = Names.fold(title.name)
        if (want.isEmpty()) return null
        val hits = get("search/$type", "query" to title.name)?.optJSONArray("results").objects()
        fun names(j: JSONObject) =
            listOfNotNull(j.text("title"), j.text("name"), j.text("original_title"), j.text("original_name")).map(Names::fold)
        fun yearFits(j: JSONObject): Boolean {
            val y = Names.yearOf(j.text("release_date") ?: j.text("first_air_date"))
            return title.year == null || y == null || kotlin.math.abs(y - title.year) <= 1
        }
        val fitting = hits.filter(::yearFits)
        val hit = fitting.firstOrNull { want in names(it) }
            ?: fitting.takeIf { title.year != null }
                ?.firstOrNull { j -> names(j).any { it.startsWith("$want ") || want.startsWith("$it ") } }
        return hit?.optInt("id")?.takeIf { it > 0 }
    }

    private fun logo(logos: JSONArray?): String? {
        val usable = logos.objects().filter { it.text("file_path")?.endsWith(".png") == true }
        return (usable.firstOrNull { it.text("iso_639_1") == Language.code }
            ?: usable.firstOrNull { it.text("iso_639_1") == "en" }
            ?: usable.firstOrNull())?.text("file_path")
    }

    private fun image(size: String, path: String?) = path?.takeIf { it.startsWith("/") }?.let { "$images$size$it" }

    /** null bei 404 oder abgelehntem Schluessel, IOException bei Netzfehlern. */
    private suspend fun get(path: String, vararg query: Pair<String, String>): JSONObject? {
        val url = api.newBuilder().addPathSegments(path).addQueryParameter("language", if (Language.code == "en") "en-US" else "${Language.code}-${Language.code.uppercase()}")
        query.forEach { (k, v) -> url.addQueryParameter(k, v) }
        val request = Request.Builder()
        // Der lange v4-Token gehoert in den Header, der kurze v3-Schluessel geht nur als Parameter.
        if (key.length > 40) request.header("Authorization", "Bearer $key") else url.addQueryParameter("api_key", key)
        return runInterruptible(Dispatchers.IO) {
            http.newCall(request.url(url.build()).build()).execute().use { r ->
                when {
                    r.code == 401 || r.code == 404 -> null
                    !r.isSuccessful -> throw IOException("TMDB ${r.code}")
                    else -> try {
                        JSONObject(r.body.string())
                    } catch (e: JSONException) {
                        throw IOException("TMDB unlesbar", e)
                    }
                }
            }
        }
    }
}

internal fun JSONObject.text(name: String): String? =
    if (isNull(name)) null else optString(name).trim().ifEmpty { null }

internal fun JSONArray?.objects(): List<JSONObject> =
    if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }
