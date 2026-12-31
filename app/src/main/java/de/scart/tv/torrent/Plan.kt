package de.scart.tv.torrent

import java.util.BitSet

/**
 * Entscheidet bei Filmen, die nicht ganz auf das Geraet passen, welche Teile da sein sollen und welche weg duerfen. Gerechnet wird in Teilen
 * des Torrents von [first] bis [last], hoechstens [budget] Bytes sind gleichzeitig da.
 *
 * Es gibt zwei Stellen, die durch den Film wandern: die des Players und die des Speicherns in Google Drive, -1 heisst keine.
 */
internal class Plan(private val first: Int, private val last: Int, pieceSize: Long, budget: Long) {
    val room = (budget / pieceSize).toInt()
    /** Am Ende steht bei vielen Videos das Inhaltsverzeichnis. */
    private val tail = ((TAIL + pieceSize - 1) / pieceSize).toInt()
    /** Ein ganzes Stueck fuer Google Drive muss am Stueck da sein. */
    private val chunk = (CHUNK / pieceSize).toInt() + 2
    private val near = ((NEAR + pieceSize - 1) / pieceSize).toInt()

    /** So viele Teile bleiben hinter dem Fenster offen, siehe [spare]. */
    private val open = ((OPEN + pieceSize - 1) / pieceSize).toInt()
    private val usable = room - open

    /** Reicht der Platz ueberhaupt? */
    val works get() = usable >= tail + 2 * chunk + near + 4

    fun wanted(play: Int, save: Int) = BitSet().apply {
        fun range(from: Int, count: Int) = set(from.coerceIn(first, last), (from + count).coerceIn(first, last) + 1)
        range(last - tail + 1, tail)
        if (save >= 0) range(save, (usable / 4).coerceAtLeast(chunk))
        if (play >= 0) range(play, if (save >= 0) usable / 2 else usable * 3 / 4)
    }

    /**
     * Die naechsten Teile hinter dem Fenster. Ohne sie waere der Baustein staendig "fertig" und wuerde das allen sagen, und viele trennen dann
     * die Verbindung. Geladen werden sie nur im Schneckentempo, siehe [TorrentCore].
     */
    fun spare(have: BitSet, wanted: BitSet, play: Int, save: Int): BitSet = BitSet().apply {
        val from = maxOf(play, save, first)
        for (p in (from..last) + (first until from)) if (cardinality() == open) break else if (!have[p] && !wanted[p]) set(p)
    }

    /** Was weichen muss, damit [wanted] Platz hat. Zuerst, was niemand mehr braucht, dann, was am spaetesten gebraucht wird. */
    fun drop(have: BitSet, wanted: BitSet, play: Int, save: Int): List<Int> {
        val over = (have.clone() as BitSet).apply { or(wanted) }.cardinality() - usable
        if (over <= 0) return emptyList()
        val free = have.stream().filter { !wanted[it] && !(play >= 0 && it in play - near..play) }.toArray().toList()
        // Schon angeschaut und schon gespeichert.
        val done = free.filter { (play < 0 || it < play) && (save < 0 || it < save) }
        // Danach zaehlt, wie weit es noch weg ist: vom Player, wenn es vor ihm liegt, sonst vom Speichern, das der Reihe nach kommt.
        val later = (free - done.toSet()).sortedByDescending { if (play in 0..it) it - play else it - save }
        return (done + later).take(over)
    }

    private companion object {
        const val TAIL = 2L * 1024 * 1024
        const val CHUNK = 8L * 1024 * 1024
        const val NEAR = 16L * 1024 * 1024
        const val OPEN = 16L * 1024 * 1024
    }
}
