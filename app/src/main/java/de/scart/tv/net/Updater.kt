package de.scart.tv.net

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import de.scart.tv.Msg
import de.scart.tv.R
import de.scart.tv.data.Prefs
import de.scart.tv.msg
import de.scart.tv.tr
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Was ueber eine App-Datei oder die installierte App zaehlt. [signers] sind Pruefsummen der Zertifikate. */
data class Apk(val app: String, val code: Long, val name: String, val signers: Set<String>)

/**
 * Zwei Wege zu einer neuen Version: von GitHub ([check], [download]) oder vom PC im Heimnetz ([start]). Geprueft wird
 * bei beiden dasselbe.
 *
 * Vom PC (update.ps1): Der Stick wartet und der PC schickt, nicht umgekehrt:
 * So baut Scart keine Verbindung am Kill-Switch vorbei auf, und der PC braucht keine Freigabe in der Firewall.
 *
 * Ein Kennwort gibt es nicht. Wer im Heimnetz ist, kann etwas schicken, angenommen wird aber nur eine
 * neuere Version von Scart mit derselben Signatur. Dasselbe prueft Android beim Installieren noch einmal.
 */
class Updater(
    private val dir: File,
    private val scope: CoroutineScope,
    /** Liest eine Datei, ohne Datei die installierte App. null, wenn es keine App ist. */
    private val read: (File?) -> Apk?,
    private val home: () -> InetAddress? = HomeServer::homeAddress,
    /** Gibt die Datei fuer den Installer frei. */
    val share: (Context, File) -> Uri = ::shareFile,
    /** Hat der Nutzer Scart das Installieren erlaubt? */
    val allowed: (Context) -> Boolean = ::mayInstall,
    private val prefs: Prefs? = null,
    private val releases: Releases? = null,
) {
    sealed interface State {
        data object Off : State
        data object NoNetwork : State
        /** [problem] sagt, warum das zuletzt Geschickte abgelehnt wurde. */
        data class Waiting(val address: String, val problem: String? = null) : State
        data class Receiving(val percent: Int) : State
        data class Ready(val file: File, val name: String) : State
    }

    /** Was auf GitHub bereitliegt. [None] heisst: noch kein Zugang eingerichtet. */
    sealed interface Online {
        data object None : Online
        data object Checking : Online
        data object Current : Online
        data class Available(val release: Release) : Online
        data class Failed(val text: Msg) : Online {
            val message get() = text.toString()
        }
    }

    private val _online = MutableStateFlow(if (prefs?.updateToken == null) Online.None else Online.Current)
    val online: StateFlow<Online> = _online
    private var checkedAt: Long? = null

    /** Beim Start und danach alle paar Stunden. Fehler bleiben still, sie zeigt erst die Update-Seite. */
    fun checkIfOld() {
        val at = checkedAt
        if (prefs?.updateToken == null || at != null && System.nanoTime() - at < 6 * 3_600_000_000_000L) return
        scope.launch {
            check()
            if (_online.value is Online.Failed) {
                _online.value = Online.Current
                checkedAt = null
            }
        }
    }

    suspend fun check() {
        val token = prefs?.updateToken ?: return
        _online.value = Online.Checking
        _online.value = try {
            val r = releases!!.latest(token)
            checkedAt = System.nanoTime()
            if (r.code > installed.code) Online.Available(r) else Online.Current
        } catch (e: UpdateException) {
            Online.Failed(e.text)
        }
    }

    /** Laedt die Version von [Online.Available] und legt sie zum Installieren bereit. Nur, solange die Seite offen ist. */
    suspend fun download() {
        val release = (_online.value as? Online.Available)?.release ?: return
        val token = prefs?.updateToken ?: return
        val t = synchronized(this) { turn } ?: return
        if (!t.busy.compareAndSet(false, true)) return
        val file = File(dir, "scart.apk")
        try {
            dir.mkdirs()
            if (dir.usableSpace < release.size * 3) throw UpdateException(msg(R.string.no_space))
            show(t, State.Receiving(0))
            releases!!.download(token, release, file) { show(t, State.Receiving(it)) }
            val new = withContext(Dispatchers.IO) { runCatching { read(file) }.getOrNull() }
            problem(new)?.let { throw UpdateException(Msg.plain(it)) }
            show(t, State.Ready(file, new!!.name))
        } catch (e: IOException) {
            file.delete()
            runCatching { show(t, idle(t)) }
            _online.value = Online.Failed((e as? UpdateException)?.text ?: msg(R.string.download_aborted))
        } finally {
            t.busy.set(false)
        }
    }

    /** Prueft den Schluessel und speichert ihn nur, wenn er passt. */
    suspend fun connect(text: String) {
        val token = Releases.token(text)
        releases!!.check(token)
        prefs!!.updateToken = token
        check()
    }

    fun disconnect() {
        prefs?.updateToken = null
        _online.value = Online.None
    }

    /** Offene Einrichtung per Handy. */
    var pairing: Pairing? = null
        private set

    fun startPairing(page: ByteArray, onDone: () -> Unit): Pairing {
        pairing?.close()
        return Pairing(page, scope, home()) { text ->
            try {
                connect(text)
            } catch (e: UpdateException) {
                throw VpnException(e.text, e)
            }
            onDone()
            tr(R.string.phone_done)
        }.also { pairing = it }
    }

    fun stopPairing() {
        pairing?.close()
        pairing = null
    }

    /** Ein Durchgang von [start] bis [stop]. Was danach noch ankommt, zaehlt nicht mehr. */
    private class Turn {
        val busy = AtomicBoolean()
        lateinit var server: HomeServer
    }

    val installed: Apk = read(null) ?: Apk("", 0, "", emptySet())
    private val _state = MutableStateFlow<State>(State.Off)
    val state: StateFlow<State> = _state
    private var turn: Turn? = null

    init {
        // Nach dem Update startet Scart neu, dann liegt die Datei hier nur noch herum.
        dir.deleteRecursively()
    }

    @Synchronized fun start() {
        stop()
        val t = Turn()
        turn = t
        t.server = HomeServer(scope, home(), PORT) { serve(t, it) }
        _state.value = idle(t)
    }

    private fun idle(t: Turn): State = t.server.address?.let { State.Waiting(it) } ?: State.NoNetwork

    @Synchronized fun stop() {
        turn?.server?.close()
        turn = null
        _state.value = State.Off
    }

    @Synchronized private fun show(t: Turn, state: State) {
        if (t !== turn) throw IOException("Beendet")
        _state.value = state
    }

    // Wartet, bis start() durch ist: Vorher steht der Server noch nicht in t.
    @Synchronized private fun waiting(t: Turn, problem: String) = State.Waiting(t.server.address!!, problem)

    private fun serve(t: Turn, r: HomeServer.Request) = when {
        r.method == "GET" && r.path == "/" -> r.say(200, "Scart ${installed.code}")
        // PUT, weil fremde Webseiten das im Browser nicht ohne Rueckfrage beim Server duerfen.
        r.method == "PUT" && r.path == "/update" -> when {
            r.length !in 1..MAX -> refuse(r, 413, tr(R.string.phone_bad_file))
            !t.busy.compareAndSet(false, true) -> refuse(r, 409, tr(R.string.update_busy))
            else -> {
                // Erst aufraeumen, dann antworten: Der PC darf sofort danach den naechsten Versuch starten.
                val (status, text) = try {
                    take(t, r)
                } catch (e: Exception) {
                    // Schlaegt fehl, wenn der Nutzer die Seite geschlossen hat. Dann gibt es nichts zu melden.
                    val gone = runCatching { waiting(t, tr(R.string.transfer_aborted)) }.getOrNull()
                    t.busy.set(false)
                    if (gone != null) runCatching { show(t, gone) }
                    throw e
                }
                t.busy.set(false)
                r.say(status, text)
            }
        }
        else -> r.say(404, tr(R.string.not_found))
    }

    private fun refuse(r: HomeServer.Request, status: Int, why: String) {
        r.skip(MAX)
        r.say(status, why)
    }

    /** Liefert die Antwort an den PC. Uebrig bleibt die Datei nur, wenn sie installiert werden darf. */
    private fun take(t: Turn, r: HomeServer.Request): Pair<Int, String> {
        val file = File(dir, "scart.apk")
        fun reject(status: Int, why: String): Pair<Int, String> {
            file.delete()
            show(t, waiting(t, why))
            return status to why
        }
        dir.mkdirs()
        // Fire OS legt beim Installieren eine Kopie an und entpackt sie.
        if (dir.usableSpace < r.length * 3L) {
            r.skip(MAX)
            return reject(507, tr(R.string.no_space))
        }
        try {
            receive(t, r, file)
        } catch (e: IOException) {
            file.delete()
            throw e
        }
        // Eine kaputte Datei darf hoechstens abgelehnt werden, nicht Scart beenden.
        val new = runCatching { read(file) }.getOrNull()
        problem(new)?.let { return reject(422, it) }
        show(t, State.Ready(file, new!!.name))
        return 200 to tr(R.string.update_arrived)
    }

    private fun receive(t: Turn, r: HomeServer.Request, into: File) {
        val buffer = ByteArray(64 * 1024)
        var at = 0
        show(t, State.Receiving(0))
        into.outputStream().use { out ->
            while (at < r.length) {
                val n = r.body.read(buffer, 0, minOf(buffer.size, r.length - at))
                if (n < 0) throw IOException("Ende")
                out.write(buffer, 0, n)
                at += n
                show(t, State.Receiving((at * 100L / r.length).toInt()))
            }
        }
    }

    private fun problem(new: Apk?): String? = when {
        new == null -> tr(R.string.apk_not_app)
        new.app != installed.app -> tr(R.string.apk_not_scart)
        installed.signers.isEmpty() || new.signers != installed.signers -> tr(R.string.apk_foreign)
        new.code <= installed.code -> tr(R.string.apk_old, new.name, installed.name)
        else -> null
    }

    private companion object {
        const val PORT = 8090
        const val MAX = 100 * 1024 * 1024
    }
}

