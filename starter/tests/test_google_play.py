"""Google's Play Store for who chooses it: only its bytes of a large file, checked, in the place of microG's stand-in."""
import hashlib
import os
import zlib

import pytest

from apk_starter import apksig, google_play, microg
from apk_starter.aurora import IncompleteDownload
from apk_starter.cli import main
from apk_starter.errors import StarterError
from apkgen import axml_manifest, make_apk
from test_cli import box  # noqa: F401  (fixture)
from test_microg import GMS, GSF, VENDING, repo


@pytest.fixture
def play(tmp_path, monkeypatch):
    """A package with Play in the middle, the microG repository, and signers by what a file holds."""
    apk = make_apk(tmp_path / "play.apk", manifest=axml_manifest(package=VENDING, label="Google Play Store")).read_bytes()
    packed = zlib.compressobj(wbits=-15)
    packed = packed.compress(apk) + packed.flush()
    whole = b"before" + packed + b"after"
    source = google_play.Source("https://example.org/gapps.zip", 6, len(packed), len(apk), hashlib.sha256(apk).hexdigest())
    monkeypatch.setitem(google_play.SOURCES, os.uname().machine, source)
    repo(tmp_path, monkeypatch)

    def signer(path):
        return google_play.SIGNER if path.read_bytes() == apk else microg.SIGNER
    monkeypatch.setattr(apksig, "verify", lambda path: apksig.Signer(signer(path)))
    monkeypatch.setattr(apksig, "signers", lambda path: frozenset({signer(path)}))
    asked = []

    def fetch(url, limit, sink, start):
        asked.append((url, start, limit))
        sink(whole[start:start + limit])
    monkeypatch.setattr(google_play, "_get", fetch)
    return apk, source, asked


@pytest.mark.parametrize("before", [False, True])
def test_takes_the_place_of_microgs_stand_in(box, play, before):  # noqa: F811
    apk, source, asked = play
    apps = box.data / "apps"
    if before:
        assert main(["--setup-microg"], env=box.env) == 0
        assert (apps / f"{VENDING}.apk").read_bytes() != apk
    assert main(["--setup-google-play"], env=box.env) == 0
    assert (apps / f"{VENDING}.apk").read_bytes() == apk
    assert (apps / f"{VENDING}.json").is_file() and (apps / f"{GMS}.json").is_file() and (apps / f"{GSF}.apk").is_file()
    assert main(["--setup-google-play"], env=box.env) == 0
    assert asked == [(source.url, source.start, source.length)]             # once, and nothing but Play


def test_a_changed_file_is_refused_before_anything_changes(box, play, monkeypatch, capsys):  # noqa: F811
    _apk, source, _asked = play
    monkeypatch.setitem(google_play.SOURCES, os.uname().machine, source._replace(sha256="0" * 64))
    assert main(["--setup-google-play"], env=box.env) != 0
    assert "checksum" in capsys.readouterr().err
    assert not list((box.data / "apps").glob("*.apk"))


def test_a_download_that_ends_early_is_tried_again(play, tmp_path):
    apk, source, _asked = play
    fetch, left = google_play._get, [2]

    def often_cut(url, limit, sink, start):
        if left[0]:
            left[0] -= 1
            sink(b"")
            raise IncompleteDownload("cut")
        fetch(url, limit, sink, start)
    google_play.download(tmp_path / "x.apk", source, often_cut)
    assert (tmp_path / "x.apk").read_bytes() == apk
    left[0] = 99
    with pytest.raises(StarterError):
        google_play.download(tmp_path / "x.apk", source, often_cut)
