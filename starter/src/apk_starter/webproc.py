"""WebKit's processes for an app that must not reach org.freedesktop.portal.Flatpak itself.

WebKit starts each web process with flatpak-spawn --sandbox, so that a web page cannot reach what the app can. The
portal behind it would as well start a program without --sandbox, with all that the Flatpak may do: the one way out of an
app's area (confine.py). So the app has no access to it. In its PATH there is another flatpak-spawn (data/flatpak-spawn),
which asks the Starter over the relay's socket, and the Starter asks the portal, for a sandbox and nothing else:

- it sees the paths that the app itself can use, passed on as open files, so nothing can be exchanged after the check;
- it has no session bus, on which the portal could be asked again, and sound only as the app has it (sound.py);
- it has the internet only if the app has."""
import os
import select
import socket
from collections.abc import Iterable, Sequence
from pathlib import Path

from .dbus import Bus

PORTAL = "org.freedesktop.portal.Flatpak"
OBJECT = "/org/freedesktop/portal/Flatpak"
SANDBOX, NO_NETWORK, WATCH_BUS, EXPOSE_PIDS = 4, 8, 16, 32          # flatpak-portal's flags
SHARE = {"share-display": 1, "share-sound": 2, "share-gpu": 4, "allow-a11y": 16}


class Request:
    """The arguments of a flatpak-spawn --sandbox, checked: ValueError for everything else."""

    def __init__(self, argv: Sequence[str], internet: bool):
        self.flags, self.share = WATCH_BUS | (0 if internet else NO_NETWORK), 0
        self.env: dict[str, str] = {}
        self.directory = "/"
        self.a11y_names: list[str] = []
        self.expose: list[tuple[str, bool]] = []                    # path, may it be written
        self.forward: list[int] = [0, 1, 2]
        rest = list(argv)
        while rest and rest[0].startswith("--"):
            name, given, value = rest.pop(0).partition("=")
            if name == "--":
                break
            if name in ("--sandbox", "--no-network", "--expose-pids", "--watch-bus") and not given:
                self.flags |= {"--sandbox": SANDBOX, "--no-network": NO_NETWORK, "--expose-pids": EXPOSE_PIDS}.get(name, 0)
            elif name == "--env" and "=" in value:
                key, _is, content = value.partition("=")
                self.env[key] = content
            elif name == "--directory":
                self.directory = value
            elif name == "--forward-fd" and value.isdecimal():
                self.forward.append(int(value))
            elif name == "--sandbox-flag" and value in SHARE:
                self.share |= SHARE[value]
            elif name == "--sandbox-flag" and value == "allow-dbus":
                pass                                                # see above
            elif name == "--sandbox-a11y-own-name":
                self.a11y_names.append(value)
            elif name in ("--sandbox-expose-path", "--sandbox-expose-path-try"):
                self.expose.append((value, True))
            elif name in ("--sandbox-expose-path-ro", "--sandbox-expose-path-ro-try"):
                self.expose.append((value, False))
            else:
                raise ValueError(f"not an option of WebKit: {name}")
        if not self.flags & SANDBOX or not rest:
            raise ValueError("only a program in a sandbox")
        self.command = rest

    def sound(self, server: Path) -> None:
        """The app's own way to the sound server (sound.py) instead of the server, where a page could record."""
        if self.share & SHARE["share-sound"]:
            self.share &= ~SHARE["share-sound"]
            self.env["PULSE_SERVER"] = f"unix:{server}"
            self.env.pop("PULSE_CLIENTCONFIG", None)                # the file is not there without share-sound
            self.expose.append((str(server), True))


def open_exposed(expose: Iterable[tuple[str, bool]], rw: Iterable[Path], ro: Iterable[Path]) -> tuple[list[int], list[int]]:
    """Descriptors of the paths that the app can use itself, (to write, to read); the others are left out."""
    writable = [p.resolve() for p in rw]
    readable = [*writable, *(p.resolve() for p in ro)]
    out: tuple[list[int], list[int]] = ([], [])
    for path, write in expose:
        try:
            # the portal takes only descriptors that were opened without following a link
            fd = os.open(os.path.realpath(path), os.O_PATH | os.O_CLOEXEC | os.O_NOFOLLOW)
        except OSError:
            continue
        real = Path(os.readlink(f"/proc/self/fd/{fd}"))
        if any(real.is_relative_to(p) for p in (writable if write else readable)):
            out[0 if write else 1].append(fd)
        else:
            os.close(fd)
    return out


def run(request: Request, fds: Sequence[int], exposed: tuple[list[int], list[int]], caller: socket.socket,
        address: str) -> int:
    """Asks the portal and waits for the end of the process: its exit status. It ends with the caller."""
    with Bus(address) as bus:
        bus.call("org.freedesktop.DBus", "/org/freedesktop/DBus", "org.freedesktop.DBus", "AddMatch", "s",
                 [f"type='signal',sender='{PORTAL}',interface='{PORTAL}',member='SpawnExited',path='{OBJECT}'"])
        files: list[int] = []

        def handles(group: Sequence[int]) -> list[int]:
            files.extend(group)
            return list(range(len(files) - len(group), len(files)))
        options = {"sandbox-flags": ("u", request.share)}
        for name, group in zip(("sandbox-expose-fd", "sandbox-expose-fd-ro"), exposed):
            if group:
                options[name] = ("ah", handles(group))
        # These last, so that they get the highest numbers in the portal: Flatpak 1.16.7 gives the paths new numbers
        # above these, and with others the process sometimes ended at once (status 255), when one was still in use
        own = dict(zip(request.forward, handles(fds), strict=True))
        if request.a11y_names:
            options["sandbox-a11y-own-names"] = ("as", request.a11y_names)
        portal, (pid,) = bus.call(PORTAL, OBJECT, PORTAL, "Spawn", "ayaaya{uh}a{ss}ua{sv}", (
            os.fsencode(request.directory) + b"\0", [os.fsencode(a) + b"\0" for a in request.command], own,
            request.env, request.flags, options), files)
        while True:
            for sender, member, values in bus.signals:
                if sender == portal and member == "SpawnExited" and values[0] == pid:
                    return os.waitstatus_to_exitcode(values[1])
            bus.signals.clear()
            if not bus.pending():
                ready = select.select([bus.socket, caller], [], [])[0]
                if caller in ready:
                    try:
                        signals = caller.recv(16)                   # the numbers of signals for the process
                    except OSError:
                        signals = b""
                    if not signals:
                        return 1                                    # it hung up. WATCH_BUS: the process ends too
                    for number in signals:
                        bus.call(PORTAL, OBJECT, PORTAL, "SpawnSignal", "uub", (pid, number, True))
                    continue
            bus.receive()
