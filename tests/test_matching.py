"""Offline checks for the YouTube matcher.

No network and no downloads: the candidates below are the shapes yt-dlp's
search returns, so the rules that decide "is this the same recording" can be
tested on their own.

Run either way:
    python -m unittest discover -s tests -v
    python tests/test_matching.py
"""

import os
import sys
import unittest

sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))

import downloadipy as app


def candidate(title, duration, channel="Some Uploader", views=1000, **extra):
    entry = {
        "title": title,
        "duration": duration,
        "channel": channel,
        "uploader": channel,
        "url": "https://www.youtube.com/watch?v=" + extra.pop("id", "vid"),
        "view_count": views,
    }
    entry.update(extra)
    return entry


def track(title, artist, duration, uri="spotify:track:abc123"):
    return {
        "title": title,
        "artist": artist,
        "duration": duration,
        "uri": uri,
        "key": uri,
    }


class MatcherTests(unittest.TestCase):
    def test_short_track_never_picks_the_thirteen_hour_podcast(self):
        """The reported bug: a 2:00 track came down as a 13-hour podcast."""
        spotify = track("Minecraft", "Some Producer", 120)
        candidates = [
            # the wrong one is first, from an official channel, and has the views
            candidate("Minecraft 13 hour podcast", 46800, "Some Producer - Topic", 5000000),
            candidate("Minecraft", 122, "Some Producer - Topic", 12000),
        ]
        chosen = app.pick_match(spotify, candidates)
        self.assertEqual(chosen["duration"], 122)
        self.assertEqual(chosen["title"], "Minecraft")

    def test_no_candidate_within_tolerance_fails_loudly_and_names_the_track(self):
        spotify = track("Minecraft", "Some Producer", 120)
        candidates = [candidate("Minecraft 13 hour podcast", 46800, "Some Producer - Topic")]
        with self.assertRaises(app.NoMatchError) as caught:
            app.pick_match(spotify, candidates)
        message = str(caught.exception)
        self.assertIn("Minecraft", message)
        self.assertIn("Some Producer", message)
        self.assertIn("2:00", message)
        self.assertIn("13:00:00", message)
        self.assertIn("Nothing was written", message)

    def test_closest_length_wins_between_official_uploads(self):
        spotify = track("Song", "Artist", 200)
        candidates = [
            candidate("Song", 203, "Artist - Topic"),
            candidate("Song", 200, "Artist - Topic"),
            candidate("Song", 198, "Artist - Topic"),
        ]
        self.assertEqual(app.pick_match(spotify, candidates)["duration"], 200)

    def test_official_upload_beats_a_closer_unofficial_one(self):
        """Official uploads are the distributor's copy, so they outrank a fan re-upload."""
        spotify = track("Song", "Artist", 200)
        candidates = [
            candidate("Song", 200, "Random Reuploads", views=900000),
            candidate("Song (Official Audio)", 202, "Artist - Topic", views=5000),
        ]
        self.assertEqual(app.pick_match(spotify, candidates)["channel"], "Artist - Topic")

    def test_artists_own_channel_counts_as_official(self):
        spotify = track("Song", "Artist", 200)
        candidates = [
            candidate("Song", 200, "Random Reuploads", views=900000),
            candidate("Song", 201, "Artist", views=5000),
        ]
        self.assertEqual(app.pick_match(spotify, candidates)["channel"], "Artist")

    def test_live_stream_is_never_matched(self):
        spotify = track("Song", "Artist", 200)
        candidates = [candidate("Song", 200, "Artist - Topic", live_status="is_live")]
        with self.assertRaises(app.NoMatchError):
            app.pick_match(spotify, candidates)

    def test_different_title_is_rejected_even_at_the_right_length(self):
        spotify = track("Minecraft", "Some Producer", 120)
        candidates = [candidate("Completely Different Song", 120, "Some Producer - Topic")]
        with self.assertRaises(app.NoMatchError):
            app.pick_match(spotify, candidates)

    def test_no_results_at_all_fails(self):
        spotify = track("Song", "Artist", 200)
        with self.assertRaises(app.NoMatchError) as caught:
            app.pick_match(spotify, [])
        self.assertIn("returned nothing", str(caught.exception))

    def test_candidate_without_a_length_is_not_guessed(self):
        spotify = track("Song", "Artist", 200)
        candidates = [candidate("Song", None, "Artist - Topic")]
        with self.assertRaises(app.NoMatchError):
            app.pick_match(spotify, candidates)

    def test_unknown_spotify_length_refuses_to_guess(self):
        spotify = track("Song", "Artist", None)
        candidates = [candidate("Song", 200, "Artist - Topic")]
        with self.assertRaises(app.NoMatchError) as caught:
            app.pick_match(spotify, candidates)
        self.assertIn("did not report a length", str(caught.exception))

    def test_tolerance_is_three_seconds(self):
        spotify = track("Song", "Artist", 200)
        self.assertEqual(
            app.pick_match(spotify, [candidate("Song", 203, "Artist - Topic")])["duration"],
            203,
        )
        with self.assertRaises(app.NoMatchError):
            app.pick_match(spotify, [candidate("Song", 204, "Artist - Topic")])

    def test_featured_artist_and_punctuation_do_not_break_the_title_check(self):
        spotify = track("Song (feat. Someone)", "Artist", 200)
        candidates = [candidate("Artist - Song ft. Someone [Official Audio]", 200, "Artist - Topic")]
        self.assertEqual(app.pick_match(spotify, candidates)["duration"], 200)

    def test_alternate_version_is_rejected_even_at_the_right_length(self):
        """A piano demo on the artist's own channel is not the Spotify master."""
        spotify = track("Stop The Wedding!", "Ashe", 199)
        candidates = [
            candidate("Ashe - Stop The Wedding! (Original Piano Demo)", 199, "Ashe"),
            candidate("Ashe - Stop The Wedding! (Lyrics)", 199, "Rap Samurai"),
        ]
        self.assertEqual(app.pick_match(spotify, candidates)["channel"], "Rap Samurai")

    def test_live_track_still_matches_a_live_upload(self):
        spotify = track("Song - Live at Wembley", "Artist", 240)
        candidates = [candidate("Artist - Song (Live at Wembley)", 240, "Artist - Topic")]
        self.assertEqual(app.pick_match(spotify, candidates)["duration"], 240)

    def test_hour_loop_is_rejected(self):
        spotify = track("Song", "Artist", 200)
        candidates = [candidate("[1 HOUR] Song (Lyrics)", 200, "Loops")]
        with self.assertRaises(app.NoMatchError):
            app.pick_match(spotify, candidates)

