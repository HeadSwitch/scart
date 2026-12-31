package de.scart.tv.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import de.scart.tv.net.VpnServer
import de.scart.tv.torrent.Feed
import de.scart.tv.torrent.Torrents
import java.security.GeneralSecurityException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import org.json.JSONArray

interface Crypto {
    fun seal(plain: ByteArray): ByteArray
    fun open(sealed: ByteArray): ByteArray
}

/** AES-GCM mit einem Schluessel, der den Android Keystore nicht verlaesst. */
class KeystoreCrypto : Crypto {
    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val spec = KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply { init(spec) }.generateKey()
    }

    override fun seal(plain: ByteArray): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        return c.iv + c.doFinal(plain)
    }

    override fun open(sealed: ByteArray): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, sealed, 0, 12))
        return c.doFinal(sealed, 12, sealed.size - 12)
    }

    private companion object {
        const val ALIAS = "lumen"
    }
}

class Prefs(context: Context, private val crypto: Crypto) : Torrents.Shelf {
    // Alter Name der App. Unter dem neuen waeren die gespeicherten Zugaenge nicht mehr zu finden.
    private val store = context.getSharedPreferences("lumen", Context.MODE_PRIVATE)

    init {
        // Bis 1.20 brauchten Updates einen Schluessel von GitHub. Er wird nicht mehr benutzt, also auch nicht aufgehoben.
        if (store.contains("updateToken")) store.edit().remove("updateToken").apply()
    }

    var account: Account?
        get() = secret("account")?.let { text ->
            val a = JSONArray(text)
            Account.parse(a.getString(0), a.getString(1), a.getString(2))
        }
        set(v) = putSecret("account", v?.let { JSONArray(listOf(it.base.toString(), it.user, it.pass)).toString() })

    /** Adresse des Xtream-Servers vom letzten Mal, fuer die Weltkarte. */
    var sourceIp: String?
        get() = secret("sourceIp")
        set(v) = putSecret("sourceIp", v)

    var tmdbKey: String?
        get() = secret("tmdb")
        set(v) = putSecret("tmdb", v?.trim()?.ifEmpty { null })

    var lastSync: Long
        get() = store.getLong("lastSync", 0)
        set(v) = store.edit().putLong("lastSync", v).apply()

    /** Mit welchem Stand der App zuletzt geladen wurde. Kennt der neue mehr, laedt das naechste Oeffnen neu. */
    var format: Int
        get() = store.getInt("format", 0)
        set(v) = store.edit().putInt("format", v).apply()

    var expires: Long?
        get() = store.getLong("expires", 0).takeIf { it > 0 }
        set(v) = store.edit().putLong("expires", v ?: 0).apply()

    /** Eingerichtete Server, auch von verschiedenen Anbietern. "vpn" ist der einzelne aus Version 1.7 und frueher. */
    var tunnels: List<VpnServer>
        get() = secret("tunnels")?.let { text ->
            val a = JSONArray(text)
            List(a.length()) { i -> a.getJSONArray(i).let { VpnServer(it.getString(0), it.getString(1)) } }
        } ?: secret("vpn")?.let { listOf(VpnServer.of(it)) }.orEmpty()
        set(v) {
            putSecret("vpn", null)
            putSecret("tunnels", v.takeIf { it.isNotEmpty() }?.let { all -> JSONArray(all.map { JSONArray(listOf(it.name, it.config)) }).toString() })
        }

    /** Welcher davon gerade gilt. */
    var tunnelAt: Int
        get() = store.getInt("tunnelAt", 0)
        set(v) = store.edit().putInt("tunnelAt", v).apply()

    val vpnConfig: String? get() = tunnels.let { it.getOrNull(tunnelAt) ?: it.firstOrNull() }?.config

    var vpnOn: Boolean
        get() = store.getBoolean("vpnOn", false)
        set(v) = store.edit().putBoolean("vpnOn", v).apply()

