package com.muhammed.downloadipy

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * The Spotify Web API calls the app needs: the signed-in user's playlists, and
 * the tracks of one playlist. Read-only, on the two playlist scopes.
 *
 * Every call reports what actually happened. A failure carries the HTTP status
 * and the start of Spotify's own reply, so a screenshot tells us whether the
 * request was refused, came back empty, or never arrived - never a silent empty
 * list dressed up as "you have no playlists".
 */
object SpotifyApi {

    data class Playlist(
        val id: String,
        val name: String,
        val cover: String?,
        val count: Int,
        val owner: String
    )

    /** items plus, when something went wrong, the words to show the user. */
    data class Result<T>(val items: List<T>, val failure: String?)

    private const val BASE = "https://api.spotify.com/v1"
    private const val ID = "^[0-9A-Za-z]{20,24}$"

    fun me(token: String): String? {
        val reply = get("$BASE/me", token)
        return reply.json?.optString("display_name")?.ifEmpty { null }
    }

    fun playlists(token: String): Result<Playlist> {
        val out = ArrayList<Playlist>()
        var url: String? = "$BASE/me/playlists?limit=50"
        var pages = 0
        while (url != null && pages < 10) {
            val reply = get(url, token)
            if (!reply.ok()) {
                return Result(out, reply.failure(url))
            }
            val json = reply.json!!
            val items = json.optJSONArray("items")
                ?: return Result(out, "Spotify answered but sent no playlist list: " + reply.snippet())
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
        return Result(out, null)
    }

    /** Tracks of one playlist, in playlist order. */
    fun tracks(token: String, playlistId: String): Result<Track> {
        val out = ArrayList<Track>()
        var url: String? = "$BASE/playlists/$playlistId/tracks" +
            "?limit=100&fields=next,items(track(id,name,duration_ms,uri,artists(name)))"
        var pages = 0
        while (url != null && pages < 10) {
            val reply = get(url, token)
            if (!reply.ok()) {
                return Result(out, reply.failure(url))
            }
            val json = reply.json!!
            val items = json.optJSONArray("items")
                ?: return Result(out, "Spotify answered but sent no track list: " + reply.snippet())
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
        return Result(out, null)
    }

    /**
     * A playlist id from anything he might type: a full open.spotify.com link,
     * an /embed/ link, a spotify:playlist: URI, or the bare id on its own.
     * Null when it is none of those. Pure string work so it can be tested.
     */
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

    private class Reply(val code: Int, val body: String, val json: JSONObject?) {

        fun ok(): Boolean = code in 200..299 && json != null

        fun snippet(): String = body.replace(Regex("\\s+"), " ").trim().take(200)

        fun failure(url: String): String {
            val host = try {
                java.net.URI(url).host ?: url
            } catch (error: Exception) {
                url
            }
            return when {
                code == 0 -> "Could not reach Spotify ($host). Check the connection and try again."
                code == 401 -> "Spotify rejected the sign-in (HTTP 401). Sign out and sign in again."
                else -> "Spotify said HTTP $code: " + snippet()
            }
        }
    }

    private fun get(url: String, token: String): Reply {
        var connection: HttpURLConnection? = null
        return try {
            connection = URL(url).openConnection() as HttpURLConnection
            connection.requestMethod = "GET"
            connection.connectTimeout = 15000
            connection.readTimeout = 20000
            connection.setRequestProperty("Authorization", "Bearer $token")
            connection.setRequestProperty("Accept", "application/json")
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val text = stream?.bufferedReader()?.use { it.readText() } ?: ""
            val json = try {
                if (text.isBlank()) null else JSONObject(text)
            } catch (error: Exception) {
                null
            }
            Reply(code, text, json)
        } catch (error: Exception) {
            Reply(0, error.message ?: error.javaClass.simpleName, null)
        } finally {
            connection?.disconnect()
        }
    }
}
