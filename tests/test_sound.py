"""sound.py between a client and a server that both speak the protocol by hand."""
import socket
import struct
import time

import pytest

from apk_starter import sound


def command(number, tag, *numbers, rest=b""):
    content = b"".join(b"L" + struct.pack(">I", n) for n in (number, tag, *numbers)) + rest
    return sound.HEAD.pack(len(content), sound.COMMAND, 0, 0, 0) + content


REFUSED = 15 + sound.HEAD.size


@pytest.fixture
def ends(tmp_path):
    """The app's end, the server's end, and the user's answer about the microphone."""
    listening = socket.socket(socket.AF_UNIX)
    listening.bind(str(tmp_path / "real"))
    listening.listen()
    allowed = []
    between = sound.Sound(tmp_path / "own", tmp_path / "real", lambda: bool(allowed))
    app = socket.socket(socket.AF_UNIX)
    app.connect(str(tmp_path / "own"))
    server, _address = listening.accept()
    for s in (app, server):
        s.settimeout(5)
    yield app, server, allowed
    for s in (app, server, listening, between):
        s.close()


def passes(app, server, packet, as_=None):
    app.sendall(packet)
    return server.recv(1 << 16) == (as_ or packet)


def refused(app, tag):
    return app.recv(1 << 16) == command(0, tag, sound.ACCESS)


def test_sound_passes_and_shared_memory_does_not(ends):
    app, server, _allowed = ends
    assert passes(app, server, command(8, 0, 0xC0000023, rest=b"cookie"), command(8, 0, 0x23, rest=b"cookie"))
    assert passes(app, server, sound.HEAD.pack(4, 7, 0, 0, 1) + b"\1\2\3\4")
    server.sendall(command(2, 0, 35))
    assert app.recv(1 << 16) == command(2, 0, 35)
    app.sendall(sound.HEAD.pack(4, 7, 0, 0, 0x80000000) + b"\1\2\3\4")
    assert server.recv(1) == b"" and app.recv(1) == b""


def test_a_packet_may_come_in_pieces(ends):
    app, server, _allowed = ends
    packet = command(20, 3)
    for i in range(len(packet)):
        app.sendall(packet[i:i + 1])
        time.sleep(0.001)
    assert server.recv(1 << 16) == packet


def test_recording_needs_the_user(ends):
    app, server, allowed = ends
    app.sendall(command(5, 4))
    assert refused(app, 4)
    allowed.append(True)
    assert passes(app, server, command(5, 5))


@pytest.mark.parametrize("number", [7, 26, 28, 30, 45, 48, 51, 67, 87, 90, 101, 103, 104, 500])
def test_nothing_of_the_server_or_other_programs(ends, number):
    app, server, allowed = ends
    allowed.append(True)
    app.sendall(command(number, 9))
    assert refused(app, 9)
    assert passes(app, server, command(20, 10))                     # and the server has not seen the other


def test_only_its_own_streams(ends):
    app, server, _allowed = ends
    app.sendall(command(37, 1, 77))
    assert refused(app, 1)
    assert passes(app, server, command(3, 2))
    server.sendall(command(2, 2, 0, 77))
    app.recv(1 << 16)
    assert passes(app, server, command(37, 3, 77))
    app.sendall(command(37, 4, 78))
    assert refused(app, 4)