    /** Sucht Scart beim Start selbst nach Updates? Bleibt beim Abmelden, wie es ist. */
    var autoUpdate: Boolean
        get() = store.getBoolean("autoUpdate", true)
        set(v) = store.edit().putBoolean("autoUpdate", v).apply()

    /** Links zur eigenen M3U-Liste und zu Programmdaten. Oft stehen darin Zugangsdaten. */
    var m3u: String?
        get() = secret("m3u")
        set(v) = putSecret("m3u", v)

    var epg: String?
        get() = secret("epg")
        set(v) = putSecret("epg", v)

    /** Programmdaten, die in der M3U-Liste genannt werden. */
    var epgOffer: String?
        get() = secret("epgOffer")
        set(v) = putSecret("epgOffer", v)

    // Ein zufaelliger Datenschluessel, einmal mit dem Android Keystore verpackt.
    // So braucht ein Listenimport keinen Keystore-Aufruf pro Sender.
    @Synchronized internal fun listKey(): ByteArray {
        secret("listKey")?.let { return Base64.decode(it, Base64.NO_WRAP) }
        return ByteArray(32).also {
            java.security.SecureRandom().nextBytes(it)
            putSecret("listKey", Base64.encodeToString(it, Base64.NO_WRAP))
        }
    }

    var listFormat: Int
        get() = store.getInt("listFormat", 0)
        set(v) = store.edit().putInt("listFormat", v).apply()

    var listSync: Long
        get() = store.getLong("listSync", 0)
        set(v) = store.edit().putLong("listSync", v).apply()

    var guideSync: Long
        get() = store.getLong("guideSync", 0)
        set(v) = store.edit().putLong("guideSync", v).apply()

    /** Name des Skins, "auto" fuer die Jahreszeit, null fuer den Standard. */
    var skin: String?
        get() = store.getString("skin", null)
        set(v) = store.edit().putString("skin", v).apply()

    var skinMotion: Boolean
        get() = store.getBoolean("skinMotion", true)
        set(v) = store.edit().putBoolean("skinMotion", v).apply()

    /** Falsche PINs in Folge und bis wann deshalb keine mehr angenommen wird. */
    var pinWrong: Int
        get() = store.getInt("pinWrong", 0)
        set(v) = store.edit().putInt("pinWrong", v).apply()

    var pinUntil: Long
        get() = store.getLong("pinUntil", 0)
        set(v) = store.edit().putLong("pinUntil", v).apply()

    /** Gewaehlte Sprache, null fuer die des Geraets. */
    var language: String?
        get() = store.getString("language", null)
        set(v) = store.edit().putString("language", v).apply()

    /** In welcher Sprache die gespeicherten Angaben von TMDB sind. Bis Version 1.11 gab es nur Deutsch. */
    var contentLanguage: String
        get() = store.getString("contentLanguage", null) ?: "de"
        set(v) = store.edit().putString("contentLanguage", v).apply()

    /** Paketname der VPN-App, die der Nutzer zuletzt gewaehlt hat. */
    var vpnApp: String?
        get() = store.getString("vpnApp", null)
        set(v) = store.edit().putString("vpnApp", v).apply()

    var killSwitch: Boolean
        get() = store.getBoolean("killSwitch", false)
        set(v) = store.edit().putBoolean("killSwitch", v).apply()

    /** Den Fernseher auf die Bildrate des Films stellen. */
    var matchRate: Boolean
        get() = store.getBoolean("matchRate", true)
        set(v) = store.edit().putBoolean("matchRate", v).apply()

