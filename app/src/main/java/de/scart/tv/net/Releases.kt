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
 * Holt neue Versionen aus dem privaten GitHub-Repo. Die fertige App liegt dort in einem eigenen Zweig (update.ps1 -GitHub).
 * Der Schluessel dafuer darf nur dieses Repo lesen, damit aber auch den Quellcode.
 */
class Releases(
    private val http: OkHttpClient,
    private val api: HttpUrl = "https://api.github.com/".toHttpUrl(),
    private val repo: String = REPO,
) {
    /** Darf [token] das Repo lesen? Sonst eine [UpdateException] mit dem Grund. */
    suspend fun check(token: String) = get(token, "") { }

    suspend fun latest(token: String): Release = get(token, "/contents/latest.json?ref=$BRANCH") { r ->
        try {
            val j = JSONObject(r.body.string())
            Release(j.getLong("code"), j.getString("name"), j.getLong("size"), j.getString("sha256").lowercase())
        } catch (e: JSONException) {
            throw UpdateException(msg(R.string.release_unreadable), e)
        }
    }

    /** Laedt nach [into] und vergleicht Laenge und Pruefsumme. Ob es wirklich Scart ist, prueft [Updater]. */
    suspend fun download(token: String, release: Release, into: File, onPercent: (Int) -> Unit) = get(token, "/contents/scart.apk?ref=$BRANCH") { r ->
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

    private suspend fun <T> get(token: String, path: String, read: (Response) -> T): T = runInterruptible(Dispatchers.IO) {
        val request = Request.Builder().url("${api}repos/$repo$path").header("Authorization", "Bearer $token")
            .header("Accept", "application/vnd.github.raw+json").header("X-GitHub-Api-Version", "2022-11-28").build()
        try {
            http.newCall(request).execute().use { r ->
                when {
                    r.code == 401 -> throw UpdateException(msg(R.string.release_key_invalid))
                    r.code == 403 || r.code == 429 -> throw UpdateException(msg(R.string.release_refused))
                    r.code == 404 && path.isEmpty() -> throw UpdateException(msg(R.string.release_no_access, repo))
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

        /**
         * Nur Schluessel, die sich auf ein Repo beschraenken lassen. Die alten (ghp_) duerfen meist alles im Konto,
         * die gehoeren nicht auf einen Fernseher.
         */
        fun token(text: String): String {
            val t = text.trim()
            if (t.startsWith("ghp_")) throw UpdateException(msg(R.string.release_key_broad))
            if (!Regex("github_pat_[A-Za-z0-9_]{10,250}").matches(t)) throw UpdateException(msg(R.string.release_key_wrong))
            return t
        }
    }
}
