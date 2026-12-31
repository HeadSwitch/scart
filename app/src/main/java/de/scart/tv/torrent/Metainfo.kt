package de.scart.tv.torrent

import de.scart.tv.data.OwnNames
import java.security.MessageDigest

/** Eine Datei in einem Torrent. [path] beginnt mit dem Namen des Torrents, sofern er mehrere Dateien hat. */
data class TorrentFile(val path: String, val size: Long)

/**
 * Der Inhalt einer .torrent-Datei, soweit Scart ihn selbst braucht: Name und Dateien. So laesst sich die Sammlung anzeigen, ohne dass
 * der Torrent-Baustein laeuft.
 */
class Metainfo private constructor(val hash: String, val name: String, val files: List<TorrentFile>) {
    /**
     * Die Videos darin. Archive legen denselben Film oft in mehreren Formaten bei ("film.mp4", "film_512kb.mp4", "film.ogv"), davon
     * bleibt eins: lieber MP4 oder MKV, dann das groesste.
     */
    val videos: List<TorrentFile> by lazy {
        files.filter { it.size > 0 && OwnNames.isVideo(it.path) && !OwnNames.isExtra(it.path) }.groupBy { stem(it.path) }.values
            .map { same -> same.maxWith(compareBy({ it.path.substringAfterLast('.').lowercase() in COMMON }, { it.size })) }
    }

    companion object {
        /** Groesser sind .torrent-Dateien fast nie. */
        const val MAX = 4 * 1024 * 1024
        private val COMMON = setOf("mp4", "mkv", "m4v")

        private fun stem(path: String) = path.substringBeforeLast('.').lowercase().replace(Regex("(_512kb|\\.ia|_archive|_edit)$"), "")

        /** Stammt [bytes] aus einem Magnet-Link, siehe [TorrentCore.metadata]? */
        fun saved(bytes: ByteArray) = try {
            ((Reader(bytes).value(0) as? Map<*, *>)?.get("file-format") as? ByteArray)?.let { String(it) } == "libtorrent resume file"
        } catch (e: BadTorrent) {
            false
        }

        /** null, wenn [bytes] keine brauchbare .torrent-Datei ist. */
        fun read(bytes: ByteArray): Metainfo? = try {
            if (bytes.size > MAX) null else parse(bytes)
        } catch (e: BadTorrent) {
            null
        }

        private fun parse(bytes: ByteArray): Metainfo? {
            val reader = Reader(bytes)
            val root = reader.value(0) as? Map<*, *> ?: return null
            val info = root["info"] as? Map<*, *> ?: return null
            // Ohne diese Liste ist es ein Torrent nur in der neuen Fassung 2. Die sind selten und haben eine andere Kennung.
            if (info["pieces"] !is ByteArray) return null
            val name = text(info, "name") ?: return null
            val files = (info["files"] as? List<*>)?.mapNotNull { f ->
                val file = f as? Map<*, *> ?: return null
                val parts = ((file["path.utf-8"] ?: file["path"]) as? List<*>)?.map { String(it as? ByteArray ?: return null) } ?: return null
                // Fuelldateien zum Ausrichten
                if ((file["attr"] as? ByteArray)?.contains('p'.code.toByte()) == true) return@mapNotNull null
                TorrentFile((listOf(name) + parts).joinToString("/"), file["length"] as? Long ?: return null)
            } ?: listOf(TorrentFile(name, info["length"] as? Long ?: return null))
            val hash = MessageDigest.getInstance("SHA-1").digest(bytes.copyOfRange(reader.infoFrom, reader.infoTo)).joinToString("") { "%02x".format(it) }
            return Metainfo(hash, name, files)
        }

        private fun text(map: Map<*, *>, key: String) = ((map["$key.utf-8"] ?: map[key]) as? ByteArray)?.let { String(it) }?.ifBlank { null }
    }

    private class BadTorrent : Exception()

    /** Liest Bencode: Zahlen, Bytefolgen, Listen und Verzeichnisse. */
    private class Reader(private val b: ByteArray) {
        private var at = 0
        var infoFrom = 0
        var infoTo = 0

        fun value(depth: Int): Any {
            if (depth > 32) throw BadTorrent()
            return when (val c = peek()) {
                'i' -> {
                    at++
                    number('e')
                }
                'l' -> {
                    at++
                    ArrayList<Any>().also { while (peek() != 'e') it += value(depth + 1) }.also { at++ }
                }
                'd' -> {
                    at++
                    val map = HashMap<String, Any>()
                    while (peek() != 'e') {
                        val key = String(bytes())
                        val from = at
                        map[key] = value(depth + 1)
                        if (depth == 0 && key == "info") {
                            infoFrom = from
                            infoTo = at
                        }
                    }
                    at++
                    map
                }
                in '0'..'9' -> bytes()
                else -> throw BadTorrent()
            }
        }

        private fun peek() = if (at < b.size) b[at].toInt().toChar() else throw BadTorrent()

        private fun number(end: Char): Long {
            val from = at
            while (peek() != end) {
                at++
                if (at - from > 20) throw BadTorrent()
            }
            return String(b, from, at++ - from).toLongOrNull() ?: throw BadTorrent()
        }

        private fun bytes(): ByteArray {
            val n = number(':')
            if (n < 0 || n > b.size - at) throw BadTorrent()
            return b.copyOfRange(at, at + n.toInt()).also { at += n.toInt() }
        }
    }
}
