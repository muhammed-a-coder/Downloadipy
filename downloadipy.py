#!/usr/bin/env python3
"""
downloadipy.py - Download all tracks from a public Spotify playlist as MP3.

No Spotify Developer App / API keys required:
  1. Fetches the public playlist web page and scrapes track metadata from the
     embedded JSON (__NEXT_DATA__) / page DOM.
  2. Searches YouTube for "<artist> - <title> official audio".
  3. Downloads the best audio stream with yt-dlp, converts to 192kbps MP3
     with FFmpeg, saves as "Artist - Title.mp3" and embeds ID3 tags.

Usage:
    python downloadipy.py [playlist_url]
"""

import json
import os
import re
import socket
import sys
import threading
import time
import unicodedata
import uuid
from concurrent import futures
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, quote, unquote, urlsplit

import requests
import yt_dlp
from bs4 import BeautifulSoup
from mutagen.easyid3 import EasyID3
from mutagen.id3 import APIC, ID3NoHeaderError, SYLT, USLT
from mutagen.mp3 import MP3

# Where the app lives. A one-file build unpacks itself into a temporary folder
# that is deleted on exit, so a frozen exe falls back to its own folder instead.
if getattr(sys, "frozen", False):
    SCRIPT_DIR = os.path.dirname(os.path.abspath(sys.executable))
else:
    SCRIPT_DIR = os.path.dirname(os.path.abspath(__file__))
DEFAULT_FOLDER = SCRIPT_DIR


def bundled_bin_dir():
    """Folder holding the binaries packed into a one-file exe, else None."""
    if not getattr(sys, "frozen", False):
        return None
    base = getattr(sys, "_MEIPASS", None) or os.path.dirname(sys.executable)
    path = os.path.join(base, "bin")
    return path if os.path.isdir(path) else None


HEADERS = {
    "User-Agent": (
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) "
        "AppleWebKit/537.36 (KHTML, like Gecko) "
        "Chrome/124.0.0.0 Safari/537.36"
    ),
    "Accept-Language": "en-US,en;q=0.9",
    "Accept": "text/html,application/xhtml+xml,application/json,*/*;q=0.8",
}

CYAN = "\033[96m"
GREEN = "\033[92m"
YELLOW = "\033[93m"
RED = "\033[91m"
DIM = "\033[90m"
BOLD = "\033[1m"
RESET = "\033[0m"


def _enable_vt():
    """Enable ANSI VT processing on Windows consoles so colors render."""
    if os.name != "nt":
        return True
    try:
        import ctypes

        handle = ctypes.windll.kernel32.GetStdHandle(-11)  # STD_OUTPUT_HANDLE
        mode = ctypes.c_uint32()
        if not ctypes.windll.kernel32.GetConsoleMode(handle, ctypes.byref(mode)):
            return False
        ENABLE_VIRTUAL_TERMINAL_PROCESSING = 0x0004
        ctypes.windll.kernel32.SetConsoleMode(
            handle, mode.value | ENABLE_VIRTUAL_TERMINAL_PROCESSING
        )
        return True
    except Exception:
        return False


USE_COLOR = _enable_vt()


def c(text, code):
    return f"{code}{text}{RESET}" if USE_COLOR else text


# ---------------------------------------------------------------- scraping --
def extract_playlist_id(url):
    """Return the playlist id found in a Spotify URL, or None."""
    if not url:
        return None
    m = re.search(r"(?:playlist|playlists)/([A-Za-z0-9_-]{10,})", url)
    return m.group(1) if m else None


def fetch_page(url, tries=3, timeout=(5, 30)):
    """Fetch a URL's HTML with retries and a hard deadline (no infinite hang).

    Each attempt is hard-capped at timeout[0]s to connect and timeout[1]s to
    receive data; the whole call can therefore never block the script.
    """
    last = None
    for i in range(1, tries + 1):
        cap = i * 25
        try:
            with futures.ThreadPoolExecutor(max_workers=1) as pool:
                fut = pool.submit(
                    requests.get, url, headers=HEADERS, timeout=timeout
                )
                resp = fut.result(timeout=cap)
            if resp.status_code == 200:
                resp.encoding = resp.apparent_encoding or resp.encoding
                return resp.text
            last = f"HTTP {resp.status_code}"
        except futures.TimeoutError:
            last = f"timed out after {cap}s"
        except Exception as exc:
            last = str(exc)
        time.sleep(1.5 * i)
    raise RuntimeError(f"Could not fetch page: {last}")


def _walk_track_nodes(node):
    """Iteratively dig through nested JSON looking for Spotify track objects."""
    stack = [node]
    while stack:
        obj = stack.pop()
        if isinstance(obj, dict):
            uri = obj.get("uri") or ""
            name = obj.get("name")
            artists = obj.get("artists")
            if (
                isinstance(name, str)
                and name.strip()
                and isinstance(artists, list)
                and str(uri).startswith("spotify:track")
            ):
                names = [
                    a.get("name")
                    for a in artists
                    if isinstance(a, dict) and isinstance(a.get("name"), str) and a.get("name")
                ]
                if names:
                    yield ", ".join(names), name.strip(), uri
                    continue
            stack.extend(obj.values())
        elif isinstance(obj, list):
            stack.extend(obj)


