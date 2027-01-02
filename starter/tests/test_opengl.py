from pathlib import Path
from types import SimpleNamespace

from apk_starter import opengl
from apk_starter.paths import Paths


def test_the_driver_is_asked_once_for_each_build_and_driver(tmp_path, monkeypatch):
    p = Paths(tmp_path / "d", tmp_path / "c", Path("/app"))
    asked, driver = [], ["lima"]

    def run(command, **_options):
        asked.append(command)
        return SimpleNamespace(returncode=0, stdout=b"old\n" if driver[0] == "lima" else b"new\n")
    monkeypatch.setattr(opengl.subprocess, "run", run)
    monkeypatch.setattr(opengl, "drivers", lambda: driver[0])
    assert opengl.too_old(p, {}) and opengl.too_old(p, {}) and len(asked) == 1
    driver[0] = "panfrost"
    assert not opengl.too_old(p, {}) and not opengl.too_old(p, {}) and len(asked) == 2


def test_without_an_answer_gtk_decides(tmp_path, monkeypatch):
    p = Paths(tmp_path / "d", tmp_path / "c", Path("/app"))
    monkeypatch.setattr(opengl.subprocess, "run", lambda *_a, **_o: SimpleNamespace(returncode=-11, stdout=b""))
    assert not opengl.too_old(p, {})


def test_drivers_by_their_names(tmp_path):
    (tmp_path / "drivers/lima").mkdir(parents=True)
    (tmp_path / "drm/renderD128/device").mkdir(parents=True)
    (tmp_path / "drm/renderD128/device/driver").symlink_to(tmp_path / "drivers/lima")
    assert opengl.drivers(tmp_path / "drm") == "lima"
