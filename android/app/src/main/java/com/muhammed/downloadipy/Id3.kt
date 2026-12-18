package com.muhammed.downloadipy

import java.io.ByteArrayOutputStream
import java.io.File

/**
 * Writes an ID3v2.3 tag in front of an MP3: title, artist, album artist, the
 * cover art and the plain lyrics (USLT). Same fields the desktop app writes.
 *
 * Written by hand so the app carries no tag library: the desktop app uses
 * mutagen, and the Android tag libraries either miss the artwork API or need
 * java.nio/AWT classes that are not on Android.
 */
object Id3 {

    fun write(
        file: File,
        title: String,
        artist: String,
        albumArtist: String,
        cover: Pair<ByteArray, String>?,
        lyrics: String?
    ) {
        val audio = stripExisting(file.readBytes())
        val frames = ByteArrayOutputStream()
        frames.write(textFrame("TIT2", title))
        frames.write(textFrame("TPE1", artist))
        frames.write(textFrame("TPE2", albumArtist))
        if (!lyrics.isNullOrEmpty()) {
            frames.write(lyricsFrame(lyrics))
        }
        if (cover != null) {
            frames.write(pictureFrame(cover.first, cover.second))
        }
        val body = frames.toByteArray()

        val header = ByteArray(10)
        header[0] = 'I'.code.toByte()
        header[1] = 'D'.code.toByte()
        header[2] = '3'.code.toByte()
        header[3] = 3 // version 2.3.0
        header[4] = 0
        header[5] = 0 // no flags
        putSynchsafe(header, 6, body.size)

        val temp = File(file.parentFile, file.name + ".tagged")
        temp.outputStream().use { out ->
            out.write(header)
            out.write(body)
            out.write(audio)
        }
        if (!temp.renameTo(file)) {
            file.delete()
            if (!temp.renameTo(file)) {
                throw IllegalStateException("could not replace ${file.name} with the tagged copy")
            }
        }
    }

    /** Drops any ID3v2 tag already at the front of the file. */
    fun stripExisting(bytes: ByteArray): ByteArray {
        var start = 0
        while (bytes.size - start >= 10 &&
            bytes[start] == 'I'.code.toByte() &&
            bytes[start + 1] == 'D'.code.toByte() &&
            bytes[start + 2] == '3'.code.toByte()
        ) {
            val size = readSynchsafe(bytes, start + 6)
            val footer = (bytes[start + 5].toInt() and 0x10) != 0
            val total = 10 + size + if (footer) 10 else 0
            if (total <= 0 || start + total > bytes.size) break
            start += total
        }
        return if (start == 0) bytes else bytes.copyOfRange(start, bytes.size)
    }

    private fun textFrame(id: String, value: String): ByteArray {
        val data = ByteArrayOutputStream()
        data.write(1) // UTF-16 with BOM
        data.write(utf16(value))
        return frame(id, data.toByteArray())
    }

    private fun lyricsFrame(value: String): ByteArray {
        val data = ByteArrayOutputStream()
        data.write(1) // UTF-16 with BOM
        data.write("eng".toByteArray(Charsets.ISO_8859_1))
        data.write(utf16("")) // empty content descriptor, terminated
        data.write(0)
        data.write(0)
        data.write(utf16(value))
        return frame("USLT", data.toByteArray())
    }

    private fun pictureFrame(image: ByteArray, mime: String): ByteArray {
        val data = ByteArrayOutputStream()
        data.write(0) // ISO-8859-1 text encoding
        data.write(mime.toByteArray(Charsets.ISO_8859_1))
        data.write(0)
        data.write(3) // front cover
        data.write(0) // empty description
        data.write(image)
        return frame("APIC", data.toByteArray())
    }

    private fun frame(id: String, data: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(id.toByteArray(Charsets.ISO_8859_1))
        out.write((data.size ushr 24) and 0xFF)
        out.write((data.size ushr 16) and 0xFF)
        out.write((data.size ushr 8) and 0xFF)
        out.write(data.size and 0xFF)
        out.write(0) // flags
        out.write(0)
        out.write(data)
        return out.toByteArray()
    }

    private fun utf16(value: String): ByteArray {
        val bytes = value.toByteArray(Charsets.UTF_16LE)
        val out = ByteArray(bytes.size + 2)
        out[0] = 0xFF.toByte() // BOM
        out[1] = 0xFE.toByte()
        System.arraycopy(bytes, 0, out, 2, bytes.size)
        return out
    }

    private fun putSynchsafe(target: ByteArray, offset: Int, value: Int) {
        target[offset] = ((value ushr 21) and 0x7F).toByte()
        target[offset + 1] = ((value ushr 14) and 0x7F).toByte()
        target[offset + 2] = ((value ushr 7) and 0x7F).toByte()
        target[offset + 3] = (value and 0x7F).toByte()
    }

    private fun readSynchsafe(bytes: ByteArray, offset: Int): Int {
        return ((bytes[offset].toInt() and 0x7F) shl 21) or
            ((bytes[offset + 1].toInt() and 0x7F) shl 14) or
            ((bytes[offset + 2].toInt() and 0x7F) shl 7) or
            (bytes[offset + 3].toInt() and 0x7F)
    }
}
