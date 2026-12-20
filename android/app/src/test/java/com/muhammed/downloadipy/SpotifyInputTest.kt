package com.muhammed.downloadipy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Whatever he types has to become a playlist id, or be refused with a message. */
class SpotifyInputTest {

    private val id = "A7BeEGclt6VZRWJ2SwZcGfY"

    @Test
    fun acceptsABareId() {
        assertEquals(id, SpotifyApi.playlistId(id))
        assertEquals(id, SpotifyApi.playlistId("  " + id + "  "))
    }

    @Test
    fun acceptsASpotifyUri() {
        assertEquals(id, SpotifyApi.playlistId("spotify:playlist:$id"))
        assertEquals(id, SpotifyApi.playlistId("spotify:playlist:$id?si=abc"))
    }

    @Test
    fun acceptsAFullLink() {
        assertEquals(id, SpotifyApi.playlistId("https://open.spotify.com/playlist/$id"))
        assertEquals(id, SpotifyApi.playlistId("https://open.spotify.com/playlist/$id?si=abc123&nd=1"))
        assertEquals(id, SpotifyApi.playlistId("https://open.spotify.com/embed/playlist/$id"))
        assertEquals(id, SpotifyApi.playlistId("http://open.spotify.com/playlist/$id"))
    }

    @Test
    fun refusesWhatItCannotRead() {
        assertNull(SpotifyApi.playlistId(""))
        assertNull(SpotifyApi.playlistId("   "))
        assertNull(SpotifyApi.playlistId("hello"))
        assertNull(SpotifyApi.playlistId("A7BeEGclt6VZRWJ2SwZcGfY&x"))
        assertNull(SpotifyApi.playlistId("A7Be"))
        assertNull(SpotifyApi.playlistId("https://open.spotify.com/track/$id"))
        assertNull(SpotifyApi.playlistId("https://open.spotify.com/playlist/"))
    }

    @Test
    fun buildsTheCanonicalLink() {
        assertEquals("https://open.spotify.com/playlist/$id", SpotifyApi.playlistUrl(id))
    }
}
