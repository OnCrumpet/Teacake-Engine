"""confine.py: what an app can and cannot reach. The kernel decides here, so the tests run real processes."""
import dataclasses
import os
import socket
import subprocess
import sys
from pathlib import Path

import pytest

from apk_starter import confine, webproc
from apk_starter.apkinfo import ApkInfo
from apk_starter.paths import Paths

pytestmark = pytest.mark.skipif(confine.landlock_version() < 2 or confine.platform.machine() not in confine.ARCH,
                                reason="this kernel has no Landlock")


def info(*permissions, label="Notes: a/b"):
    return ApkInfo(path=Path("x.apk"), package="org.example.notes", label=label, version_name="1", version_code=1,
                   min_sdk=21, target_sdk=35, icon=None, permissions=tuple("android.permission." + p for p in permissions))


@pytest.fixture
def home(tmp_path, monkeypatch):
    # /tmp belongs to the app in its sandbox, but these tests keep the "home" there
    monkeypatch.setattr(confine, "SYSTEM", tuple(s for s in confine.SYSTEM if s != "tmp"))
    home = tmp_path / "home"
    for name in ("Downloads", "Pictures", ".config", "data/data/org.example.notes", "data/data/org.example.bank",
                 "data/apps"):
        (home / name).mkdir(parents=True)
    for file in ("Downloads/tax.pdf", "Pictures/cat.jpg", "data/data/org.example.bank/key", "data/apps/a.apk", ".secret"):
        (home / file).write_text("content")
    (home / ".config/user-dirs.dirs").write_text(
        'XDG_DOWNLOAD_DIR="$HOME/Downloads"\nXDG_PICTURES_DIR="$HOME/Pictures"\n')
    return home


def run(home, app, script, denied=(), files=()):
    paths = Paths(home / "data", home / "cache", Path("/app"))
    env = {"HOME": str(home), "PATH": "/usr/bin:/bin"}
    with confine.Confined(paths, app, "id", env, denied, files) as confined:
        done = subprocess.run([sys.executable, "-c", script], env=confined.child_env(env), cwd="/",
                              preexec_fn=confined.apply, capture_output=True, text=True)
    return done.stdout.strip() or done.stderr.strip().rsplit("\n", 1)[-1]


def reading(path):
    return f"print(open({str(path)!r}).read())"


def test_reads_its_own_files_only(home):
    own = home / "data/data/org.example.notes/note"
    assert run(home, info(), f"open({str(own)!r}, 'w').write('mine'); {reading(own)}") == "mine"
    assert run(home, info(), reading(home / "data/apps/a.apk")) == "content"
    for file in ("data/data/org.example.bank/key", ".secret", "Pictures/cat.jpg", "Downloads/tax.pdf"):
        assert "PermissionError" in run(home, info(), reading(home / file)), file
    assert "PermissionError" in run(home, info(), f"open({str(home / 'data/apps/a.apk')!r}, 'w')")
    assert "PermissionError" in run(home, info(), f"import os; print(os.listdir({str(home / 'data/data')!r}))")


def test_programs_that_it_starts_are_confined_too(home):
    script = f"import subprocess; print(subprocess.run(['cat', {str(home / '.secret')!r}]).returncode)"
    assert run(home, info(), script) == "1"


def test_moves_files_between_its_folders(home):
    own = home / "data/data/org.example.notes"
    script = f"import os; os.makedirs({str(own / 'a')!r}); open({str(own / 'f')!r}, 'w'); " \
             f"os.rename({str(own / 'f')!r}, {str(own / 'a/f')!r}); print('moved')"
    assert run(home, info(), script) == "moved"


