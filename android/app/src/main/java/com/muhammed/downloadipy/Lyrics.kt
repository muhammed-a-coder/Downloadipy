package com.muhammed.downloadipy

/**
 * Same sources and same order as the desktop app: LRCLib exact lookup, then
 * LRCLib search, then Lyrics.ovh. Every LRCLib record is checked against the
 * artist, the title and the length first, so a namesake by another artist is
 * never used. Nothing is invented and nothing is substituted.
 */
object Lyrics {

    data class Found(val plain: String?, val synced: String?, val source: String)

    private fun titleVariants(title: String): List<String> {
        val out = ArrayList<String>()
        out.add(title.trim())
        val withoutFeatured = Regex(
            "[\\[(]\\s*(?:feat\\.?|ft\\.?|featuring|with)\\s[^\\])]*[\\])]",
            RegexOption.IGNORE_CASE
        ).replace(title, " ")
        val trimmed = withoutFeatured.replace(Regex("\\s*[\\[(][^\\])]*[\\])]\\s*$"), "").trim()
        if (trimmed.isNotEmpty() && !trimmed.equals(title.trim(), ignoreCase = true)) out.add(trimmed)
        return out.filter { it.isNotEmpty() }
    }

    private fun sameSong(
        recordArtist: String?,
        recordTitle: String?,
        recordDuration: Double?,
        artist: String,
        title: String,
        duration: Int?
    ): Boolean {
        val wantedArtist = Matcher.norm(artist)
        val gotArtist = Matcher.norm(recordArtist)
        val gotTitle = Matcher.norm(recordTitle)
        if (gotArtist.isEmpty() || gotTitle.isEmpty()) return false
        if (wantedArtist.isNotEmpty() && !gotArtist.contains(wantedArtist) && !wantedArtist.contains(gotArtist)) {
            return false
        }
        if (!Matcher.titleMatches(title, recordTitle ?: "")) return false
        if (duration != null && recordDuration != null && Math.abs(recordDuration - duration) > 5) return false
        return true
    }

    private fun json(url: String): org.json.JSONArray? {
        return try {
            org.json.JSONArray(Spotify.http(url))
        } catch (error: Exception) {
            null
        }
    }

    private fun jsonObject(url: String): org.json.JSONObject? {
        return try {
            org.json.JSONObject(Spotify.http(url))
        } catch (error: Exception) {
            null
        }
    }

    private fun encode(value: String): String = java.net.URLEncoder.encode(value, "UTF-8")

    private fun fromRecord(record: org.json.JSONObject, source: String): Found? {
        val plain = record.optString("plainLyrics").trim()
        val synced = record.optString("syncedLyrics").trim()
        if (plain.isEmpty() && synced.isEmpty()) return null
        return Found(plain.ifEmpty { null }, synced.ifEmpty { null }, source)
    }

    fun fetch(artist: String, title: String, duration: Int?): Found? {
        for (variant in titleVariants(title)) {
            val get = jsonObject(
                "https://lrclib.net/api/get?artist_name=${encode(artist)}&track_name=${encode(variant)}"
            )
            if (get != null && sameSong(
                    get.optString("artistName"),
                    get.optString("trackName"),
                    if (get.has("duration")) get.optDouble("duration") else null,
                    artist, title, duration
                )
            ) {
                fromRecord(get, "LRCLib")?.let { return it }
            }

            val search = json(
                "https://lrclib.net/api/search?artist_name=${encode(artist)}&track_name=${encode(variant)}"
            )
            if (search != null) {
                for (index in 0 until search.length()) {
                    val record = search.optJSONObject(index) ?: continue
                    val ok = sameSong(
                        record.optString("artistName"),
                        record.optString("trackName"),
                        if (record.has("duration")) record.optDouble("duration") else null,
                        artist, title, duration
                    )
                    if (!ok) continue
                    fromRecord(record, "LRCLib")?.let { return it }
                }
            }
        }

        val ovh = jsonObject("https://api.lyrics.ovh/v1/${encode(artist)}/${encode(title)}")
        if (ovh != null) {
            val text = ovh.optString("lyrics").trim()
            if (text.isNotEmpty()) return Found(text, null, "Lyrics.ovh")
        }
        return null
    }
}