def extract_tracks(html):
    """Return a de-duplicated ordered list of track dicts.

    Each dict carries what the matcher needs: artist, title, the Spotify track
    uri, the length in seconds (None if the page did not give one) and the
    track id.
    """
    tracks = []
    seen = set()

    def add(artist, title, uri, duration_ms=None):
        artist = re.sub(r"\s+", " ", (artist or "").replace("\xa0", " ")).strip()
        title = re.sub(r"\s+", " ", (title or "").replace("\xa0", " ")).strip()
        if not artist or not title:
            return
        key = uri or f"{artist.lower()}|{title.lower()}"
        if key in seen:
            return
        seen.add(key)
        duration = None
        try:
            if duration_ms:
                duration = int(round(int(duration_ms) / 1000.0))
        except (TypeError, ValueError):
            duration = None
        tracks.append({
            "artist": artist,
            "title": title,
            "uri": uri if uri.startswith("spotify:track:") else "",
            "duration": duration,
            "key": key,
        })

    soup = BeautifulSoup(html, "html.parser")

    script = soup.find("script", id="__NEXT_DATA__")
    if script and script.string:
        try:
            data = json.loads(script.string)
            track_list = None
            try:
                track_list = data["props"]["pageProps"]["state"]["data"]["entity"]["trackList"]
            except (KeyError, TypeError):
                pass

            if isinstance(track_list, list):
                for item in track_list:
                    if not isinstance(item, dict):
                        continue
                    add(
                        item.get("subtitle"),
                        item.get("title"),
                        str(item.get("uri") or ""),
                        item.get("duration"),
                    )
            else:
                for artist, title, uri in _walk_track_nodes(data):
                    add(artist, title, uri)
        except (ValueError, TypeError):
            pass

    if not tracks:
        for row in soup.select('div[data-testid="tracklist-row"]'):
            t = row.select_one('div[data-testid="tracklist-row-title"]')
            a = row.select_one('div[data-testid="tracklist-row-artists"]')
            if t and a:
                add(
                    a.get_text(" ", strip=True),
                    t.get_text(" ", strip=True).split("\n")[0].strip(),
                    "",
                )

    return tracks


# ---------------------------------------------------------------- matching --
SEARCH_RESULTS = 10        # YouTube results to consider for each track
DURATION_TOLERANCE = 3     # seconds; YouTube rounds lengths to the second

# "(feat. X)", "[ft. X]", "(with X)": the same song, spelled two ways.
_FEATURED = re.compile(
    r"[\[(]\s*(?:feat\.?|ft\.?|featuring|with)\s[^\])]*[\])]", re.IGNORECASE
)

# Words that mean "a different recording of this song", not the Spotify master.
# A candidate is only rejected for one of these when the Spotify title does not
# say it too, so a live album track can still be matched to a live upload.
_OTHER_VERSION = re.compile(
    r"\b(?:live|cover|karaoke|instrumental|remix|remixed|demo|reaction|nightcore|"
    r"8d|sped up|slowed|reverb|acoustic|piano version|tutorial|mashup|extended|"
    r"1 hour|hour loop)\b",
    re.IGNORECASE,
)


class NoMatchError(Exception):
    """No YouTube result could be trusted to be the same recording."""


def _norm(text):
    """Lower-case, accent-free, punctuation-free form used for comparisons."""
    text = unicodedata.normalize("NFKD", str(text or ""))
    text = "".join(ch for ch in text if not unicodedata.combining(ch))
    text = re.sub(r"[^\w]+", " ", text.lower(), flags=re.UNICODE)
    return re.sub(r"\s+", " ", text).strip()


def _mmss(seconds):
    total = int(round(float(seconds or 0)))
    hours, rest = divmod(total, 3600)
    minutes, secs = divmod(rest, 60)
    if hours:
        return f"{hours}:{minutes:02d}:{secs:02d}"
    return f"{minutes}:{secs:02d}"


def _describe_gap(delta):
    delta = int(round(delta))
    minutes, seconds = divmod(abs(delta), 60)
    hours, minutes = divmod(minutes, 60)
    if hours:
        amount = f"{hours}h {minutes:02d}m"
    elif minutes:
        amount = f"{minutes}m {seconds:02d}s"
    else:
        amount = f"{seconds}s"
    return amount + (" longer" if delta > 0 else " shorter")


def _title_matches(wanted, candidate):
    """True when the two titles are the same song once noise is stripped.

    Handles the usual mismatches: "feat." versus "ft.", a trailing
    "(Official Audio)", a "- Remastered" suffix, or the uploader prefixing the
    artist name. Length is the real guard; this only throws out uploads whose
    titles have nothing to do with the track.
    """
    a, b = _norm(wanted), _norm(candidate)
    if not a or not b:
        return False
    if a in b or b in a:
        return True

    wanted_words = set(_norm(_FEATURED.sub(" ", str(wanted or ""))).split())
    candidate_words = set(_norm(_FEATURED.sub(" ", str(candidate or ""))).split())
    if not wanted_words or not candidate_words:
        return False
    return wanted_words <= candidate_words or candidate_words <= wanted_words


def _is_official(entry, artist):
    """True for the artist's own channel or a distributor "- Topic" upload."""
    channel = _norm(entry.get("channel") or entry.get("uploader"))
    if not channel:
        return False
    if channel.endswith(" topic"):
        return True
    wanted = _norm(artist)
    if not wanted:
        return False
    return bool(re.search(r"(^|\s)" + re.escape(wanted) + r"(\s|$)", channel))


