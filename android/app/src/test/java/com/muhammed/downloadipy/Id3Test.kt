package com.muhammed.downloadipy

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The ID3 tag the app writes into every finished MP3. */
class Id3Test {

    private val audio = ByteArray(4096) { (it * 7).toByte() }.also {
        // MPEG frame sync at the front, so a real player sees audio after the tag
        it[0] = 0xFF.toByte()
        it[1] = 0xFB.toByte()
    }

    private fun tempFile(bytes: ByteArray): File {
        val file = File.createTempFile("id3test", ".mp3")
        file.writeBytes(bytes)
        file.deleteOnExit()
        return file
    }

    private fun synchsafe(bytes: ByteArray, offset: Int): Int =
        ((bytes[offset].toInt() and 0x7F) shl 21) or
            ((bytes[offset + 1].toInt() and 0x7F) shl 14) or
            ((bytes[offset + 2].toInt() and 0x7F) shl 7) or
            (bytes[offset + 3].toInt() and 0x7F)

    private fun frames(tag: ByteArray): Map<String, ByteArray> {
        val out = LinkedHashMap<String, ByteArray>()
        var at = 10
        val end = 10 + synchsafe(tag, 6)
        while (at + 10 <= end) {
            val id = String(tag, at, 4, Charsets.ISO_8859_1)
            if (id.isBlank() || id[0] == '\u0000') break
            val size = ((tag[at + 4].toInt() and 0xFF) shl 24) or
                ((tag[at + 5].toInt() and 0xFF) shl 16) or
                ((tag[at + 6].toInt() and 0xFF) shl 8) or
                (tag[at + 7].toInt() and 0xFF)
            out[id] = tag.copyOfRange(at + 10, at + 10 + size)
            at += 10 + size
        }
        return out
    }

    private fun utf16(data: ByteArray, from: Int, to: Int): String {
        require(data[from] == 0xFF.toByte() && data[from + 1] == 0xFE.toByte()) { "missing BOM" }
        return String(data, from + 2, to - from - 2, Charsets.UTF_16LE)
    }

    @Test
    fun writesTitleArtistAlbumArtistLyricsAndCover() {
        val file = tempFile(audio)
        val cover = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 1, 2, 3, 4)
        Id3.write(file, "Habibi (Albi)", "Amr Diab, Another", "Amr Diab", cover to "image/png", "line one\nline two")

        val bytes = file.readBytes()
        assertEquals('I'.code.toByte(), bytes[0])
        assertEquals('D'.code.toByte(), bytes[1])
        assertEquals('3'.code.toByte(), bytes[2])
        assertEquals(3, bytes[3].toInt())
        assertEquals(0, bytes[4].toInt())

        val tagEnd = 10 + synchsafe(bytes, 6)
        assertArrayEquals(audio, bytes.copyOfRange(tagEnd, bytes.size))

        val parsed = frames(bytes)
        assertTrue(parsed.keys.containsAll(listOf("TIT2", "TPE1", "TPE2", "USLT", "APIC")))

        val title = parsed["TIT2"]!!
        assertEquals(1, title[0].toInt()) // UTF-16
        assertEquals("Habibi (Albi)", utf16(title, 1, title.size))
        assertEquals("Amr Diab, Another", utf16(parsed["TPE1"]!!, 1, parsed["TPE1"]!!.size))
        assertEquals("Amr Diab", utf16(parsed["TPE2"]!!, 1, parsed["TPE2"]!!.size))

        val lyrics = parsed["USLT"]!!
        assertEquals(1, lyrics[0].toInt())
        assertEquals("eng", String(lyrics, 1, 3, Charsets.ISO_8859_1))
        assertEquals(0xFF.toByte(), lyrics[4]) // empty description: BOM, then the terminator
        assertEquals(0, lyrics[6].toInt())
        assertEquals("line one\nline two", utf16(lyrics, 8, lyrics.size))

        val picture = parsed["APIC"]!!
        assertEquals(0, picture[0].toInt())
        val mimeEnd = (1 until picture.size).first { picture[it] == 0.toByte() }
        assertEquals("image/png", String(picture, 1, mimeEnd - 1, Charsets.ISO_8859_1))
        assertEquals(3, picture[mimeEnd + 1].toInt()) // front cover
        assertArrayEquals(cover, picture.copyOfRange(mimeEnd + 3, picture.size))
    }

    @Test
    fun replacesAnExistingTagInsteadOfStacking() {
        val file = tempFile(audio)
        Id3.write(file, "First", "Artist", "Artist", null, null)
        Id3.write(file, "Second", "Artist", "Artist", null, null)

        val bytes = file.readBytes()
        val firstEnd = 10 + synchsafe(bytes, 6)
        assertEquals(0xFF.toByte(), bytes[firstEnd]) // audio, not a second tag
        assertArrayEquals(audio, bytes.copyOfRange(firstEnd, bytes.size))
        assertEquals("Second", utf16(frames(bytes)["TIT2"]!!, 1, frames(bytes)["TIT2"]!!.size))
    }

    @Test
    fun worksWithoutCoverOrLyrics() {
        val file = tempFile(audio)
        Id3.write(file, "Song", "Artist", "Artist", null, null)
        val parsed = frames(file.readBytes())
        assertEquals(setOf("TIT2", "TPE1", "TPE2"), parsed.keys)
        assertArrayEquals(audio, Id3.stripExisting(file.readBytes()))
    }
}
