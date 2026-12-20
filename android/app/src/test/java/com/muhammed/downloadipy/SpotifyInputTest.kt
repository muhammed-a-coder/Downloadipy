package com.muhammed.downloadipy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Whatever he types has to become a playlist id, or be refused with a message. */
class SpotifyInputTest {

    private val id = "A7BeEGclt6VZRWJ2SwZcGfY"

    @Test
    fun acceptsABareId() {
        assertEquals(id, PlaylistLink.playlistId(id))
        assertEquals(id, PlaylistLink.playlistId("  " + id + "  "))
    }

    @Test
    fun acceptsASpotifyUri() {
        assertEquals(id, PlaylistLink.playlistId("spotify:playlist:$id"))
        assertEquals(id, PlaylistLink.playlistId("spotify:playlist:$id?si=abc"))
    }

    @Test
    fun acceptsAFullLink() {
        assertEquals(id, PlaylistLink.playlistId("https://open.spotify.com/playlist/$id"))
        assertEquals(id, PlaylistLink.playlistId("https://open.spotify.com/playlist/$id?si=abc123&nd=1"))
        assertEquals(id, PlaylistLink.playlistId("https://open.spotify.com/embed/playlist/$id"))
        assertEquals(id, PlaylistLink.playlistId("http://open.spotify.com/playlist/$id"))
    }

    @Test
    fun refusesWhatItCannotRead() {
        assertNull(PlaylistLink.playlistId(""))
        assertNull(PlaylistLink.playlistId("   "))
        assertNull(PlaylistLink.playlistId("hello"))
        assertNull(PlaylistLink.playlistId("A7BeEGclt6VZRWJ2SwZcGfY&x"))
        assertNull(PlaylistLink.playlistId("A7Be"))
        assertNull(PlaylistLink.playlistId("https://open.spotify.com/track/$id"))
        assertNull(PlaylistLink.playlistId("https://open.spotify.com/playlist/"))
    }

    @Test
    fun buildsTheCanonicalLink() {
        assertEquals("https://open.spotify.com/playlist/$id", PlaylistLink.playlistUrl(id))
    }
}
