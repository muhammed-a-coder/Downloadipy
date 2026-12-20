package com.muhammed.downloadipy

import android.net.Uri
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * The Spotify Web API calls the app needs: the signed-in user's playlists, and
 * the tracks of one playlist. Read-only, on the two playlist scopes.
 */
object SpotifyApi {

    data class Playlist(
        val id: String,
        val name: String,
        val cover: String?,
        val count: Int,
        val owner: String
    )

    fun me(token: String): String? = get("https://api.spotify.com/v1/me", token)
        ?.optString("display_name")
        ?.ifEmpty { null }

    fun playlists(token: String): List<Playlist> {
        val out = ArrayList<Playlist>()
        var url: String? = "https://api.spotify.com/v1/me/playlists?limit=50"
        var pages = 0
        while (url != null && pages < 10) {
            val json = get(url, token) ?: break
            val items = json.optJSONArray("items") ?: break
            for (index in 0 until items.length()) {
                val item = items.optJSONObject(index) ?: continue
                val id = item.optString("id")
                if (id.isEmpty()) continue
                val images = item.optJSONArray("images")
                val cover = if (images != null && images.length() > 0) {
                    images.optJSONObject(images.length() - 1)?.optString("url")
                } else {
                    null
                }
                val tracks = item.optJSONObject("tracks")
                out.add(
                    Playlist(
                        id = id,
                        name = item.optString("name").ifEmpty { "Untitled playlist" },
                        cover = cover?.ifEmpty { null },
                        count = tracks?.optInt("total", 0) ?: 0,
                        owner = item.optJSONObject("owner")?.optString("display_name") ?: ""
                    )
                )
            }
            url = json.optString("next").ifEmpty { null }
            pages++
        }
        return out
    }

    /** Tracks of one playlist, in playlist order. */
    fun tracks(token: String, playlistId: String): List<Track> {
        val out = ArrayList<Track>()
        var url: String? = "https://api.spotify.com/v1/playlists/$playlistId/tracks" +
            "?limit=100&fields=next,items(track(id,name,duration_ms,uri,artists(name)))"
        var pages = 0
        while (url != null && pages < 10) {
            val json = get(url, token) ?: break
            val items = json.optJSONArray("items") ?: break
            for (index in 0 until items.length()) {
                val entry = items.optJSONObject(index) ?: continue
                val track = entry.optJSONObject("track") ?: continue
                val name = track.optString("name")
                if (name.isEmpty()) continue
                val artists = ArrayList<String>()
                val list = track.optJSONArray("artists")
                if (list != null) {
                    for (a in 0 until list.length()) {
                        val artist = list.optJSONObject(a)?.optString("name")
                        if (!artist.isNullOrEmpty()) artists.add(artist)
                    }
                }
                val durationMs = track.optLong("duration_ms", 0L)
                out.add(
                    Track(
                        id = out.size,
                        artist = artists.joinToString(", ").ifEmpty { "Unknown artist" },
                        title = name,
                        uri = track.optString("uri"),
                        duration = if (durationMs > 0) Math.round(durationMs / 1000.0).toInt() else null
                    )
                )
            }
            url = json.optString("next").ifEmpty { null }
            pages++
        }
        return out
    }

    /** Playlist id from an open.spotify.com link, or null. */
    fun playlistId(link: String): String? {
        val trimmed = link.trim()
        val uri = try {
            Uri.parse(trimmed)
        } catch (error: Exception) {
            return null
        }
        val segments = uri.pathSegments ?: return null
        val at = segments.indexOf("playlist")
        if (at >= 0 && at + 1 < segments.size) return segments[at + 1]
        val spotify = trimmed.removePrefix("spotify:playlist:")
        return if (spotify != trimmed && spotify.isNotEmpty()) spotify else null
    }

    private fun get(url: String, token: String): JSONObject? {
        var connection: HttpURLConnection? = null
        return try {
            connection = URL(url).openConnection() as HttpURLConnection
            connection.requestMethod = "GET"
            connection.connectTimeout = 15000
            connection.readTimeout = 20000
            connection.setRequestProperty("Authorization", "Bearer $token")
            connection.setRequestProperty("Accept", "application/json")
            val code = connection.responseCode
            if (code !in 200..299) {
                return null
            }
            val text = connection.inputStream.bufferedReader().use { it.readText() }
            JSONObject(text)
        } catch (error: Exception) {
            null
        } finally {
            connection?.disconnect()
        }
    }
}
