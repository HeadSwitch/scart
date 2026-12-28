package de.scart.tv.net

import java.io.BufferedInputStream
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Semaphore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** Kleiner HTTP-Server, der nur Anfragen aus dem Heimnetz annimmt, eine je Verbindung. Laeuft bis [close]. */
class HomeServer(
    scope: CoroutineScope,
    private val host: InetAddress?,
    port: Int,
    private val handle: (Request) -> Unit,
) : Closeable {
    private val server: ServerSocket? = host?.let { listen(it, port) }
    private val slots = Semaphore(8)

    /** null, wenn der Stick in keinem Heimnetz ist. */
    val address: String? get() = server?.let { "http://${host!!.hostAddress}:${it.localPort}/" }

    init {
        if (server != null) scope.launch(Dispatchers.IO) {
            while (!server.isClosed) {
                val socket = try {
                    server.accept()
                } catch (e: IOException) {
                    break
                }
                if (!isHome(socket.inetAddress) || !slots.tryAcquire()) {
                    runCatching { socket.close() }
                    continue
                }
                launch {
                    try {
                        socket.use { handle(Request.read(it)) }
                    } catch (e: IOException) {
                        // Abgebrochene Verbindungen sind bei Browsern normal.
                    } finally {
                        slots.release()
                    }
                }
            }
        }
    }

    override fun close() {
        runCatching { server?.close() }
    }

    /** [length] ist -1, wenn die Angabe unbrauchbar ist. */
    class Request private constructor(private val socket: Socket, val method: String?, val path: String?, val length: Int, val body: InputStream) {
        fun bytes(): ByteArray {
            val into = ByteArray(length)
            var at = 0
            while (at < into.size) {
                val n = body.read(into, at, into.size - at)
                if (n < 0) throw IOException("Ende")
                at += n
            }
            return into
        }

        /** Liest den Inhalt weg. Sonst reisst die Verbindung ab, bevor eine Ablehnung ankommt. */
        fun skip(most: Int) {
            val junk = ByteArray(8192)
            var left = length.coerceIn(0, most)
            while (left > 0) left -= body.read(junk, 0, minOf(left, junk.size)).also { if (it < 0) throw IOException("Ende") }
        }

        fun say(status: Int, text: String) = answer(status, "text/plain", text.toByteArray())

        fun answer(status: Int, type: String, body: ByteArray) {
            val head = "HTTP/1.1 $status OK\r\nContent-Type: $type; charset=utf-8\r\nContent-Length: ${body.size}\r\n" +
                "Cache-Control: no-store\r\nReferrer-Policy: no-referrer\r\nX-Content-Type-Options: nosniff\r\nX-Frame-Options: DENY\r\n" +
                "Content-Security-Policy: default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; connect-src 'self'\r\n" +
                "Connection: close\r\n\r\n"
            socket.getOutputStream().apply {
                write(head.toByteArray())
                write(body)
                flush()
            }
        }

        companion object {
            internal fun read(socket: Socket): Request {
                socket.soTimeout = 10_000
                val input = BufferedInputStream(socket.getInputStream())
                val request = line(input).split(' ')
                var length = 0
                while (true) {
                    val header = line(input)
                    if (header.isEmpty()) break
                    if (header.startsWith("Content-Length:", true)) length = header.substringAfter(':').trim().toIntOrNull() ?: -1
                }
                return Request(socket, request.getOrNull(0), request.getOrNull(1), length, input)
            }

            private fun line(input: InputStream): String {
                val out = StringBuilder()
                while (true) {
                    val c = input.read()
                    if (c < 0) throw IOException("Ende")
                    if (c == '\n'.code) return out.toString().trimEnd('\r')
                    if (out.length >= 4096) throw IOException("Zeile zu lang")
                    out.append(c.toChar())
                }
            }
        }
    }

    companion object {
        private fun listen(host: InetAddress, wanted: Int): ServerSocket? {
            for (port in listOf(wanted, 0)) {
                val s = ServerSocket()
                try {
                    s.reuseAddress = true
                    s.bind(InetSocketAddress(host, port))
                    return s
                } catch (e: IOException) {
                    s.close()
                }
            }
            return null
        }

        internal fun isHome(a: InetAddress) = a.isSiteLocalAddress || a.isLoopbackAddress

        /** Adresse im WLAN oder LAN. VPN-Schnittstellen zaehlen nicht, dort findet niemand den Stick. */
        fun homeAddress(): InetAddress? = runCatching {
            NetworkInterface.getNetworkInterfaces().asSequence()
                .filter { it.isUp && !it.isLoopback && !it.isPointToPoint && !it.name.startsWith("tun") && !it.name.startsWith("wg") }
                .sortedBy { if (it.name.startsWith("wlan") || it.name.startsWith("eth")) 0 else 1 }
                .flatMap { it.inetAddresses.asSequence() }
                .firstOrNull { it is Inet4Address && it.isSiteLocalAddress }
        }.getOrNull()
    }
}
