package de.scart.tv.torrent

import android.os.Build
import android.os.Process
import de.scart.tv.R
import de.scart.tv.msg
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.zip.ZipInputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

/**
 * Der Torrent-Baustein libtorrent4j. Er liegt der App nicht bei, sondern kommt erst, wenn jemand Torrents einschaltet, direkt von Maven
 * Central. Dort liegen auch alle anderen Bausteine von Scart. Angenommen wird nur genau die Datei, deren Pruefsumme hier steht.
 */
class TorrentPart(
    private val dir: File,
    private val http: OkHttpClient,
    private val from: Source? = forDevice(),
    /** Pausen vor weiteren Versuchen. Hinter einem VPN teilen sich viele eine Adresse, da ist Maven Central manchmal kurz ausgelastet. */
    private val pauses: List<Long> = listOf(3_000, 8_000, 15_000),
) {
    class Source(val url: String, val size: Long, val sha256: String, val entry: String)

    val file = File(dir, "libtorrent4j-$VERSION.so")
    val ready get() = file.exists()
    /** Groesse zum Anzeigen, null, wenn es fuer dieses Geraet keinen gibt. */
    val megabytes get() = from?.let { ((it.size + 999_999) / 1_000_000).toInt() }

    suspend fun load(onPercent: (Int) -> Unit) = withContext(Dispatchers.IO) {
        if (ready) return@withContext
        val source = from ?: throw TorrentException(msg(R.string.torrent_unsupported))
        dir.deleteRecursively()
        dir.mkdirs()
        // Gepackt, ausgepackt und etwas Luft.
        if (dir.usableSpace < source.size * 6) throw TorrentException(msg(R.string.no_space))
        val pack = File(dir, "part.jar")
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            reach(source.url).use { r ->
                pack.outputStream().use { out ->
                    val input = r.body.byteStream()
                    val buffer = ByteArray(64 * 1024)
                    var done = 0L
                    while (true) {
                        ensureActive()
                        val n = input.read(buffer)
                        if (n < 0) break
                        done += n
                        if (done > source.size) throw TorrentException(msg(R.string.torrent_part_wrong))
                        digest.update(buffer, 0, n)
                        out.write(buffer, 0, n)
                        onPercent((done * 100 / source.size).toInt())
                    }
                }
            }
            if (digest.digest().joinToString("") { "%02x".format(it) } != source.sha256) throw TorrentException(msg(R.string.torrent_part_wrong))
            val raw = File(dir, "part.so")
            ZipInputStream(pack.inputStream().buffered()).use { zip ->
                while ((zip.nextEntry ?: throw TorrentException(msg(R.string.torrent_part_wrong))).name != source.entry) Unit
                raw.outputStream().use { zip.copyTo(it) }
            }
            // Neuere Fassungen von Android laden Nachgeladenes nur, wenn es niemand mehr aendern kann.
            raw.setReadOnly()
            if (!raw.renameTo(file)) throw IOException()
        } catch (e: TorrentException) {
            throw e
        } catch (e: IOException) {
            throw TorrentException(msg(R.string.torrent_part_failed), e)
        } finally {
            pack.delete()
            File(dir, "part.so").delete()
        }
    }

    private suspend fun reach(url: String): Response {
        for (pause in pauses) {
            val r = http.newCall(Request.Builder().url(url).build()).execute()
            if (r.code != 429 && r.code < 500) return r.also { if (!it.isSuccessful) throw it.use { IOException() } }
            r.close()
            delay(pause)
        }
        return http.newCall(Request.Builder().url(url).build()).execute().also { if (!it.isSuccessful) throw it.use { IOException() } }
    }

    fun remove() {
        dir.deleteRecursively()
    }

    companion object {
        const val VERSION = "2.1.0-39"
        private const val AT = "https://repo1.maven.org/maven2/org/libtorrent4j"
        internal val ARM = Source(
            "$AT/libtorrent4j-android-arm/$VERSION/libtorrent4j-android-arm-$VERSION.jar", 5_423_797,
            "914157778f514661aabe4d3e72451c1d3004401ce6659407ab7ce94a3f273fbc", "lib/armeabi-v7a/libtorrent4j.so",
        )
        internal val ARM64 = Source(
            "$AT/libtorrent4j-android-arm64/$VERSION/libtorrent4j-android-arm64-$VERSION.jar", 6_210_960,
            "59aa4c32c0dc62c95e24c2e3fdf805624625a1f8214e2442fae492e381ecbbdc", "lib/arm64-v8a/libtorrent4j.so",
        )

        /** Es zaehlt, wie Scart laeuft: Viele Sticks haben einen Prozessor mit 64 Bit, aber ein System mit 32. */
        private fun forDevice() = when {
            // Braucht Funktionen, die es erst ab Android 9 gibt, also ab Fire OS 7.
            Build.VERSION.SDK_INT < Build.VERSION_CODES.P -> null
            !System.getProperty("os.arch").orEmpty().let { it.startsWith("arm") || it.startsWith("aarch64") } -> null
            Process.is64Bit() -> ARM64
            else -> ARM
        }
    }
}
