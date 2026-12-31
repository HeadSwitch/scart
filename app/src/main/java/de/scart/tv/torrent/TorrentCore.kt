package de.scart.tv.torrent

import java.io.File
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import org.libtorrent4j.AlertListener
import org.libtorrent4j.Priority
import org.libtorrent4j.SessionManager
import org.libtorrent4j.SessionParams
import org.libtorrent4j.SettingsPack
import org.libtorrent4j.TorrentFlags
import org.libtorrent4j.TorrentHandle
import org.libtorrent4j.TorrentInfo
import org.libtorrent4j.Vectors
import org.libtorrent4j.alerts.Alert
import org.libtorrent4j.alerts.AlertType
import org.libtorrent4j.alerts.MetadataReceivedAlert
import org.libtorrent4j.alerts.SaveResumeDataAlert
import org.libtorrent4j.swig.add_torrent_params
import org.libtorrent4j.swig.byte_vector
import org.libtorrent4j.swig.error_code
import org.libtorrent4j.swig.libtorrent
import org.libtorrent4j.swig.settings_pack.bool_types
import org.libtorrent4j.swig.settings_pack.int_types
import org.libtorrent4j.swig.settings_pack.string_types

/** Was der Zuschauer sieht, waehrend es laedt. [rate] in Byte je Sekunde, [checking], solange schon Geladenes geprueft wird. */
data class TorrentStatus(val peers: Int, val rate: Int, val done: Long, val uploaded: Long, val checking: Boolean = false)

/**
 * Laedt genau eine Datei aus einem Torrent, und zwar die Teile zuerst, die der Player als Naechstes braucht. Kennt weder Android noch das
 * VPN, darum kuemmert sich [TorrentService].
 */
class TorrentCore(tune: (SettingsPack) -> Unit = {}) {
    private val session = SessionManager()
    internal val sessionForTest get() = session
    internal val handleForTest get() = handle
    private var handle: TorrentHandle? = null
    private var pieceSize = 1L
    private var from = 0L
    private var size = 0L
    private var focused = -1

    init {
        // Voreingestellt sind Speicherabbilder der Dateien. Dafuer faengt der Baustein Signale ab, die auch Java braucht, und stuerzt dann
        // manchmal ab, bei vollem Speicher sowieso.
        session.start(SessionParams(settings().also(tune)).apply { setPosixDiskIO() })
    }

    /**
     * Holt zu einem Magnet-Link das Verzeichnis. null, wenn sich in [seconds] niemand findet, der es hat. Es kommt in der Form, in der
     * der Baustein seinen Stand sichert: Fuer eine .torrent-Datei fehlen bei Torrents mit neuer Kennung Angaben.
     *
     * Die fertige Funktion des Bausteins (fetchMagnet) wartet bei Torrents mit alter und neuer Kennung vergeblich.
     */
    fun metadata(magnet: String, seconds: Int, temp: File): ByteArray? {
        val got = ArrayBlockingQueue<ByteArray>(1)
        val listener = object : AlertListener {
            override fun types() = intArrayOf(AlertType.METADATA_RECEIVED.swig(), AlertType.SAVE_RESUME_DATA.swig())
            override fun alert(alert: Alert<*>) {
                if (alert is MetadataReceivedAlert) alert.handle().saveResumeData(TorrentHandle.SAVE_INFO_DICT)
                if (alert is SaveResumeDataAlert) got.offer(Vectors.byte_vector2bytes(libtorrent.write_resume_data_buf_ex(alert.params().swig())))
            }
        }
        val problem = error_code()
        val p = libtorrent.parse_magnet_uri(magnet, problem)
        if (problem.value() != 0) return null
        // Nur das Verzeichnis, vom Inhalt noch nichts.
        p.save_path = temp.absolutePath
        p.flags = p.flags.and_(TorrentFlags.AUTO_MANAGED.inv()).and_(TorrentFlags.PAUSED.inv()).or_(TorrentFlags.UPLOAD_MODE)
        session.addListener(listener)
        val h = session.swig().add_torrent(p, problem)
        try {
            return if (problem.value() != 0) null else got.poll(seconds.toLong(), TimeUnit.SECONDS)
        } finally {
            session.removeListener(listener)
            if (h.is_valid) session.swig().remove_torrent(h)
        }
    }

