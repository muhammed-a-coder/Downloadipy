"""Check the built APK really carries what it needs to run.

The Android app is Kotlin, but the downloading is done by yt-dlp, a Python
program that youtubedl-android packs into the APK at res/raw/ytdlp and runs on
the interpreter in libpython.so. A build that loses either one still compiles
and still signs, so the only way to know is to open the file and look.

Usage: python3 check_apk.py path/to/app-debug.apk
"""

import io
import sys
import zipfile


def fail(message: str) -> None:
    print("FAIL: " + message)
    raise SystemExit(1)


def main() -> None:
    if len(sys.argv) != 2:
        fail("usage: check_apk.py path/to/app-debug.apk")
    path = sys.argv[1]

    with open(path, "rb") as handle:
        if handle.read(2) != b"PK":
            fail(path + " is not a zip: no PK header")

    apk = zipfile.ZipFile(path)
    names = apk.namelist()
    print("entries:", len(names))

    for needed in ("AndroidManifest.xml", "classes.dex", "res/raw/ytdlp"):
        if needed not in names:
            fail(needed + " is missing: the app would ship an interpreter with no yt-dlp to run")

    payload = apk.read("res/raw/ytdlp")
    try:
        # yt-dlp is packed as a zipapp, so the file can start with a shebang
        # line before the zip itself; read it as a zip, not by its first bytes.
        inner = zipfile.ZipFile(io.BytesIO(payload))
    except zipfile.BadZipFile:
        fail("res/raw/ytdlp is not a readable zip")
    entries = inner.namelist()
    version_file = next((name for name in entries if name.endswith("yt_dlp/version.py")), None)
    if version_file is None:
        fail("the bundled yt-dlp zip has no yt_dlp/version.py")
    text = inner.read(version_file).decode("utf-8", "replace")
    line = next((row.strip() for row in text.splitlines() if "__version__" in row), "unknown")
    print("bundled yt-dlp:", line, "(" + str(len(entries)) + " files)")

    if not any(name.startswith("yt_dlp_ejs/") for name in entries):
        fail("yt_dlp_ejs is missing: yt-dlp cannot solve YouTube's JavaScript challenge without it")

    abis = sorted({name.split("/")[1] for name in names if name.startswith("lib/")})
    print("ABIs:", ", ".join(abis))
    for abi in ("arm64-v8a", "armeabi-v7a"):
        for library in ("libpython.so", "libffmpeg.so", "libqjs.so"):
            wanted = "lib/" + abi + "/" + library
            if wanted not in names:
                fail(wanted + " is missing")

    print("APK contents check passed")


if __name__ == "__main__":
    main()
