"""Two apps that use each other: the user is asked, the other app hears who calls, and nobody else gets in."""
import json
import os
import socket
import subprocess
from pathlib import Path
from types import SimpleNamespace

import pytest

from apk_starter import microg, partners
from apk_starter.settings import Settings, save_settings

A, B = "org.example.a", "org.example.b"


@pytest.fixture
def two(tmp_path, monkeypatch):
    """The Starters of two apps; the answers to the questions come from `answers`."""
    (tmp_path / "apps").mkdir()
    for pkg in (A, B):
        (tmp_path / "apps" / f"{pkg}.json").write_text("{}")
    sockets = tmp_path / "s"
    sockets.mkdir()
    paths = SimpleNamespace(meta=lambda p: tmp_path / "apps" / f"{p}.json", apk=lambda p: tmp_path / "apps" / f"{p}.apk",
                            settings=lambda: tmp_path / "settings.json", program=lambda: Path("/bin/apk-starter"))
    asked, answers, started = [], [0], []

    def run(argv, **kw):
        asked.append(argv[1:])
        return SimpleNamespace(returncode=answers[0])

    monkeypatch.setattr(partners.subprocess, "run", run)
    a, b = (partners.Partners(paths, p, sockets, {}, started.append) for p in (A, B))
    yield SimpleNamespace(a=a, b=b, asked=asked, answers=answers, started=started, sockets=sockets)
    a.close()
    b.close()


def listen(side):
    """The app's own end of the socket on which it hears of other apps."""
    mine, its = socket.socketpair(socket.AF_UNIX, socket.SOCK_SEQPACKET)
    mine.settimeout(5)
    side.listen(its.fileno())
    its.close()
    return mine


@pytest.mark.parametrize("services", sorted(microg.SERVICES))
def test_googles_services_work_for_every_app_without_a_question(two, services):
    (two.sockets.parent / "apps" / f"{services}.apk").touch()   # GsfProxy and Companion are no apps in the list
    two.b.pkg = services
    two.b.open()
    ear = listen(two.b)
    _mine, its = socket.socketpair(socket.AF_UNIX, socket.SOCK_SEQPACKET)
    assert two.a.connect(services, "x11:1", its.fileno()) == partners.CONNECTED
    assert json.loads(ear.recv(4096)) == {"from": A}
    two.a.open()                                                # and bring push messages to it
    ear = listen(two.a)
    assert two.b.connect(A, None, its.fileno()) == partners.CONNECTED
    assert json.loads(ear.recv(4096)) == {"from": services}
    assert two.asked == []


def test_googles_services_hear_what_an_app_may(two):
    def allows(permission, app=A):
        return two.b.allows(app, f"android.permission.{permission}")
    assert allows("ACCESS_FINE_LOCATION") == partners.FAILED    # not every app may ask for others
    two.b.pkg = microg.GMS
    assert allows("ACCESS_FINE_LOCATION") == partners.REFUSED   # the user was not asked yet
    assert allows("READ_CONTACTS") == partners.CONNECTED
    settings = Settings().with_app(A, allowed=("location",), denied=("contacts",))
    save_settings(two.sockets.parent / "settings.json", settings)
    assert allows("ACCESS_FINE_LOCATION") == partners.CONNECTED
    assert allows("READ_CONTACTS") == partners.REFUSED
    assert allows("ACCESS_FINE_LOCATION", B) == partners.REFUSED
    for app, permission in ((None, "x"), ("../a", "x"), (A, None)):
        assert two.b.allows(app, permission) == partners.FAILED


def test_connects_and_names_the_caller(two):
    two.b.open()
    ear = listen(two.b)
    mine, its = socket.socketpair(socket.AF_UNIX, socket.SOCK_SEQPACKET)
    assert two.a.connect(B, "x11:1", its.fileno()) == partners.CONNECTED
    assert two.asked == [["--allow-app", f"{A}:{B}@x11:1"]]
    data, fds, _f, _a = socket.recv_fds(ear, 4096, 1)
    assert json.loads(data) == {"from": A}
    with socket.socket(fileno=fds[0]) as end:
        end.send(b"hello")
    assert mine.recv(10) == b"hello"


