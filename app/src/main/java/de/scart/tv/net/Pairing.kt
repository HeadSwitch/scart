package de.scart.tv.net

import de.scart.tv.R
import de.scart.tv.tr
import java.io.Closeable
import java.io.IOException
import java.net.InetAddress
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.runBlocking

/**
 * Nimmt eine Datei vom Handy an. Laeuft nur, solange der QR-Code zu sehen ist, bei der Suche bis man sie verlaesst, und
 * nur im Heimnetz.
 *
 * Die Verbindung ist einfaches HTTP, die Datei enthaelt aber einen privaten Schluessel. Deshalb
 * verschluesselt das Handy sie mit dem [code]. Der steht im QR-Code hinter dem #, diesen Teil einer
 * Adresse schickt ein Browser nie mit. Wer nur mithoert, kann nichts lesen, wer den Code nicht kennt,
 * nichts unterschieben. Gegen jemanden, der im WLAN aktiv die Seite austauscht, hilft das nicht.
 */
class Pairing(
    private val page: ByteArray,
    scope: CoroutineScope,
    host: InetAddress? = HomeServer.homeAddress(),
    /** Groesser darf das Geschickte nicht sein. */
    private val most: Int = MAX,
    /** Fuer Seiten, die mitlaufen: was gerade dort stehen soll. Geht mit dem Code verschluesselt hinaus. */
    private val state: (() -> String)? = null,
    /** Liefert den Text fuers Handy, bei [VpnException] deren Meldung. */
    private val receive: suspend (String) -> String,
) : Closeable {
    val code = newCode()
    private val wrong = AtomicInteger()
    // Als Letztes: Ab hier koennen Anfragen kommen.
    private val server = HomeServer(scope, host, PORT, ::serve)

    /** null, wenn der Stick in keinem Heimnetz ist. */
    val address: String? get() = server.address
    val link: String? get() = address?.let { "$it#$code" }

    @Volatile private var closed = false

    /** Falsch auch ohne Heimnetz und nach zu vielen falschen Codes. */
    val open get() = !closed && address != null

    override fun close() {
        closed = true
        server.close()
    }

    private fun serve(r: HomeServer.Request) = when {
        // Eine Verbindung kann noch angenommen sein, waehrend gerade geschlossen wird.
        closed -> throw IOException()
        r.method == "GET" && r.path == "/" -> r.answer(200, "text/html", page)
        r.method == "POST" && r.path == "/send" -> if (r.length in 49..most) take(r) else {
            r.skip(8 * 1024 * 1024)
            r.say(413, tr(R.string.phone_bad_file))
        }
        r.method == "GET" && r.path == "/state" && state != null -> r.answer(200, "application/octet-stream", seal(code, state()))
        else -> r.say(404, tr(R.string.not_found))
    }

    private fun take(r: HomeServer.Request) {
        val text = open(code, r.bytes())
        if (text == null) {
            // Gegen Durchprobieren: Danach braucht es einen neuen QR-Code.
            val over = wrong.incrementAndGet() >= TRIES
            // Vor der Antwort, sonst passt genau dazwischen noch ein Versuch.
            if (over) closed = true
            r.say(403, if (over) tr(R.string.phone_too_many) else tr(R.string.phone_wrong_code))
            if (over) close()
            return
        }
        try {
            r.say(200, runBlocking { receive(text) })
        } catch (e: VpnException) {
            r.say(422, e.message!!)
        }
    }

    companion object {
        private const val PORT = 8089
        const val MAX = 64 * 1024 + 48
        private const val TRIES = 10

        // Ohne 0/O, 1/I/L: Der Code laesst sich auch abtippen. 12 Zeichen sind knapp 60 Bit.
        private const val LETTERS = "ABCDEFGHJKMNPQRSTUVWXYZ23456789"

        private fun newCode(): String {
            val random = SecureRandom()
            return String(CharArray(12) { LETTERS[random.nextInt(LETTERS.length)] })
        }

        private fun hmac(key: ByteArray, vararg parts: ByteArray): ByteArray = Mac.getInstance("HmacSHA256").run {
            init(SecretKeySpec(key, "HmacSHA256"))
            parts.forEach(::update)
            doFinal()
        }

        /** Verschluesselt fuers Handy, genau wie [open] es von dort erwartet. */
        internal fun seal(code: String, text: String): ByteArray {
            val key = hmac(code.toByteArray(), "scart-pairing-1".toByteArray())
            val nonce = ByteArray(16).also(SecureRandom()::nextBytes)
            val body = nonce + mix(key, nonce, text.toByteArray())
            return body + hmac(hmac(key, "mac".toByteArray()), body)
        }

        private fun mix(key: ByteArray, nonce: ByteArray, text: ByteArray): ByteArray {
            val enc = hmac(key, "enc".toByteArray())
            for (i in text.indices step 32) {
                val stream = hmac(enc, nonce, ByteBuffer.allocate(4).putInt(i / 32).array())
                for (j in 0 until minOf(32, text.size - i)) text[i + j] = (text[i + j].toInt() xor stream[j].toInt()).toByte()
            }
            return text
        }

        /** Gegenstueck zu seal() in pairing.html: 16 Byte Zufall, Inhalt, 32 Byte Pruefsumme. null, wenn sie nicht stimmt. */
        internal fun open(code: String, sealed: ByteArray): String? {
            if (sealed.size < 48) return null
            val key = hmac(code.toByteArray(), "scart-pairing-1".toByteArray())
            val body = sealed.copyOf(sealed.size - 32)
            val tag = sealed.copyOfRange(sealed.size - 32, sealed.size)
            if (!MessageDigest.isEqual(tag, hmac(hmac(key, "mac".toByteArray()), body))) return null
            return String(mix(key, body.copyOf(16), body.copyOfRange(16, body.size)))
        }
    }
}
