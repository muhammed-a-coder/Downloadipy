package com.muhammed.downloadipy

import java.io.File

/**
 * Writes the Spotify metadata into the downloaded file: title, artist, album
 * artist, the cover art and the plain lyrics. Same fields the desktop app
 * writes with mutagen; see [Id3] for the tag writer.
 */
object Tagger {

    fun write(
        file: File,
        title: String,
        artists: List<String>,
        cover: Pair<ByteArray, String>?,
        plainLyrics: String?
    ) {
        val joined = artists.joinToString(", ").ifEmpty { "Unknown artist" }
        Id3.write(
            file = file,
            title = title,
            artist = joined,
            albumArtist = artists.firstOrNull() ?: joined,
            cover = cover,
            lyrics = plainLyrics
        )
    }
}