    /** Was zu einem eigenen Speicher gespeichert ist. Sein Bereich ist aus, bis der Nutzer ihn einschaltet. */
    inner class Saved(private val onKey: String, private val syncKey: String, private val accountKey: String) {
        var on: Boolean
            get() = store.getBoolean(onKey, false)
            set(v) = store.edit().putBoolean(onKey, v).apply()

        var sync: Long
            get() = store.getLong(syncKey, 0)
            set(v) = store.edit().putLong(syncKey, v).apply()

        var account: OwnAccount?
            get() = secret(accountKey)?.let { text ->
                if (accountKey == SERVER) return@let ServerAccount.load(text)
                if (accountKey == TORRENT) return@let TorrentAccount
                if (accountKey == DRIVE) return@let DriveAccount.load(text)
                val a = JSONArray(text)
                DavAccount.parse(a.getString(0), a.getString(1), a.getString(2))
            }
            set(v) = putSecret(accountKey, when (v) {
                null -> null
                is DavAccount -> JSONArray(listOf(v.base.toString(), v.user, v.pass)).toString()
                is ServerAccount -> v.save()
                TorrentAccount -> "ja"
                is DriveAccount -> v.save()
            })
    }

    /** Fuer dieses Profil gleicht Scart den Stand mit dem Medienserver ab: das, mit dem er verbunden wurde. */
    var serverProfile: Int
        get() = store.getInt("serverProfile", 1)
        set(v) = store.edit().putInt("serverProfile", v).apply()

    /**
     * Zufallszahl, mit der ein Medienserver die Geraete auseinanderhaelt, ohne sie wuerde ein zweiter Fernseher den ersten abmelden.
     * Sie hat nichts mit dem Geraet zu tun, geht nur an diesen Server und verschwindet beim Abmelden.
     */
    @Synchronized fun serverDevice(): String = secret("serverDevice") ?: ByteArray(8).also(java.security.SecureRandom()::nextBytes)
        .joinToString("") { "%02x".format(it) }.also { putSecret("serverDevice", it) }

    override var torrentFeeds: List<Feed>
        get() = secret("torrentFeeds")?.let { text -> JSONArray(text).let { a -> List(a.length()) { a.getJSONArray(it).let { f -> Feed(f.getString(0), f.getString(1)) } } } }.orEmpty()
        set(v) = putSecret("torrentFeeds", if (v.isEmpty()) null else JSONArray(v.map { JSONArray(listOf(it.url, it.name)) }).toString())

    fun storage(which: Storage) = when (which) {
        Storage.Own -> Saved("ownOn", "ownSync", "dav")
        Storage.Debrid -> Saved("debridOn", "debridSync", "debrid")
        Storage.Server -> Saved("serverOn", "serverSync", SERVER)
        Storage.Torrent -> Saved("torrentOn", "torrentSync", TORRENT)
        Storage.Drive -> Saved("driveOn", "driveSync", DRIVE)
    }

    /** Abmelden. VPN und Kill-Switch bleiben, sonst waere die naechste Anmeldung ungeschuetzt. */
    fun clear() = store.edit().remove("account").remove("sourceIp").remove("tmdb").remove("lastSync").remove("live").remove("format").remove("expires")
        .remove("dav").remove("ownOn").remove("ownSync").remove("debrid").remove("debridOn").remove("debridSync")
        .remove(SERVER).remove("serverOn").remove("serverSync").remove("serverProfile").remove("serverDevice")
        .remove(TORRENT).remove("torrentOn").remove("torrentSync")
        .remove("torrentFeeds").remove(DRIVE).remove("driveOn").remove("driveSync")
        .remove("m3u").remove("epg").remove("epgOffer").remove("listKey").remove("listFormat").remove("listSync").remove("guideSync").apply()

    /** Ist der Schluessel weg oder der Eintrag beschaedigt, gilt das Geraet als nicht eingerichtet. */
    private fun secret(name: String): String? = try {
        store.getString(name, null)?.let { String(crypto.open(Base64.decode(it, Base64.NO_WRAP))) }
    } catch (e: GeneralSecurityException) {
        null
    } catch (e: IllegalArgumentException) {
        null
    }

    private companion object {
        const val SERVER = "server"
        const val TORRENT = "torrent"
        const val DRIVE = "drive"
    }

    private fun putSecret(name: String, value: String?) {
        val e = store.edit()
        if (value == null) e.remove(name)
        else e.putString(name, Base64.encodeToString(crypto.seal(value.toByteArray()), Base64.NO_WRAP))
        e.apply()
    }
}
