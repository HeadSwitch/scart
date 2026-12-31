package de.scart.tv.torrent

import android.util.Xml
import java.io.ByteArrayInputStream
import java.io.IOException
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserException

/** Ein RSS- oder Atom-Feed, den der Nutzer selbst eingetragen hat. */
data class Feed(val url: String, val name: String)

/** Ein Eintrag daraus. [link] ist ein Magnet-Link oder die Adresse einer .torrent-Datei. */
data class FeedItem(val name: String, val link: String, val size: Long?)

/** Liest Feeds. Es zaehlt nur, was auf einen Torrent zeigt. */
internal object Feeds {
    private const val MOST = 200
    private val torrentTypes = setOf("application/x-bittorrent", "application/x-bittorrent;x-scheme-handler/magnet")

    /** Name und Eintraege, null, wenn es kein Feed ist. */
    fun read(bytes: ByteArray): Pair<String, List<FeedItem>>? = try {
        parse(bytes)
    } catch (e: XmlPullParserException) {
        null
    } catch (e: IOException) {
        null
    }

    private fun parse(bytes: ByteArray): Pair<String, List<FeedItem>>? {
        // Selbst erfundene Abkuerzungen braucht kein Feed. Ineinander geschachtelt machen sie aus ein paar Zeilen viele Gigabyte. Ohne die Nullen
        // faellt das auch in Texten mit zwei Byte je Zeichen auf.
        if ("<!ENTITY" in String(bytes.filter { it.toInt() != 0 }.toByteArray(), Charsets.ISO_8859_1).uppercase()) return null
        val xml = Xml.newPullParser().apply {
            setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
            setInput(ByteArrayInputStream(bytes), null)
        }
        var known = false
        var name = ""
        val items = ArrayList<FeedItem>()
        var inside = false
        var title = ""
        var size: Long? = null
        val links = ArrayList<Pair<Int, String>>()
        // Je kleiner die Zahl, desto sicherer ist es ein Torrent.
        fun link(rank: Int, url: String?) {
            val u = url?.trim().orEmpty()
            if (u.startsWith("magnet:?", true)) links += 0 to u else if (u.startsWith("http://", true) || u.startsWith("https://", true)) links += (if (u.substringBefore('?').endsWith(".torrent", true)) 1 else rank) to u
        }
        while (xml.next() != XmlPullParser.END_DOCUMENT && items.size < MOST) {
            val tag = xml.name?.lowercase()
            if (xml.eventType == XmlPullParser.START_TAG) when (tag) {
                "rss", "feed", "rdf" -> known = true
                "item", "entry" -> {
                    inside = true
                    title = ""
                    size = null
                    links.clear()
                }
                "title" -> xml.words().let { if (inside) title = it else if (name.isEmpty()) name = it }
                "enclosure" -> if (inside) {
                    link(if (xml.getAttributeValue(null, "type")?.lowercase() in torrentTypes) 2 else 9, xml.getAttributeValue(null, "url"))
                    xml.getAttributeValue(null, "length")?.toLongOrNull()?.let { if (it > 0) size = size ?: it }
                }
                "link" -> if (inside) {
                    val to = xml.getAttributeValue(null, "href")
                    if (to != null) link(if (xml.getAttributeValue(null, "type")?.lowercase() in torrentTypes) 2 else 9, to) else link(9, xml.words())
                }
                "magneturi", "magneturl" -> if (inside) link(0, xml.words())
                "contentlength", "size" -> if (inside) xml.words().toLongOrNull()?.let { if (it > 0) size = it }
                "attr" -> if (inside) when (xml.getAttributeValue(null, "name")?.lowercase()) {
                    "magneturl" -> link(0, xml.getAttributeValue(null, "value"))
                    "size" -> xml.getAttributeValue(null, "value")?.toLongOrNull()?.let { size = it }
                }
            } else if (xml.eventType == XmlPullParser.END_TAG && (tag == "item" || tag == "entry")) {
                inside = false
                val best = links.filter { it.first < 9 }.minByOrNull { it.first }
                if (best != null && title.isNotBlank()) items += FeedItem(title, best.second, size)
            }
        }
        return if (known) name to items else null
    }

    /** Der Text bis zum Ende dieses Elements, auch wenn darin noch andere stecken. */
    private fun XmlPullParser.words(): String {
        val out = StringBuilder()
        val depth = depth
        while (next() != XmlPullParser.END_TAG || this.depth > depth) {
            if (eventType == XmlPullParser.END_DOCUMENT) break
            if (eventType == XmlPullParser.TEXT && out.length < 4000) out.append(text)
        }
        return out.toString().replace(Regex("\\s+"), " ").trim()
    }
}
