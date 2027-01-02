"""Android's own paths for the apps: /data/data/<package>, /storage/emulated/0, /sdcard, /system/bin, the fonts
and the time zones.

An Android app may name them itself instead of asking for them: Termux's programs are built for
/data/data/com.termux, and every program for Android names its loader, /system/bin/linker64. The root folder of a
Flatpak's sandbox is a tmpfs of its own that the app may write to, so the paths can lead to where the files are. Qt reads its fonts from
/system/fonts and stops the app without that folder; the C library of ARM code reads the time zones from its own. Each
start of an app has its own sandbox (flatpak run), so they always belong to the one app that runs in it."""
import base64
import contextlib
import hashlib
import itertools
import os
import re
import shutil
import struct
import subprocess
import tempfile
import time
from pathlib import Path

from .dexopt import FLATPAK_INFO, runtime_key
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

# Android's dumpsys: an app may list the services and is refused what they report
DUMPSYS = """#!/bin/sh
if [ "$1" = -l ]; then
	echo "Currently running services:"
	for name in activity alarm audio batterystats connectivity display input_method notification package power window; do echo "  $name"; done
	exit
fi
echo "Permission Denial: can't dump $1 due to missing android.permission.DUMP permission"
"""


NETWORK_PROGRAMS = ("ip", "ifconfig", "ping", "ping6")
NETTOOLS = Path(__file__).with_name("nettools.py")

# The fonts that apps know by name, fontconfig's pattern for what this system has in their place, and their
# language and script in Android's list of fonts, where they stand in for signs that the font of a text lacks
FONTS = {
    "DroidSans.ttf": ("Roboto:regular", None),
    "DroidSans-Bold.ttf": ("Roboto:bold", None),
    "DroidSansMono.ttf": ("monospace:regular", None),
    "NotoSerif-Regular.ttf": ("serif:regular", None),
    "NotoSerif-Bold.ttf": ("serif:bold", None),
    "NotoSerif-Italic.ttf": ("serif:italic", None),
    "NotoSans-Regular.ttf": ("sans:regular", ""),
    "NotoSansArabic-Regular.ttf": ("sans:regular:lang=ar", "und-Arab"),
    "NotoSansHebrew-Regular.ttf": ("sans:regular:lang=he", "und-Hebr"),
    "NotoSansThai-Regular.ttf": ("sans:regular:lang=th", "und-Thai"),
    "NotoSansArmenian-Regular.ttf": ("sans:regular:lang=hy", "und-Armn"),
    "NotoSansGeorgian-Regular.ttf": ("sans:regular:lang=ka", "und-Geor"),
    "NotoSansEthiopic-Regular.ttf": ("sans:regular:lang=am", "und-Ethi"),
    "NotoSansDevanagari-Regular.ttf": ("sans:regular:lang=hi", "und-Deva"),
    "NotoSansBengali-Regular.ttf": ("sans:regular:lang=bn", "und-Beng"),
    "NotoSansTamil-Regular.ttf": ("sans:regular:lang=ta", "und-Taml"),
    "NotoSansTelugu-Regular.ttf": ("sans:regular:lang=te", "und-Telu"),
    "NotoSansKhmer-Regular.ttf": ("sans:regular:lang=km", "und-Khmr"),
    "NotoSansCJK-Regular.ttc": ("sans:regular:lang=zh-cn", "zh-Hans"),
    "NotoSansSC-Regular.otf": ("sans:regular:lang=zh-cn", "zh-Hans"),
    "NotoSansTC-Regular.otf": ("sans:regular:lang=zh-tw", "zh-Hant"),
    "NotoSansJP-Regular.otf": ("sans:regular:lang=ja", "ja"),
    "NotoSansKR-Regular.otf": ("sans:regular:lang=ko", "ko"),
    "NotoSansSymbols-Regular-Subsetted.ttf": ("sans:regular:charset=2605 266b", "und-Zsym"),
    "NotoColorEmoji.ttf": ("emoji", "und-Zsye"),
    "NotoSansSymbols-Regular-Subsetted2.ttf": ("sans:regular:charset=2939", "und-Zsym"),    # arrows of games
    "NotoSansSymbols-Regular-Subsetted3.ttf": ("Noto Sans Symbols,sans:regular:charset=24d8 2460", "und-Zsym"),    # signs in circles
}
# The fonts whose family name is asked for as well, not only the file's
NAMED = {"DroidSansMono.ttf": "Droid Sans Mono"}
# Other names for the families, as in Android's fonts.xml (frameworks/base/data/fonts/fonts.xml)
ALIASES = (("sans-serif-thin", 100), ("sans-serif-light", 300), ("sans-serif-medium", 500), ("sans-serif-black", 900),
           ("arial", 0), ("helvetica", 0), ("tahoma", 0), ("verdana", 0), ("sans-serif-condensed", 0))