def test_the_users_files_need_the_permission(home):
    pictures = reading(home / "Pictures/cat.jpg")
    assert run(home, info("READ_MEDIA_IMAGES"), pictures) == "content"
    assert run(home, info("READ_EXTERNAL_STORAGE"), pictures) == "content"
    assert "PermissionError" in run(home, info("READ_MEDIA_AUDIO"), pictures)
    assert "PermissionError" in run(home, info("READ_MEDIA_IMAGES"), pictures,
                                    denied=["android.permission.READ_MEDIA_IMAGES"])
    assert "PermissionError" in run(home, info("READ_MEDIA_IMAGES"), f"open({str(home / 'Pictures/new')!r}, 'w')")
    assert run(home, info("WRITE_EXTERNAL_STORAGE"), reading(home / "Downloads/tax.pdf")) == "content"


def test_a_file_opened_with_the_app(home):
    assert run(home, info(), reading(home / "Downloads/tax.pdf"), files=[home / "Downloads/tax.pdf"]) == "content"


def test_a_folder_of_its_own_in_downloads(home):
    script = "import os; dirs = open(os.environ['XDG_CONFIG_HOME'] + '/user-dirs.dirs').read(); " \
             "folder = dirs.split('XDG_DOWNLOAD_DIR=\"')[1].split('\"')[0]; print(folder); {}"
    own = home / "Downloads/Notes: ab"
    assert run(home, info(), script.format("open(folder + '/saved', 'w')")) == str(own)
    assert (own / "saved").exists()
    (own / "saved").unlink()
    assert run(home, info(), script.format("pass")) == str(own)
    assert not own.exists()                             # nothing saved, no trace


def test_the_internet_needs_the_permission(home):
    script = "import socket; socket.socket(socket.{}); print('socket')"
    for family in ("AF_INET", "AF_INET6"):
        assert "PermissionError" in run(home, info(), script.format(family))
        assert run(home, info("INTERNET"), script.format(family)) in ("socket", "OSError: [Errno 97] Address family "
                                                                      "not supported by protocol")
    assert run(home, info(), script.format("AF_UNIX")) == "socket"
    page = dataclasses.replace(info(), web_page=True)       # its browser is the app itself here
    assert "PermissionError" not in run(home, page, script.format("AF_INET"))


def test_nothing_that_identifies_the_computer(home):
    script = """import fcntl, glob, socket, struct
for name in glob.glob("/sys/class/net/*"):
    try: print(open(name + "/address").read())
    except PermissionError: pass
    open(name + "/mtu").read()
    try: fcntl.ioctl(socket.socket(socket.AF_INET), 0x8927, struct.pack("40s", name[15:].encode())); print("ioctl")
    except PermissionError: pass
try: print(open("/etc/machine-id").read())
except (PermissionError, FileNotFoundError): pass
open("/etc/passwd").read()
print("end")"""
    assert run(home, info("INTERNET"), script) == "end"


def test_no_io_uring(home):
    script = "import ctypes; l = ctypes.CDLL(None, use_errno=True); print(l.syscall(425, 1, None), ctypes.get_errno())"
    assert run(home, info("INTERNET"), script) == "-1 38"


def test_glib_may_read_what_the_flatpak_can_do(home):
    """GLib takes the network for missing if it cannot read the file (GitNex, Breezy Weather)."""
    paths = Paths(home / "data", home / "cache", Path("/app"))
    confined = confine.Confined(paths, info(), "id", {"HOME": str(home)}, ())
    confined.sockets.mkdir(parents=True)
    confined._prepare_home(confined._desktop_config())
    assert (Path("/.flatpak-info"), confine.READ) in confined._rules()


def test_webkit_gets_a_sandbox_and_nothing_else():
    wanted = webproc.Request(["--watch-bus", "--sandbox", "--forward-fd=41", "--env=A=b=c", "--sandbox-flag=share-gpu",
                              "--sandbox-flag=allow-dbus", "--sandbox-expose-path-ro=/x", "--directory=/", "WebProcess",
                              "--sandbox-flag=share-sound"], internet=False)
    assert wanted.command == ["WebProcess", "--sandbox-flag=share-sound"]
    assert wanted.flags == webproc.SANDBOX | webproc.WATCH_BUS | webproc.NO_NETWORK
    assert (wanted.share, wanted.forward, wanted.env) == (4, [0, 1, 2, 41], {"A": "b=c"})
    assert wanted.expose == [("/x", False)]
    for argv in (["cat"], ["--host", "cat"], ["--sandbox"], ["--sandbox", "--app-path=/x", "cat"],
                 ["--", "--sandbox", "cat"]):
        with pytest.raises(ValueError):
            webproc.Request(argv, internet=True)


