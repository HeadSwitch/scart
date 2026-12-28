package de.scart.tv

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.annotation.DelicateCoilApi
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.allowHardware
import coil3.request.crossfade
import de.scart.tv.data.Library
import de.scart.tv.data.Playable
import de.scart.tv.data.Prefs
import de.scart.tv.ui.ScartRoot
import de.scart.tv.ui.Ui
import de.scart.tv.net.Engine
import de.scart.tv.net.Vpn
import de.scart.tv.net.VpnException
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import okio.Buffer
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Kein Test, sondern die echte App zum Ausprobieren im Browser (vorschau.ps1). Nur Video fehlt: Der
 * Player zeigt Schwarz und zaehlt die Zeit. Der Server ist nur von diesem Rechner erreichbar.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = TestApp::class, qualifiers = "w960dp-h540dp-land-television-tvdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class Preview {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private object NoEngine : Engine {
        override fun permission() = null
        override fun up(config: String) = throw VpnException(Msg.plain("In der Vorschau am PC gibt es kein VPN."))
        override fun down() = Unit
    }

    private sealed interface Input {
        data class Key(val code: Int, val down: Boolean) : Input
        data class Text(val c: String) : Input
    }

    private val inputs = LinkedBlockingQueue<Input>()
    private val lock = Object()
    private var frame = ByteArray(0)
    private var number = 0
    @Volatile private var stop = false

    @OptIn(DelicateCoilApi::class)
    @Test fun run() {
        val mode = System.getProperty("scart.preview").orEmpty()
        assumeTrue(mode.isNotEmpty())
        val fake = Fake()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val library = if (mode == "eigene") {
            val http = fake.guard.protect(OkHttpClient.Builder()).connectTimeout(15, TimeUnit.SECONDS).readTimeout(45, TimeUnit.SECONDS).followSslRedirects(false).build()
            Library(fake.context, fake.db, http, Prefs(fake.context, FlipCrypto), scope)
        } else runBlocking {
            fake.connected()
            fake.library.also { lib ->
                val s = lib.dao.title("s1")!!
                lib.saveProgress(Playable(s, lib.loadEpisodes(s)[2]), 1_500_000, 2_400_000)
                lib.saveProgress(Playable(lib.dao.title("m1")!!, null), 3_200_000, 9_180_000)
                listOf("m6", "s2", "m2").forEach { lib.toggleFavorite(it) }
            }
        }
        val client = fake.guard.protect(OkHttpClient.Builder()).build()
        // Am PC gibt es kein Android-VPN. Bei eigener Quelle darf es deshalb nicht so aussehen, als waere eins da.
        val vpn = if (mode == "eigene") Vpn(library.prefs, fake.guard, NoEngine, scope) else fake.vpn
        // Hardware-Bilder lassen sich nicht in ein normales Bild zeichnen.
        SingletonImageLoader.setUnsafe(
            ImageLoader.Builder(fake.context).components { add(OkHttpNetworkFetcherFactory({ client })) }.allowHardware(false).crossfade(180).build(),
        )
        var player: FakePlayer? = null
        val app = Ui(library, CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate), vpn, fake.updater) { FakePlayer().also { player = it } }

        val server = MockWebServer().apply {
            dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest) = answer(request)
            }
            start(InetAddress.getByName("127.0.0.1"), 8098)
        }
        rule.mainClock.autoAdvance = false
        rule.setContent { ScartRoot(app) }
        println("Vorschau bereit: http://127.0.0.1:8098")

        val view = rule.activity.window.decorView
        var clock = System.nanoTime()
        var hash = 0
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        while (!stop) {
            val input = inputs.poll(25, TimeUnit.MILLISECONDS)
            if (input != null) handle(input, app)
            val passed = ((System.nanoTime() - clock) / 1_000_000).coerceIn(16, 400)
            clock = System.nanoTime()
            rule.mainClock.advanceTimeBy(passed)
            rule.waitForIdle()
            player?.let { p -> if (!p.released && p.isPlaying) rule.runOnUiThread { p.move((p.now + passed).coerceAtMost(p.length)); if (p.now >= p.length) p.finish() } }
            bitmap.eraseColor(android.graphics.Color.BLACK)
            rule.runOnUiThread { view.draw(Canvas(bitmap)) }
            val pixels = java.nio.ByteBuffer.allocate(bitmap.byteCount).also(bitmap::copyPixelsToBuffer)
            val now = pixels.array().contentHashCode()
            if (now != hash) {
                hash = now
                val out = ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 88, it) }
                synchronized(lock) {
                    frame = out.toByteArray()
                    number++
                    lock.notifyAll()
                }
            }
        }
        server.close()
        fake.close()
    }

    private fun handle(i: Input, app: Ui) {
        when (i) {
            is Input.Key -> rule.runOnUiThread {
                // Zurueck auf der Startseite wuerde die App beenden, hier soll sie offen bleiben.
                if (i.code == KeyEvent.KEYCODE_BACK) {
                    if (!i.down && rule.activity.onBackPressedDispatcher.hasEnabledCallbacks()) rule.activity.onBackPressedDispatcher.onBackPressed()
                } else rule.activity.dispatchKeyEvent(KeyEvent(if (i.down) KeyEvent.ACTION_DOWN else KeyEvent.ACTION_UP, i.code))
            }
            is Input.Text -> {
                val field = rule.onAllNodes(isFocused() and hasSetTextAction())
                val search = app.place.memory as? de.scart.tv.ui.SearchMemory
                if (field.fetchSemanticsNodes().isNotEmpty()) { if (i.c == "\b") field[0].performTextClearance() else field[0].performTextInput(i.c) }
                else if (search != null) search.text = if (i.c == "\b") search.text.dropLast(1) else (search.text + i.c.lowercase()).take(40)
            }
        }
    }

    private fun answer(r: RecordedRequest): MockResponse {
        // Andere Webseiten duerfen hier nichts ausloesen und nichts mitlesen.
        if (r.headers["Host"] != "127.0.0.1:8098" || r.headers["Sec-Fetch-Site"] !in listOf(null, "same-origin", "none")) return MockResponse(code = 403)
        return when (r.url.encodedPath) {
            "/" -> MockResponse.Builder().addHeader("Content-Type", "text/html; charset=utf-8").body(PAGE).build()
            "/frame" -> {
                val seen = r.url.queryParameter("n")?.toIntOrNull() ?: -1
                val (n, bytes) = synchronized(lock) {
                    if (number == seen) lock.wait(2000)
                    number to frame
                }
                if (n == seen || bytes.isEmpty()) MockResponse(code = 204)
                else MockResponse.Builder().addHeader("Content-Type", "image/jpeg").addHeader("Cache-Control", "no-store").addHeader("X-N", "$n").body(Buffer().write(bytes)).build()
            }
            "/key" -> {
                KEYS[r.url.queryParameter("k")]?.let { inputs += Input.Key(it, r.url.queryParameter("d") == "1") }
                MockResponse(code = 204)
            }
            "/text" -> {
                r.body?.utf8()?.take(200)?.let { inputs += Input.Text(it) }
                MockResponse(code = 204)
            }
            "/stop" -> {
                stop = true
                MockResponse(code = 204)
            }
            else -> MockResponse(code = 404)
        }
    }

    private companion object {
        val KEYS = mapOf(
            "up" to KeyEvent.KEYCODE_DPAD_UP, "down" to KeyEvent.KEYCODE_DPAD_DOWN, "left" to KeyEvent.KEYCODE_DPAD_LEFT,
            "right" to KeyEvent.KEYCODE_DPAD_RIGHT, "ok" to KeyEvent.KEYCODE_DPAD_CENTER, "back" to KeyEvent.KEYCODE_BACK,
            "play" to KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
        )
        const val PAGE = """<!doctype html><html lang="de"><meta charset="utf-8"><meta name="viewport" content="width=device-width">
<title>Scart Vorschau</title><style>
*{box-sizing:border-box}body{margin:0;background:#000;color:#a1a1aa;font:13px system-ui;min-height:100vh;display:flex;flex-direction:column;align-items:center;justify-content:center;gap:14px;padding:14px}
img{width:100%;max-width:1280px;aspect-ratio:16/9;background:#0b0b0c;display:block}
div{display:flex;flex-wrap:wrap;gap:6px;justify-content:center}button{background:#1a1a1d;color:#f4f4f5;border:0;border-radius:6px;padding:9px 14px;font:inherit;touch-action:none}
button:active{background:#f4f4f5;color:#000}p{margin:0;text-align:center;line-height:1.6}</style>
<img id="i" alt="App">
<div><button data-k="left">←</button><button data-k="up">↑</button><button data-k="down">↓</button><button data-k="right">→</button><button data-k="ok">OK</button><button data-k="back">Zurück</button><button data-k="play">Play/Pause</button></div>
<p id="s">Pfeiltasten, Enter = OK (lange halten: Favorit), Esc = Zurück, Leertaste = Play/Pause<br>VPN und Video gibt es hier nur zum Schein, echt sind sie erst auf dem Stick</p>
<script>
const map={ArrowUp:'up',ArrowDown:'down',ArrowLeft:'left',ArrowRight:'right',Enter:'ok',Escape:'back'},img=document.getElementById('i'),s=document.getElementById('s'),help=s.innerHTML;
let q=Promise.resolve();const post=(u,b)=>q=q.then(()=>fetch(u,{method:'POST',body:b})).catch(()=>{});
const key=(k,d)=>post('/key?k='+k+'&d='+(d?1:0));
addEventListener('keydown',e=>{if(e.ctrlKey||e.metaKey||e.altKey)return;const k=map[e.key];if(k){e.preventDefault();if(k==='ok'&&e.repeat)return;key(k,1);if(k!=='ok')key(k,0)}
else if(e.key==='Backspace'){e.preventDefault();post('/text','\b')}else if(e.key.length===1){e.preventDefault();if(e.key===' '){key('play',1);key('play',0)}else post('/text',e.key)}});
addEventListener('keyup',e=>{if(e.key==='Enter'){e.preventDefault();key('ok',0)}});
addEventListener('paste',e=>post('/text',e.clipboardData.getData('text')));
document.querySelectorAll('button').forEach(b=>{let on=0;b.onpointerdown=e=>{e.preventDefault();on=1;key(b.dataset.k,1)};const up=()=>{if(on){on=0;key(b.dataset.k,0)}};b.onpointerup=up;b.onpointerleave=up;b.tabIndex=-1});
(async()=>{let n=-1,u;for(;;){try{const r=await fetch('/frame?n='+n);if(r.status===200){n=r.headers.get('X-N');const o=u;u=URL.createObjectURL(await r.blob());img.src=u;if(o)setTimeout(()=>URL.revokeObjectURL(o),500)}s.innerHTML=help}catch{s.textContent='Vorschau ist beendet';n=-1;await new Promise(f=>setTimeout(f,1500))}}})();
</script></html>"""
    }
}
