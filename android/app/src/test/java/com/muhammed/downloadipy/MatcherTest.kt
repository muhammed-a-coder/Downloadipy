package com.muhammed.downloadipy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** The matching contract, same rules the desktop app enforces. */
class MatcherTest {

    private fun track(title: String, artist: String, duration: Int?) =
        Track(id = 1, artist = artist, title = title, uri = "spotify:track:x", duration = duration)

    private fun candidate(
        title: String,
        channel: String,
        duration: Int?,
        views: Long = 1000,
        live: Boolean = false
    ) = Matcher.Candidate(title, duration, channel, "https://youtu.be/x", views, live)

    @Test
    fun picksTheOfficialChannelOverAViewedFanUpload() {
        val chosen = Matcher.pick(
            track("Blinding Lights", "The Weeknd", 200),
            listOf(
                candidate("The Weeknd - Blinding Lights (Official Video)", "Fan Uploads", 200, 90_000_000),
                candidate("The Weeknd - Blinding Lights (Official Audio)", "The Weeknd - Topic", 200, 1_000)
            )
        )
        assertEquals("The Weeknd - Topic", chosen.channel)
    }

    @Test
    fun picksTheClosestLengthWhenBothAreOfficial() {
        val chosen = Matcher.pick(
            track("Song", "Artist", 200),
            listOf(
                candidate("Artist - Song", "Artist - Topic", 203),
                candidate("Artist - Song", "Artist - Topic", 199)
            )
        )
        assertEquals(199, chosen.duration)
    }

    @Test
    fun rejectsAnHourLongPodcastForAShortTrack() {
        val wanted = track("Intro", "Artist", 132)
        try {
            Matcher.pick(
                wanted,
                listOf(candidate("Artist - Intro (13 hour podcast)", "Some Channel", 46_800))
            )
            fail("expected NO MATCH")
        } catch (error: Matcher.NoMatch) {
            val message = error.message ?: ""
            assertTrue(message, message.startsWith("NO MATCH"))
            assertTrue(message, message.contains("2:12"))
            assertTrue(message, message.contains("13:00:00"))
            assertTrue(message, message.contains("Nothing was saved"))
        }
    }

    @Test
    fun rejectsLiveCoverKaraokeRemixDemoAndSpedUp() {
        val wanted = track("Song", "Artist", 200)
        for (bad in listOf(
            "Artist - Song (Live)",
            "Artist - Song (Cover)",
            "Artist - Song (Karaoke)",
            "Artist - Song (Remix)",
            "Artist - Song (Demo)",
            "Artist - Song (Sped Up)"
        )) {
            try {
                Matcher.pick(wanted, listOf(candidate(bad, "Artist - Topic", 200)))
                fail("expected NO MATCH for $bad")
            } catch (error: Matcher.NoMatch) {
                // expected
            }
        }
    }

    @Test
    fun keepsAMarkerThatIsPartOfTheSpotifyTitle() {
        val chosen = Matcher.pick(
            track("Song (Live)", "Artist", 200),
            listOf(candidate("Artist - Song (Live)", "Artist - Topic", 200))
        )
        assertEquals("Artist - Song (Live)", chosen.title)
    }

    @Test
    fun rejectsLiveStreams() {
        try {
            Matcher.pick(
                track("Song", "Artist", 200),
                listOf(candidate("Artist - Song", "Artist - Topic", 200, live = true))
            )
            fail("expected NO MATCH")
        } catch (error: Matcher.NoMatch) {
            assertTrue(error.message!!.contains("1 live"))
        }
    }

    @Test
    fun toleranceIsThreeSecondsEitherWay() {
        val wanted = track("Song", "Artist", 200)
        assertEquals(203, Matcher.pick(wanted, listOf(candidate("Artist - Song", "Artist - Topic", 203))).duration)
        assertEquals(197, Matcher.pick(wanted, listOf(candidate("Artist - Song", "Artist - Topic", 197))).duration)
        try {
            Matcher.pick(wanted, listOf(candidate("Artist - Song", "Artist - Topic", 204)))
            fail("expected NO MATCH at 4s off")
        } catch (error: Matcher.NoMatch) {
            assertTrue(error.message!!.contains("tolerance 3s"))
        }
    }

    @Test
    fun neverFallsBackToANameMatch() {
        try {
            Matcher.pick(
                track("Song", "Artist", 200),
                listOf(candidate("Artist - Song", "Artist - Topic", 260))
            )
            fail("expected NO MATCH")
        } catch (error: Matcher.NoMatch) {
            assertTrue(error.message!!.contains("closest"))
        }
    }

    @Test
    fun missingLengthOnEitherSideIsNotUsable() {
        try {
            Matcher.pick(track("Song", "Artist", 200), listOf(candidate("Artist - Song", "Artist - Topic", null)))
            fail("expected NO MATCH")
        } catch (error: Matcher.NoMatch) {
            assertTrue(error.message!!.contains("no length"))
        }
        try {
            Matcher.pick(track("Song", "Artist", null), listOf(candidate("Artist - Song", "Artist - Topic", 200)))
            fail("expected NO MATCH")
        } catch (error: Matcher.NoMatch) {
            assertTrue(error.message!!.contains("did not report a length"))
        }
    }

    @Test
    fun emptySearchSaysSo() {
        try {
            Matcher.pick(track("Song", "Artist", 200), emptyList())
            fail("expected NO MATCH")
        } catch (error: Matcher.NoMatch) {
            assertTrue(error.message!!.contains("returned nothing"))
        }
    }

    @Test
    fun featuredArtistsDoNotBlockATitleMatch() {
        val chosen = Matcher.pick(
            track("Song (feat. Other)", "Artist", 200),
            listOf(candidate("Artist - Song ft. Other (Official Audio)", "Artist - Topic", 200))
        )
        assertTrue(chosen.title.contains("Song"))
    }

    @Test
    fun lengthsArePrintedAsMinutesAndSeconds() {
        assertEquals("2:12", Matcher.mmss(132))
        assertEquals("13:00:00", Matcher.mmss(46_800))
        assertEquals("12h 57m longer", Matcher.describeGap(46_800 - 132))
    }
}
