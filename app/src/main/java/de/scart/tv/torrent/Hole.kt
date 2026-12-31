package de.scart.tv.torrent

import android.os.ParcelFileDescriptor
import java.io.File
import java.io.IOException

/** Gibt den Platz mitten in einer Datei frei, ohne sie zu kuerzen. Der Quelltext des Bausteins liegt in tools/hole. */
object Hole {
    private val loaded by lazy {
        try {
            System.loadLibrary("hole")
            true
        } catch (e: UnsatisfiedLinkError) {
            false
        }
    }

    @JvmStatic private external fun punch(fd: Int, from: Long, count: Long): Int

    fun free(file: File, from: Long, count: Long): Boolean = loaded && try {
        ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_WRITE).use { punch(it.fd, from, count) == 0 }
    } catch (e: IOException) {
        false
    }

    /** Nicht jedes Dateisystem kann das, deshalb erst an einer kleinen Datei probieren. */
    fun works(dir: File): Boolean {
        val file = File(dir, "loch")
        return try {
            dir.mkdirs()
            file.writeBytes(ByteArray(256 * 1024) { 1 })
            free(file, 64 * 1024, 128 * 1024) && file.length() == 256L * 1024 && file.readBytes().count { it.toInt() == 0 } == 128 * 1024
        } catch (e: IOException) {
            false
        } finally {
            file.delete()
        }
    }
}