def _other_version(candidate_title, spotify_title):
    """Name the version marker that makes this a different recording, or None."""
    known = {match.group(0).lower() for match in _OTHER_VERSION.finditer(spotify_title or "")}
    for match in _OTHER_VERSION.finditer(candidate_title or ""):
        if match.group(0).lower() not in known:
            return match.group(0).lower()
    return None


def pick_match(track, candidates, tolerance=DURATION_TOLERANCE):
    """Pick the YouTube result that is provably the same recording.

    Length is the hard filter: anything more than `tolerance` seconds away from
    the Spotify length is rejected, which is what keeps a 13-hour podcast out of
    a two-minute track. Survivors are ranked official upload first, then closest
    length, then views. Raises NoMatchError rather than guessing.
    """
    artist = track.get("artist") or ""
    title = track.get("title") or ""
    wanted = track.get("duration")

    ranked = []
    reasons = {
        "live": 0, "different title": 0, "different version": 0,
        "no length": 0, "wrong length": 0,
    }

    for entry in candidates or []:
        if not isinstance(entry, dict):
            continue
        if entry.get("live_status") in ("is_live", "is_upcoming"):
            reasons["live"] += 1
            continue
        if not _title_matches(title, entry.get("title")):
            reasons["different title"] += 1
            continue
        if _other_version(entry.get("title"), title):
            reasons["different version"] += 1
            continue
        duration = entry.get("duration")
        if duration is None or wanted is None:
            reasons["no length"] += 1
            continue
        if abs(duration - wanted) > tolerance:
            reasons["wrong length"] += 1
            continue
        official = _is_official(entry, artist)
        ranked.append((
            (not official, abs(duration - wanted), -(entry.get("view_count") or 0)),
            entry,
        ))

    if not ranked:
        raise NoMatchError(_no_match_message(track, candidates, reasons, tolerance))
    ranked.sort(key=lambda pair: pair[0])
    return ranked[0][1]


def _no_match_message(track, candidates, reasons, tolerance):
    title = track.get("title") or "?"
    artist = track.get("artist") or "?"
    label = f'"{title}" by {artist}'
    entries = [entry for entry in (candidates or []) if isinstance(entry, dict)]
    wanted = track.get("duration")

    if not entries:
        return (
            f"NO MATCH: {label} - the YouTube search returned nothing. "
            "Nothing was written."
        )
    if wanted is None:
        return (
            f"NO MATCH: {label} - Spotify did not report a length, so no result "
            "can be verified. Nothing was written."
        )

    lengths = [
        entry.get("duration") for entry in entries
        if isinstance(entry.get("duration"), (int, float))
    ]
    checked = ", ".join(
        f"{count} {reason}" for reason, count in reasons.items() if count
    ) or "none usable"

    if not lengths:
        return (
            f"NO MATCH: {label} - Spotify says {_mmss(wanted)} but none of the "
            f"{len(entries)} YouTube results reported a length "
            f"({checked}). Nothing was written."
        )

    closest = min(lengths, key=lambda value: abs(value - wanted))
    return (
        f"NO MATCH: {label} - Spotify says {_mmss(wanted)}; the closest of "
        f"{len(entries)} YouTube results is {_mmss(closest)} "
        f"({_describe_gap(closest - wanted)}, tolerance {tolerance}s). "
        f"Rejected: {checked}. Nothing was written."
    )


def download_image(url):
    """Fetch cover art as (image_bytes, mime), or None."""
    if not url:
        return None
    for candidate in (url.replace("ab67616d00001e02", "ab67616d0000b273"), url):
        try:
            resp = requests.get(candidate, headers=HEADERS, timeout=25)
            if resp.status_code == 200 and resp.content:
                mime = (resp.headers.get("Content-Type") or "").split(";")[0]
                if not mime or mime.startswith("text"):
                    mime = (
                        "image/jpeg"
                        if candidate.lower().endswith((".jpg", ".jpeg"))
                        else "image/png"
                    )
                return resp.content, mime
        except requests.RequestException:
            continue
    return None


_META_CACHE = {}


def spotify_track_meta(uri):
    """Title, artists, length and cover art from Spotify's public track page."""
    if uri in _META_CACHE:
        return _META_CACHE[uri]

    meta = {}
    match = re.match(r"spotify:track:([A-Za-z0-9]+)$", uri or "")
    if match:
        try:
            html = fetch_page(
                "https://open.spotify.com/embed/track/" + match.group(1), tries=2
            )
            script = BeautifulSoup(html, "html.parser").find(
                "script", id="__NEXT_DATA__"
            )
            data = json.loads(script.string) if script and script.string else {}
            entity = data["props"]["pageProps"]["state"]["data"]["entity"]
            images = (entity.get("visualIdentity") or {}).get("image") or []
            cover = None
            if images:
                cover = max(
                    images, key=lambda img: img.get("maxWidth") or 0
                ).get("url")
            meta = {
                "title": (entity.get("title") or entity.get("name") or "").strip(),
                "artists": [
                    artist.get("name")
                    for artist in (entity.get("artists") or [])
                    if isinstance(artist, dict) and artist.get("name")
                ],
                "duration": int(round((entity.get("duration") or 0) / 1000)) or None,
                "cover": cover,
            }
        except Exception:
            meta = {}

    _META_CACHE[uri] = meta
    return meta


