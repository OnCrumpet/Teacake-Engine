"""boxed.py: what goes into an app's sandbox where the kernel has no Landlock."""
from pathlib import Path
from types import SimpleNamespace

import pytest

from apk_starter import boxed, webproc
from apk_starter.paths import Paths

P = "android.permission."


@pytest.fixture
def box(tmp_path):
    def make(permissions, denied=()):
        paths = Paths(tmp_path / "data", tmp_path / "cache", Path("/app"))
        config = tmp_path / ".config"
        config.mkdir(exist_ok=True)
        (config / "user-dirs.dirs").write_text('XDG_DOWNLOAD_DIR="$HOME/Downloads"\nXDG_PICTURES_DIR="$HOME/Pictures"\n')
        for name in ("Downloads", "Pictures"):
            (tmp_path / name).mkdir(exist_ok=True)
        info = SimpleNamespace(package="org.a", label="A", web_page=False, permissions=[P + p for p in permissions])
        env = {"HOME": str(tmp_path), "DBUS_SESSION_BUS_ADDRESS": "unix:path=/real/bus", "WAYLAND_DISPLAY": "w"}
        made = boxed.Boxed(paths, info, "id", env, [P + p for p in denied])
        for folder in (paths.data("org.a"), paths.data("org.b"), made.sockets):
            folder.mkdir(parents=True, exist_ok=True)
        made._prepare_home({})
        made.renew(made.denied)
        return made
    return make


def given(made):
    request = made.request(["atl", "x.apk"], made.child_env({"ATL_X": "1", "WAYLAND_DISPLAY": "w"}))
    assert request.command == ["atl", "x.apk"] and request.flags & webproc.SANDBOX
    write, read = ([path for path, may_write in request.expose if may_write is kind] for kind in (True, False))
    return request, write, read


def test_only_the_apps_own_folders(box, tmp_path):
    made = box(["INTERNET"])
    request, write, read = given(made)
    assert str(made.paths.data("org.a")) in write
    assert str(tmp_path / "Downloads/A") in write                   # its own folder in Downloads
    assert not {str(tmp_path / n) for n in ("Downloads", "Pictures")} & {*write, *read}
    assert not any("org.b" in path for path in write + read)
    assert not request.flags & webproc.NO_NETWORK
    assert request.env["ATL_X"] == "1" and "WAYLAND_DISPLAY" not in request.env


def test_the_users_folders_only_once_allowed(box, tmp_path):
    made = box(["READ_EXTERNAL_STORAGE"], denied=["READ_EXTERNAL_STORAGE"])
    assert str(tmp_path / "Pictures") not in given(made)[2]
    made.renew(())
    _request, write, read = given(made)
    assert str(tmp_path / "Pictures") in read and str(tmp_path / "Pictures") not in write
    assert str(tmp_path / "Downloads") in write


def test_no_internet_without_the_permission(box):
    assert given(box([]))[0].flags & webproc.NO_NETWORK


def test_without_a_filter_for_the_bus_nothing_starts(box):
    with pytest.raises(OSError):
        box([])._close_in()