class LyricTests(unittest.TestCase):
    def test_title_variants_drop_the_featured_artist_and_brackets(self):
        self.assertEqual(
            app._lyric_title_variants("Song (feat. Someone)"),
            ["Song (feat. Someone)", "Song"],
        )
        self.assertEqual(
            app._lyric_title_variants("Song [From GTAVI: Original Score]"),
            ["Song [From GTAVI: Original Score]", "Song"],
        )
        self.assertEqual(app._lyric_title_variants("Plain Title"), ["Plain Title"])

    def test_a_record_by_another_artist_is_not_used(self):
        record = {"artistName": "Some Cover Band", "trackName": "Minecraft", "duration": 120}
        self.assertFalse(app._same_song(record, "Some Producer", "Minecraft", 120))

    def test_a_record_for_another_song_is_not_used(self):
        record = {"artistName": "Some Producer", "trackName": "Different Song", "duration": 120}
        self.assertFalse(app._same_song(record, "Some Producer", "Minecraft", 120))

    def test_a_record_with_the_wrong_length_is_not_used(self):
        record = {"artistName": "Some Producer", "trackName": "Minecraft", "duration": 240}
        self.assertFalse(app._same_song(record, "Some Producer", "Minecraft", 120))

    def test_a_matching_record_is_used(self):
        record = {"artistName": "Some Producer", "trackName": "Minecraft", "duration": 122}
        self.assertTrue(app._same_song(record, "Some Producer", "Minecraft", 120))


if __name__ == "__main__":
    unittest.main(verbosity=2)
