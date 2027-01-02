"""Every app keeps to its own files, and to itself if it does not ask for the internet, as on Android.

Android gives each app a Linux user ID of its own; in the Flatpak all apps run as the same user with the same
folders. The kernel can take rights away from a process and everything it starts, for good: files with Landlock, the
network with a seccomp filter. Both cost next to nothing, and unlike a sandbox of its own (isolation.py) the app keeps
what the Flatpak has: game controllers, Bluetooth, the system bus, WebKit's processes, the document portal.

An app can use:
- its data folder and XDG folders of its own; ART's code and the installed APKs read only, as on Android;
- microG data (Play Services run in the app's own process) and a keyring for accounts and keys, both its own too;
- the user's Pictures, Videos, Music and Documents (read only) and Downloads, if its manifest names the permission for
  them and the user allows it when the app asks. Without it, it gets a folder of its own in Downloads, where also goes
  what an app saves in Music, Pictures, ... (ATL's saved_files.c);
- the internet, if its manifest asks for android.permission.INTERNET. A web page packed as an app may leave that out,
  since on Android a browser shows it: here it is shown in the app, whose web engine then needs the internet.

Install, uninstall and starting another app go over a socket to the Starter, which stays outside (isolation.py).

The app reaches the session bus through a filter (as in isolation.py) that leaves out org.freedesktop.portal.Flatpak,
which would start a process outside of all this; WebKit's processes are started by the Starter (webproc.py). From Linux
7.1 on Landlock also guards sockets, before that the Starter looks at every connection (guard.py), so that there is no way
around the filter. The sound server is behind such a filter as well (sound.py), for the microphone.

It does not see what identifies the computer: hardware addresses and serial numbers (IDENTITY). The system's network
interface (netlink) still tells the address of a network card to native code that asks it directly.

What it does not close: what a display server lets every program do."""
import configparser
import ctypes
import errno
import glob
import os
import platform
import re
import secrets
import shutil
import socket
import struct
import subprocess
import sys
import threading
from collections.abc import Callable, Iterable, Mapping
from pathlib import Path

from . import androidroot, guard, isolation, shaders, sound, webproc
from .apkinfo import ApkInfo
from .paths import Paths

WEBKIT = "libexec/apk-starter"          # the folder of data/flatpak-spawn
OFF_ENV = "APK_STARTER_CONFINE"         # "0": as before, every app can read what the Flatpak can
P = "android.permission."
ALL_FILES = ("MANAGE_EXTERNAL_STORAGE", "READ_EXTERNAL_STORAGE", "WRITE_EXTERNAL_STORAGE")
MEDIA = {"PICTURES": (*ALL_FILES, "READ_MEDIA_IMAGES"), "VIDEOS": (*ALL_FILES, "READ_MEDIA_VIDEO"),
         "MUSIC": (*ALL_FILES, "READ_MEDIA_AUDIO"), "DOCUMENTS": ALL_FILES, "DOWNLOAD": ALL_FILES}
# The sandbox's folders without anything of the user in them; /home and /var (where Flatpak shows the data of all
# apps once more) are missing here on purpose
SYSTEM = ("app", "usr", "etc", "bin", "sbin", "lib", "lib32", "lib64", "proc", "sys", "tmp", "run",
          "data", "storage", "sdcard", "system", "apex")
# What identifies the computer for good; Android keeps it from apps as well
IDENTITY = ("/etc/machine-id", "/sys/class/net/*/address", "/sys/class/net/*/phys_port_id",
            "/sys/class/ieee80211/*/macaddress", "/sys/class/ieee80211/*/addresses", "/sys/class/block/*/serial",
            "/sys/class/block/*/wwid", "/sys/class/block/*/device/serial", "/sys/class/block/*/device/wwid")
CAMERAS = ("video", "media", "v4l")
RECORDS = re.compile(r"pcmC\d+D\d+c|(dsp|audio)\d*")          # ALSA's and OSS's devices that record

# linux/landlock.h; the system calls have the same numbers on all of Linux's architectures
CREATE_RULESET, ADD_RULE, RESTRICT_SELF = 444, 445, 446
VERSION = 1                             # LANDLOCK_CREATE_RULESET_VERSION
PATH_BENEATH = 1
SOCKETS = 9                             # the version that guards sockets
EXECUTE, WRITE_FILE, READ_FILE, READ_DIR, TRUNCATE = 1 << 0, 1 << 1, 1 << 2, 1 << 3, 1 << 14
ALL = (1 << 15) - 1                     # up to TRUNCATE (version 3)
READ = EXECUTE | READ_FILE | READ_DIR
CONNECT = 1 << 16                       # LANDLOCK_ACCESS_FS_RESOLVE_UNIX (version 9)
FILE = EXECUTE | WRITE_FILE | READ_FILE | TRUNCATE | CONNECT        # what a rule for a single file may hold
PR_SET_NO_NEW_PRIVS, PR_SET_SECCOMP = 38, 22

