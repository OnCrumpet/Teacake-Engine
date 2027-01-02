"""microG: GmsCore, GsfProxy and microG Companion, set up like Aurora Store: downloaded from the official microG F-Droid repository,
checked, installed (Spec 15).

The installed microG APKs sit in apps/ (as on Android, Play Services count as installed). As on a phone, one microG works
for all apps (ATL_SHARED_SERVICES): it has a process and an area of its own, is started when an app first needs it
(partners.py), and keeps the Google login away from the apps. Its data are those of «microG settings».

Without the starter's relay ATL loads Play Services into the app's own process instead, with the data folder
<ANDROID_APP_DATA_DIR>/<package>.apk_ (link_into). Parts that apps take from microG to run themselves, such as its maps,
use that folder in both cases."""
import hashlib
import json
import os
import re
import time
import urllib.error
from collections.abc import Callable, Mapping
from pathlib import Path
from xml.etree import ElementTree

from . import apksig
from .apkinfo import ApkInfo, read_apk_info
from .aurora import IncompleteDownload, _get
from .errors import StarterError
from .i18n import _
from .paths import Paths

GMS = "com.google.android.gms"
GSF = "com.google.android.gsf"
# microG Companion: microG's Play Store stand-in (licensing for Play apps, Play Integrity, installing for Aurora)
VENDING = "com.android.vending"
SERVICES = (GMS, GSF, VENDING)
INDEX = "https://microg.org/fdroid/repo/index-v1.json"
APK_URL = "https://microg.org/fdroid/repo/{apk}"
# GmsCore and Companion are signed (APK signature v2) by the NOGAPPS Project; checked 3.11.2026 for 0.3.17.252432
# (252432034), for Companion 22.11.2026 with 0.3.18.40226 (84022636).
SIGNER = "9bd06727e62796c0130eb6dab39b73157451582cbd138e86c468acc395d14165"
# GsfProxy 8 (2016, final) has only a v1 signature: its file checksum is pinned instead (same signer, per the index)
PINNED_SHA256 = {GSF: "86891b174301f06a1c84187b545a0a2a57044c6b768f3e84e865908743349692"}
MAX_SIZE = {GMS: 200 << 20, GSF: 1 << 20, VENDING: 32 << 20}
SIGNED = (GMS, VENDING)
APK_NAME = re.compile(r"[A-Za-z0-9._-]+\.apk")


def installed(paths: Paths) -> bool:
    """microG is set up: GmsCore as an app (list, menu entry), GsfProxy and Companion in apps/."""
    return paths.meta(GMS).is_file() and paths.apk(GSF).is_file() and paths.apk(VENDING).is_file()


def _entry(index: bytes, pkg: str) -> dict:
    try:
        versions = json.loads(index)["packages"][pkg]
        best = max(versions, key=lambda v: v["versionCode"])
        name, digest, code = best["apkName"], best["hash"], best["versionCode"]
        ok = best.get("hashType") == "sha256" and APK_NAME.fullmatch(name) and re.fullmatch(r"[0-9a-f]{64}", digest)
        if not ok or not isinstance(code, int):
            raise ValueError
    except (ValueError, KeyError, TypeError):
        raise StarterError(_("the microG repository lists no usable version of {package}").format(package=pkg)) \
            from None
    return {"apk": name, "sha256": digest, "code": code}


INDEX_TRIES = 3


def _index(fetch: Callable[[str, int, Callable[[bytes], None]], None]) -> bytes:
    """The repository index, complete: a cut-off download (connection closed early, or JSON that does not parse) is
    fetched again, up to INDEX_TRIES times, and then reported as incomplete, not as a missing version."""
    for attempt in range(INDEX_TRIES):
        index = bytearray()
        try:
            fetch(INDEX, 8 << 20, index.extend)
            json.loads(index)
            return bytes(index)
        except (IncompleteDownload, ValueError):    # ValueError: JSON cut off (UnicodeDecodeError is one too)
            if attempt + 1 < INDEX_TRIES:
                time.sleep(attempt + 1)
    raise StarterError(_("the microG repository index was downloaded incompletely {tries} times; "
                         "check the connection and try again").format(tries=INDEX_TRIES))