TZDATA = ("apex/com.android.tzdata/etc/tz/tzdata", "system/usr/share/zoneinfo/tzdata")
CERTIFICATES = ("system/etc/security/cacerts", "apex/com.android.conscrypt/cacerts")


def _link(link: Path, target: Path | str) -> None:
    if link.is_symlink() and os.readlink(link) == str(target):
        return
    link.unlink(missing_ok=True)
    link.parent.mkdir(parents=True, exist_ok=True)
    link.symlink_to(target)


def _time_zones(zoneinfo: Path, root: Path) -> None:
    """The system's time zones, in the one file that Android's C library has them in (bionic/libc/tzcode/bionic.cpp):
    a header, an index of names, places and lengths, then the TZif files. ART reads it as well (ZoneInfoDB.java): only
    with the names in order and something behind the zones, where Android 13 and older have a list of countries."""
    file = root / TZDATA[0]
    if file.exists():
        return
    zones: dict[bytes, bytes] = {}
    for folder, folders, files in os.walk(zoneinfo):
        folders[:] = {*folders} - {"posix", "right"}
        for file_name in files:
            path = Path(folder, file_name)
            name = path.relative_to(zoneinfo).as_posix().encode()
            zone = path.read_bytes() if len(name) < 40 else b""
            if zone.startswith(b"TZif"):
                zones[name] = zone
    index, data = b"", b""
    for name, zone in sorted(zones.items()):
        index += struct.pack(">40s3I", name, len(data), len(zone), 0)
        data += zone
    start = 24
    header = struct.pack(">12s3I", b"tzdata2025a", start, start + len(index), start + len(index) + len(data))
    file.parent.mkdir(parents=True, exist_ok=True)
    file.write_bytes(header + index + data + b"#\n")
    _link(root / TZDATA[1], os.path.relpath(file, (root / TZDATA[1]).parent))


def _renamed(font: Path, family: str) -> bytes:
    """A TrueType font under another family name (Emacs looks for the name inside the files), b"" if it is another kind
    of font. OpenType spec, "Organization of an OpenType Font" and "name"."""
    data = font.read_bytes()
    count = int.from_bytes(data[4:6], "big")
    tables = {data[at:at + 4]: struct.unpack(">2I", data[at + 8:at + 16]) for at in range(12, 12 + 16 * count, 16)}
    if data[:4] != b"\0\1\0\0" or b"glyf" not in tables:
        return b""
    contents = {tag: data[start:start + length] for tag, (start, length) in tables.items() if tag != b"DSIG"}
    records, strings = b"", b""
    for number, text in ((1, family), (2, "Regular"), (4, family), (6, family.replace(" ", ""))):
        value = text.encode("utf-16-be")
        records += struct.pack(">6H", 3, 1, 0x409, number, len(value), len(strings))
        strings += value
    contents[b"name"] = struct.pack(">3H", 0, 4, 6 + len(records)) + records + strings

    def checksum(part: bytes) -> int:
        part += b"\0" * (-len(part) % 4)
        return sum(struct.unpack(f">{len(part) // 4}I", part)) & 0xffffffff

    contents[b"head"] = contents[b"head"][:8] + bytes(4) + contents[b"head"][12:]        # its sum over the whole file
    power = len(contents).bit_length() - 1
    header = data[:4] + struct.pack(">4H", len(contents), 16 << power, power, 16 * (len(contents) - (1 << power)))
    start, body = 12 + 16 * len(contents), b""
    for tag, content in sorted(contents.items()):
        if tag == b"head":
            at = start + len(body) + 8
        header += tag + struct.pack(">3I", checksum(content), start + len(body), len(content))
        body += content + b"\0" * (-len(content) % 4)
    whole = bytearray(header + body)
    whole[at:at + 4] = struct.pack(">I", (0xb1b0afba - checksum(bytes(whole))) & 0xffffffff)
    return bytes(whole)


