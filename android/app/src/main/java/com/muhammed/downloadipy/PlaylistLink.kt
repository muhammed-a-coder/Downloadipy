package com.muhammed.downloadipy

/**
 * Turns whatever he pastes into a playlist id: a full open.spotify.com link,
 * an /embed/ link, a spotify:playlist: URI, or the bare id on its own.
 * Pure string work, so it is unit-tested on the JVM.
 */
object PlaylistLink {

    private const val ID = "^[0-9A-Za-z]{20,24}$"

    fun playlistId(link: String): String? {
        val text = link.trim()
        if (text.isEmpty()) return null
        val bare = Regex(ID)
        if (bare.matches(text)) return text

        if (text.startsWith("spotify:playlist:", ignoreCase = true)) {
            val id = text.substring("spotify:playlist:".length).substringBefore("?").trim()
            return if (bare.matches(id)) id else null
        }

        val uri = try {
            java.net.URI(text)
        } catch (error: Exception) {
            return null
        }
        val path = uri.path ?: return null
        val segments = path.split("/").filter { it.isNotEmpty() }
        val at = segments.indexOf("playlist")
        if (at >= 0 && at + 1 < segments.size) {
            val id = segments[at + 1].substringBefore("?")
            if (bare.matches(id)) return id
        }
        return null
    }

    fun playlistUrl(id: String): String = "https://open.spotify.com/playlist/$id"
}