# --------------------------------------------------------------- download --
def safe_filename(text):
    text = re.sub(r'[<>:"/\\|?*\x00-\x1f]', "_", text)
    text = unquote(text)
    text = re.sub(r"\s+", " ", text).strip().rstrip(". ")
    return text[:180] or "audio"


def unique_target(path):
    if not os.path.exists(path):
        return path
    root, ext = os.path.splitext(path)
    for i in range(2, 1000):
        cand = f"{root} ({i}){ext}"
        if not os.path.exists(cand):
            return cand
    return f"{root}_{int(time.time())}{ext}"


def embed_tags(filepath, track):
    """Write the Spotify metadata into the file: title, artist, album, number."""
    try:
        tags = EasyID3(filepath)
    except ID3NoHeaderError:
        tags = EasyID3()
        tags.filename = filepath
        tags.add_tags()

    artists = [name for name in (track.get("artists") or []) if name]
    artist = ", ".join(artists) or track.get("artist") or ""

    tags["title"] = track.get("title") or ""
    tags["artist"] = artist
    if artists:
        tags["albumartist"] = artists[0]
    elif artist:
        tags["albumartist"] = artist
    if track.get("album"):
        tags["album"] = track["album"]
    if track.get("track_number"):
        tags["tracknumber"] = str(track["track_number"])
    tags.save()


def spotify_cover(uri):
    """Fetch a track's Spotify album art as (image_bytes, mime) or None."""
    match = re.match(r"spotify:track:([A-Za-z0-9]+)$", uri or "")
    if not match:
        return None
    try:
        for _ in range(3):
            resp = requests.get(
                "https://open.spotify.com/oembed",
                params={"url": "spotify:track:" + match.group(1)},
                headers=HEADERS,
                timeout=25,
            )
            if resp.status_code == 200:
                art_url = (resp.json() or {}).get("thumbnail_url")
                if art_url:
                    return download_image(art_url)
            time.sleep(2)
    except Exception:
        pass
    return None


def embed_cover(filepath, image_bytes, mime):
    """Replace any embedded cover art with the given album art."""
    audio = MP3(filepath)
    if audio.tags is None:
        audio.add_tags()
    audio.tags.delall("APIC")
    audio.tags.add(APIC(encoding=3, mime=mime, type=3, desc="Cover", data=image_bytes))
    audio.save()


def _lyric_title_variants(title):
    """The title as-is, plus the same title without "(feat. …)" or a suffix."""
    variants = [(title or "").strip()]
    base = _FEATURED.sub(" ", title or "")
    base = re.sub(r"\s*[\[(][^\])]*[\])]\s*$", "", base).strip()
    if base and base.lower() != (title or "").strip().lower():
        variants.append(base)
    return [name for name in variants if name]


def _same_song(record, artist, title, duration=None):
    """True when a lyrics record is this song, not a namesake by someone else."""
    record_artist = _norm(record.get("artistName"))
    record_title = _norm(record.get("trackName"))
    if not record_artist or not record_title:
        return False
    wanted_artist = _norm(artist)
    if wanted_artist and not (
        wanted_artist in record_artist or record_artist in wanted_artist
    ):
        return False
    if not _title_matches(title, record.get("trackName")):
        return False
    record_duration = record.get("duration")
    if duration and record_duration:
        try:
            if abs(float(record_duration) - float(duration)) > 5:
                return False
        except (TypeError, ValueError):
            return False
    return True


def fetch_lyrics(artist, title, duration=None):
    """Return (plain, synced, source) for this track.

    Sources, in order: LRCLib's exact lookup, LRCLib's search (which copes with
    a title spelled slightly differently), then Lyrics.ovh. Every LRCLib record
    is checked against the artist, the title and the length, so a different
    song's lyrics are never used. (None, None, None) means nothing was found.
    """
    queries = [
        (artist, variant)
        for variant in _lyric_title_variants(title)
    ]

    for query_artist, query_title in queries:
        try:
            resp = requests.get(
                "https://lrclib.net/api/get",
                params=[("artist_name", query_artist), ("track_name", query_title)],
                headers=HEADERS,
                timeout=20,
            )
            if resp.status_code == 200:
                record = resp.json()
                if isinstance(record, dict) and _same_song(record, artist, title, duration):
                    plain = (record.get("plainLyrics") or "").strip()
                    synced = (record.get("syncedLyrics") or "").strip()
                    if plain or synced:
                        return plain or None, synced or None, "LRCLib"
        except Exception:
            pass

        try:
            resp = requests.get(
                "https://lrclib.net/api/search",
                params=[("artist_name", query_artist), ("track_name", query_title)],
                headers=HEADERS,
                timeout=20,
            )
            if resp.status_code == 200:
                for record in resp.json() or []:
                    if not isinstance(record, dict):
                        continue
                    if not _same_song(record, artist, title, duration):
                        continue
                    plain = (record.get("plainLyrics") or "").strip()
                    synced = (record.get("syncedLyrics") or "").strip()
                    if plain or synced:
                        return plain or None, synced or None, "LRCLib"
        except Exception:
            pass

    try:
        resp = requests.get(
            f"https://api.lyrics.ovh/v1/{quote(artist)}/{quote(title)}",
            headers=HEADERS,
            timeout=20,
        )
        if resp.status_code == 200:
            lyrics = (resp.json().get("lyrics") or "").strip()
            if lyrics:
                return lyrics, None, "Lyrics.ovh"
    except Exception:
        pass

    return None, None, None