# asm/unistd: socket, io_uring_setup (could open sockets past the filter; Android keeps it from apps as well)
ARCH = {"x86_64": (0xC000003E, 41), "aarch64": (0xC00000B7, 198)}
IO_URING_SETUP = 425
IOCTL = {"x86_64": 16, "aarch64": 29}
SIOCGIFHWADDR = 0x8927                  # linux/sockios.h

_libc = ctypes.CDLL(None, use_errno=True)


def landlock_version() -> int:
    """0 without Landlock."""
    return max(0, _libc.syscall(CREATE_RULESET, None, ctypes.c_size_t(0), VERSION))


def enabled(env: Mapping[str, str]) -> bool:
    """Version 1 (before Linux 5.19) would not let an app move a file from one of its folders to another."""
    return (Path("/.flatpak-info").is_file() and env.get(OFF_ENV) != "0" and platform.machine() in ARCH
            and landlock_version() >= 2)


def has(info: ApkInfo, denied: Iterable[str], names: Iterable[str]) -> bool:
    """Does the manifest name one of the permissions, and did the user leave it on?"""
    off = set(denied)
    return any(P + n in info.permissions and P + n not in off for n in names)


def online(info: ApkInfo) -> bool:
    return info.web_page or has(info, (), ("INTERNET",))


def _ruleset(rules: list[tuple[Path, int]], sockets: bool = False) -> int:
    version = landlock_version()
    handled = (ALL if version >= 3 else ALL & ~TRUNCATE) | (CONNECT if sockets else 0)
    attr = struct.pack("Q", handled)
    ruleset = _libc.syscall(CREATE_RULESET, attr, ctypes.c_size_t(len(attr)), 0)
    if ruleset < 0:
        raise OSError(ctypes.get_errno(), "landlock_create_ruleset")
    os.set_inheritable(ruleset, False)
    for path, rights in rules:
        try:
            fd = os.open(path, os.O_PATH | os.O_CLOEXEC)
        except OSError:
            continue                    # not there
        try:
            allowed = rights & handled if os.path.isdir(f"/proc/self/fd/{fd}") else rights & handled & FILE
            if _libc.syscall(ADD_RULE, ruleset, PATH_BENEATH, struct.pack("=Qi", allowed, fd), 0) < 0 \
                    and ctypes.get_errno() != errno.EBADFD:             # a pipe (/dev/stderr): no rules apply to it
                raise OSError(ctypes.get_errno(), "landlock_add_rule", str(path))
        except BaseException:
            os.close(ruleset)
            raise
        finally:
            os.close(fd)
    return ruleset


def _all_but(top: Path, hidden: Iterable[Path]) -> list[tuple[Path, int]]:
    """Rules for a folder without some files in it. Landlock only allows, and always all below a folder: so each folder
    on the way to such a file is given in parts. Names stay visible."""
    hidden = set(hidden)
    parents = {parent for file in hidden for parent in file.parents}
    if top not in parents:
        return [(top, ALL)]
    rules, split = [(top, READ_DIR)], [top]
    while split:
        try:
            entries = list(os.scandir(split.pop()))
        except OSError:
            continue
        for entry in entries:
            path = Path(entry.path)
            if entry.is_symlink() or path in hidden:        # what a link points to has its own rule
                continue
            if path in parents:
                split.append(path)
            else:
                rules.append((path, ALL))
    return rules


def _system() -> list[tuple[Path, int]]:
    hidden = [Path(os.path.realpath(file)) for pattern in IDENTITY for file in glob.glob(pattern)]
    return [rule for name in SYSTEM for rule in _all_but(Path("/", name), hidden)]


