# 🎵 Downloadipy

A clone-and-download tool that turns **public Spotify playlists into local
MP3 files** — no Spotify Developer App, no API keys, no paid service.

You paste a public playlist link, pick a folder, and Downloadipy scrapes the
track list, finds each track on YouTube via `yt-dlp`, converts it to a clean
**192 kbps MP3**, and embeds the **real Spotify album cover** and **lyrics**
into every file. Everything runs locally on your machine.

---

## ⚡ Quick Start

Requires Python 3.11+ and **FFmpeg** on your PATH.

```bash
cd Downloadipy
pip install yt-dlp mutagen beautifulsoup4 requests
```

Install FFmpeg if you don't have it (one of these):

```bash
winget install ffmpeg          # Windows
brew install ffmpeg            # macOS
sudo apt install ffmpeg        # Debian/Ubuntu
```

Run it:

```bash
python downloadipy.py
python downloadipy.py "https://open.spotify.com/playlist/37i9dQZF1DXcBWIGoYBM5M"   # an example public playlist
```

### Windows: no Python, no FFmpeg

Grab `Downloadipy.exe` from the
[latest release](https://github.com/muhammed-a-coder/Downloadipy/releases/latest)
and double-click it. A console window opens and asks for the playlist URL and
the folder, exactly like running the script. FFmpeg and the JavaScript runtime
`yt-dlp` needs are packed inside the exe, so there is nothing else to install
and no folder to keep next to it.

---

### On your phone: the web page

The program can serve a small page on your own Wi-Fi, so you can pick tracks on
a phone and have the files written on the computer.

```bash
python downloadipy.py --web          # or: Downloadipy.exe --web
```

It prints two addresses:

```
  On this computer:  http://127.0.0.1:8000
  On your phone:     http://192.168.1.23:8000
```

Open the phone address in the phone's browser (same Wi-Fi), paste a public
playlist link, tick the tracks you want, press Download. Every row shows its own
result: Saved, NO MATCH with both lengths, or Failed with the reason. Files are
written to the folder shown at the top of the page; change it with `--folder`
and the port with `--port`.

The page is plain HTML served by the program itself: no account, no cloud, and
nothing is reachable from outside your network. Anyone on the same network can
open it while it runs, so stop it with Ctrl-C when you are done.

---

## 🧭 What It Does

1. **Prompts** for the Spotify playlist URL and validates it.
2. **Scrapes** the public playlist page server-rendered JSON and extracts
   every `(artist, title, track-uri)` — no API keys.
3. **Asks** for an output folder (Enter = the Downloadipy folder).
4. **Searches** YouTube for `"{artist} - {title} official audio"` via
   `yt-dlp` and downloads the best audio stream.
5. **Converts** it to a **192 kbps MP3** with FFmpeg.
6. **Embeds** ID3 tags, the **Spotify album cover**, and **lyrics**
   (plain + timed) into each MP3.
7. **Retries** any failed track automatically (up to 3 passes), then shows a
   clear summary of what was and wasn't saved.

---

## 🛠️ How It Works

Everything runs with **no API keys and no login**.

- **Spotify scraping** (built-in) — fetches `open.spotify.com/embed/playlist/<id>`,
  parses the embedded `__NEXT_DATA__` JSON for the full `trackList`, and falls
  back to the main playlist page / DOM rows if the layout ever changes.
  Public playlists only. Degrades with a clear message — never a crash.
- **Audio download** — `yt-dlp` searches YouTube for the track's official
  audio, downloads the best available stream, and `FFmpegExtractAudio`
  converts it to a 192 kbps MP3.
- **Album cover** — the real Spotify cover is pulled from Spotify's public
  oEmbed endpoint and embedded as an ID3 `APIC` frame; the YouTube thumbnail
  is kept as a fallback if Spotify returns nothing.
- **Lyrics** — fetched from the free **LRCLib** API (no key) with
  **Lyrics.ovh** as fallback, then embedded as `USLT` (plain) and `SYLT`
  (timed) frames so phone players can display them.
- **Resilience** — every network step has a hard timeout, retries with
  backoff (5+ tries), and up to 3 whole-run passes over failed tracks.
  One bad track never stops the rest.

### Not included: private, paid, or DRM content

Downloadipy only works on **public** playlists and only downloads audio that
YouTube itself offers. It does **not** log in to Spotify, does not touch
private/paid previews, and does not bypass YouTube DRM, paywalls, or
region locks. If a track errors, it is skipped and reported — never
force-fetched.

### Files produced per track

```
Artist-Track                  (example saved name: "Runaway.mp3")
  ├─ 192 kbps MP3
  ├─ ID3 title/artist tags
  ├─ Spotify album cover (APIC)
  └─ Lyrics: USLT + SYLT frames
```

---

## 🧠 Why Files Are Named Title-Only

Filenames use **only the track title** (e.g. `Runaway.mp3`), with a
`Title (2).mp3` suffix if a name is already taken. Artist and title remain
embedded inside the file's ID3 tags, so music apps still sort and display
them correctly — the folder just stays clean.

---

## ⚙️ Usage

```bash
python downloadipy.py                                            # interactive
python downloadipy.py "https://open.spotify.com/playlist/XXXX"   # skip URL prompt
```

After the URL prompt:

```
Paste the Spotify playlist URL: https://open.spotify.com/playlist/...
Enter download folder [Enter = default '...\Downloadipy']: D:\Music
```

Per-track progress looks like:

```
[1/11] Downloading AURORA - Runaway
      downloading 100.0% @ 391.61KiB/s (eta 00:00)
      Saved -> Runaway.mp3 (cover, lyrics)
```

### Input type support

| Input          | Used for                                          |
|----------------|---------------------------------------------------|
| Spotify URL    | Track/artist metadata (public playlists only)     |
| Download path  | Where the MP3s are saved (Enter = default folder) |

---

## 🔒 Responsible Use

Downloadipy downloads music for your **personal archive and offline
listening**. Keep it that way:

- Only download playlists you made, or that the owner shares publicly for
  this purpose.
- Don't redistribute the downloaded files, and respect the copyright and
  regional terms of the content and of the services involved.
- Prefer tracks you have rights to — this tool is a convenience copy-aid,
  not a content distribution pipeline.

---

## 📄 License

MIT. See [LICENSE](LICENSE).

Downloadipy orchestrates `yt-dlp`, which carries its own license and terms.
Use it in line with the upstream project's conditions.

---

## ⚠️ Disclaimer

Track matching is strict on purpose: a track is only downloaded when a
YouTube result is the same length as the Spotify track, so a playlist can end
up with a few `NO MATCH` lines instead of files. That is deliberate — a wrong
file is worse than a miss. Free/community-maintained scraping paths can also
break as sites change. Verify important downloads against the original track
before relying on them.

---

**Author:** [Muhammed Azzouz Ali](https://github.com/muhammed-a-coder)