def test_webkit_sees_only_what_the_app_may_use(tmp_path):
    own, other = tmp_path / "own", tmp_path / "other"
    own.mkdir()
    other.mkdir()
    (own / "link").symlink_to(other)
    shared = tmp_path / "shared"
    shared.mkdir()
    rw, ro = webproc.open_exposed([(str(own), True), (str(own / "link"), True), (str(other), False), (str(shared), True),
                                   (str(shared), False), ("/this_path_doesnt_exist", False)], [own], [shared])
    assert [os.readlink(f"/proc/self/fd/{fd}") for fd in rw + ro] == [str(own), str(shared)]
    for fd in rw + ro:
        os.close(fd)


def test_only_the_filtered_bus(home, monkeypatch):
    """The Flatpak's own session bus, where org.freedesktop.portal.Flatpak would start anything, is out of reach."""
    with socket.socket(socket.AF_UNIX) as bus:
        bus.bind(str(home / "bus"))
        bus.listen()
        monkeypatch.setattr(confine.isolation.Sandbox, "_start_proxy",
                            lambda self: (setattr(self, "_proxy", subprocess.Popen(["true"])),
                                          setattr(self, "filtered", socket.socket(socket.AF_UNIX)),
                                          self.filtered.bind(str(self.bus)), self.filtered.listen()))
        script = f"import os, socket; socket.socket(socket.AF_UNIX).connect(" \
                 f"os.environ['DBUS_SESSION_BUS_ADDRESS'][10:]); print('filtered'); " \
                 f"socket.socket(socket.AF_UNIX).connect({str(home / 'bus')!r})"
        paths = Paths(home / "data", home / "cache", Path("/app"))
        env = {"HOME": str(home), "PATH": "/usr/bin:/bin", "DBUS_SESSION_BUS_ADDRESS": f"unix:path={home / 'bus'}"}
        with confine.Confined(paths, info(), "id", env, ()) as confined:
            done = subprocess.run([sys.executable, "-c", script], env=confined.child_env(env), cwd="/",
                                  preexec_fn=confined.apply, capture_output=True, text=True)
    assert done.stdout == "filtered\n" and "PermissionError" in done.stderr