def embed_lyrics(filepath, plain, synced):
    """Embed ID3 USLT (plain) and SYLT (timed) lyric frames into an MP3."""
    audio = MP3(filepath)
    if audio.tags is None:
        audio.add_tags()
    if plain:
        audio.tags.delall("USLT")
        audio.tags.add(USLT(encoding=3, lang="eng", desc="", text=plain))
    if synced:
        audio.tags.delall("SYLT")
        sylt = []
        for line in synced.splitlines():
            line = line.strip()
            if not line:
                continue
            m = re.match(r"\[(\d+):(\d+(?:\.\d+)?)\](.*)$", line)
            if m:
                ms = int(m.group(1)) * 60000 + int(
                    round(float(m.group(2)) * 1000)
                )
                sylt.append((m.group(3).strip(), ms))
        if sylt:
            audio.tags.add(
                SYLT(encoding=3, lang="eng", format=2, type=1, desc="", text=sylt)
            )
    audio.save()


CURRENT_PROGRESS = {"percent": ""}


def progress_hook(state):
    if state.get("status") == "downloading":
        pct = state.get("_percent_str", "").strip()
        speed = state.get("_speed_str", "").strip()
        eta = state.get("_eta_str", "").strip()
        line = f"   {c('downloading', YELLOW)} {pct}"
        if speed:
            line += f" @ {speed}"
        if eta:
            line += f" (eta {eta})"
        CURRENT_PROGRESS["percent"] = pct
        sys.stdout.write("\r" + line + "   ")
        sys.stdout.flush()
    elif state.get("status") == "finished":
        sys.stdout.write("\r" + " " * 80 + "\r")
        sys.stdout.flush()


def download_track(track, dest):
    """Download the one YouTube upload that matches this Spotify track.

    Never saves a guess: when no result is provably the same recording this
    raises NoMatchError and writes nothing.
    """
    artist = track.get("artist") or ""
    title = track.get("title") or ""
    uri = track.get("uri") or ""

    search_opts = {
        "quiet": True,
        "no_warnings": True,
        "noprogress": True,
        "extract_flat": "in_playlist",
        "socket_timeout": 60,
        "extractor_retries": 2,
    }
    with yt_dlp.YoutubeDL(search_opts) as ydl:
        results = ydl.extract_info(
            f"ytsearch{SEARCH_RESULTS}:{artist} {title}", download=False
        )
    candidates = [
        entry for entry in ((results or {}).get("entries") or []) if entry
    ]
    chosen = pick_match(track, candidates)

    prefix = f"_dl_{os.getpid()}_{uuid.uuid4().hex[:8]}"

    opts = {
        "format": "bestaudio/best",
        "outtmpl": os.path.join(dest, f"{prefix}_%(id)s.%(ext)s"),
        "noplaylist": True,
        "quiet": True,
        "no_warnings": True,
        "noprogress": True,
        "writethumbnail": True,
        "progress_hooks": [progress_hook],
        "postprocessors": [
            {
                "key": "FFmpegExtractAudio",
                "preferredcodec": "mp3",
                "preferredquality": "192",
            },
            {"key": "FFmpegMetadata"},
            {"key": "EmbedThumbnail"},
        ],
        "socket_timeout": 90,
        "retries": 5,
        "fragment_retries": 5,
        "extractor_retries": 3,
        "concurrent_fragment_downloads": 4,
        "retry_sleep": lambda n: min(n * 3, 30),
    }

    bundled = bundled_bin_dir()
    if bundled:
        # One-file exe: use the FFmpeg and JS runtime shipped inside the exe.
        opts["ffmpeg_location"] = bundled
        qjs = os.path.join(bundled, "qjs.exe" if os.name == "nt" else "qjs")
        if os.path.isfile(qjs):
            opts["js_runtimes"] = {"quickjs": {"path": qjs}}

    temp_files = []
    try:
        with yt_dlp.YoutubeDL(opts) as ydl:
            ydl.extract_info(
                chosen.get("url") or chosen.get("webpage_url") or chosen.get("id"),
                download=True,
            )

        temp_files = [f for f in os.listdir(dest) if f.startswith(prefix)]
        mp3s = [f for f in temp_files if f.lower().endswith(".mp3")]
        if not mp3s:
            detail = temp_files[0] if temp_files else "<none>"
            raise RuntimeError(
                "MP3 conversion failed (FFmpeg error) - saw: " + detail
            )

        raw = os.path.join(dest, mp3s[0])

        # The search hit was the right length; the file itself must be too.
        if track.get("duration"):
            actual = MP3(raw).info.length
            if abs(actual - track["duration"]) > DURATION_TOLERANCE + 1:
                raise NoMatchError(
                    f'NO MATCH: "{title}" by {artist} - the download runs '
                    f"{_mmss(actual)} but Spotify says {_mmss(track['duration'])}; "
                    "discarded, nothing was written."
                )

        target = os.path.join(dest, f"{safe_filename(title)}.mp3")
        target = unique_target(target)
        os.replace(raw, target)

        meta = spotify_track_meta(uri)
        embed_tags(target, {
            "title": meta.get("title") or title,
            "artists": meta.get("artists") or [artist],
            "artist": artist,
            "album": meta.get("album"),
            "track_number": meta.get("track_number"),
        })

        extras = []
        cover = download_image(meta.get("cover")) or spotify_cover(uri)
        if cover:
            embed_cover(target, cover[0], cover[1])
            extras.append("cover")
        primary = (meta.get("artists") or [artist])[0]
        plain, synced, source = fetch_lyrics(
            primary, meta.get("title") or title, track.get("duration")
        )
        if plain or synced:
            embed_lyrics(target, plain, synced)
            extras.append(f"lyrics from {source}")
        else:
            extras.append("no lyrics found (tried LRCLib and Lyrics.ovh)")
        return target, extras
    finally:
        for f in temp_files + [
            f for f in os.listdir(dest) if f.startswith(prefix)
        ]:
            try:
                os.remove(os.path.join(dest, f))
            except OSError:
                pass


