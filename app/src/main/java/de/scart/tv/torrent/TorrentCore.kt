package de.scart.tv.torrent

import java.io.File
import java.util.BitSet
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import org.libtorrent4j.AlertListener
import org.libtorrent4j.Priority
import org.libtorrent4j.SessionManager
import org.libtorrent4j.SessionParams
import org.libtorrent4j.SettingsPack
import org.libtorrent4j.TcpEndpoint
import org.libtorrent4j.TorrentFlags
import org.libtorrent4j.TorrentHandle
import org.libtorrent4j.TorrentInfo
import org.libtorrent4j.Vectors
import org.libtorrent4j.alerts.Alert
import org.libtorrent4j.alerts.AlertType
import org.libtorrent4j.alerts.ExternalIpAlert
import org.libtorrent4j.alerts.MetadataReceivedAlert
import org.libtorrent4j.alerts.SaveResumeDataAlert
import org.libtorrent4j.swig.add_torrent_params
import org.libtorrent4j.swig.bitfield
import org.libtorrent4j.swig.byte_vector
import org.libtorrent4j.swig.error_code
import org.libtorrent4j.swig.libtorrent
import org.libtorrent4j.swig.peer_info_vector
import org.libtorrent4j.swig.settings_pack.bool_types
import org.libtorrent4j.swig.settings_pack.int_types
import org.libtorrent4j.swig.settings_pack.string_types

/**
 * Was der Zuschauer sieht, waehrend es laedt. [rate] in Byte je Sekunde, [checking], solange schon Geladenes geprueft wird. [seeds] haben den
 * ganzen Film. [ahead] Bytes liegen ab der Stelle des Players bereit, [enough] heisst, mehr braucht es gerade nicht. [map] zeigt fuer
 * [CELLS] gleich grosse Abschnitte des Films, ob sie auf dem Geraet sind.
 */
data class TorrentStatus(
    val peers: Int, val rate: Int, val done: Long, val uploaded: Long, val checking: Boolean = false,
    val seeds: Int = 0, val ahead: Long = 0, val enough: Boolean = false, val map: List<Boolean> = emptyList(),
) {
    /** Nur Zahlen, so gehen sie durch die Leitung zwischen den beiden Prozessen. */
    fun pack(): LongArray {
        val bits = LongArray(CELLS / 60)
        map.forEachIndexed { i, on -> if (on) bits[i / 60] = bits[i / 60] or (1L shl i % 60) }
        fun Boolean.number() = if (this) 1L else 0L
        return longArrayOf(peers.toLong(), rate.toLong(), done, uploaded, checking.number(), seeds.toLong(), ahead, enough.number()) + bits
    }

    companion object {
        const val CELLS = 120

        fun unpack(n: LongArray) = TorrentStatus(
            n[0].toInt(), n[1].toInt(), n[2], n[3], n[4] == 1L, n[5].toInt(), n[6], n[7] == 1L, List(CELLS) { n[8 + it / 60] shr it % 60 and 1L == 1L },
        )
    }
}

/**
 * Laedt genau eine Datei aus einem Torrent, und zwar die Teile zuerst, die der Player als Naechstes braucht. Kennt weder Android noch das
 * VPN, darum kuemmert sich [TorrentService].
 */
