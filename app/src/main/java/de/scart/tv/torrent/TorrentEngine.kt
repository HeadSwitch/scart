package de.scart.tv.torrent

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.os.RemoteException
import de.scart.tv.Msg
import de.scart.tv.R
import de.scart.tv.msg
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Ein Fehler, dessen Text der Zuschauer sieht. */
class TorrentException(val text: Msg, cause: Throwable? = null) : IOException(null, cause) {
    override val message get() = text.toString()
}

/** Der laufende Torrent-Teil. Getrennt, damit Tests ohne Android-Dienst auskommen. Alles hier wartet, also nie im Hauptthread. */
interface TorrentEngine : Closeable {
    fun metadata(magnet: String, seconds: Int, into: File): Boolean
    /** Mit [budget] liegen nie mehr als so viele Bytes auf dem Geraet, 0 heisst der ganze Film. */
    fun open(torrent: File, file: TorrentFile, folder: File, budget: Long): File
    fun ready(at: Long, wait: Int): Long
    /** Wie [ready], aber fuer das Speichern und ohne zu warten. -1, wenn es damit vorbei ist. */
    fun have(at: Long): Long
    /** Es schaut niemand mehr zu. */
    fun leave()
    /** Holt eine Seite auf demselben Weg, den die Torrents nehmen. Leer, wenn es nicht ging. */
    fun page(url: String): String
    /** Unter welchen Adressen andere im Torrent-Netz dieses Geraet sehen. */
    fun seenAs(): List<String>
    fun status(): TorrentStatus
}

/** Startet [TorrentService] und spricht mit ihm. */
class ServiceEngine(private val context: Context, library: File) : TorrentEngine {
    private val connected = CountDownLatch(1)
    @Volatile private var service: ITorrent? = null
    @Volatile private var closed = false

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            service = ITorrent.Stub.asInterface(binder)
            connected.countDown()
        }

        // Er hat sich beendet, meist, weil das VPN weg ist. Android wuerde ihn sonst von selbst neu starten.
        override fun onServiceDisconnected(name: ComponentName) = unbind()
    }

    init {
        if (!context.bindService(Intent(context, TorrentService::class.java), connection, Context.BIND_AUTO_CREATE)) throw broken()
        if (!connected.await(10, TimeUnit.SECONDS)) {
            unbind()
            throw broken()
        }
        when (ask { start(library.path) }) {
            "" -> Unit
            "vpn" -> {
                close()
                throw TorrentException(msg(R.string.torrent_need_vpn))
            }
            else -> {
                close()
                throw broken()
            }
        }
    }

    private fun broken(cause: Throwable? = null) = TorrentException(msg(R.string.torrent_failed), cause)

    private fun <T> ask(block: ITorrent.() -> T): T = try {
        (service ?: throw TorrentException(msg(R.string.torrent_stopped))).block()
    } catch (e: RemoteException) {
        throw TorrentException(msg(R.string.torrent_stopped), e)
    } catch (e: IllegalStateException) {
        throw broken(e)
    }

    override fun metadata(magnet: String, seconds: Int, into: File) = ask { metadata(magnet, seconds, into.path) }

    override fun open(torrent: File, file: TorrentFile, folder: File, budget: Long) = File(ask { open(torrent.path, file.path, file.size, folder.path, budget) })

    override fun ready(at: Long, wait: Int) = ask { ready(at, wait) }

    override fun have(at: Long) = ask { have(at) }

    override fun leave() = ask { leave() }

    override fun page(url: String) = ask { page(url) }

    override fun seenAs() = ask { seenAs() }.toList()

    override fun status() = TorrentStatus.unpack(ask { status() })

    override fun close() {
        // Kommt nie zurueck, weil es den anderen Prozess dann nicht mehr gibt.
        runCatching { service?.quit() }
        unbind()
    }

    @Synchronized private fun unbind() {
        service = null
        if (closed) return
        closed = true
        runCatching { context.unbindService(connection) }
    }
}
