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
    fun open(torrent: File, file: TorrentFile, folder: File): File
    fun ready(at: Long, wait: Int): Long
    /** Wie [ready], aber ohne zu warten und ohne die Reihenfolge zu aendern. */
    fun have(at: Long): Long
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

    override fun open(torrent: File, file: TorrentFile, folder: File) = File(ask { open(torrent.path, file.path, file.size, folder.path) })

    override fun ready(at: Long, wait: Int) = ask { ready(at, wait) }

    override fun have(at: Long) = ask { have(at) }

    override fun status() = ask { status() }.let { TorrentStatus(it[0].toInt(), it[1].toInt(), it[2], it[3], it[4] == 1L) }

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
