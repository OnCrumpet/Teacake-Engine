"""Google's own Play Store, for someone who chose it: it is never part of the starter. microG stands behind it in the
place of Google's Play services, so that is set up with it. On Android Play may install apps without a further
question: the click on its «Install» is the answer."""
import hashlib
import os
import urllib.error
import zlib
from collections.abc import Callable, Mapping
from pathlib import Path
from typing import NamedTuple

from . import apksig
from .apkinfo import ApkInfo, read_apk_info
from .aurora import IncompleteDownload, _get
from .errors import ApkError, StarterError
from .i18n import _
from .paths import Paths

PACKAGE = "com.android.vending"         # also microG Companion's name, which is signed by another certificate
# the certificate of Google's Play Store and Play services (read from Play 30.4.17, 41.3.25 and 51.8.09)
SIGNER = "f0fd6c5b410f25cb25c3b53346c8972fae30f8ee7411df910480ad6b2d60db83"


class Source(NamedTuple):
    """Play's APK within a package of Google's apps: only its own bytes are downloaded."""
    url: str
    start: int          # of its compressed bytes (deflate)
    length: int
    size: int           # unpacked
    sha256: str


# Google offers the file to makers of devices only. MindTheGapps (github.com/MindTheGapps) publishes it unchanged for
# people who add it to an Android without Google.
_RELEASE = "https://github.com/MindTheGapps/{0}/releases/download/MindTheGapps-{0}-{1}/MindTheGapps-{0}-{1}.zip"
SOURCES = {
    "x86_64": Source(_RELEASE.format("13.0.0-x86_64", "20231025_201203"), 68346874, 24090061, 62701830,     # 30.4.17
                     "dd3b3cddc53f60834f9e10b43d5c8fc2305af51af0d037fd5f016de6822ce61e"),
    "aarch64": Source(_RELEASE.format("17.0.0-arm64", "20261127_104311"), 205019845, 39762139, 106972026,   # 51.8.09
                      "259bdd44ebaed8a0378b9773d5b838e9cb45383ae084458b3ec44e06a88c1039"),
}
TRIES = 3


def installed(paths: Paths) -> bool:
    """Quick, for what each app is told at its start: only the name of the signer is read."""
    try:
        return paths.apk(PACKAGE).is_file() and apksig.signers(paths.apk(PACKAGE)) == {SIGNER}
    except (ApkError, OSError):
        return False


def may_install(paths: Paths, pkg: str | None) -> bool:
    """Is it, with the signature checked over the whole file: before anything is installed without a question."""
    if pkg != PACKAGE or not installed(paths):
        return False
    try:
        return apksig.verify(paths.apk(PACKAGE)).cert_sha256 == SIGNER
    except (ApkError, OSError):
        return False


def download(dest: Path, source: Source, fetch: Callable[..., None] | None = None) -> ApkInfo:
    """Play's APK into dest, checked: its SHA-256 and Google's signature over it."""
    for attempt in range(TRIES):
        digest, unpack, size = hashlib.sha256(), zlib.decompressobj(-zlib.MAX_WBITS), 0
        try:
            with open(dest, "wb") as f:
                def sink(chunk: bytes) -> None:
                    nonlocal size
                    data = unpack.decompress(chunk, source.size - size + 1)
                    size += len(data)
                    digest.update(data)
                    f.write(data)
                (fetch or _get)(source.url, source.length, sink, source.start)
            break
        except IncompleteDownload as e:
            reason = e
        except (urllib.error.URLError, TimeoutError, ConnectionError, zlib.error) as e:
            raise StarterError(_("cannot download Google Play: {reason}").format(
                reason=getattr(e, "reason", e))) from None
    else:
        raise StarterError(_("cannot download Google Play: {reason}").format(reason=reason))
    if digest.hexdigest() != source.sha256 or apksig.verify(dest).cert_sha256 != SIGNER:
        raise StarterError(_("the downloaded {package} does not match its checksum; it was not installed").format(
            package=PACKAGE))
    return read_apk_info(dest)


def setup(paths: Paths, env: Mapping[str, str], lang: str | None, report: Callable[[str], None],
          warn: Callable[[str], None], fetch: Callable[..., None] | None = None) -> ApkInfo:
    """Download and install what is missing of microG and Play, in the place of microG's stand-in for Play."""
    from . import microg
    from .cli import install_files, parts_dir, remove_app
    source = SOURCES.get(os.uname().machine)
    if not source:
        raise StarterError(_("Google Play does not run on this computer's processor"))
    with parts_dir(paths) as tmp:
        if installed(paths) and paths.meta(PACKAGE).is_file():
            microg.setup(paths, env, lang, report, warn, companion=False)
            return read_apk_info(paths.apk(PACKAGE), lang)
        report(_("Downloading Google Play…"))
        apk = Path(tmp) / f"{PACKAGE}.apk"
        download(apk, source, fetch)            # first, so that nothing has changed when it fails
        microg.setup(paths, env, lang, report, warn, companion=False)
        if paths.apk(PACKAGE).is_file() and not installed(paths):
            remove_app(paths, PACKAGE, True)
        return install_files(paths, [apk], lang, env, report, warn)