# -------------------------------------------------------------------- main --
def main():
    print(c(BOLD + "Downloadipy" + RESET, CYAN))
    print(c("-" * 50, DIM))

    url = sys.argv[1] if len(sys.argv) > 1 else None
    if not url:
        url = input(c("Paste the Spotify playlist URL: ", BOLD)).strip()
    if not extract_playlist_id(url):
        print(c("Invalid Spotify playlist URL. Expected form:", RED))
        print(c("  https://open.spotify.com/playlist/<playlist-id>", DIM))
        sys.exit(1)

    print()
    playlist_url = re.sub(
        r"(open\.spotify\.com)/intl-[^/]+/", r"\1/", url.strip()
    )
    if "?" in playlist_url:
        playlist_url = playlist_url.split("?")[0]
    embed_url = "https://open.spotify.com/embed/playlist/" + extract_playlist_id(url)

    folder = input(
        c(f"Enter download folder [Enter = default '{DEFAULT_FOLDER}']: ", BOLD)
    ).strip().strip('"')
    if not folder:
        folder = DEFAULT_FOLDER
    folder = os.path.abspath(folder)
    os.makedirs(folder, exist_ok=True)
    if not os.access(folder, os.W_OK):
        print(c(f"Folder is not writable: {folder}", RED))
        sys.exit(1)
    print(c(f"Saving MP3s to: {folder}", DIM))

    print()
    stop_fetch = {"flag": False}

    def animate():
        dots = ""
        while not stop_fetch["flag"]:
            sys.stdout.write(
                "\r" + c("Fetching public playlist page" + dots, DIM) + "   "
            )
            sys.stdout.flush()
            time.sleep(0.4)
            dots = (dots + ".")[:8]

    th = threading.Thread(target=animate, daemon=True)
    th.start()
    try:
        html = fetch_page(embed_url)
    except RuntimeError as exc:
        stop_fetch["flag"] = True
        th.join(timeout=0.6)
        sys.stdout.write("\r" + " " * 60 + "\r")
        print(c(str(exc), RED))
        sys.exit(1)
    stop_fetch["flag"] = True
    th.join(timeout=0.6)
    sys.stdout.write("\r" + " " * 60 + "\r")
    print(c("Playlist page fetched.", GREEN))
    tracks = extract_tracks(html)
    if not tracks:
        print(c("Trying the full playlist page as a fallback...", DIM))
        try:
            html = fetch_page(playlist_url)
            tracks = extract_tracks(html)
        except RuntimeError as exc:
            print(c(str(exc), RED))
            sys.exit(1)

    if not tracks:
        print(c(
            "No tracks found. The playlist may be private or the page layout "
            "changed. Only public playlists are supported (no API keys).",
            RED,
        ))
        sys.exit(1)

    print(c(f"Found {len(tracks)} track(s):", GREEN))
    table_width = 18
    col_w = (80 - table_width - 2) // 2
    for i, track in enumerate(tracks, 1):
        line = f"  {c(f'[{i:02d}]', CYAN)} "
        line += f"{track['artist'][:col_w]:<{col_w}} " + c("|", DIM)
        line += f" {track['title'][:col_w]:<{col_w}}"
        if track.get("duration"):
            line += " " + c(_mmss(track["duration"]), DIM)
        print(line)
    print()

    print(c("-" * 50, DIM))

    start = time.time()
    done = set()
    unmatched = set()
    attempts = 0

    while len(done) + len(unmatched) < len(tracks) and attempts < 3:
        attempts += 1
        queue = [
            track for track in tracks
            if track["key"] not in done and track["key"] not in unmatched
        ]
        for idx, track in enumerate(queue, 1):
            artist = track["artist"]
            title = track["title"]
            if attempts > 1:
                print(
                    c(
                        f"[{idx}/{len(queue)}] (attempt {attempts}) "
                        f"{BOLD}Downloading {artist} - {title}{RESET}",
                        YELLOW,
                    ),
                    flush=True,
                )
            else:
                print(
                    c(
                        f"[{idx}/{len(queue)}] "
                        f"{BOLD}Downloading {artist} - {title}{RESET}",
                        GREEN,
                    ),
                    flush=True,
                )
            try:
                target, extras = download_track(track, folder)
                if target:
                    done.add(track["key"])
                    suffix = " (" + ", ".join(extras) + ")" if extras else ""
                    print(
                        c(
                            f"      Saved -> {os.path.basename(target)}{suffix}",
                            GREEN,
                        )
                    )
                else:
                    print(c("      FAILED: no output file", RED))
            except NoMatchError as exc:
                unmatched.add(track["key"])
                print(c(f"      {exc}", YELLOW))
            except Exception as exc:
                msg = str(exc).split("\n")[0][:200]
                print(c(f"      FAILED: {msg}", RED))
            print()
            time.sleep(1.5)

        remaining = len(tracks) - len(done) - len(unmatched)
        if remaining and attempts < 3:
            print(c(f"{remaining} track(s) failed - retrying...", YELLOW))
            print(c("-" * 50, DIM))

    ok = len(done)
    missed = len(unmatched)
    failed = len(tracks) - ok - missed
    elapsed = time.time() - start
    print(c("=" * 50, DIM))
    print(c(
        f"Done! {ok} downloaded, {missed} no match, {failed} failed, "
        f"in {elapsed:.0f}s",
        CYAN,
    ))
    if missed:
        print(c(
            "Tracks marked NO MATCH were skipped on purpose: nothing on YouTube "
            "matched Spotify's length, and a wrong file is worse than a miss.",
            YELLOW,
        ))
    print(c(f"Files are in: {folder}", GREEN))


