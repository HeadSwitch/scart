package de.scart.tv.data

import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import okio.ByteString.Companion.decodeBase64
import okio.ByteString.Companion.toByteString

/** Eine Adresse gehoert genau zu ihrem Listenlink. Ein Wechsel darf keine Platzhalter neu belegen. */
internal class StreamPaths(bytes: ByteArray, link: String) {
    private val key = SecretKeySpec(bytes, "AES")
    private val source = MessageDigest.getInstance("SHA-256").digest(link.toByteArray())
    private val random = SecureRandom()

    fun seal(url: String): String {
        val iv = ByteArray(12).also(random::nextBytes)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv))
        cipher.updateAAD(source)
        return "v2:" + (iv + cipher.doFinal(url.toByteArray())).toByteString().base64()
    }

    fun open(value: String): String? {
        if (!value.startsWith("v2:")) return null
        val data = value.substring(3).decodeBase64()?.toByteArray() ?: return null
        if (data.size < 29) return null
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, data, 0, 12))
        cipher.updateAAD(source)
        return try {
            String(cipher.doFinal(data, 12, data.size - 12), Charsets.UTF_8)
        } catch (_: java.security.GeneralSecurityException) {
            null
        }
    }
}
