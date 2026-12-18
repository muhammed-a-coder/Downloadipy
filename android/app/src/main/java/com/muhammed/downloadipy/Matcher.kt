package com.muhammed.downloadipy

/**
 * The matching rules from the desktop app, ported line for line: a result is
 * only used when its length is within 3 seconds of Spotify's, it is not a live
 * stream or an alternate recording, and its title is the same song. Survivors
 * are ranked by the artist's own or "- Topic" channel first, then closest
 * length, then views. When nothing survives it raises NoMatch; there is no
 * fallback to a name match.
 */
object Matcher {

    const val TOLERANCE = 3

    class NoMatch(message: String) : Exception(message)

    data class Candidate(
        val title: String,
        val duration: Int?,
        val channel: String,
        val url: String,
        val views: Long,
        val live: Boolean
    )

    private val FEATURED = Regex(
        "[\\[(]\\s*(?:feat\\.?|ft\\.?|featuring|with)\\s[^\\])]*[\\])]",
        RegexOption.IGNORE_CASE
    )

    private val OTHER_VERSION = Regex(
        "\\b(?:live|cover|karaoke|instrumental|remix|remixed|demo|reaction|nightcore|8d|" +
            "sped up|slowed|reverb|acoustic|piano version|tutorial|mashup|extended|1 hour|hour loop)\\b",
        RegexOption.IGNORE_CASE
    )

    fun norm(text: String?): String {
        val decomposed = java.text.Normalizer.normalize(text ?: "", java.text.Normalizer.Form.NFD)
        val noMarks = decomposed.replace(Regex("\\p{M}+"), "")
        return noMarks.lowercase()
            .replace(Regex("[^\\p{L}\\p{N}]+"), " ")
            .trim()
            .replace(Regex("\\s+"), " ")
    }

    fun mmss(seconds: Int?): String {
        if (seconds == null) return "?"
        val hours = seconds / 3600
        val minutes = (seconds % 3600) / 60
        val secs = seconds % 60
        return if (hours > 0) String.format("%d:%02d:%02d", hours, minutes, secs)
        else String.format("%d:%02d", minutes, secs)
    }

    fun describeGap(delta: Int): String {
        val size = Math.abs(delta)
        val hours = size / 3600
        val minutes = (size % 3600) / 60
        val secs = size % 60
        val amount = when {
            hours > 0 -> String.format("%dh %02dm", hours, minutes)
            minutes > 0 -> String.format("%dm %02ds", minutes, secs)
            else -> "${secs}s"
        }
        return if (delta > 0) "$amount longer" else "$amount shorter"
    }

    fun titleMatches(wanted: String, candidate: String): Boolean {
        val a = norm(wanted)
        val b = norm(candidate)
        if (a.isEmpty() || b.isEmpty()) return false
        if (a.contains(b) || b.contains(a)) return true
        val wantedWords = norm(FEATURED.replace(wanted, " ")).split(" ").filter { it.isNotEmpty() }.toSet()
        val candidateWords = norm(FEATURED.replace(candidate, " ")).split(" ").filter { it.isNotEmpty() }.toSet()
        if (wantedWords.isEmpty() || candidateWords.isEmpty()) return false
        return wantedWords.containsAll(candidateWords) || candidateWords.containsAll(wantedWords)
    }

    fun isOfficial(candidate: Candidate, artist: String): Boolean {
        val channel = norm(candidate.channel)
        if (channel.isEmpty()) return false
        if (channel.endsWith(" topic")) return true
        val wanted = norm(artist)
        if (wanted.isEmpty()) return false
        return Regex("(^|\\s)" + Regex.escape(wanted) + "(\\s|$)").containsMatchIn(channel)
    }

    fun otherVersion(candidateTitle: String, spotifyTitle: String): String? {
        val known = OTHER_VERSION.findAll(spotifyTitle).map { it.value.lowercase() }.toSet()
        for (match in OTHER_VERSION.findAll(candidateTitle)) {
            val marker = match.value.lowercase()
            if (!known.contains(marker)) return marker
        }
        return null
    }

    private class Ranked(val official: Boolean, val delta: Int, val views: Long, val candidate: Candidate)

    fun pick(track: Track, candidates: List<Candidate>): Candidate {
        val reasons = LinkedHashMap<String, Int>()
        fun bump(reason: String) {
            reasons[reason] = (reasons[reason] ?: 0) + 1
        }

        val survivors = ArrayList<Ranked>()
        for (candidate in candidates) {
            if (candidate.live) {
                bump("live")
                continue
            }
            if (!titleMatches(track.title, candidate.title)) {
                bump("different title")
                continue
            }
            if (otherVersion(candidate.title, track.title) != null) {
                bump("different version")
                continue
            }
            val length = candidate.duration
            val wanted = track.duration
            if (length == null || wanted == null) {
                bump("no length")
                continue
            }
            if (Math.abs(length - wanted) > TOLERANCE) {
                bump("wrong length")
                continue
            }
            survivors.add(Ranked(isOfficial(candidate, track.artist), Math.abs(length - wanted), candidate.views, candidate))
        }

        if (survivors.isEmpty()) {
            throw NoMatch(noMatchMessage(track, candidates, reasons))
        }
        survivors.sortWith(
            compareBy({ if (it.official) 0 else 1 }, { it.delta }, { -it.views })
        )
        return survivors[0].candidate
    }

    fun noMatchMessage(track: Track, candidates: List<Candidate>, reasons: Map<String, Int>): String {
        val label = "\"${track.title}\" by ${track.artist}"
        if (candidates.isEmpty()) {
            return "NO MATCH: $label - the YouTube search returned nothing. Nothing was saved."
        }
        if (track.duration == null) {
            return "NO MATCH: $label - Spotify did not report a length, so no result can be " +
                "verified. Nothing was saved."
        }

        val lengths = candidates.mapNotNull { it.duration }
        val checked = reasons.entries.filter { it.value > 0 }
            .joinToString(", ") { "${it.value} ${it.key}" }
            .ifEmpty { "none usable" }

        if (lengths.isEmpty()) {
            return "NO MATCH: $label - Spotify says ${mmss(track.duration)} but none of the " +
                "${candidates.size} YouTube results reported a length ($checked). Nothing was saved."
        }

        val closest = lengths.minByOrNull { Math.abs(it - track.duration) }!!
        return "NO MATCH: $label - Spotify says ${mmss(track.duration)}; the closest of " +
            "${candidates.size} YouTube results is ${mmss(closest)} " +
            "(${describeGap(closest - track.duration)}, tolerance ${TOLERANCE}s). " +
            "Rejected: $checked. Nothing was saved."
    }
}