def console_belongs_to_us():
    """True when this console window was created for us alone (double click),
    rather than shared with the shell that launched us."""
    if os.name != "nt":
        return False
    try:
        import ctypes

        kernel32 = ctypes.windll.kernel32
        pids = (ctypes.c_uint32 * 16)()
        attached = kernel32.GetConsoleProcessList(pids, len(pids))
        return attached == 1
    except Exception:
        return False


def pause_before_exit():
    """Keep the window open after a double-clicked run so the summary can be
    read. A terminal run, a piped run or CI never waits."""
    if not getattr(sys, "frozen", False):
        return
    try:
        if not sys.stdin.isatty():
            return
    except (AttributeError, ValueError):
        return
    if not console_belongs_to_us():
        return
    try:
        input(c("\nPress Enter to close this window.", DIM))
    except (EOFError, KeyboardInterrupt):
        pass


# ------------------------------------------------------------------ web ui --
WEB_PORT = 8000
SAVE_FOLDER = {"path": ""}
_STATE = {"tracks": [], "job": None}
_STATE_LOCK = threading.Lock()


def template_path():
    """Where webui.html lives: next to the script, or inside a frozen exe."""
    base = getattr(sys, "_MEIPASS", None) or SCRIPT_DIR
    return os.path.join(base, "webui.html")


def lan_ip():
    """The address a phone on the same network should use."""
    sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    try:
        sock.connect(("8.8.8.8", 80))
        return sock.getsockname()[0]
    except OSError:
        return "127.0.0.1"
    finally:
        sock.close()


def playlist_tracks(url):
    """Scrape a public playlist and number the tracks for the web page."""
    playlist_id = extract_playlist_id(url)
    if not playlist_id:
        raise ValueError(
            "That does not look like a Spotify playlist link. Paste one that "
            "starts with https://open.spotify.com/playlist/"
        )

    html = fetch_page("https://open.spotify.com/embed/playlist/" + playlist_id)
    tracks = extract_tracks(html)
    if not tracks:
        html = fetch_page("https://open.spotify.com/playlist/" + playlist_id)
        tracks = extract_tracks(html)
    if not tracks:
        raise ValueError(
            "No tracks found. The playlist may be private, or Spotify changed "
            "the page. Only public playlists work."
        )

    for index, track in enumerate(tracks, 1):
        track["id"] = index
    return tracks


def run_job(job, tracks, folder):
    """Download the ticked tracks one at a time, recording each outcome."""
    os.makedirs(folder, exist_ok=True)
    for track in tracks:
        item = job["items"][track["id"]]
        job["current"] = track["id"]
        item["status"] = "working"
        item["message"] = "searching YouTube"
        CURRENT_PROGRESS["percent"] = ""
        try:
            target, extras = download_track(track, folder)
            item["status"] = "saved"
            item["file"] = os.path.basename(target)
            item["message"] = ", ".join(extras)
        except NoMatchError as exc:
            item["status"] = "nomatch"
            item["message"] = str(exc)
        except Exception as exc:
            item["status"] = "failed"
            item["message"] = str(exc).split("\n")[0][:200]
        finally:
            job["current"] = None
            CURRENT_PROGRESS["percent"] = ""
    job["state"] = "done"


def job_status(job_id):
    with _STATE_LOCK:
        job = _STATE.get("job")
        if not job or job["id"] != job_id:
            return {"ok": False, "error": "unknown job"}
        items = [dict({"id": track_id}, **job["items"][track_id]) for track_id in job["order"]]
        counts = {"saved": 0, "nomatch": 0, "failed": 0, "pending": 0}
        for item in items:
            status = item["status"]
            if status in counts:
                counts[status] += 1
            else:
                counts["pending"] += 1
        return {
            "ok": True,
            "state": job["state"],
            "items": items,
            "counts": counts,
            "current": job.get("current"),
            "percent": CURRENT_PROGRESS.get("percent") or "",
        }


