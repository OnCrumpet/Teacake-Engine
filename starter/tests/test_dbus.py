"""dbus.py: the Starter's own small D-Bus client."""
import shutil
import subprocess

import pytest

from apk_starter import dbus


def both_ways(signature, *values):
    out = bytearray()
    for kind, value in zip(dbus._types(signature), values, strict=True):
        dbus._put(out, kind, value)
    back, at = [], 0
    for kind in dbus._types(signature):
        value, at = dbus._take(bytes(out), at, kind)
        back.append(value)
    assert at == len(out)
    return back


def test_values_come_back_as_they_were():
    assert dbus._types("ayaaya{uh}a{ss}ua{sv}") == ["ay", "aay", "a{uh}", "a{ss}", "u", "a{sv}"]
    assert both_ways("ayaaya{uh}a{ss}ua{sv}", b"/\0", [b"a\0", b"bcd\0"], {0: 3, 41: 4}, {"A": "ä=b", "": ""}, 20,
                     {"fds": ("ah", [0, 1]), "flags": ("u", 5), "names": ("as", ["x"])}) == [
        list(b"/\0"), [list(b"a\0"), list(b"bcd\0")], [(0, 3), (41, 4)], [("A", "ä=b"), ("", "")], 20,
        [("fds", [0, 1]), ("flags", 5), ("names", ["x"])]]
    assert both_ways("ya{sv}y", 1, {}, 2) == [1, [], 2]


def test_the_same_bytes_as_gnomes_bindings():
    try:
        from gi.repository import Gio, GLib
    except ImportError:
        pytest.skip("no GNOME bindings for this Python")
    values = (b"/\0", [b"atl\0", b"x.apk\0"], {0: 2, 1: 3}, {"A": "b"}, 20)
    options = {"sandbox-flags": 5, "sandbox-expose-fd": [0, 1]}
    made = GLib.Variant("(ayaaya{uh}a{ss}ua{sv})", (*values, {
        "sandbox-flags": GLib.Variant("u", 5), "sandbox-expose-fd": GLib.Variant("ah", [0, 1])}))
    message = Gio.DBusMessage.new_method_call(None, "/a", None, "B")
    message.set_serial(1)
    message.set_body(made)
    blob = bytes(message.to_blob(Gio.DBusCapabilityFlags.UNIX_FD_PASSING))
    out = bytearray()
    for kind, value in zip(dbus._types("ayaaya{uh}a{ss}ua{sv}"),
                           (*values, {"sandbox-flags": ("u", options["sandbox-flags"]),
                                      "sandbox-expose-fd": ("ah", options["sandbox-expose-fd"])}), strict=True):
        dbus._put(out, kind, value)
    assert blob.endswith(bytes(out))


CLIENT = """
import os
from apk_starter import dbus
with dbus.Bus(os.environ["DBUS_SESSION_BUS_ADDRESS"], timeout=10) as bus:
    D, P = "org.freedesktop.DBus", "/org/freedesktop/DBus"
    sender, (names,) = bus.call(D, P, D, "ListNames")
    assert sender == D and D in names
    bus.call(D, P, D, "AddMatch", "s", ["type='signal',member='NameOwnerChanged'"])
    bus.call(D, P, D, "RequestName", "su", ["org.example.A", 4])
    while not any(member == "NameOwnerChanged" and values[0] == "org.example.A" for _s, member, values in bus.signals):
        bus.receive()
    try:
        bus.call("org.example.Nobody", "/", "org.example.Nobody", "Hi")
    except dbus.Error as e:
        print("refused:", e)
"""


@pytest.mark.skipif(not shutil.which("dbus-run-session"), reason="no D-Bus here")
def test_calls_signals_and_errors_on_a_real_bus(tmp_path):
    import sys
    from pathlib import Path
    done = subprocess.run(["dbus-run-session", "--", sys.executable, "-c", CLIENT], capture_output=True, text=True,
                          timeout=30, env={"PATH": "/usr/bin:/bin", "HOME": str(tmp_path),
                                           "PYTHONPATH": str(Path(dbus.__file__).parent.parent)})
    assert done.returncode == 0 and "refused:" in done.stdout, done.stderr


def test_no_bus_is_an_error():
    for address in ("", "unix:path=/nonexistent", "tcp:host=x"):
        with pytest.raises(OSError):
            dbus.Bus(address)