/** Vor Android 8 gilt die Erlaubnis fuer das ganze Geraet, dort meldet sich der Installer selbst. */
fun mayInstall(context: Context) = Build.VERSION.SDK_INT < 26 || context.packageManager.canRequestPackageInstalls()

/** Die Seite in den Einstellungen des Sticks, auf der man Scart das Installieren erlaubt. */
fun permissionIntent(context: Context): Intent =
    Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + context.packageName)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

fun shareFile(context: Context, file: File): Uri = FileProvider.getUriForFile(context, context.packageName + ".update", file)

fun apkReader(context: Context): (File?) -> Apk? = { file ->
    val pm = context.packageManager
    // Der neuere Weg GET_SIGNING_CERTIFICATES liefert fuer Dateien nicht auf jeder Android-Version etwas.
    @Suppress("DEPRECATION") val flags = PackageManager.GET_SIGNATURES
    val info: PackageInfo? = if (file == null) pm.getPackageInfo(context.packageName, flags) else pm.getPackageArchiveInfo(file.path, flags)
    info?.let {
        @Suppress("DEPRECATION") val signers = it.signatures.orEmpty().map { s ->
            MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { b -> "%02x".format(b) }
        }
        Apk(it.packageName, PackageInfoCompat.getLongVersionCode(it), it.versionName.orEmpty(), signers.toSet())
    }
}

/** Oeffnet die Rueckfrage von Fire OS. Ohne deren Bestaetigung wird nichts installiert. */
fun installIntent(uri: Uri): Intent = Intent(Intent.ACTION_VIEW)
    .setDataAndType(uri, "application/vnd.android.package-archive")
    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
