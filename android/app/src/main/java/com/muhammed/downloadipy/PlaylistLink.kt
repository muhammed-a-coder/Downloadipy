package com.muhammed.downloadipy

import java.net.URLDecoder

/**
 * Turns whatever he pastes into a playlist id: a full open.spotify.com link,
 * an /embed/ link, a spotify:playlist: URI, the bare id, a percent-encoded
 * fragment, or a fragment with junk in front of it. Pure string work, so it is
 * unit-tested on the JVM.
 */
object PlaylistLink {

    private const val ID = "^[0-9A-Za-z]{20,24}$"
    private val RUN = Regex("[0-9A-Za-z]{20,24}")

    fun playlistId(link: String): String? {
        val raw = link.trim()
        if (raw.isEmpty()) return null
        val decoded = decode(raw)
        for (text in listOf(decoded, raw).distinct()) {
            idFrom(text)?.let { return it }
        }
        return null
    }

    private fun idFrom(text: String): String? {
        val trimmed = text.trim()
        val bare = Regex(ID)
        if (bare.matches(trimmed)) return trimmed

        if (trimmed.startsWith("spotify:playlist:", ignoreCase = true)) {
            val id = trimmed.substring("spotify:playlist:".length).substringBefore("?").trim()
            if (bare.matches(id)) return id
        }

        // A link with the id somewhere in its path: .../playlist/<id>?si=...
        val uri = try {
            java.net.URI(trimmed)
        } catch (error: Exception) {
            null
        }
        val path = uri?.path
        if (path != null) {
            val segments = path.split("/").filter { it.isNotEmpty() }
            val at = segments.indexOf("playlist")
            if (at >= 0 && at + 1 < segments.size) {
                val id = segments[at + 1].substringBefore("?")
                if (bare.matches(id)) return id
            }
        }

        // A link to a single track, album, artist, episode or show is a
        // different thing, so it is refused instead of being fetched as a
        // playlist that cannot exist.
        val lower = trimmed.lowercase()
        if (!lower.contains("/playlist/") &&
            Regex("/(track|album|artist|episode|show|user)/").containsMatchIn(lower)
        ) {
            return null
        }

        // Last resort: the last id-shaped run anywhere in the text, so a
        // fragment like "fig%3A1RafgC8raXr0Ox7PCSQ365" still works.
        return RUN.findAll(trimmed).lastOrNull()?.value
    }

    fun playlistUrl(id: String): String = "https://open.spotify.com/playlist/$id"

    private fun decode(text: String): String = try {
        URLDecoder.decode(text, "UTF-8")
    } catch (error: Exception) {
        text
    }
}
