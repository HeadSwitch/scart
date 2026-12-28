package de.scart.tv.data

import android.util.Base64
import androidx.room.Entity
import androidx.room.PrimaryKey
import androidx.room.withTransaction
import de.scart.tv.R
import de.scart.tv.tr
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Wer schaut. Jedes Profil hat eigenen Verlauf, eigene Favoriten und eigene Wahl von Kopie und Ton.
 *
 * [pin] schuetzt in zwei Richtungen: Ein normales Profil laesst sich nur mit ihr oeffnen, ein Kinderprofil nur mit ihr
 * verlassen. Solange niemand ein zweites Profil anlegt, ist die Tabelle leer und es gilt [FIRST].
 */
@Entity
data class Profile(@PrimaryKey val id: Int, val name: String, val kids: Boolean, val pin: String?, val active: Boolean) {
    val label get() = name.ifBlank { if (kids) tr(R.string.profile_kids) else tr(R.string.profile_n, id) }

    companion object {
        val FIRST = Profile(1, "", kids = false, pin = null, active = true)
    }
}

/** Was ein Kinderprofil sehen darf. Was hier nicht steht, ist gesperrt, auch alles, was die Quelle neu hinzufuegt. */
@Entity(primaryKeys = ["profile", "kind", "id"])
data class Allowed(val profile: Int, val kind: Int, val id: String)

data class AllowedRow(val id: String, val name: String, val raw: String, val allowed: Boolean, val count: Int)

/** Gespeichert wird nie die PIN selbst. Bei vier Ziffern hilft das nur gegen Mitlesen, nicht gegen Durchprobieren der Datei. */
object Pin {
    const val LENGTH = 4
    private const val ROUNDS = 20_000

    private fun hash(pin: String, salt: ByteArray) =
        SecretKeyFactory.getInstance("PBKDF2WithHmacSHA1").generateSecret(PBEKeySpec(pin.toCharArray(), salt, ROUNDS, 160)).encoded

    private fun ByteArray.text() = Base64.encodeToString(this, Base64.NO_WRAP)

    fun seal(pin: String): String {
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        return salt.text() + ":" + hash(pin, salt).text()
    }

    fun fits(pin: String, sealed: String): Boolean {
        val (salt, want) = sealed.split(':').map { Base64.decode(it, Base64.NO_WRAP) }
        return MessageDigest.isEqual(hash(pin, salt), want)
    }
}

sealed interface PinResult {
    data object Ok : PinResult
    data object Wrong : PinResult
    /** Nach zu vielen Versuchen. */
    data class Wait(val seconds: Int) : PinResult
}

/** Anlegen, wechseln, schuetzen. Wer was darf, entscheidet [lockFor], die Oberflaeche fragt nur ab. */
class Profiles(private val db: ScartDb, private val prefs: Prefs, private val now: () -> Long, private val password: () -> String?) {
    private val dao = db.dao()

    val all: Flow<List<Profile>> = dao.profiles().map { it.ifEmpty { listOf(Profile.FIRST) } }

    private suspend fun list() = dao.profilesNow().ifEmpty { listOf(Profile.FIRST) }

    suspend fun active(): Profile = list().let { all -> all.find { it.active } ?: all.first() }

    /**
     * Wessen PIN es braucht, um von [from] nach [to] zu kommen, null, wenn keine. [start]: Die App wurde gerade geoeffnet.
     * Dann weiss niemand, wer davor sitzt: Auch das zuletzt genutzte Profil will seine PIN, und die eines Kinderprofils
     * sperrt alle normalen ohne eigene. Sonst reichte einem Kind ein Neustart.
     */
    fun lockFor(from: Profile, to: Profile, all: List<Profile>, start: Boolean): Profile? = when {
        from.id == to.id && (to.kids || !start) -> null
        !to.kids && to.pin != null -> to
        from.kids && from.pin != null -> from
        start && !to.kids -> all.find { it.kids && it.pin != null }
        else -> null
    }

    suspend fun activate(id: Int) = db.withTransaction { dao.setActive(id) }

    suspend fun add(kids: Boolean): Profile = db.withTransaction {
        if (dao.profilesNow().isEmpty()) dao.putProfile(Profile.FIRST)
        Profile(dao.profilesNow().maxOf { it.id } + 1, "", kids, null, false).also { dao.putProfile(it) }
    }

    /** Aendert ein Profil. Das erste steht vielleicht noch gar nicht in der Tabelle. */
    private suspend fun change(id: Int, block: (Profile) -> Profile) = db.withTransaction {
        list().find { it.id == id }?.let { dao.putProfile(block(it)) }
    }

    suspend fun rename(id: Int, name: String) = change(id) { it.copy(name = name.trim().take(20)) }

    suspend fun setPin(id: Int, pin: String?) {
        val sealed = pin?.let { withContext(Dispatchers.Default) { Pin.seal(it) } }
        change(id) { it.copy(pin = sealed) }
    }

    /** Mit allem, was dazugehoert. Das letzte normale Profil bleibt, sonst kaeme niemand mehr in die Einstellungen. */
    suspend fun remove(id: Int): Boolean = db.withTransaction {
        val all = list()
        val rest = all.filter { it.id != id }
        if (rest.none { !it.kids }) return@withTransaction false
        dao.dropProfile(id)
        if (all.find { it.id == id }?.active == true) dao.setActive(rest.first { !it.kids }.id)
        true
    }

    suspend fun allow(profile: Int, kind: Int, ids: Collection<String>, on: Boolean) = db.withTransaction {
        ids.map { Allowed(profile, kind, it) }.let { if (on) dao.putAllowed(it) else dao.dropAllowed(it) }
        // Die Top 10 dieses Profils stimmen nicht mehr.
        dao.dropChartsOf(profile)
    }

    /** Fuenf Versuche, dann eine Minute Pause. Die Pause uebersteht auch einen Neustart der App. */
    private suspend fun guarded(right: suspend () -> Boolean): PinResult {
        val left = prefs.pinUntil - now()
        if (left in 1..PAUSE) return PinResult.Wait(((left + 999) / 1000).toInt())
        if (right()) {
            prefs.pinWrong = 0
            return PinResult.Ok
        }
        val wrong = prefs.pinWrong + 1
        prefs.pinWrong = wrong % TRIES
        if (wrong < TRIES) return PinResult.Wrong
        prefs.pinUntil = now() + PAUSE
        return PinResult.Wait((PAUSE / 1000).toInt())
    }

    suspend fun check(owner: Profile, pin: String): PinResult = guarded {
        val sealed = list().find { it.id == owner.id }?.pin
        sealed == null || withContext(Dispatchers.Default) { Pin.fits(pin, sealed) }
    }

    /** Wer die PIN vergessen hat, weist sich mit dem Passwort der Quelle aus, ohne Login mit dem Link der M3U-Liste. Danach ist die PIN weg. */
    suspend fun reset(owner: Profile, entered: String): PinResult = guarded {
        val want = password()
        val text = entered.trim()
        want != null && listOf(text, text.toHttpUrlOrNull()?.toString() ?: text).any { MessageDigest.isEqual(it.toByteArray(), want.toByteArray()) }
    }.also { if (it == PinResult.Ok) setPin(owner.id, null) }

    companion object {
        const val TRIES = 5
        const val PAUSE = 60_000L
    }
}
