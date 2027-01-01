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


def text(value):
    return b"N" if value is None else b"t" + value + b"\0"


def properties(**values):
    parts = [text(key.replace("_", ".").encode()) + b"L" + struct.pack(">I", len(value)) + b"x" + struct.pack(">I", len(value)) + value
             for key, value in values.items()]
    return b"P" + b"".join(parts) + b"N"


def recording(tag, source=None, number=sound.ANY, of=sound.ANY, **values):
    """CREATE_RECORD_STREAM as libpulse sends it (protocol 13)."""
    return command(5, tag, rest=b"a\3\1\0\0\xac\x44" + b"m\1\0" + b"L" + struct.pack(">I", number) + text(source) + b"L\xff\xff\xff\xff" + b"0"
                   + b"L\xff\xff\xff\xff" + b"0" * 7 + b"01" + properties(media_name=b"x\0", **values) + b"L" + struct.pack(">I", of))


def recorded(tag, source):
    return command(2, tag, 0, 5, 4096, 1024, rest=b"a\3\1\0\0\xac\x44" + b"m\1\0" + b"L\0\0\0\1" + text(source) + b"0")


def test_recording_needs_the_user(ends):
    app, server, allowed = ends
    app.sendall(recording(4))
    assert refused(app, 4)
    allowed.append(True)
    assert passes(app, server, recording(5))
    assert passes(app, server, recording(6, b"@DEFAULT_SOURCE@", application_name=b"y\0"))
    server.sendall(recorded(6, b"sink.monitor"))                    # what the user has set as the microphone
    assert app.recv(1 << 16) == recorded(6, b"sink.monitor")


def test_a_microphone_is_not_what_others_play(ends):
    app, server, allowed = ends
    allowed.append(True)
    for tag, wrong in enumerate([recording(0, b"sink.monitor"), recording(1, b"@DEFAULT_MONITOR@"), recording(2, number=3), recording(3, of=7),
                                 recording(4, stream_capture_sink=b"true\0"), recording(5, target_object=b"77\0"), command(5, 6)]):
        app.sendall(wrong)
        assert refused(app, tag)
    app.sendall(command(82, 8, 2, rest=properties(stream_capture_sink=b"true\0")))   # its streams inherit the program's
    assert refused(app, 8)
    assert passes(app, server, command(82, 9, 2, rest=properties(application_name=b"x\0")))


@pytest.mark.parametrize("source, passed", [(b"microphone", True), (b"sink.monitor", False), (None, False)])
def test_the_server_says_what_a_name_meant(ends, source, passed):
    app, server, allowed = ends
    allowed.append(True)
    assert passes(app, server, recording(1, b"name"))
    server.sendall(recorded(1, source))
    assert app.recv(1 << 16) == (recorded(1, source) if passed else b"")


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
