"""Google's own Play Store, installed by someone who chose it (never downloaded or shipped by the starter). On Android
it may install apps without a further question: the click on its «Install» is the answer."""
from .errors import ApkError
from .paths import Paths
from . import apksig

PACKAGE = "com.android.vending"         # also microG Companion's name, which is signed by another certificate
# the certificate of Google's Play Store and Play services (read from Play 41.3.25)
SIGNER = "f0fd6c5b410f25cb25c3b53346c8972fae30f8ee7411df910480ad6b2d60db83"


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
