package de.scart.tv.torrent

import android.app.Service
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.IBinder
import android.os.Process
import android.system.Os
import android.util.Base64
import java.io.File
import java.io.IOException
import java.net.Proxy
import java.security.KeyStore
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Der Torrent-Teil in einem eigenen Prozess. Sein Baustein oeffnet Verbindungen an [de.scart.tv.net.Guard] vorbei, deshalb gilt hier eine
 * haertere Regel: Bevor er geladen wird, bindet sich der ganze Prozess ans VPN. Alles, was er danach oeffnet, kann nur dort hinaus, auch
 * Anfragen nach Namen. Faellt das VPN weg, beendet sich der Prozess sofort. Ohne VPN laeuft er gar nicht erst an, egal ob der
 * Kill-Switch an ist.
 *
 * Getrennt ist er auch, damit ein Fehler im Baustein nicht die App mitreisst und sein Speicher nach dem Film wieder frei ist.
 */
class TorrentService : Service() {
    private val manager by lazy { getSystemService(ConnectivityManager::class.java) }
    private val networks = LinkedBlockingQueue<Network>()
    @Volatile private var bound: Network? = null
    @Volatile private var core: TorrentCore? = null

    private val watch = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            networks.offer(network)
        }

        override fun onLost(network: Network) {
            networks.remove(network)
            if (network == bound) die()
        }
    }

    override fun onCreate() {
        super.onCreate()
        val vpn = NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_VPN)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN).build()
        manager.registerNetworkCallback(vpn, watch)
    }

    private fun die() = Process.killProcess(Process.myPid())

    override fun onDestroy() = die()

    override fun onBind(intent: Intent): IBinder = object : ITorrent.Stub() {
        @Synchronized override fun start(library: String): String {
            if (core != null) return ""
            val network = networks.poll(3, TimeUnit.SECONDS) ?: return "vpn"
            bound = network
            if (!manager.bindProcessToNetwork(network) || manager.boundNetworkForProcess != network) return "vpn"
            return try {
                certificates()
                System.setProperty("libtorrent4j.jni.path", library)
                core = TorrentCore(free = Hole::free)
                ""
            } catch (e: LinkageError) {
                "part"
            }
        }

        override fun metadata(magnet: String, seconds: Int, into: String): Boolean {
            val got = running().metadata(magnet, seconds, cacheDir) ?: return false
            File(into).writeBytes(got)
            return true
        }

        override fun open(torrent: String, path: String, size: Long, folder: String, budget: Long): String =
            running().open(File(torrent).readBytes(), TorrentFile(path, size), File(folder), budget).path

        override fun ready(at: Long, wait: Int) = running().ready(at, wait.toLong())

        override fun have(at: Long) = running().have(at)

        override fun page(url: String): String = try {
            running()
            // Ein eigener Zugang ohne [de.scart.tv.net.Guard]: Hier soll sich zeigen, wohin dieser Prozess von selbst geht.
            OkHttpClient.Builder().proxy(Proxy.NO_PROXY).callTimeout(15, TimeUnit.SECONDS).build()
                .newCall(Request.Builder().url(url).build()).execute().use { if (it.isSuccessful) it.body.string() else "" }
        } catch (e: IOException) {
            ""
        }

        override fun seenAs() = running().seenAs().toTypedArray()

        override fun leave() = running().leave()

        override fun status() = running().status().pack()

        override fun quit() = die()
    }

    // Diese Ausnahme kommt auch auf der anderen Seite an.
    private fun running() = core ?: throw IllegalStateException()

    /** Der Baustein kennt die Zertifikate von Android nicht und koennte Tracker und Webquellen mit HTTPS sonst nicht pruefen. */
    private fun certificates() {
        val file = File(cacheDir, "torrent-ca.pem")
        runCatching {
            val store = KeyStore.getInstance("AndroidCAStore").apply { load(null) }
            file.bufferedWriter().use { out ->
                for (name in store.aliases()) {
                    val body = Base64.encodeToString(store.getCertificate(name)?.encoded ?: continue, Base64.DEFAULT)
                    out.write("-----BEGIN CERTIFICATE-----\n$body-----END CERTIFICATE-----\n")
                }
            }
            Os.setenv("SSL_CERT_FILE", file.path, true)
        }
    }
}