class TorrentCore(
    tune: (SettingsPack) -> Unit = {},
    /** Gibt den Platz mitten in einer Datei frei, siehe [Hole]. */
    private val free: (File, Long, Long) -> Boolean = { _, _, _ -> false },
) {
    private val session = SessionManager()
    internal val sessionForTest get() = session
    internal val handleForTest get() = handle
    @Volatile private var handle: TorrentHandle? = null
    /** Zu diesem Magnet-Link sucht [metadata] gerade das Verzeichnis. */
    @Volatile private var seeking: TorrentHandle? = null
    private var pieceSize = 1L
    private var from = 0L
    private var size = 0L
    private var focused = -1

    /** Nur bei Filmen, die nicht ganz auf das Geraet passen. */
    private var plan: Plan? = null
    private lateinit var torrent: ByteArray
    private lateinit var path: File
    private lateinit var folder: File
    @Volatile private var play = -1
    @Volatile private var save = -1
    private var arranged = Triple(-2, -2, 0L)
    private var asked = BitSet()
    private var trickle = BitSet()
    private var slow = false
    /** Hat der Baustein als vorhanden gemerkt, ist auf dem Geraet aber schon wieder geloescht. */
    private val dropped = BitSet()

    private val outside = ConcurrentHashMap.newKeySet<String>()

    init {
        session.addListener(object : AlertListener {
            override fun types() = intArrayOf(AlertType.EXTERNAL_IP.swig())
            override fun alert(alert: Alert<*>) {
                if (alert is ExternalIpAlert) outside += alert.externalAddress().toString()
            }
        })
        // Voreingestellt sind Speicherabbilder der Dateien. Dafuer faengt der Baustein Signale ab, die auch Java braucht, und stuerzt dann
        // manchmal ab, bei vollem Speicher sowieso.
        session.start(SessionParams(settings().also(tune)).apply { setPosixDiskIO() })
    }

    /** Unter welchen Adressen andere im Torrent-Netz dieses Geraet sehen. Das sagen sie von selbst dazu, sobald man mit ihnen spricht. */
    fun seenAs(): List<String> = outside.toList().sorted()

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
        if (problem.value() == 0) seeking = TorrentHandle(h)
        try {
            return if (problem.value() != 0) null else got.poll(seconds.toLong(), TimeUnit.SECONDS)
        } finally {
            seeking = null
            session.removeListener(listener)
            if (h.is_valid) session.swig().remove_torrent(h)
        }
    }

    /**
     * Beginnt zu laden und liefert den Ort der Datei. Lesen darf man sie nur so weit, wie [ready] es sagt.
     *
     * Mit [budget] sind nie mehr als so viele Bytes gleichzeitig da: Was angeschaut und gespeichert ist, wird wieder geloescht. Die Datei
     * behaelt dabei ihre Laenge und bekommt Loecher. Wer weit zurueckspult, wartet, bis die Stelle neu geladen ist.
     */
    @Synchronized fun open(torrent: ByteArray, file: TorrentFile, folder: File, budget: Long = 0): File {
        val problem = error_code()
        val p = params(torrent)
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
        path = File(files.filePath(at, folder.absolutePath))
        this.torrent = torrent
        this.folder = folder
        if (budget > 0) {
            plan = Plan(piece(0), piece(size - 1), pieceSize, budget).also { if (!it.works) throw IllegalStateException() }
            // Es ist immer wieder kurz alles da, was gerade gebraucht wird. Die anderen sollen deshalb nicht jedes Mal gehen.
            session.applySettings(SettingsPack().apply { setBoolean(bool_types.close_redundant_connections.swigValue(), false) })
            play = piece(0)
            add(p, info.numPieces(), BitSet(), plan!!.wanted(play, -1))
            arrange()
            // Auch wenn gerade niemand fragt, zum Beispiel in einer Pause.
            thread(isDaemon = true, name = "fenster") {
                while (handle != null) {
                    runCatching { arrange() }
                    runCatching { lonely() }
                    Thread.sleep(500)
                }
            }
            return path
        }
        p.set_file_priorities(byte_vector().apply { all.forEach { add(if (it == at) Priority.DEFAULT.swig() else 0) } })
        val h = add(p)
        // Bei vielen Videos steht das Inhaltsverzeichnis am Ende. Ohne das kann der Player nicht anfangen.
        for (i in piece((size - TAIL).coerceAtLeast(0))..piece(size - 1)) h.piecePriority(i, Priority.TOP_PRIORITY)
        focus(piece(0))
        return path
    }

    private fun params(torrent: ByteArray): add_torrent_params {
        val problem = error_code()
        val p = if (Metainfo.saved(torrent)) libtorrent.read_resume_data_ex(Vectors.bytes2byte_vector(torrent), problem)
        else add_torrent_params().apply { set_ti(TorrentInfo.bdecode(torrent).swig()) }
        if (problem.value() != 0) throw IllegalStateException()
        return p
    }

    private fun add(p: add_torrent_params): TorrentHandle {
        val problem = error_code()
        p.save_path = folder.absolutePath
        p.flags = p.flags.and_(TorrentFlags.PAUSED.inv()).and_(TorrentFlags.UPLOAD_MODE.inv()).or_(TorrentFlags.SEQUENTIAL_DOWNLOAD)
        val added = session.swig().add_torrent(p, problem)
        if (problem.value() != 0 || !added.is_valid) throw IllegalStateException()
        return TorrentHandle(added).also {
            handle = it
            it.unsetFlags(TorrentFlags.AUTO_MANAGED)
            it.resume()
        }
    }

    // ---- Filme, die nicht ganz auf das Geraet passen

    /** Beginnt mit [wanted], alles Weitere kommt von [arrange]. Von [have] nimmt der Baustein an, dass es schon auf dem Geraet liegt. */
    private fun add(p: add_torrent_params, count: Int, have: BitSet, wanted: BitSet) {
        p.set_piece_priorities(byte_vector().apply { repeat(count) { add(if (wanted[it]) Priority.DEFAULT.swig() else 0) } })
        if (!have.isEmpty) p.set_have_pieces(bitfield(count, false).apply { have.stream().forEach { set_bit(it) } })
        asked = wanted.clone() as BitSet
        slow = false
        dropped.clear()
        focused = -1
        add(p)
    }

    /** Rueckt das Fenster nach: holt, was gebraucht wird, und loescht, was weichen muss. */
    @Synchronized private fun arrange() {
        val plan = plan ?: return
        val now = System.nanoTime()
        if (arranged.first == play && arranged.second == save && now - arranged.third < 450_000_000) return
        arranged = Triple(play, save, now)
        val wanted = plan.wanted(play, save)
        // Schon Geloeschtes wird wieder gebraucht. Der Baustein kann nichts vergessen, deshalb faengt er mit dem an, was wirklich noch da ist.
        if (wanted.intersects(dropped)) restart(wanted)
        val h = handle ?: return
        val got = h.status(TorrentHandle.QUERY_PIECES).pieces()
        val have = BitSet().apply { for (p in piece(0)..piece(size - 1)) if (got.getBit(p) && !dropped[p]) set(p) }
        // Zusammenhaengendes in einem Rutsch.
        val out = plan.drop(have, wanted, play, save).filter(h::havePiece).sorted()
        var i = 0
        while (i < out.size) {
            var j = i
            while (j + 1 < out.size && out[j + 1] == out[j] + 1) j++
            val start = (out[i] * pieceSize - from).coerceAtLeast(0)
            // Klappt es nicht, bleiben die Teile eben da.
            if (free(path, start, minOf((out[j] + 1) * pieceSize - from, size) - start)) dropped.set(out[i], out[j] + 1)
            i = j + 1
        }
        val spare = plan.spare(have, wanted, play, save)
        val all = (wanted.clone() as BitSet).apply { or(spare) }
        for (p in wanted.stream()) if (!asked[p] || trickle[p]) h.piecePriority(p, Priority.DEFAULT)
        for (p in spare.stream()) if (!asked[p]) h.piecePriority(p, Priority.LOW)
        for (p in asked.stream()) if (!all[p]) h.piecePriority(p, Priority.IGNORE)
        asked = all
        trickle = spare
        // Alles Noetige ist da: Der Rest hat Zeit.
        val full = wanted.stream().allMatch { have[it] }
        if (full != slow) h.setDownloadLimit(if (full) TRICKLE else 0)
        slow = full
    }

    private fun restart(wanted: BitSet) {
        val h = handle ?: return
        val got = h.status(TorrentHandle.QUERY_PIECES).pieces()
        val count = got.size()
        val have = BitSet().apply { for (p in 0 until count) if (got.getBit(p) && !dropped[p] && h.havePiece(p)) set(p) }
        // Die anderen gleich wieder ansprechen, statt sie neu zu suchen.
        val peers = peer_info_vector().also { h.swig().get_peer_info(it) }.map { TcpEndpoint(it.remote_endpoint()) }
        session.swig().remove_torrent(h.swig())
        for (i in 0 until 100) if (h.isValid) Thread.sleep(20)
        add(params(torrent), count, have, wanted)
        // Ein leerer Stand sagt nichts: Dann gelten die von davor.
        if (peers.isNotEmpty()) known = peers
        greet()
    }

    private var known = emptyList<TcpEndpoint>()
    private var alone = 0

    private fun greet() = known.forEach { handle?.swig()?.connect_peer(it.swig()) }

    /** Nach einem Neuanfang halten uns manche noch fuer verbunden und legen auf. Bis wieder jemand da ist, fragt Scart deshalb oefter nach. */
    @Synchronized private fun lonely() {
        val h = handle ?: return
        if (known.isEmpty() || h.status().numPeers() > 0) alone = 0 else if (++alone % 4 == 0) greet()
    }

    private fun present(h: TorrentHandle, p: Int) = !dropped[p] && h.havePiece(p)

    /** Es schaut niemand mehr zu, nur das Speichern laeuft noch. */
    fun leave() {
        play = -1
    }

    private fun piece(at: Long) = ((from + at) / pieceSize).toInt()

    /**
     * Wie viele Bytes ab [at] fertig und geprueft sind. Ist es noch keins, wartet der Aufruf bis zu [wait] Millisekunden darauf.
     * Dabei ruecken die Teile ab dieser Stelle nach vorn.
     */
    fun ready(at: Long, wait: Long): Long {
        if (at !in 0 until size) return 0
        val end = System.nanoTime() + wait * 1_000_000
        val last = piece(size - 1)
        val first = piece(at)
        play = first
        while (true) {
            arrange()
            val h = handle ?: return 0
            if (present(h, first)) break
            focus(first)
            if (System.nanoTime() >= end) return 0
            Thread.sleep(40)
        }
        val h = handle ?: return 0
        // Mit wanderndem Fenster nur ein kurzes Stueck auf einmal: Es rueckt erst weiter, wenn der Player wieder fragt.
        val most = if (plan == null) AHEAD else (STEP / pieceSize).toInt()
        var p = first
        while (p < last && p - first < most && present(h, p + 1)) p++
        if (p < last) focus(p + 1)
        return minOf(size, (p + 1) * pieceSize - from) - at
    }

    /** Wie [ready], aber fuer das Speichern: ohne zu warten und ohne dem Player etwas wegzunehmen. -1 heisst, es wird nichts mehr gespeichert. */
    fun have(at: Long): Long {
        if (at !in 0 until size) {
            save = -1
            return 0
        }
        val first = piece(at)
        save = first
        arrange()
        val h = handle ?: return 0
        var p = first
        while (p <= piece(size - 1) && p - first < AHEAD && present(h, p)) p++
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
            if (plan != null && !asked[p]) break
            if (!present(h, p)) h.setPieceDeadline(p, 200 + i * 400)
        }
    }

    fun status(): TorrentStatus {
        val h = handle ?: return TorrentStatus(seeking?.takeIf { it.isValid }?.status()?.numPeers() ?: 0, 0, 0, 0)
        val s = h.status(TorrentHandle.QUERY_PIECES)
        // Ist alles da, braucht es keine Verbindung mehr.
        if (s.isFinished && plan == null) h.pause()
        val got = s.pieces()
        val count = got.size()
        val last = piece(size - 1)
        fun here(p: Int) = p < count && got.getBit(p) && !dropped[p]
        val start = play.coerceAtLeast(piece(0))
        val until = (start..last).firstOrNull { !here(it) } ?: (last + 1)
        return TorrentStatus(
            s.numPeers(), s.downloadPayloadRate(), s.totalWantedDone(), s.allTimeUpload(),
            s.state() == org.libtorrent4j.TorrentStatus.State.CHECKING_FILES || s.state() == org.libtorrent4j.TorrentStatus.State.CHECKING_RESUME_DATA,
            s.numSeeds(), (minOf(size, until * pieceSize - from) - (start * pieceSize - from).coerceAtLeast(0)).coerceAtLeast(0), if (plan == null) s.isFinished else slow,
            List(TorrentStatus.CELLS) { i -> (piece(size * i / TorrentStatus.CELLS)..piece((size * (i + 1) / TorrentStatus.CELLS - 1).coerceAtLeast(size * i / TorrentStatus.CELLS))).all(::here) },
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
        private const val TRICKLE = 8 * 1024
        private const val STEP = 4L * 1024 * 1024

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
            // Voreingestellt ist eine Minute. So lange soll nach einem kurzen Aussetzer niemand warten.
            set(int_types.min_reconnect_time, 4)
            // Fire-TV-Sticks haben wenig Speicher.
            set(int_types.connections_limit, 80)
            set(int_types.max_queued_disk_bytes, 2 * 1024 * 1024)
            set(int_types.aio_threads, 2)
            set(int_types.hashing_threads, 1)
        }
    }
}
