"""confine.py for a kernel without Landlock: each app in a Flatpak sandbox of its own, with the same files.

Phones often have such a kernel (postmarketOS builds its own without Landlock), and there every app could read the data
of all others. Flatpak can start a program in another sandbox that holds only what it is given (isolation.py). Here it is
given what confine.py allows: the app's folders, the user's folders once the user has allowed them, the session bus, the
sound server and the Starter behind the same filters, and the system bus behind a filter of its own, so that sensors,
the modem, Bluetooth and Wi-Fi are there. WebKit's processes are started by the Starter (webproc.py).

What is missing in comparison, since Flatpak cannot hand it on to such a sandbox: game controllers (/dev/input) and
Bluetooth's own sockets. What stays open: numbers that identify the computer (confine.IDENTITY). The start takes a
little longer. So Landlock comes first wherever the kernel has it."""
import configparser
import os
import signal
import socket
import subprocess
import sys
import threading
from collections.abc import Iterable, Mapping
from functools import cache
from pathlib import Path

from . import confine, isolation, webproc
from .paths import Paths
from .webproc import OBJECT, PORTAL

MIN_PORTAL = 3                  # sandbox-expose-fd
SYSTEM_BUS = Path("/run/dbus/system_bus_socket")


@cache
def _portal_version(address: str) -> int:
    """0 where nobody answers: not every system has Flatpak's own portal."""
    from gi.repository import Gio, GLib
    try:
        bus = Gio.bus_get_sync(Gio.BusType.SESSION, None)
        answer = bus.call_sync(PORTAL, OBJECT, "org.freedesktop.DBus.Properties", "Get",
                               GLib.Variant("(ss)", (PORTAL, "version")), GLib.VariantType("(v)"),
                               Gio.DBusCallFlags.NONE, 5000, None)
        return answer.unpack()[0]
    except GLib.Error as e:
        print(f"apk-starter: no sandbox for each app: {e.message}", file=sys.stderr, flush=True)
        return 0


def enabled(env: Mapping[str, str]) -> bool:
    address = env.get("DBUS_SESSION_BUS_ADDRESS")
    return (Path("/.flatpak-info").is_file() and env.get(confine.OFF_ENV) != "0" and confine.landlock_version() < 2
            and bool(address) and _portal_version(address) >= MIN_PORTAL)


class Process:
    """What run.py uses of a Popen, for a program that the portal starts."""

    def __init__(self, request: webproc.Request, exposed: tuple[list[int], list[int]], address: str):
        self.returncode: int | None = None
        self._ours, theirs = socket.socketpair()
        read, write = os.pipe()
        self.stdout = open(read, "rb", buffering=0)
        nothing = os.open("/dev/null", os.O_RDONLY | os.O_CLOEXEC)

        def wait() -> None:
            status = 1
            try:
                status = webproc.run(request, (nothing, write, write), exposed, theirs, address)
            except Exception as e:                              # of D-Bus: the portal says why there is no sandbox
                os.write(write, f"apk-starter: {e}\n".encode())
            finally:
                for fd in (nothing, write, *exposed[0], *exposed[1]):
                    os.close(fd)
                self.returncode = status
        self._thread = threading.Thread(target=wait, daemon=True)
        self._thread.start()

    def poll(self) -> int | None:
        return self.returncode

    def wait(self, timeout: float | None = None) -> int:
        self._thread.join(timeout)
        if self.returncode is None:
            raise subprocess.TimeoutExpired("app", timeout or 0)
        return self.returncode

    def send_signal(self, number: int) -> None:
        self._ours.send(bytes([number]))

    def terminate(self) -> None:
        self.send_signal(signal.SIGTERM)

    def kill(self) -> None:
        self.send_signal(signal.SIGKILL)


class Boxed(confine.Confined):
    """start() asks Flatpak's portal for the sandbox; nothing is applied to the process itself."""

    def __init__(self, paths: Paths, *args, **kwargs):
        super().__init__(paths, *args, **kwargs)
        self.system = self.bus.with_suffix(".system")
        self._system_proxy = None
        self._user: list[tuple[Path, int]] = []

    def _close_in(self) -> None:
        if self._proxy is None:
            raise OSError("no session bus for the app's sandbox")
        if SYSTEM_BUS.is_socket():
            self._system_proxy = self._filter_bus(f"unix:path={SYSTEM_BUS}", self.system, system_rules())
        self._user = self._user_rules()

    def renew(self, denied: Iterable[str]) -> None:
        self.denied = tuple(denied)
        self._prepare_home(self._desktop_config())
        self._user = self._user_rules()

    def request(self, cmd: list[str], env: Mapping[str, str]) -> webproc.Request:
        rw, ro = self._folders()
        rw += [self.relay, self.bus]
        rw += [socket for socket, there in ((self.sound, self._sound), (self.system, self._system_proxy)) if there]
        rw += [p for p, rights in self._user if rights == confine.ALL]
        ro += [p for p, rights in self._user if rights != confine.ALL]
        ro = [p for p in ro if not p.is_relative_to(self.paths.prefix)]         # /app is there anyway
        out = ["--sandbox", "--sandbox-flag=share-display", "--sandbox-flag=share-gpu"]
        if self._sound is None:
            out.append("--sandbox-flag=share-sound")
        out += [f"--sandbox-expose-path={p}" for p in rw] + [f"--sandbox-expose-path-ro={p}" for p in ro]
        out += [f"--env={k}={v}" for k, v in env.items()]
        return webproc.Request([*out, *cmd], confine.online(self.info))

    def start(self, cmd: list[str], *, env: Mapping[str, str], **_popen) -> "Process":
        """In place of subprocess.Popen() (run.py)."""
        request = self.request(cmd, env)
        return Process(request, webproc.open_exposed(request.expose, [Path(p) for p, write in request.expose if write],
                                                     [Path(p) for p, _write in request.expose]),
                       self.env["DBUS_SESSION_BUS_ADDRESS"])

    def child_env(self, env: Mapping[str, str]) -> dict[str, str]:
        out = super().child_env(env)
        for name in isolation.NOT_INHERITED - {"DBUS_SESSION_BUS_ADDRESS", "PULSE_SERVER", isolation.RELAY_ENV}:
            out.pop(name, None)                 # Flatpak sets them for the new sandbox
        if self._sound is None:
            out.pop("PULSE_SERVER", None)
        if self._system_proxy is not None:
            out["DBUS_SYSTEM_BUS_ADDRESS"] = f"unix:path={self.system}"
        return out

    def close(self) -> None:
        super().close()
        if self._system_proxy is not None:
            process, ready = self._system_proxy
            os.close(ready)                     # the proxy ends with it
            process.wait()
            self._system_proxy = None
            self.system.unlink(missing_ok=True)


def system_rules() -> list[str]:
    """What the Flatpak may do on the system bus: its manifest."""
    info = configparser.ConfigParser(delimiters=("=",), interpolation=None)
    info.optionxform = str
    info.read("/.flatpak-info", encoding="utf-8")
    policies = info["System Bus Policy"].items() if info.has_section("System Bus Policy") else ()
    return ["--filter", *(f"--{policy}={name}" for name, policy in policies if policy in ("see", "talk", "own"))]