class WebHandler(BaseHTTPRequestHandler):
    server_version = "Downloadipy"
    protocol_version = "HTTP/1.1"

    def log_message(self, fmt, *args):
        return

    def _send(self, status, payload, content_type):
        data = payload if isinstance(payload, bytes) else payload.encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", content_type)
        self.send_header("Content-Length", str(len(data)))
        self.send_header("Cache-Control", "no-store")
        self.end_headers()
        self.wfile.write(data)

    def _json(self, status, payload):
        self._send(status, json.dumps(payload), "application/json; charset=utf-8")

    def _payload(self):
        try:
            size = int(self.headers.get("Content-Length") or 0)
        except (TypeError, ValueError):
            size = 0
        raw = self.rfile.read(size) if size else b""
        try:
            data = json.loads(raw.decode("utf-8") or "{}")
        except ValueError:
            return {}
        return data if isinstance(data, dict) else {}

    def do_GET(self):
        parts = urlsplit(self.path)
        if parts.path in ("/", "/index.html"):
            try:
                with open(template_path(), "r", encoding="utf-8") as handle:
                    page = handle.read()
            except OSError:
                self._send(500, "webui.html is missing next to Downloadipy.",
                           "text/plain; charset=utf-8")
                return
            self._send(200, page, "text/html; charset=utf-8")
            return
        if parts.path == "/api/job":
            job_id = (parse_qs(parts.query).get("id") or [""])[0]
            self._json(200, job_status(job_id))
            return
        self._json(404, {"ok": False, "error": "not found"})

    def do_POST(self):
        parts = urlsplit(self.path)
        if parts.path == "/api/playlist":
            self._load_playlist()
            return
        if parts.path == "/api/download":
            self._start_download()
            return
        self._json(404, {"ok": False, "error": "not found"})

    def _load_playlist(self):
        url = str(self._payload().get("url") or "").strip()
        try:
            tracks = playlist_tracks(url)
        except ValueError as exc:
            self._json(400, {"ok": False, "error": str(exc)})
            return
        except Exception as exc:
            self._json(400, {"ok": False,
                             "error": "Could not read that playlist: " + str(exc)})
            return

        with _STATE_LOCK:
            _STATE["tracks"] = tracks
            _STATE["job"] = None

        self._json(200, {
            "ok": True,
            "folder": SAVE_FOLDER["path"],
            "tracks": [
                {
                    "id": track["id"],
                    "artist": track["artist"],
                    "title": track["title"],
                    "length": _mmss(track["duration"]) if track["duration"] else "",
                }
                for track in tracks
            ],
        })

    def _start_download(self):
        wanted = set()
        for value in self._payload().get("ids") or []:
            try:
                wanted.add(int(value))
            except (TypeError, ValueError):
                continue

        busy = False
        with _STATE_LOCK:
            job = _STATE.get("job")
            if job and job["state"] == "running":
                busy = True
            else:
                tracks = [t for t in _STATE["tracks"] if t["id"] in wanted]
                if tracks:
                    job = {
                        "id": uuid.uuid4().hex,
                        "state": "running",
                        "items": {t["id"]: {"status": "queued", "message": ""} for t in tracks},
                        "order": [t["id"] for t in tracks],
                        "current": None,
                    }
                    _STATE["job"] = job

        if busy:
            self._json(409, {"ok": False, "error": "A download is already running."})
            return
        if not tracks:
            self._json(400, {"ok": False, "error": "Tick at least one track first."})
            return

        threading.Thread(
            target=run_job, args=(job, tracks, SAVE_FOLDER["path"]), daemon=True
        ).start()
        self._json(200, {"ok": True, "job": job["id"], "total": len(tracks)})


def web_main(args):
    port = WEB_PORT
    folder = DEFAULT_FOLDER

    index = 0
    while index < len(args):
        arg = args[index]
        if arg in ("--port", "-p") and index + 1 < len(args):
            try:
                port = int(args[index + 1])
            except ValueError:
                print(c("--port needs a number, for example --port 8080", RED))
                sys.exit(1)
            index += 2
        elif arg in ("--folder", "-f") and index + 1 < len(args):
            folder = os.path.abspath(args[index + 1])
            index += 2
        else:
            print(c(f"Unknown option for --web: {arg}", RED))
            print(c("Usage: downloadipy --web [--port 8000] [--folder PATH]", DIM))
            sys.exit(1)

    SAVE_FOLDER["path"] = folder
    os.makedirs(folder, exist_ok=True)

    try:
        server = ThreadingHTTPServer(("0.0.0.0", port), WebHandler)
    except OSError as exc:
        print(c(f"Could not listen on port {port}: {exc}", RED))
        print(c("Try another port: downloadipy --web --port 8080", DIM))
        sys.exit(1)

    print(c(BOLD + "Downloadipy" + RESET, CYAN))
    print(c("-" * 50, DIM))
    print(c("Web page is running.", GREEN))
    print()
    print("  On this computer:  " + c(f"http://127.0.0.1:{port}", BOLD))
    print("  On your phone:     " + c(f"http://{lan_ip()}:{port}", BOLD))
    print()
    print(c("Open that address in the phone's browser, on the same Wi-Fi.", DIM))
    print(c(f"Saving files to: {folder}", DIM))
    print(c("Anyone on this network can open the page while it runs.", DIM))
    print(c("Press Ctrl-C to stop.", DIM))
    print()

    try:
        server.serve_forever()
    except KeyboardInterrupt:
        print()
        print(c("Stopped.", YELLOW))
    finally:
        server.server_close()


if __name__ == "__main__":
    try:
        if sys.argv[1:2] in (["--web"], ["--serve"]):
            web_main(sys.argv[2:])
        else:
            main()
    except KeyboardInterrupt:
        print("\n" + c("Interrupted by user.", YELLOW))
        sys.exit(130)
    finally:
        pause_before_exit()