def test_refused_by_the_user(two):
    two.b.open()
    two.answers[0] = partners.REFUSED
    assert two.a.connect(B, None, 0) == partners.REFUSED
    assert two.a.connect(B, None, 0) == partners.REFUSED and len(two.asked) == 1     # an app that tries again at once
    two.a._refused.clear()
    two.answers[0] = 1
    assert two.a.connect(B, None, 0) == partners.FAILED


@pytest.mark.parametrize("other", [None, 5, "", "../b", A, "org.example.none", "com.google.android.gms"])
def test_no_question_for_what_is_no_other_app(two, other):
    assert two.a.connect(other, None, 0) == partners.FAILED
    assert two.asked == []


def test_window_name_is_one_word_or_left_out(two, monkeypatch):
    monkeypatch.setattr(two.a, "_knock", lambda *a: True)
    for window in ("a\nb", "x" * 300, 7, None):
        two.a.connect(B, window, 0)
        assert two.asked[-1][1] == f"{A}:{B}@"


def test_starts_the_other_app_if_it_is_not_open(two, monkeypatch):
    ears = []

    def popen(argv, **kw):
        assert argv[1:] == ["--partner", B]
        two.b.open()
        ears.append(listen(two.b))
        return SimpleNamespace(poll=lambda: None)

    monkeypatch.setattr(partners.subprocess, "Popen", popen)
    _mine, its = socket.socketpair(socket.AF_UNIX, socket.SOCK_SEQPACKET)
    assert two.a.connect(B, None, its.fileno()) == partners.CONNECTED
    assert len(two.started) == 1


def test_door_takes_only_well_formed_callers(two):
    two.b.open()
    ear = listen(two.b)
    ear.settimeout(0.3)
    door = two.sockets / (two.sockets / f"{B}.open").read_text()
    for message, n in ((b"{}", 1), (b"no json", 1), (b'{"from": "../x"}', 1), (b'{"from": "org.example.a"}', 0)):
        with socket.socket(socket.AF_UNIX, socket.SOCK_SEQPACKET) as s:
            s.connect(str(door))
            r, w = os.pipe()
            socket.send_fds(s, [message], [r][:n])
            assert s.recv(2) == b""
            os.close(r)
            os.close(w)
    with pytest.raises(TimeoutError):
        ear.recv(10)


def test_closed_door_leaves_nothing(two):
    two.b.open()
    two.b.close()
    assert list(two.sockets.iterdir()) == []


def test_one_question_for_a_pair(tmp_path, monkeypatch):
    """The yes to one app's question lets the other answer it; a no, or one asked for itself, stands."""
    from apk_starter import cli, install_request
    from apk_starter.settings import load_settings, save_settings
    (tmp_path / "apps").mkdir()
    for pkg in (A, B):
        (tmp_path / "apps" / f"{pkg}.json").write_text("{}")
    paths = SimpleNamespace(meta=lambda p: tmp_path / "apps" / f"{p}.json", apk=lambda p: tmp_path / p,
                            settings=lambda: tmp_path / "settings.json")
    monkeypatch.setattr(cli, "cached_apk_info", lambda paths, apk, *_: SimpleNamespace(label=apk.name))
    asked, answer = [], ["yes"]
    monkeypatch.setattr(install_request, "_dialog", lambda env, heading, *_: asked.append(heading) or answer[0])
    assert install_request.allow_app(paths, {}, f"{A}:{B}") == 0
    assert install_request.allow_app(paths, {}, f"{B}:{A}") == 0
    assert len(asked) == 1
    settings = load_settings(paths.settings())
    save_settings(paths.settings(), settings.with_app(A, allowed=(), denied=(partners.KEY + B,)))
    answer[0] = "no"
    assert install_request.allow_app(paths, {}, f"{A}:{B}") != 0    # switched off
    assert install_request.allow_app(paths, {}, f"{B}:{A}") != 0    # asks for itself now
    assert len(asked) == 2
