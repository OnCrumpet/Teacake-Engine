"""Apps that use each other, as on Android: a mail app the one with its keys, a news app the one that receives its push
messages. Each app has an area of its own (confine.py), so neither can reach the other by itself. Their Starters make
the connection, and the user is asked once for each pair (install_request.allow_app()).

Each Starter has a «door», a socket that only Starters reach: apps can neither see the folder it is in nor connect to it
(Landlock, guard.py), and its name is random besides. The Starter of app A hands the Starter of app B one end of a socket
pair, and that one gives it to B together with A's name, so B can rely on who it talks to. If B is not open, it is
started without a window; it ends by itself once nobody uses it any more. Whether A may use what it asks B for is checked
by B's own process, as Android's system does (ATL: ATLPartner.java)."""
import contextlib
import json
import os
import secrets
import socket
import subprocess
import sys
import threading
import time
from collections.abc import Callable, Mapping
from pathlib import Path

from . import microg, permissions
from .apkinfo import PACKAGE_RE
from .microg import SERVICES
from .paths import Paths
from .settings import load_settings

KEY = "app:"                            # in settings.AppSettings.allowed, refused, denied: the other app's name follows
CONNECTED, FAILED, REFUSED = 0, 1, 3    # 3: as install_request.STATUS_ABORTED
START_S = 60                            # an app's first start may compile it
LISTEN_S = 40                           # until the started app takes connections
PAUSE_S = 0.1
QUIET_S = 60                            # after a no: apps try again at once by themselves
MESSAGE_MAX = 4096


class Partners:
    def __init__(self, paths: Paths, pkg: str, sockets: Path, env: Mapping[str, str],
                 started: Callable[[subprocess.Popen], None]):
        self.paths, self.pkg, self.sockets, self.env, self.started = paths, pkg, sockets, env, started
        self._door: socket.socket | None = None
        self._path = sockets / f"{secrets.token_hex(8)}.door"
        self._app: socket.socket | None = None          # the app listens at its other end
        self._changed = threading.Condition()
        self._refused: dict[str, float] = {}

    # -- the other app's side: the door ------------------------------------------------------------------------
    def open(self) -> None:
        self._door = socket.socket(socket.AF_UNIX, socket.SOCK_SEQPACKET | socket.SOCK_CLOEXEC)
        self._door.bind(str(self._path))
        self._door.listen(8)
        name = _name(self.sockets, self.pkg)
        tmp = name.with_name(f"{name.name}.{os.getpid()}.tmp")
        tmp.write_text(self._path.name, encoding="ascii")
        os.replace(tmp, name)
        threading.Thread(target=self._visitors, args=(self._door,), daemon=True).start()

    def close(self) -> None:
        if self._door is not None:
            name = _name(self.sockets, self.pkg)
            with contextlib.suppress(OSError):
                if name.read_text(encoding="ascii") == self._path.name:
                    name.unlink()
            self._path.unlink(missing_ok=True)
            self._door.close()
            self._door = None
        self.listen(None)

    def listen(self, fd: int | None) -> None:
        """The app takes connections at the other end of `fd` from now on."""
        with self._changed:
            if self._app is not None:
                self._app.close()
            self._app = socket.socket(fileno=os.dup(fd)) if fd is not None else None
            self._changed.notify_all()

    def _visitors(self, door: socket.socket) -> None:
        while True:
            try:
                visitor, _address = door.accept()
            except OSError:
                return
            threading.Thread(target=self._visit, args=(visitor,), daemon=True).start()

    def _visit(self, visitor: socket.socket) -> None:
        fds: list[int] = []
        try:
            with visitor:
                data, fds, _flags, _address = socket.recv_fds(visitor, MESSAGE_MAX, 1)
                caller = json.loads(data)["from"]
                if len(fds) != 1 or not isinstance(caller, str) or not PACKAGE_RE.fullmatch(caller):
                    return
                with self._changed:
                    if not self._changed.wait_for(lambda: self._app is not None or self._door is None, LISTEN_S) \
                            or self._app is None:
                        return
                    socket.send_fds(self._app, [json.dumps({"from": caller}).encode()], fds)
                visitor.sendall(b"ok")
        except (OSError, ValueError, KeyError, TypeError) as e:
            print(f"apk-starter: no connection from another app to {self.pkg}: {e}", file=sys.stderr, flush=True)
        finally:
            for fd in fds:
                os.close(fd)

    # -- this app's side ---------------------------------------------------------------------------------------
    def connect(self, other: object, window: object, fd: int) -> int:
        """The app wants to use another one and gives it the end `fd` of a socket pair."""
        if not isinstance(other, str) or not PACKAGE_RE.fullmatch(other) or other == self.pkg \
                or not (self.paths.meta(other).is_file() or microg.may_start(self.paths, other)):
            return FAILED
        # Google's services: every app may ask them, without a question on a phone too, and they bring push messages to
        # apps. They see to it themselves what an app gets, and ask the user before it gets to an account
        services = other in SERVICES or self.pkg in SERVICES
        if time.monotonic() < self._refused.get(other, 0):
            return REFUSED
        shown = window if isinstance(window, str) and len(window) < 200 and window.isprintable() else ""
        program = str(self.paths.program())
        answer = 0 if services else subprocess.run([program, "--allow-app", f"{self.pkg}:{other}@{shown}"],
                                                env=dict(self.env), stdin=subprocess.DEVNULL).returncode
        if answer != 0:
            if answer != REFUSED:
                return FAILED
            self._refused[other] = time.monotonic() + QUIET_S
            return REFUSED
        child: subprocess.Popen | None = None
        end = time.monotonic() + START_S
        while time.monotonic() < end:
            if self._knock(other, fd):
                return CONNECTED
            if child is None or child.poll() is not None:       # (it was about to end when it was asked to start)
                if child is not None:
                    time.sleep(1)
                child = subprocess.Popen([program, "--partner", other], env=dict(self.env), stdin=subprocess.DEVNULL,
                                         start_new_session=True)
                self.started(child)
            time.sleep(PAUSE_S)
        return FAILED

    def allows(self, app: object, permission: object) -> int:
        """Google's services do something for an app that needs a permission, such as finding out where it is: has the user
        switched it off for that app, or not allowed it yet?"""
        if self.pkg not in SERVICES or not isinstance(app, str) or not PACKAGE_RE.fullmatch(app) \
                or not isinstance(permission, str):
            return FAILED
        mine = load_settings(self.paths.settings()).app(app)
        key = next((k for k, _label, names in permissions.GROUPS if permission.removeprefix(permissions.P) in names), None)
        if key in mine.denied or (key in permissions.ASKED and key not in mine.allowed):
            return REFUSED
        return CONNECTED

    def _knock(self, other: str, fd: int) -> bool:
        try:
            door = self.sockets / Path(_name(self.sockets, other).read_text(encoding="ascii")).name
            with socket.socket(socket.AF_UNIX, socket.SOCK_SEQPACKET | socket.SOCK_CLOEXEC) as s:
                s.settimeout(LISTEN_S + 5)
                s.connect(str(door))
                socket.send_fds(s, [json.dumps({"from": self.pkg}).encode()], [fd])
                return s.recv(2) == b"ok"
        except OSError:
            return False


def _name(sockets: Path, pkg: str) -> Path:
    """The file with the name of the app's door."""
    return sockets / f"{pkg}.open"