def download(pkg: str, dest: Path, fetch: Callable[[str, int, Callable[[bytes], None]], None] | None = None,
             signer: str = SIGNER) -> ApkInfo:
    """The newest APK of `pkg` from the microG repository into dest, checked: SHA-256 of the file (from the index,
    and pinned for GsfProxy), for GmsCore and Companion also the v2 signature by the NOGAPPS certificate, package name and version."""
    fetch = fetch or _get
    try:
        entry = _entry(_index(fetch), pkg)
        digest = hashlib.sha256()

        def sink(chunk: bytes) -> None:
            digest.update(chunk)
            f.write(chunk)
        with open(dest, "wb") as f:
            fetch(APK_URL.format(apk=entry["apk"]), MAX_SIZE[pkg], sink)
    except (urllib.error.URLError, TimeoutError, ConnectionError) as e:
        raise StarterError(_("cannot download microG from the microG repository: {reason}").format(
            reason=getattr(e, "reason", e))) from None
    if digest.hexdigest() != entry["sha256"] or digest.hexdigest() != PINNED_SHA256.get(pkg, entry["sha256"]):
        raise StarterError(_("the downloaded {package} does not match its checksum; it was not installed").format(
            package=pkg))
    if pkg in SIGNED:
        found = apksig.verify(dest).cert_sha256
        if found != signer:
            raise StarterError(_("the downloaded microG is not signed by the NOGAPPS Project (certificate {found}); "
                                 "it was not installed").format(found=found))
    info = read_apk_info(dest)
    if info.package != pkg or info.version_code != entry["code"]:
        raise StarterError(_("the downloaded file is not {package} {code}").format(package=pkg, code=entry["code"]))
    return info


def setup(paths: Paths, env: Mapping[str, str], lang: str | None, report: Callable[[str], None],
          warn: Callable[[str], None],
          fetch: Callable[[str, int, Callable[[bytes], None]], None] | None = None, companion: bool = True) -> ApkInfo:
    """Download and install what is missing: GmsCore as «microG settings» (list and menu entry), GsfProxy and
    Companion into apps/ only (Companion's own launcher activity is disabled; its settings are in «microG settings»).
    `companion`: False where Google's Play Store comes in its place. Returns GmsCore's app."""
    from .cli import install_files, parts_dir
    info = None
    with parts_dir(paths) as tmp:
        parts = (GSF, VENDING) if companion else (GSF,)
        if not paths.meta(GMS).is_file() or not all(paths.apk(pkg).is_file() for pkg in parts):
            report(_("Downloading microG…"))
        # GsfProxy and Companion first: installing GmsCore fails at its menu entry when the launcher portal is
        # missing or refused
        for pkg in parts:
            if not paths.apk(pkg).is_file():
                apk = Path(tmp) / f"{pkg}.apk"
                download(pkg, apk, fetch)
                paths.apps_dir().mkdir(parents=True, exist_ok=True)
                part = paths.apk(pkg).with_name(f"{pkg}.apk.{os.getpid()}.tmp")
                part.write_bytes(apk.read_bytes())
                os.replace(part, paths.apk(pkg))    # a dangling link from an older build is replaced, not followed
        if not paths.meta(GMS).is_file():
            apk = Path(tmp) / f"{GMS}.apk"
            download(GMS, apk, fetch)
            info = install_files(paths, [apk], lang, env, report, warn, label=_("microG settings"))
    return info or read_apk_info(paths.apk(GMS), lang)


def _symlink(link: Path, target: Path) -> None:
    if link.is_symlink() and link.readlink() == target:
        return
    if link.is_symlink():
        link.unlink()
    elif link.exists():
        return                  # a real file or folder: leave it alone
    link.symlink_to(target)


