package de.scart.tv

import android.app.Application
import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.room.Room
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.disk.DiskCache
import coil3.disk.directory
import coil3.memory.MemoryCache
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.crossfade
import coil3.serviceLoaderEnabled
import de.scart.tv.data.DavAuth
import de.scart.tv.data.KeystoreCrypto
import de.scart.tv.data.Library
import de.scart.tv.data.ScartDb
import de.scart.tv.data.Prefs
import de.scart.tv.data.SourceWatch
import de.scart.tv.net.Guard
import de.scart.tv.net.Releases
import de.scart.tv.net.Updater
import de.scart.tv.net.Vpn
import de.scart.tv.net.VpnWatch
import de.scart.tv.net.WireGuardEngine
import de.scart.tv.net.apkReader
import de.scart.tv.net.vpnApps
import de.scart.tv.torrent.ServiceEngine
import de.scart.tv.torrent.TorrentDataSource
import de.scart.tv.torrent.TorrentPart
import de.scart.tv.torrent.Torrents
import de.scart.tv.ui.FADE
import de.scart.tv.ui.Ui
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import okhttp3.OkHttpClient

class ScartApp : Application(), SingletonImageLoader.Factory {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val prefs by lazy { Prefs(this, KeystoreCrypto()) }

    /** Steht vor der ersten Verbindung fest: Der Kill-Switch gilt ab dem Start. */
    private val guard by lazy { Guard(prefs.killSwitch).also { VpnWatch(this, it) } }

    @OptIn(UnstableApi::class)
    override fun onCreate() {
        super.onCreate()
        // Der Torrent-Teil laeuft in einem eigenen Prozess und braucht von hier nichts.
        if (File("/proc/self/cmdline").runCatching { readText() }.getOrDefault("").trimEnd('\u0000').endsWith(":torrent")) return
        // Der Player schreibt sonst Fehler samt Adresse ins Protokoll des Geraets, und in der Adresse steht das Passwort.
        androidx.media3.common.util.Log.setLogLevel(androidx.media3.common.util.Log.LOG_LEVEL_OFF)
        useLanguage()
    }

    /** Auch bei jedem Oeffnen: Die Sprache des Geraets kann sich geaendert haben. */
    fun useLanguage() = Language.use(this, prefs.language)

    val vpn by lazy { Vpn(prefs, guard, WireGuardEngine(this), scope, { vpnApps(this) }) }

    private val davAuth = DavAuth()
    private val watch = SourceWatch()

    /** Der einzige Zugang ins Netz. Bilder und Videos nutzen Abwandlungen davon mit demselben Schutz. */
    private val http by lazy {
        guard.protect(OkHttpClient.Builder())
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(45, TimeUnit.SECONDS)
            // Von HTTPS auf HTTP umzuleiten wuerde die Zugangsdaten in der Adresse offenlegen.
            .followSslRedirects(false)
            .addInterceptor(davAuth)
            .eventListener(watch)
            .build()
    }

    private val torrents by lazy {
        val home = noBackupFilesDir.resolve("torrents")
        // Auch die Adresse einer .torrent-Datei leitet oft weiter, manchmal auf HTTP. Zugangsdaten stehen in keiner.
        val open = http.newBuilder().followSslRedirects(true).build()
        Torrents(home, cacheDir.resolve("torrent"), open, guard, scope, TorrentPart(home.resolve("part"), http), { ServiceEngine(this, it) }, shelf = prefs)
    }

    val library by lazy {
        val db = Room.databaseBuilder(this, ScartDb::class.java, "lumen.db").addMigrations(ScartDb.TO_2, ScartDb.TO_3, ScartDb.TO_4, ScartDb.TO_5, ScartDb.TO_6).build()
        Library(this, db, http, prefs, scope, davAuth = davAuth, watch = watch, torrents = torrents)
    }

    private val updater by lazy { Updater(cacheDir.resolve("update"), scope, apkReader(this), prefs = prefs, releases = Releases(http)) }

    fun newUi() = Ui(library, scope, vpn, updater, ::newPlayer)

    @OptIn(UnstableApi::class)
    private fun newPlayer(context: Context): Player {
        // Der Videoserver leitet oft auf einen anderen Rechner weiter, auch auf HTTP.
        val media = http.newBuilder().followSslRedirects(true).build()
        return ExoPlayer.Builder(context, DefaultRenderersFactory(context).setEnableDecoderFallback(true))
            .setMediaSourceFactory(DefaultMediaSourceFactory(TorrentDataSource.Factory(torrents, OkHttpDataSource.Factory(media))))
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
            .setHandleAudioBecomingNoisy(true)
            // Sonst meldet der Player ab Android 12 jede Wiedergabe an die Statistik des Systems.
            .setUsePlatformDiagnostics(false)
            // Das uebernimmt FrameMatcher, zwei Stellen wuerden sich ins Gehege kommen.
            .setVideoChangeFrameRateStrategy(C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_OFF)
            .build()
            .apply {
                trackSelectionParameters = trackSelectionParameters.buildUpon().setPreferredAudioLanguage(Language.code).build()
            }
    }

    override fun newImageLoader(context: PlatformContext) = ImageLoader.Builder(context)
        // Sonst meldet sich zusaetzlich ein ungeschuetzter Netzzugang von selbst an.
        .serviceLoaderEnabled(false)
        .components { add(OkHttpNetworkFetcherFactory({ http.newBuilder().followSslRedirects(true).build() })) }
        .memoryCache { MemoryCache.Builder().maxSizePercent(context, .2).build() }
        .diskCache { DiskCache.Builder().directory(cacheDir.resolve("images")).maxSizeBytes(200L * 1024 * 1024).build() }
        .crossfade(FADE)
        .build()
}