@pytest.mark.skipif(confine.landlock_version() >= confine.SOCKETS, reason="Landlock does it from Linux 7.1 on")
def test_every_connection_is_looked_at(home, monkeypatch):
    """guard.py: no name leads to the real bus, and all other connections are as they were."""
    monkeypatch.setattr(confine.isolation.Sandbox, "_start_proxy",
                        lambda self: setattr(self, "_proxy", subprocess.Popen(["true"])))
    with socket.socket(socket.AF_UNIX) as bus, socket.create_server(("127.0.0.1", 0)) as server, \
            socket.socket(socket.AF_UNIX) as named:
        bus.bind(str(home / "bus"))
        bus.listen()
        named.bind("\0apk-starter-test-" + home.parent.name)
        named.listen()
        own = home / "data/data/org.example.notes"
        port = server.getsockname()[1]
        script = f"""
import ctypes, os, socket, subprocess, sys, threading
def go(address, family=socket.AF_UNIX, block=True):
    s = socket.socket(family)
    s.setblocking(block)
    try:
        s.connect(address)
        return "open"
    except OSError as e:
        return type(e).__name__
bus, own = {str(home / 'bus')!r}, {str(own)!r}
os.symlink(bus, own + "/link")
here = os.open({str(home)!r}, os.O_PATH)
print(go(bus), go(own + "/link"), go("/proc/self/root" + bus), go(f"/proc/self/fd/{{here}}/bus"), go(own + "/../../../bus"))
os.chdir({str(home)!r})
print(go("bus"), go("./bus"), go("/proc/self/cwd/bus"), go("/proc/thread-self/cwd/bus"))
mine = socket.socket(socket.AF_UNIX); mine.bind(own + "/mine"); mine.listen()
name = socket.socket(socket.AF_UNIX); name.bind("\\0mine-" + str(os.getpid())); name.listen()
os.chdir(own)
print(go(own + "/mine"), go("mine"), go("/proc/self/cwd/mine"), go("\\0mine-" + str(os.getpid())), go(own + "/none"))
print(go(("127.0.0.1", {port}), socket.AF_INET), go(("127.0.0.1", {port}), socket.AF_INET, False), go(("127.0.0.1", 1), socket.AF_INET))
child = "import socket; socket.socket(socket.AF_UNIX).connect(" + repr(bus) + ")"
print("PermissionError" in subprocess.run([sys.executable, "-c", child], capture_output=True, text=True).stderr)
l = ctypes.CDLL(None)
print(l.prctl(4, 0, 0, 0, 0), l.prctl(3, 0, 0, 0, 0), go("mine"))
"""
        app = info("INTERNET")
        paths = Paths(home / "data", home / "cache", Path("/app"))
        env = {"HOME": str(home), "PATH": "/usr/bin:/bin", "DBUS_SESSION_BUS_ADDRESS": f"unix:path={home / 'bus'}"}
        with confine.Confined(paths, app, "id", env, ()) as confined:
            for _again in range(2):                                 # as when the app starts itself again
                done = subprocess.run([sys.executable, "-c", script], env=confined.child_env(env), cwd="/",
                                      preexec_fn=confined.apply, capture_output=True, text=True)
                (own / "link").unlink()
                (own / "mine").unlink()
                assert done.stderr == "" and done.stdout.splitlines() == [
                    "PermissionError " * 4 + "PermissionError", "PermissionError " * 3 + "PermissionError",
                    "open open open open FileNotFoundError", "open BlockingIOError ConnectionRefusedError", "True", "0 1 open"]


def test_a_changing_address_does_not_help(home, monkeypatch):
    """The Starter connects to the address that it has read, whatever the app writes there meanwhile."""
    monkeypatch.setattr(confine.isolation.Sandbox, "_start_proxy",
                        lambda self: setattr(self, "_proxy", subprocess.Popen(["true"])))
    with socket.socket(socket.AF_UNIX) as bus:
        bus.bind(str(home / "bus"))
        bus.listen(500)
        bus.setblocking(False)
        own = home / "data/data/org.example.notes/mine"
        script = f"""
import ctypes, socket, struct, threading, time
l = ctypes.CDLL(None, use_errno=True)
good, bad = (struct.pack("H108s", 1, p.encode()) for p in ({str(own)!r}, {str(home / 'bus')!r}))
mine = socket.socket(socket.AF_UNIX); mine.bind({str(own)!r}); mine.listen(4000)
where = ctypes.create_string_buffer(good, 110)
stop = False
def change():
    while not stop:
        where[:110] = bad
        where[:110] = good
threads = [threading.Thread(target=change) for _ in range(2)]
[t.start() for t in threads]
results = set()
end = time.time() + 2
while time.time() < end:
    s = socket.socket(socket.AF_UNIX)
    results.add(0 if l.connect(s.fileno(), where, 110) == 0 else ctypes.get_errno())
stop = True
print(sorted(results - {{2, 111}}))
"""
        paths = Paths(home / "data", home / "cache", Path("/app"))
        env = {"HOME": str(home), "PATH": "/usr/bin:/bin", "DBUS_SESSION_BUS_ADDRESS": f"unix:path={home / 'bus'}"}
        with confine.Confined(paths, info(), "id", env, ()) as confined:
            done = subprocess.run([sys.executable, "-c", script], env=confined.child_env(env), cwd="/",
                                  preexec_fn=confined.apply, capture_output=True, text=True)
        assert done.stderr == "" and done.stdout.strip() in ("[0, 13]", "[0]", "[13]")
        with pytest.raises(BlockingIOError):                        # nobody has come through
            bus.accept()
