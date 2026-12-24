"""Android's own paths for the apps: /data/data/<package>, /storage/emulated/0, /sdcard, /system/bin, the fonts
and the time zones.

An Android app may name them itself instead of asking for them: Termux's programs are built for
/data/data/com.termux, and every program for Android names its loader, /system/bin/linker64. The root folder of a
Flatpak's sandbox is a tmpfs of its own that the app may write to, so the paths can lead to where the files are. Qt reads its fonts from
/system/fonts and stops the app without that folder; the C library of ARM code reads the time zones from its own. Each
start of an app has its own sandbox (flatpak run), so they always belong to the one app that runs in it."""
import os
import struct
import subprocess
from pathlib import Path

from .paths import Paths

GETPROP = """#!/bin/sh
# Android's getprop: the properties that scripts ask for
if [ $# = 0 ]; then
	for name in ro.build.version.release ro.build.version.sdk ro.product.cpu.abi; do echo "[$name]: [$("$0" $name)]"; done
	exit
fi
case $1 in
	ro.build.version.release) echo {release} ;;
	ro.build.version.sdk) echo {sdk} ;;
	ro.product.cpu.abi) case $(uname -m) in aarch64) echo arm64-v8a ;; *) uname -m ;; esac ;;
	*) echo "$2" ;;
esac
"""


# The fonts that apps know by name, and fontconfig's pattern for what this system has in their place
FONTS = {
    "DroidSans.ttf": "Roboto:regular",
    "DroidSans-Bold.ttf": "Roboto:bold",
    "DroidSansMono.ttf": "monospace:regular",
    "NotoSerif-Regular.ttf": "serif:regular",
    "NotoSerif-Bold.ttf": "serif:bold",
    "NotoSerif-Italic.ttf": "serif:italic",
    "NotoSansCJK-Regular.ttc": "sans:regular:lang=zh-cn",
    "NotoSansArabic-Regular.ttf": "sans:regular:lang=ar",
    "NotoSansHebrew-Regular.ttf": "sans:regular:lang=he",
    "NotoSansDevanagari-Regular.ttf": "sans:regular:lang=hi",
    "NotoSansThai-Regular.ttf": "sans:regular:lang=th",
    "NotoColorEmoji.ttf": "emoji",
}
TZDATA = ("apex/com.android.tzdata/etc/tz/tzdata", "system/usr/share/zoneinfo/tzdata")


def _link(link: Path, target: Path | str) -> None:
    if link.is_symlink() and os.readlink(link) == str(target):
        return
    link.unlink(missing_ok=True)
    link.parent.mkdir(parents=True, exist_ok=True)
    link.symlink_to(target)


def _time_zones(zoneinfo: Path, root: Path) -> None:
    """The system's time zones, in the one file that Android's C library has them in (bionic/libc/tzcode/bionic.cpp):
    a header, an index of names, places and lengths, then the TZif files."""
    file = root / TZDATA[0]
    if file.exists():
        return
    index, data = b"", b""
    for folder, folders, files in os.walk(zoneinfo):
        folders[:] = sorted({*folders} - {"posix", "right"})
        for file_name in files:
            path = Path(folder, file_name)
            name = path.relative_to(zoneinfo).as_posix().encode()
            zone = path.read_bytes() if len(name) < 40 else b""
            if zone.startswith(b"TZif"):
                index += struct.pack(">40s3I", name, len(data), len(zone), 0)
                data += zone
    start = 24
    header = struct.pack(">12s3I", b"tzdata2025a", start, start + len(index), start + len(index) + len(data))
    file.parent.mkdir(parents=True, exist_ok=True)
    file.write_bytes(header + index + data)
    _link(root / TZDATA[1], file)


def _fonts(paths: Paths, folder: Path) -> None:
    if folder.is_dir():
        return
    folder.mkdir(parents=True)
    roboto = paths.prefix / "share/atl/fonts/Roboto-Regular.ttf"
    if roboto.is_file():
        (folder / roboto.name).symlink_to(roboto)
    # All at once: one after the other they would hold up the start of the app
    asked = {name: subprocess.Popen(["fc-match", "--format=%{file}", pattern], stdout=subprocess.PIPE,
                                    stderr=subprocess.DEVNULL, text=True) for name, pattern in FONTS.items()}
    for name, process in asked.items():
        file = process.communicate()[0]
        if file:
            (folder / name).symlink_to(file)


def prepare(paths: Paths, pkg: str, sdk: int, root: Path = Path("/")) -> None:
    """Best effort: an app that never uses the paths runs without them."""
    files = paths.data(pkg) / f"{pkg}.apk_"               # ATL's data folder of the app, its external storage too
    try:
        _link(root / "data/data" / pkg, files)
        _link(root / "data/user/0", root / "data/data")
        _link(root / "storage/emulated/0", files)
        _link(root / "sdcard", files)
        _time_zones(Path("/usr/share/zoneinfo"), root)
        _fonts(paths, root / "system/fonts")
        programs = root / "system/bin"
        if programs.is_dir():
            return
        # Android's programs (toybox): those of the runtime have the same names
        programs.mkdir(parents=True)
        for name in os.listdir("/usr/bin"):
            (programs / name).symlink_to(f"/usr/bin/{name}")
        loader = paths.prefix / "libexec/bionic/linker64"
        if loader.is_file():
            (programs / "linker64").symlink_to(loader)
        getprop = programs / "getprop"
        getprop.unlink(missing_ok=True)
        release = sdk - 20 if sdk >= 33 else 12 if sdk >= 31 else sdk - 19 if sdk >= 28 else 8
        getprop.write_text(GETPROP.replace("{sdk}", str(sdk)).replace("{release}", str(release)), encoding="utf-8")
        getprop.chmod(0o755)
    except OSError:
        pass