# microG's settings that are no choice of the user but belong to one device (here: one app)
OWN_SETTINGS = re.compile(r"device_profile_serial|gcm_last_persistent_id|gcm_learnt_\w+|vending_play_integrity_apps")
SETTINGS = f"shared_prefs/{GMS}_preferences.xml"
LOCATION_SETTINGS = "shared_prefs/unified_nlp.xml"


def _settings(file: Path) -> list[ElementTree.Element]:
    try:
        root = ElementTree.parse(file).getroot()
    except (OSError, ElementTree.ParseError):
        return []
    return [e for e in root if e.get("name")]


def _take_settings(chosen: Path, own: Path) -> None:
    """What was chosen in «microG settings» counts for the app's microG as well; the rest of the app's file stays."""
    new = {e.get("name"): e for e in _settings(chosen) if not OWN_SETTINGS.fullmatch(e.get("name", ""))}
    _write_settings(own, {**{e.get("name"): e for e in _settings(own)}, **new})


def _write_settings(file: Path, both: Mapping[str | None, ElementTree.Element]) -> None:
    old = {e.get("name"): e for e in _settings(file)}
    if {n: ElementTree.tostring(e) for n, e in old.items()} == {n: ElementTree.tostring(e) for n, e in both.items()}:
        return
    root = ElementTree.Element("map")
    for e in both.values():
        e.tail = None
        root.append(e)
    file.parent.mkdir(parents=True, exist_ok=True)
    tmp = file.with_name(f"{file.name}.{os.getpid()}.tmp")
    tmp.write_bytes(b"<?xml version='1.0' encoding='utf-8' standalone='yes' ?>\n" + ElementTree.tostring(root, "utf-8"))
    os.replace(tmp, file)


def prepare_for_play(paths: Paths) -> None:
    """Google's Play Store signs in only on a device that is registered with Google, and apps from it expect push messages.
    microG has both switched off at first. Who installs Play gets them; what was chosen in «microG settings» stays."""
    file = paths.data(GMS) / f"{GMS}.apk_" / SETTINGS
    mine = {e.get("name"): e for e in _settings(file)}
    for name in ("checkin_enable_service", "gcm_enable_mcs_service"):
        mine.setdefault(name, ElementTree.Element("boolean", name=name, value="true"))
    _write_settings(file, mine)


def shared(paths: Paths) -> str | None:
    """What ATL is told about the one microG for all apps: «push» if Cloud Messaging is on, so that an app which gets push
    messages starts it with itself; None without microG."""
    if not paths.meta(GMS).is_file():
        return None
    mine = {e.get("name"): e.get("value") for e in _settings(paths.data(GMS) / f"{GMS}.apk_" / SETTINGS)}
    return "push" if mine.get("gcm_enable_mcs_service") == "true" else "1"


def may_start(paths: Paths, pkg: str) -> bool:
    """One of microG's packages that are no app in the list (GsfProxy, Companion), which an app uses."""
    return pkg in SERVICES and paths.apk(pkg).is_file()


def link_into(paths: Paths, pkg: str) -> None:
    """Give `pkg` a microG of its own (before ATL starts it). What runs of Play Services in the app's own process can read
    all of their data: a Google account that was signed in to in one app would be open to every other. So each app has
    its own microG data, as if it were alone on a device, with what was chosen in «microG settings» and with the
    unpacked libraries (read only) in common."""
    from . import google_play
    base = paths.data(pkg)
    for mpkg in SERVICES:
        if mpkg == pkg or not paths.apk(mpkg).is_file() or (mpkg == VENDING and google_play.installed(paths)):
            continue
        name = f"{mpkg}.apk_"
        shared, own = paths.data(mpkg) / name, base / name
        if own.is_symlink():            # older builds: one microG for all apps
            own.unlink()
        own.mkdir(parents=True, exist_ok=True)
        (shared / "lib").mkdir(parents=True, exist_ok=True)
        _symlink(own / "lib", shared / "lib")
        if mpkg == GMS:
            for file in (SETTINGS, LOCATION_SETTINGS):
                _take_settings(shared / file, own / file)
