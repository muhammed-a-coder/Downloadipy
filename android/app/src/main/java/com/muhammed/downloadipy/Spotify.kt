package com.muhammed.downloadipy

data class Track(
    val id: Int,
    val artist: String,
    val title: String,
    val uri: String,
    val duration: Int?
)

/**
 * Reads the public Spotify embed pages: the playlist for the track list and
 * one track page for the precise title, artists, length and cover art.
 * Same sources the desktop app uses, so both produce identical metadata.
 */
object Spotify {

    data class Meta(val title: String, val artists: List<String>, val duration: Int?, val cover: String?)

    private const val UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"

    private val NEXT_DATA =
        Regex("<script id=\"__NEXT_DATA__\" type=\"application/json\">(.*?)</script>", RegexOption.DOT_MATCHES_ALL)

    fun http(url: String, timeoutMs: Int = 30000): String {
        val connection = java.net.URL(url).openConnection() as java.net.HttpURLConnection
        connection.connectTimeout = 15000
        connection.readTimeout = timeoutMs
        connection.instanceFollowRedirects = true
        connection.setRequestProperty("User-Agent", UA)
        connection.setRequestProperty("Accept-Language", "en-US,en;q=0.9")
        connection.setRequestProperty("Accept", "text/html,application/json,*/*;q=0.8")
        return try {
            val stream = if (connection.responseCode in 200..299) connection.inputStream else connection.errorStream
            val text = stream?.bufferedReader()?.use { it.readText() } ?: ""
            if (connection.responseCode !in 200..299) {
                throw IllegalStateException("HTTP " + connection.responseCode)
            }
            text
        } finally {
            connection.disconnect()
        }
    }

    fun extractPlaylistId(url: String): String? =
        Regex("(?:playlist|playlists)/([A-Za-z0-9_-]{10,})").find(url)?.groupValues?.get(1)

    fun playlist(url: String): List<Track> {
        val id = extractPlaylistId(url)
            ?: throw IllegalArgumentException(
                "That does not look like a Spotify playlist link. Paste one that starts with " +
                    "https://open.spotify.com/playlist/"
            )
        var tracks = parse("https://open.spotify.com/embed/playlist/" + id)
        if (tracks.isEmpty()) {
            tracks = parse("https://open.spotify.com/playlist/" + id)
        }
        if (tracks.isEmpty()) {
            throw IllegalStateException(
                "No tracks found. The playlist may be private, or Spotify changed the page. " +
                    "Only public playlists work."
            )
        }
        return tracks
    }

    private fun parse(url: String): List<Track> {
        val html = http(url)
        val match = NEXT_DATA.find(html) ?: return emptyList()
        val root = org.json.JSONObject(match.groupValues[1])
        val entity = root.optJSONObject("props")
            ?.optJSONObject("pageProps")
            ?.optJSONObject("state")
            ?.optJSONObject("data")
            ?.optJSONObject("entity") ?: return emptyList()
        val list = entity.optJSONArray("trackList") ?: return emptyList()

        val out = ArrayList<Track>()
        val seen = HashSet<String>()
        for (index in 0 until list.length()) {
            val item = list.optJSONObject(index) ?: continue
            val title = item.optString("title").trim()
            val artist = item.optString("subtitle").replace('\u00A0', ' ').replace(Regex("\\s+"), " ").trim()
            val uri = item.optString("uri")
            if (title.isEmpty() || artist.isEmpty() || !uri.startsWith("spotify:track:")) continue
            if (!seen.add(uri)) continue
            val ms = item.optLong("duration", 0L)
            out.add(
                Track(
                    id = out.size + 1,
                    artist = artist,
                    title = title,
                    uri = uri,
                    duration = if (ms > 0) Math.round(ms / 1000.0).toInt() else null
                )
            )
        }
        return out
    }

    /** Title, artists, length and cover art for one track, or null. */
    fun trackMeta(uri: String): Meta? {
        val id = Regex("^spotify:track:([A-Za-z0-9]+)$").find(uri)?.groupValues?.get(1) ?: return null
        return try {
            val html = http("https://open.spotify.com/embed/track/" + id)
            val match = NEXT_DATA.find(html) ?: return null
            val entity = org.json.JSONObject(match.groupValues[1])
                .optJSONObject("props")?.optJSONObject("pageProps")?.optJSONObject("state")
                ?.optJSONObject("data")?.optJSONObject("entity") ?: return null

            val artists = ArrayList<String>()
            val array = entity.optJSONArray("artists")
            if (array != null) {
                for (index in 0 until array.length()) {
                    val name = array.optJSONObject(index)?.optString("name") ?: continue
                    if (name.isNotEmpty()) artists.add(name)
                }
            }

            var cover: String? = null
            var best = -1
            val images = entity.optJSONObject("visualIdentity")?.optJSONArray("image")
            if (images != null) {
                for (index in 0 until images.length()) {
                    val image = images.optJSONObject(index) ?: continue
                    val width = image.optInt("maxWidth", 0)
                    if (width > best) {
                        best = width
                        cover = image.optString("url")
                    }
                }
            }

            val ms = entity.optLong("duration", 0L)
            Meta(
                title = entity.optString("title").ifEmpty { entity.optString("name") }.trim(),
                artists = artists,
                duration = if (ms > 0) Math.round(ms / 1000.0).toInt() else null,
                cover = cover
            )
        } catch (error: Exception) {
            null
        }
    }

    fun coverBytes(url: String?): Pair<ByteArray, String>? {
        if (url.isNullOrEmpty()) return null
        return try {
            val connection = java.net.URL(url.replace("ab67616d00001e02", "ab67616d0000b273"))
                .openConnection() as java.net.HttpURLConnection
            connection.connectTimeout = 15000
            connection.readTimeout = 25000
            connection.setRequestProperty("User-Agent", UA)
            val bytes = connection.inputStream.use { it.readBytes() }
            val mime = (connection.contentType ?: "image/jpeg").substringBefore(";")
            if (bytes.isEmpty()) null else Pair(bytes, mime)
        } catch (error: Exception) {
            null
        }
    }
}