def _program(code: bytes) -> tuple[ctypes.Array, ctypes.Array]:
    """The instructions, and the struct sock_fprog that points to them."""
    buffer = ctypes.create_string_buffer(code, len(code))
    return buffer, ctypes.create_string_buffer(struct.pack("HP", len(code) // 8, ctypes.addressof(buffer)))


def _filter(internet: bool, guarded: bool = False) -> bytes:
    """seccomp-bpf: no sockets of the internet protocols (Android's kernel answers EACCES as well). `guarded`: connect()
    goes to the Starter (guard.py), which must be able to look into the process, so that stays allowed."""
    arch, sys_socket = ARCH[platform.machine()]
    load, equal, answer = 0x20, 0x15, 0x06                      # BPF_LD|W|ABS, BPF_JMP|JEQ|K, BPF_RET|K
    allow, refuse = 0x7FFF0000, 0x00050000                      # SECCOMP_RET_ALLOW, SECCOMP_RET_ERRNO
    program = [(load, 0, 0, 4), (equal, 1, 0, arch), (answer, 0, 0, refuse | errno.ENOSYS),
               (load, 0, 0, 0), (0x35, 0, 1, 0x40000000), (answer, 0, 0, refuse | errno.ENOSYS),    # JGE: x32's calls
               (equal, 0, 1, IO_URING_SETUP), (answer, 0, 0, refuse | errno.ENOSYS),
               (equal, 0, 4, IOCTL[platform.machine()]), (load, 0, 0, 24), (equal, 0, 1, SIOCGIFHWADDR),
               (answer, 0, 0, refuse | errno.EACCES), (load, 0, 0, 0)]
    if guarded:
        machine = platform.machine()
        program += [(equal, 0, 1, guard.CONNECT[machine]), (answer, 0, 0, guard.USER_NOTIF),
                    (equal, 0, 4, guard.PRCTL[machine]), (load, 0, 0, 16), (equal, 0, 1, guard.PR_SET_DUMPABLE),
                    (answer, 0, 0, refuse), (load, 0, 0, 0)]
    if not internet:
        program += [(equal, 0, 4, sys_socket), (load, 0, 0, 16), (equal, 1, 0, socket.AF_INET),
                    (equal, 0, 1, socket.AF_INET6), (answer, 0, 0, refuse | errno.EACCES)]
    program.append((answer, 0, 0, allow))
    return b"".join(struct.pack("HBBI", *line) for line in program)


def _sockets(folders: Iterable[Path], without: Iterable[Path]) -> list[Path]:
    """The sockets of the desktop that the Flatpak has: display, sound, system bus, ..."""
    out, left_out = [], {p.resolve() for p in without}
    for folder in folders:
        for where, dirs, files in os.walk(folder):
            # the host's files and the document portal hold thousands of files and no sockets
            dirs[:] = [d for d in dirs if d not in ("host", "doc")]
            for name in files:
                path = Path(where, name)
                if path.is_socket() and path.resolve() not in left_out:
                    out.append(path)
    return out


def app_folder(info: ApkInfo) -> str:
    """The name of the app's folder in Downloads."""
    return (re.sub(r"[/\x00-\x1f\"$`\\]", "", info.label).strip(" .") or info.package)[:80]


class Confined(isolation.Sandbox):
    """For one start of an app: its folders, the socket to the Starter, and apply() for the new process."""
    start = subprocess.Popen                    # what starts the app

    def __init__(self, paths: Paths, info: ApkInfo, app_id: str, env: Mapping[str, str], denied: Iterable[str],
                 files: Iterable[Path] = (), graphics: Mapping[str, str] | None = None,
                 microphone: Callable[[], bool] = lambda: False, alone: bool = True):
        super().__init__(paths, info.package, app_id, env)
        self.graphics = graphics or env         # the app's environment, which chooses GTK's renderer
        self.info, self.denied, self.files = info, tuple(denied), tuple(files)
        # the process IDs of two Flatpak instances are often the same
        name = secrets.token_hex(8)
        self.relay, self.bus, self.sound = (self.sockets / f"{name}.{end}" for end in ("relay", "bus", "sound"))
        self.microphone = microphone
        self.alone = alone                      # False: the app runs already and only gets a link from this start
        self._sound: sound.Sound | None = None
        self.saved: Path | None = None          # the app's folder in Downloads
        self.apply: Callable[[], None] | None = None
        self._guard: guard.Guard | None = None

    def open(self) -> None:
        self.sockets.mkdir(parents=True, exist_ok=True)
        if len(os.fsencode(self.relay)) > isolation.SUN_PATH_MAX:
            raise OSError(f"socket path too long for the app's sandbox: {self.relay}")
        self._prepare_home(self._desktop_config())
        # fontconfig's list of all fonts takes seconds to make; the Starter asks for fonts at each start and so keeps
        # it (androidroot.py). Read only for the app
        shared = self.paths.cache_home / "fontconfig"
        shared.mkdir(exist_ok=True)
        cache = self.home / "cache/fontconfig"
        if not cache.is_symlink():
            shutil.rmtree(cache, ignore_errors=True)
        isolation._link(cache, shared)
        shaders.copy_to(self.paths, self.graphics, self.home / "cache")
        self._start_proxy()
        self._start_relay()
        if self.alone:
            self.partners.open()
        if self._proxy is not None and (real := sound.server(self.env)) is not None:
            self._sound = sound.Sound(self.sound, real, self.microphone)
        self._close_in()

    def _close_in(self) -> None:
        if self._proxy is not None and landlock_version() < SOCKETS:
            self._guard = guard.Guard(self._closed(), self.sockets, (self.bus, self.relay, self.sound))
        self.apply = self._prepare(self._rules())

    def renew(self, denied: Iterable[str]) -> None:
        """The app starts again, and the user may have allowed more than at its first start."""
        os.close(self._ruleset_fd)
        self.apply = None
        self.denied = tuple(denied)
        self._prepare_home(self._desktop_config())
        self.apply = self._prepare(self._rules())

    def bus_rules(self) -> list[str]:
        """What the Flatpak may do on the session bus (its manifest and what Flatpak always allows), without
        org.freedesktop.portal.Flatpak."""
        info = configparser.ConfigParser(delimiters=("=",), interpolation=None)
        info.optionxform = str
        info.read("/.flatpak-info", encoding="utf-8")
        rules = ["--filter"]
        if name := self.env.get("FLATPAK_ID"):
            rules += [f"--own={name}", f"--own={name}.*"]
        if info.has_section("Session Bus Policy"):
            rules += [f"--{policy}={name}" for name, policy in info["Session Bus Policy"].items()
                      if policy in ("see", "talk", "own")]
        return [*rules, *(f"--talk=org.freedesktop.portal.{name}" for name in ("Desktop", "Documents", "IBus", "Fcitx"))]

    def spawn(self, request: dict, fds: list[int], caller: socket.socket) -> int:
        argv = request["spawn"]
        if self._proxy is None or not isinstance(argv, list) or not all(isinstance(a, str) for a in argv):
            raise ValueError("malformed request")
        wanted = webproc.Request(argv, online(self.info))
        if len(fds) != len(wanted.forward):
            raise ValueError("malformed request")
        rw, ro, _rw_try, _ro_try = self.exposed()
        if self._sound is not None:
            wanted.sound(self.sound)
            rw.append(self.sound)
        exposed = webproc.open_exposed(wanted.expose, rw, ro)
        try:
            return webproc.run(wanted, fds, exposed, caller, self.env["DBUS_SESSION_BUS_ADDRESS"])
        finally:
            for fd in (*exposed[0], *exposed[1]):
                os.close(fd)

    def _real_bus(self) -> Path:
        return Path(self.env["DBUS_SESSION_BUS_ADDRESS"].partition("path=")[2].partition(",")[0])

    def _closed(self) -> list[Path]:
        """The sockets that the app only gets behind a filter."""
        real = sound.server(self.env)
        return [self._real_bus(), *([real] if self._sound is not None and real is not None else [])]

    def _user_dirs(self) -> dict[str, Path]:
        home = Path(self.env.get("HOME", "/"))
        return isolation.user_dirs(Path(self.env.get("XDG_CONFIG_HOME") or home / ".config"), home)

    def _own_downloads(self, own: Path) -> None:
        own.mkdir(exist_ok=True)
        config = self.home / "config/user-dirs.dirs"           # where ATL and GLib look for the folder
        lines = [l for l in config.read_text(encoding="utf-8").splitlines() if "XDG_DOWNLOAD_DIR" not in l]
        config.write_text("\n".join([*lines, f'XDG_DOWNLOAD_DIR="{own}"', ""]), encoding="utf-8")

    def _folders(self) -> tuple[list[Path], list[Path]]:
        """The app's own folders and what it shares with all apps: (to write, to read)."""
        rw, ro, _rw_try, _ro_try = self.exposed()
        ro += [self.paths.cache_home / "fontconfig", androidroot.shared(self.paths)]
        home = Path(self.env.get("HOME", "/"))
        ro += [*self._desktop_config().values(), home / ".themes", home / ".local/share/themes",
               Path(__file__).resolve().parent.parent, *self.files]
        return rw, ro

    def _rules(self) -> list[tuple[Path, int]]:
        rw, ro = self._folders()
        rules = _system()
        # An older Flatpak gives all devices where a newer one gives the game controllers. The camera only comes
        # through the desktop, which asks the user
        rules += [(node, ALL) for node in Path("/dev").iterdir()
                  if not node.name.startswith(CAMERAS) and node.name != "snd" and not RECORDS.fullmatch(node.name)]
        # sound without a server, which the Flatpak gets as well
        may_record = has(self.info, self.denied, ("RECORD_AUDIO",))
        rules += [(Path("/dev/snd"), READ_DIR)]
        rules += [(node, ALL) for node in Path("/dev/snd").glob("*") if may_record or not RECORDS.fullmatch(node.name)]
        # GLib and GTK read what the Flatpak may do; without it GLib says that there is no network
        ro.append(Path("/.flatpak-info"))
        rules += [(p, READ) for p in ro] + [(p, ALL) for p in rw]
        if self._proxy is not None and self._guard is None:
            rules += [(p, CONNECT) for p in (self.bus, self.relay, self.sound, Path("/tmp/.X11-unix"),
                                             *_sockets((Path("/run"), Path(self.env.get("XDG_RUNTIME_DIR", "/run"))), self._closed()))]
        return rules + self._user_rules()

    def _user_rules(self) -> list[tuple[Path, int]]:
        """The user's folders, as the app is allowed them."""
        rules: list[tuple[Path, int]] = []
        for name, folder in self._user_dirs().items():
            if name not in MEDIA or not folder.is_dir():
                continue
            if name == "DOWNLOAD":
                self.saved = folder / app_folder(self.info)
            if has(self.info, self.denied, MEDIA[name]):
                rules.append((folder, ALL if name == "DOWNLOAD" else READ))
            elif name == "DOWNLOAD":
                try:
                    self._own_downloads(self.saved)
                    rules.append((self.saved, ALL))
                except (OSError, UnicodeError) as e:
                    print(f"apk-starter: no folder in Downloads for {self.pkg}: {e}", file=sys.stderr)
        return rules

    def _prepare(self, rules: list[tuple[Path, int]]) -> Callable[[], None]:
        """Everything is made here: between fork() and exec() only the three calls remain."""
        ruleset = _ruleset(rules, self._proxy is not None and self._guard is None)
        self._ruleset_fd = ruleset
        internet = online(self.info)
        buffer, program = _program(_filter(internet))
        guarded, guarded_program = _program(_filter(internet, True))
        prctl, syscall, zero, watch = _libc.prctl, _libc.syscall, ctypes.c_ulong(0), self._guard
        seccomp, flags = guard.SECCOMP[platform.machine()], ctypes.c_ulong(guard.NEW_LISTENER | guard.WAIT_KILLABLE)

        def apply() -> None:
            keep = buffer, guarded                              # the programs point into them
            if (prctl(PR_SET_NO_NEW_PRIVS, ctypes.c_ulong(1), zero, zero, zero)
                    or syscall(RESTRICT_SELF, ruleset, 0)):
                raise OSError(ctypes.get_errno(), "the app cannot be confined")
            listener = -1 if watch is None else syscall(seccomp, guard.SET_MODE_FILTER, flags, guarded_program)
            if listener >= 0:
                watch.hand_over(listener)
            # without a guard, or where a container around the Flatpak has one already: there can only be one
            elif prctl(PR_SET_SECCOMP, ctypes.c_ulong(2), program, zero, zero):
                raise OSError(ctypes.get_errno(), "the app cannot be confined")
            del keep
        return apply

    def child_env(self, env: Mapping[str, str]) -> dict[str, str]:
        kept = {k: env[k] for k in isolation.NOT_INHERITED if k in env and k != isolation.RELAY_ENV}
        if self.saved is not None:
            kept["ATL_SAVE_DIR"] = str(self.saved)
        if self._proxy is not None:
            kept["DBUS_SESSION_BUS_ADDRESS"] = f"unix:path={self.bus}"
            kept["PATH"] = f"{self.paths.prefix / WEBKIT}:{env.get('PATH', '/usr/bin')}"
        if self._sound is not None:
            kept["PULSE_SERVER"] = f"unix:{self.sound}"
        return {**super().child_env(env), **kept}

    def close(self) -> None:
        super().close()
        if self._guard is not None:
            self._guard.close()
            self._guard = None
        if self._sound is not None:
            self._sound.close()
            self._sound = None
            self.sound.unlink(missing_ok=True)
        if self.apply is not None:
            os.close(self._ruleset_fd)
            self.apply = None
        if self.saved is not None:
            try:
                self.saved.rmdir()                              # nothing was saved there
            except OSError:
                pass
