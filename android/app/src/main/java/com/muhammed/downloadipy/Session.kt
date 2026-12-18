package com.muhammed.downloadipy

/** The playlist loaded on the screen, shared with the download service. */
object Session {
    @Volatile
    var tracks: List<Track> = emptyList()

    fun track(id: Int): Track? = tracks.firstOrNull { it.id == id }
}
