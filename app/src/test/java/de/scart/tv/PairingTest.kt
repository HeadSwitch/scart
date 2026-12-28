package de.scart.tv

import de.scart.tv.net.HomeServer
import de.scart.tv.net.Pairing
import de.scart.tv.net.VpnException
import java.io.IOException
import java.net.InetAddress
import java.net.Socket
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Verschluesselt wie die Seite auf dem Handy. */
fun sealLikePhone(code: String, text: String): ByteArray {
    fun hmac(key: ByteArray, data: ByteArray) = Mac.getInstance("HmacSHA256").run { init(SecretKeySpec(key, "HmacSHA256")); doFinal(data) }
    val key = hmac(code.toByteArray(), "scart-pairing-1".toByteArray())
    val nonce = ByteArray(16).also { SecureRandom().nextBytes(it) }
    val enc = hmac(key, "enc".toByteArray())
    val data = text.toByteArray()
    val sealed = ByteArray(data.size) { i ->
        val block = hmac(enc, nonce + byteArrayOf(0, 0, (i / 32 shr 8).toByte(), (i / 32).toByte()))
        (data[i].toInt() xor block[i % 32].toInt()).toByte()
    }
    return nonce + sealed + hmac(hmac(key, "mac".toByteArray()), nonce + sealed)
}

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [30], application = TestApp::class)
class PairingTest {
    private val got = mutableListOf<String>()
    private var refuse = false
    private val home = InetAddress.getByName("127.0.0.1")
    private val pairing = Pairing("<seite>".toByteArray(), CoroutineScope(SupervisorJob() + Dispatchers.IO), home) {
        if (refuse) throw VpnException(msg(R.string.wg_invalid))
        got += it
        "Übernommen"
    }
    private val phone = OkHttpClient()

    @After fun close() = pairing.close()

    private fun send(body: ByteArray): Pair<Int, String> =
        phone.newCall(Request.Builder().url(pairing.address + "send").post(body.toRequestBody()).build()).execute().use { it.code to it.body.string() }

    @Test fun seiteUndDateiKommenAn() {
        val page = phone.newCall(Request.Builder().url(pairing.link!!).build()).execute().use { it.body.string() }
        assertEquals("<seite>", page)
        val text = "ä".repeat(2000)
        assertEquals(200 to "Übernommen", send(sealLikePhone(pairing.code, text)))
        assertEquals(listOf(text), got)
    }

    /** Erzeugt mit tools/pairing-vektor.js, also mit dem Code, der wirklich auf dem Handy laeuft. */
    @Test fun verstehtDieSeiteAufDemHandy() {
        val hex = "000102030405060708090a0b0c0d0e0fad08de639bd3044d9b0fa660095a764baede4119f853b7e4f8d64123ac2419adabfa8bd500d0fd1be12d478189bc36bc6303fa144258adc86c792f0e942dd90b3f90e1fea56c3737ed2c77d008c41f9d57805265e2008debe38abf5e64c6a9921f82"
        val sealed = ByteArray(hex.length / 2) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
        assertEquals("Geheime Datei mit Umlaut ä und mehr als zweiunddreißig Zeichen.\n", Pairing.open("ABCDEFGH2345", sealed))
        assertNull(Pairing.open("ABCDEFGH2346", sealed))
        sealed.indices.forEach { i ->
            assertNull("Byte $i veraendert", Pairing.open("ABCDEFGH2345", sealed.copyOf().also { it[i] = (it[i] + 1).toByte() }))
        }
    }

    @Test fun codeStehtNurHinterDemRautezeichenUndIstJedesMalNeu() {
        assertEquals(pairing.address + "#" + pairing.code, pairing.link)
        assertEquals(12, pairing.code.length)
        val other = Pairing(ByteArray(0), CoroutineScope(Dispatchers.IO), home) { "" }
        assertNotEquals(pairing.code, other.code)
        other.close()
        val sealed = sealLikePhone(pairing.code, "PrivateKey = abc")
        assertFalse("nichts im Klartext auf der Leitung", "PrivateKey" in String(sealed, Charsets.ISO_8859_1))
    }

    @Test fun falscherCodeBringtNichtsUndNachZehnIstSchluss() {
        repeat(9) { assertEquals(403 to "Der Code stimmt nicht.", send(sealLikePhone("AAAAAAAAAAAA", "x".repeat(50)))) }
        // Gegenprobe: Bis hierher geht der richtige noch.
        assertEquals(200, send(sealLikePhone(pairing.code, "gut")).first)
        assertTrue("neu öffnen" in send(sealLikePhone("AAAAAAAAAAAA", "x".repeat(50))).second)
        assertThrows(IOException::class.java) { send(sealLikePhone(pairing.code, "zu spaet")) }
        assertEquals(listOf("gut"), got)
    }

    @Test fun unbrauchbaresWirdErklaertUndZuGrossesAbgelehnt() {
        refuse = true
        assertEquals(422 to "Das ist keine gültige WireGuard-Datei.", send(sealLikePhone(pairing.code, "Quatsch")))
        assertEquals(413, send(ByteArray(10)).first)
        assertEquals(413, send(ByteArray(70_000)).first)
        assertEquals(404, phone.newCall(Request.Builder().url(pairing.address + "anderes").build()).execute().use { it.code })
    }

    @Test fun haengendeVerbindungHaeltNiemandenAuf() {
        // Browser oeffnen gern Verbindungen auf Vorrat, ohne etwas zu schicken.
        val idle = List(5) { Socket(home, pairing.address!!.substringAfterLast(':').trimEnd('/').toInt()) }
        assertEquals(200, send(sealLikePhone(pairing.code, "geht")).first)
        idle.forEach { it.close() }
    }

    @Test fun nurImHeimnetzUndNurSolangeOffen() {
        fun ip(s: String) = InetAddress.getByName(s)
        listOf("192.168.1.4", "10.0.0.8", "172.16.3.3").forEach { assertTrue(it, HomeServer.isHome(ip(it))) }
        listOf("8.8.8.8", "203.0.113.7", "172.32.0.1").forEach { assertFalse(it, HomeServer.isHome(ip(it))) }
        pairing.close()
        assertThrows(IOException::class.java) { send(sealLikePhone(pairing.code, "x")) }
    }
}