    /** Beginnt zu laden und liefert den Ort der Datei. Lesen darf man sie nur so weit, wie [ready] es sagt. */
    fun open(torrent: ByteArray, file: TorrentFile, folder: File): File {
        val problem = error_code()
        val p = if (Metainfo.saved(torrent)) libtorrent.read_resume_data_ex(Vectors.bytes2byte_vector(torrent), problem)
        else add_torrent_params().apply { set_ti(TorrentInfo.bdecode(torrent).swig()) }
        if (problem.value() != 0) throw IllegalStateException()
        // info und files zeigen nur in p hinein. Deshalb alles auslesen, bevor p zum letzten Mal gebraucht wird: Danach darf Java es wegraeumen.
        val info = TorrentInfo(p.ti_ptr())
        val files = info.files()
        val name = file.path.substringAfterLast('/')
        val all = 0 until files.numFiles()
        // Die Nummern zaehlen bei manchen Torrents anders, deshalb ueber Groesse und Name.
        val at = all.filter { files.fileSize(it) == file.size }.let { same -> same.find { files.fileName(it) == name } ?: same.singleOrNull() }
            ?: throw IllegalStateException()
        pieceSize = info.pieceLength().toLong()
        from = files.fileOffset(at)
        size = file.size
        focused = -1
        val path = File(files.filePath(at, folder.absolutePath))
        p.save_path = folder.absolutePath
        p.set_file_priorities(byte_vector().apply { all.forEach { add(if (it == at) Priority.DEFAULT.swig() else 0) } })
        p.flags = p.flags.and_(TorrentFlags.PAUSED.inv()).and_(TorrentFlags.UPLOAD_MODE.inv()).or_(TorrentFlags.SEQUENTIAL_DOWNLOAD)
        val added = session.swig().add_torrent(p, problem)
        if (problem.value() != 0 || !added.is_valid) throw IllegalStateException()
        val h = TorrentHandle(added)
        handle = h
        h.unsetFlags(TorrentFlags.AUTO_MANAGED)
        h.resume()
        // Bei vielen Videos steht das Inhaltsverzeichnis am Ende. Ohne das kann der Player nicht anfangen.
        for (p in piece((size - TAIL).coerceAtLeast(0))..piece(size - 1)) h.piecePriority(p, Priority.TOP_PRIORITY)
        focus(piece(0))
        return path
    }

    private fun piece(at: Long) = ((from + at) / pieceSize).toInt()

    /**
     * Wie viele Bytes ab [at] fertig und geprueft sind. Ist es noch keins, wartet der Aufruf bis zu [wait] Millisekunden darauf.
     * Dabei ruecken die Teile ab dieser Stelle nach vorn.
     */
    fun ready(at: Long, wait: Long): Long {
        val h = handle ?: return 0
        if (at !in 0 until size) return 0
        val end = System.nanoTime() + wait * 1_000_000
        val last = piece(size - 1)
        val first = piece(at)
        while (!h.havePiece(first)) {
            focus(first)
            if (System.nanoTime() >= end) return 0
            Thread.sleep(40)
        }
        var p = first
        while (p < last && p - first < AHEAD && h.havePiece(p + 1)) p++
        if (p < last) focus(p + 1)
        return minOf(size, (p + 1) * pieceSize - from) - at
    }

    /** Wie [ready], aber ohne zu warten und ohne die Reihenfolge zu aendern. */
    fun have(at: Long): Long {
        val h = handle ?: return 0
        if (at !in 0 until size) return 0
        val first = piece(at)
        var p = first
        while (p <= piece(size - 1) && p - first < AHEAD && h.havePiece(p)) p++
        return if (p == first) 0 else minOf(size, p * pieceSize - from) - at
    }

    /** Die naechsten Teile ab [first] zuerst. Beim Spulen verfallen die Wuensche von vorher. */
    @Synchronized private fun focus(first: Int) {
        val h = handle ?: return
        if (first == focused) return
        if (first < focused || first > focused + 1) {
            h.clearPieceDeadlines()
            h.setSequentialRange(first)
        }
        focused = first
        val count = (WINDOW / pieceSize).toInt().coerceIn(3, 24)
        for (i in 0 until count) {
            val p = first + i
            if (p > piece(size - 1)) break
            if (!h.havePiece(p)) h.setPieceDeadline(p, 200 + i * 400)
        }
    }

    fun status(): TorrentStatus {
        val s = handle?.status() ?: return TorrentStatus(0, 0, 0, 0)
        // Ist alles da, braucht es keine Verbindung mehr.
        if (s.isFinished) handle?.pause()
        return TorrentStatus(
            s.numPeers(), s.downloadPayloadRate(), s.totalWantedDone(), s.allTimeUpload(),
            s.state() == org.libtorrent4j.TorrentStatus.State.CHECKING_FILES || s.state() == org.libtorrent4j.TorrentStatus.State.CHECKING_RESUME_DATA,
        )
    }

    fun close() {
        handle = null
        session.stop()
    }

    companion object {
        private const val TAIL = 2L * 1024 * 1024
        private const val WINDOW = 16L * 1024 * 1024
        private const val AHEAD = 512

        private fun settings() = SettingsPack().apply {
            fun set(name: bool_types, on: Boolean) = setBoolean(name.swigValue(), on)
            fun set(name: int_types, value: Int) = setInteger(name.swigValue(), value)
            fun set(name: string_types, value: String) = setString(name.swigValue(), value)
            // Scart gibt nichts weiter: Niemand bekommt einen Platz, und wer trotzdem fragt, wird abgewiesen.
            set(int_types.unchoke_slots_limit, 0)
            set(int_types.allowed_fast_set_size, 0)
            set(int_types.max_allowed_in_request_queue, -1)
            // Nichts, was sich im Heimnetz oder am Router bemerkbar macht.
            set(bool_types.enable_lsd, false)
            set(bool_types.enable_upnp, false)
            set(bool_types.enable_natpmp, false)
            // Nennt anderen weder den Namen noch die Fassung des Programms.
            set(bool_types.anonymous_mode, true)
            // Der voreingestellte Server hierfuer gehoert Google. Gefragt wird nur bei Torrents mit WebTorrent-Tracker.
            set(string_types.webtorrent_stun_server, "stun.cloudflare.com:3478")
            // Fire-TV-Sticks haben wenig Speicher.
            set(int_types.connections_limit, 80)
            set(int_types.max_queued_disk_bytes, 2 * 1024 * 1024)
            set(int_types.aio_threads, 2)
            set(int_types.hashing_threads, 1)
        }
    }
}
