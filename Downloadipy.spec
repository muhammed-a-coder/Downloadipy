# -*- mode: python ; coding: utf-8 -*-
"""PyInstaller build: one self-contained Downloadipy.exe.

One file, console subsystem, so double-clicking the exe opens a console window
and nothing else has to be installed on the machine. FFmpeg, ffprobe and the
QuickJS runtime that yt-dlp uses to solve YouTube's JavaScript challenges are
packed inside the exe under bin/ and unpacked next to the app at runtime;
downloadipy.py points yt-dlp at that folder when it is running frozen.

The three binaries are expected in ./ffmpeg. The build workflow downloads them.
"""

import os

from PyInstaller.utils.hooks import collect_all

HERE = os.path.abspath(SPECPATH)
BUNDLED = os.path.join(HERE, "ffmpeg")
BINARY_NAMES = ("ffmpeg.exe", "ffprobe.exe", "qjs.exe")

datas = []
binaries = []
hiddenimports = []

# yt-dlp loads extractors lazily and needs its EJS challenge scripts, so pull
# both packages in whole rather than trusting static analysis to find them.
for package in ("yt_dlp", "yt_dlp_ejs"):
    pkg_datas, pkg_binaries, pkg_hiddenimports = collect_all(package)
    datas += pkg_datas
    binaries += pkg_binaries
    hiddenimports += pkg_hiddenimports

for name in BINARY_NAMES:
    source = os.path.join(BUNDLED, name)
    if not os.path.isfile(source):
        raise SystemExit(
            "Missing " + source + " - the build workflow downloads it, "
            "see .github/workflows/build.yml"
        )
    binaries.append((source, "bin"))

# the phone page served by `Downloadipy.exe --web`
web_page = os.path.join(HERE, "webui.html")
if not os.path.isfile(web_page):
    raise SystemExit("Missing " + web_page)
datas.append((web_page, "."))

a = Analysis(
    ["downloadipy.py"],
    pathex=[HERE],
    binaries=binaries,
    datas=datas,
    hiddenimports=hiddenimports,
    hookspath=[],
    runtime_hooks=[],
    excludes=["tkinter", "pydoc_data"],
    noarchive=False,
)

pyz = PYZ(a.pure)

exe = EXE(
    pyz,
    a.scripts,
    a.binaries,
    a.datas,
    [],
    name="Downloadipy",
    debug=False,
    bootloader_ignore_signals=False,
    strip=False,
    upx=False,
    console=True,
    disable_windowed_traceback=False,
    argv_emulation=False,
    target_arch=None,
    codesign_identity=None,
    entitlements_file=None,
)