def _fonts(paths: Paths, system: Path) -> None:
    """/system/fonts and the list of its fonts, /system/etc/fonts.xml, which Flutter's apps read."""
    folder = system / "fonts"
    if folder.is_dir():
        return
    folder.mkdir(parents=True)
    # All at once: one after the other they would hold up the start of the app
    asked = {name: subprocess.Popen(["fc-match", "--format=%{file}\n%{index}", pattern], stdout=subprocess.PIPE,
                                    stderr=subprocess.DEVNULL, text=True) for name, (pattern, _) in FONTS.items()}
    found = {}
    for name, process in asked.items():
        file, _, index = process.communicate()[0].partition("\n")
        # A collection of fonts only if it is one: games ask for the font of a language by its number in there
        if file and (not name.endswith(".ttc") or file.endswith((".ttc", ".otc"))):
            if not (own := name in NAMED and _renamed(Path(file), NAMED[name])):
                (folder / name).symlink_to(file)
            else:
                (folder / name).write_bytes(own)
            found[name] = file, int(index or 0) & 0xffff      # above it: a variable font's named instance
    roboto = paths.prefix / "share/atl/fonts/Roboto-Regular.ttf"
    if roboto.is_file():
        (folder / roboto.name).symlink_to(roboto)

    def font(name: str, weight: int = 400, style: str = "normal", axes: str = "") -> str:
        index = found.get(name, ("", 0))[1]
        return f'<font weight="{weight}" style="{style}"' + (f' index="{index}"' if index else "") + f">{name}{axes}</font>"

    if roboto.is_file():                                      # one variable font for all weights
        sans = [font(roboto.name, weight, axes=f'<axis tag="wght" stylevalue="{weight}"/>')
                for weight in range(100, 1000, 100)]
    else:
        sans = [font("DroidSans.ttf"), font("DroidSans-Bold.ttf", 700)]
    lines = ['<?xml version="1.0" encoding="utf-8"?>', '<familyset version="23">',
             '<family name="sans-serif">', *sans, "</family>"]
    lines += [f'<alias name="{name}" to="sans-serif"' + (f' weight="{weight}"' if weight else "") + "/>"
              for name, weight in ALIASES]
    lines += ['<family name="serif">', font("NotoSerif-Regular.ttf"), font("NotoSerif-Bold.ttf", 700),
              font("NotoSerif-Italic.ttf", style="italic"), "</family>",
              '<family name="monospace">', font("DroidSansMono.ttf"), "</family>"]
    seen = set()
    for name, (_, language) in FONTS.items():
        if language is not None and name in found and (language, *found[name]) not in seen:
            seen.add((language, *found[name]))    # Godot looks only at the fonts of a sign's script
            lines += [f'<family lang="{language}">' if language else "<family>", font(name), "</family>"]
    lines.append("</familyset>\n")
    listing = system / "etc/fonts.xml"
    listing.parent.mkdir(parents=True, exist_ok=True)
    listing.write_text("\n".join(lines), encoding="utf-8")


def _der(data: bytes, start: int) -> tuple[int, int]:
    """Where the content of the DER element at `start` begins and ends."""
    length, at = data[start + 1], start + 2
    if length >= 0x80:
        size = length & 0x7f
        length, at = int.from_bytes(data[at:at + size], "big"), at + size
    return at, at + length


def _subject(certificate: bytes) -> bytes:
    """The subject's name of an X.509 certificate, as it is in there."""
    at = _der(certificate, _der(certificate, 0)[0])[0]        # Certificate, TBSCertificate
    if certificate[at] == 0xa0:                               # the version, which old ones lack
        at = _der(certificate, at)[1]
    for _ in ("serial number", "signature", "issuer", "validity"):
        at = _der(certificate, at)[1]
    return certificate[at:_der(certificate, at)[1]]


def _certificates(bundle: Path, root: Path) -> None:
    """/system/etc/security/cacerts, where Dart and others look for the authorities that they trust: a file for each,
    named by the start of the MD5 sum of its subject (OpenSSL's X509_NAME_hash_old())."""
    folder = root / CERTIFICATES[0]
    if folder.is_dir():
        return
    folder.mkdir(parents=True)
    for pem in re.findall("-----BEGIN CERTIFICATE-----.+?-----END CERTIFICATE-----", bundle.read_text(), re.DOTALL):
        subject = _subject(base64.b64decode("".join(pem.splitlines()[1:-1])))
        name = hashlib.md5(subject, usedforsecurity=False).digest()[3::-1].hex()
        number = next(i for i in itertools.count() if not (folder / f"{name}.{i}").exists())
        (folder / f"{name}.{number}").write_text(pem + "\n")
    _link(root / CERTIFICATES[1], os.path.relpath(folder, (root / CERTIFICATES[1]).parent))


