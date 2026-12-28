package de.scart.tv.net

import de.scart.tv.Msg
import de.scart.tv.R
import de.scart.tv.msg
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONException
import org.json.JSONObject

/** Mit einem Text, der so angezeigt werden darf. */
class UpdateException(val text: Msg, cause: Throwable? = null) : IOException(null, cause) {
    override val message get() = text.toString()
}

/** Was auf GitHub bereitliegt. */
data class Release(val code: Long, val name: String, val size: Long, val sha256: String)

/**
 * Holt neue Versionen aus dem Repo auf GitHub, ohne Konto und ohne Schluessel. Die fertige App liegt dort in einem eigenen
 * Zweig (update.ps1 -GitHub). Bewusst nicht ueber die Programmierschnittstelle: Die laesst ohne Anmeldung nur 60 Anfragen je
 * Stunde und Adresse zu, und hinter einem VPN teilen sich viele eine Adresse.
 */
class Releases(
    private val http: OkHttpClient,
    private val base: HttpUrl = "https://raw.githubusercontent.com/".toHttpUrl(),
    private val repo: String = REPO,
) {
    suspend fun latest(): Release = get("latest.json") { r ->
        try {
            val j = JSONObject(r.body.string())
            Release(j.getLong("code"), j.getString("name"), j.getLong("size"), j.getString("sha256").lowercase())
        } catch (e: JSONException) {
            throw UpdateException(msg(R.string.release_unreadable), e)
        }
    }

    /** Laedt nach [into] und vergleicht Laenge und Pruefsumme. Ob es wirklich Scart ist, prueft [Updater]. */
    suspend fun download(release: Release, into: File, onPercent: (Int) -> Unit) = get("scart.apk") { r ->
        val sum = MessageDigest.getInstance("SHA-256")
        var at = 0L
        val source = r.body.byteStream()
        val buffer = ByteArray(64 * 1024)
        into.outputStream().use { out ->
            while (true) {
                val n = source.read(buffer)
                if (n < 0) break
                at += n
                if (at > release.size) break
                out.write(buffer, 0, n)
                sum.update(buffer, 0, n)
                onPercent((at * 100 / release.size.coerceAtLeast(1)).toInt())
            }
        }
        if (at != release.size || sum.digest().joinToString("") { "%02x".format(it) } != release.sha256) {
            throw UpdateException(msg(R.string.release_damaged))
        }
    }

    private suspend fun <T> get(file: String, read: (Response) -> T): T = runInterruptible(Dispatchers.IO) {
        val request = Request.Builder().url("$base$repo/$BRANCH/$file").build()
        try {
            http.newCall(request).execute().use { r ->
                when {
                    r.code == 403 || r.code == 429 -> throw UpdateException(msg(R.string.release_refused))
                    r.code == 404 -> throw UpdateException(msg(R.string.release_none))
                    !r.isSuccessful -> throw UpdateException(msg(R.string.release_error, r.code))
                }
                read(r)
            }
        } catch (e: UpdateException) {
            throw e
        } catch (e: IOException) {
            throw UpdateException(msg(if (e.isNoVpn()) R.string.no_vpn else R.string.release_down), e)
        }
    }

    companion object {
        const val BRANCH = "app"
        const val REPO = "HeadSwitch/scart"
    }
}
