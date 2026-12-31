package de.scart.tv.torrent

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import java.io.RandomAccessFile

/** Liest einen Film, waehrend er noch laedt, und wartet an Stellen, die noch fehlen. */
@OptIn(UnstableApi::class)
class TorrentDataSource(private val torrents: Torrents) : BaseDataSource(true) {
    private var uri: Uri? = null
    private var stream: Torrents.Stream? = null
    private var file: RandomAccessFile? = null
    private var at = 0L
    private var left = 0L
    /** Bis hierhin ist alles da. */
    private var ready = 0L

    override fun open(spec: DataSpec): Long {
        transferInitializing(spec)
        uri = spec.uri
        val s = torrents.open(spec.uri.toString())
        stream = s
        at = spec.position
        ready = at
        left = if (spec.length == C.LENGTH_UNSET.toLong()) (s.size - at).coerceAtLeast(0) else spec.length
        transferStarted(spec)
        return left
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        val s = stream ?: return C.RESULT_END_OF_INPUT
        if (left <= 0 || at >= s.size) return C.RESULT_END_OF_INPUT
        if (at >= ready) ready = at + s.await(at)
        // Die Datei gibt es erst, wenn das erste Stueck da ist.
        val f = file ?: RandomAccessFile(s.file, "r").also {
            it.seek(at)
            file = it
        }
        val n = f.read(buffer, offset, minOf(length.toLong(), left, ready - at).toInt())
        if (n < 0) return C.RESULT_END_OF_INPUT
        at += n
        left -= n
        bytesTransferred(n)
        return n
    }

    override fun getUri() = uri

    override fun close() {
        file?.close()
        file = null
        if (stream != null) transferEnded()
        stream = null
        uri = null
    }

    /** Torrents von hier, alles andere ueber [other]. */
    class Factory(private val torrents: Torrents, private val other: DataSource.Factory) : DataSource.Factory {
        override fun createDataSource(): DataSource = Either(TorrentDataSource(torrents), other.createDataSource())
    }

    private class Either(private val torrent: DataSource, private val other: DataSource) : DataSource {
        private var now: DataSource? = null

        override fun open(spec: DataSpec): Long = (if (Torrents.handles(spec.uri.toString())) torrent else other).also { now = it }.open(spec)
        override fun read(buffer: ByteArray, offset: Int, length: Int) = now!!.read(buffer, offset, length)
        override fun getUri() = now?.uri
        override fun getResponseHeaders() = now?.responseHeaders.orEmpty()
        override fun addTransferListener(listener: TransferListener) {
            torrent.addTransferListener(listener)
            other.addTransferListener(listener)
        }
        override fun close() {
            now?.close()
            now = null
        }
    }
}