def _programs(paths: Paths, sdk: int, programs: Path) -> None:
    """Android's programs (toybox): those of the runtime have the same names."""
    programs.mkdir(parents=True)
    for name in os.listdir("/usr/bin"):
        os.symlink(f"/usr/bin/{name}", f"{programs}/{name}")
    loader = paths.prefix / "libexec/bionic/linker64"
    if loader.is_file():
        (programs / "linker64").symlink_to(loader)
    getprop = programs / "getprop"
    getprop.unlink(missing_ok=True)
    release = sdk - 20 if sdk >= 33 else 12 if sdk >= 31 else sdk - 19 if sdk >= 28 else 8
    getprop.write_text(GETPROP.replace("{sdk}", str(sdk)).replace("{release}", str(release)), encoding="utf-8")
    getprop.chmod(0o755)
    (programs / "dumpsys").write_text(DUMPSYS, encoding="utf-8")
    (programs / "dumpsys").chmod(0o755)
    for name in NETWORK_PROGRAMS:
        if not (programs / name).is_symlink():            # the runtime has none
            (programs / name).write_text(f'#!/bin/sh\nexec /usr/bin/python3 -I "{NETTOOLS}" {name} "$@"\n',
                                         encoding="utf-8")
            (programs / name).chmod(0o755)


FONT_FOLDERS = ("/usr/share/fonts", "/usr/local/share/fonts", "/run/host/fonts", "/run/host/local-fonts",
                "/run/host/user-fonts")
KEEP_S = 30 * 24 * 3600


def _state(paths: Paths, sdk: int) -> str:
    """Changes when the files below /system would: with the build, the runtime, the Android version, the fonts of the
    computer (a folder's time changes with what is in it) and its certificates."""
    parts = [runtime_key(paths), str(sdk)]
    with contextlib.suppress(OSError, UnicodeError):
        parts += re.findall(r"(?m)^runtime-commit=.*", FLATPAK_INFO.read_text(encoding="utf-8"))
    with contextlib.suppress(OSError):
        parts.append(str(os.stat("/etc/ssl/certs/ca-certificates.crt").st_mtime_ns))
    for top in FONT_FOLDERS:
        parts += [f"{folder} {os.stat(folder).st_mtime_ns}" for folder, _folders, _files in os.walk(top)]
    return hashlib.sha256("\n".join(parts).encode()).hexdigest()[:24]


def _android(paths: Paths, sdk: int) -> Path:
    """The folders system/ and apex/, which are the same for all apps. Making them takes a quarter of a second, much
    longer on a slow computer, so they are kept."""
    folder = shared(paths)
    made = folder / _state(paths, sdk)
    if made.is_dir():
        os.utime(made)
        return made
    folder.mkdir(parents=True, exist_ok=True)
    for old in folder.iterdir():
        if time.time() - old.stat().st_mtime > KEEP_S:
            _remove(old)
    tmp = Path(tempfile.mkdtemp(dir=folder))
    tmp.chmod(0o755)
    _time_zones(Path("/usr/share/zoneinfo"), tmp)
    _certificates(Path("/etc/ssl/certs/ca-certificates.crt"), tmp)
    _fonts(paths, tmp / "system")
    _programs(paths, sdk, tmp / "system/bin")
    # Not writable, as on Android: apps take a writable /system for a rooted device and warn or refuse
    for part, _folders, _files in os.walk(tmp):
        os.chmod(part, 0o555)
    try:
        tmp.rename(made)
    except OSError:                                       # another app was faster
        _remove(tmp)
    return made


def _remove(folder: Path) -> None:
    for part, _folders, _files in os.walk(folder):
        with contextlib.suppress(OSError):
            os.chmod(part, 0o755)                         # from the top, os.walk() opens the next ones after it
    shutil.rmtree(folder, ignore_errors=True)


def shared(paths: Paths) -> Path:
    return paths.cache_home / "apk-starter" / "android"


def prepare(paths: Paths, pkg: str, sdk: int, root: Path = Path("/")) -> None:
    """Best effort: an app that never uses the paths runs without them."""
    files = paths.data(pkg) / f"{pkg}.apk_"               # ATL's data folder of the app, its external storage too
    try:
        _link(root / "data/data" / pkg, files)
        _link(root / "data/user/0", root / "data/data")
        # Apps that one app starts share its root directory (a store, Google's services). The first one keeps these two, as
        # its open files are there; the others go by the long path (ATL: Environment.nameOfAppDataDirectory())
        for name in ("storage/emulated/0", "sdcard"):
            if not (root / name).is_symlink():
                _link(root / name, files)
        android = _android(paths, sdk)
        for name in ("system", "apex"):
            _link(root / name, android / name)
    except (OSError, ValueError, IndexError):
        pass
