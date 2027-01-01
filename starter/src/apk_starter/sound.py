"""The sound server for one app: whoever may play sound there may also record the microphone and what other programs
play, see what they play, and load the server's modules. So the app talks to the Starter instead (confine.py), which
passes on what a player needs, and a recording only if the user allows the app the microphone. Even then it is one of
the microphone, not of what other programs play.

PulseAudio's protocol, which PipeWire speaks as well: packets with a head of five numbers, either a command (channel
0xFFFFFFFF; pulsecore/native-common.h, tagstruct.h) or sound. Shared memory is turned off when a client signs in, since it
would lead past the check; what it saves is one copy of the sound."""
import socket
import struct
import threading
from collections.abc import Callable, Iterator, Mapping
from pathlib import Path

HEAD = struct.Struct(">5I")                 # length, channel, offset (2), flags
COMMAND = 0xFFFFFFFF
SEEK_MODE = 0xFF                            # the flags of a packet with sound; the others are for shared memory
MAX_COMMAND, MAX_SOUND = 1 << 16, 1 << 24   # the server's own limit is the second one
CHUNK = 1 << 16
VERSION = 0xFFFF                            # AUTH: the upper bits offer shared memory
NO_ANSWER = 0xFFFFFFFF
ERROR, REPLY = 0, 2
ACCESS = 1                                  # PA_ERR_ACCESS

CREATE_PLAYBACK, CREATE_RECORD, AUTH = 3, 5, 8
ALLOWED = {
    CREATE_PLAYBACK, 4, 6, AUTH, 9,         # DELETE_PLAYBACK_, DELETE_RECORD_STREAM, SET_CLIENT_NAME
    10, 11, 12, 13, 14,                     # LOOKUP_SINK, LOOKUP_SOURCE, DRAIN_PLAYBACK_STREAM, STAT, GET_PLAYBACK_LATENCY
    15, 16, 17, 18, 19,                     # CREATE_, DELETE_, FINISH_UPLOAD_STREAM, PLAY_, REMOVE_SAMPLE
    20, 21, 22, 23, 24,                     # GET_SERVER_INFO, GET_SINK_INFO, .._LIST, GET_SOURCE_INFO, .._LIST
    35, 36, 39,                             # SUBSCRIBE, SET_SINK_VOLUME, SET_SINK_MUTE
    41, 42, 43, 46, 47,                     # CORK_, FLUSH_, TRIGGER_PLAYBACK_STREAM, SET_PLAYBACK_, SET_RECORD_STREAM_NAME
    57, 58, 59, 60,                         # GET_RECORD_LATENCY, CORK_, FLUSH_RECORD_STREAM, PREBUF_PLAYBACK_STREAM
    72, 73, 74, 75,                         # SET_.._STREAM_BUFFER_ATTR, UPDATE_.._STREAM_SAMPLE_RATE
    *range(80, 86),                         # UPDATE_.._PROPLIST, REMOVE_.._PROPLIST: its own streams and itself
}
MICROPHONE = {CREATE_RECORD, 38, 40}        # SET_SOURCE_VOLUME, SET_SOURCE_MUTE
OWN_PLAYBACK = {29, 37, 69}                 # GET_SINK_INPUT_INFO, SET_SINK_INPUT_VOLUME, .._MUTE: not other programs'
OWN_RECORD = {31, 98, 99}                   # GET_SOURCE_OUTPUT_INFO, SET_SOURCE_OUTPUT_VOLUME, .._MUTE
ANY = 0xFFFFFFFF
MONITOR = b".monitor"                       # the source with what a sink plays
# The properties of a recording, or of the program, which its streams inherit. PipeWire has some that lead to the sound of
# others (stream.capture.sink, target.object, node.target).
DESCRIBES = {CREATE_RECORD, 9, 80, 82}      # SET_CLIENT_NAME, UPDATE_RECORD_STREAM_PROPLIST, UPDATE_CLIENT_PROPLIST
PROPERTIES = (b"application.", b"media.", b"window.", b"event.")


def server(env: Mapping[str, str]) -> Path | None:
    """The socket of the sound server; None without one."""
    where = env.get("PULSE_SERVER", "")
    path = Path(where.removeprefix("unix:") if where else f"{env.get('XDG_RUNTIME_DIR', '')}/pulse/native")
    return path if path.is_absolute() and path.is_socket() else None


def _numbers(content: bytes, count: int) -> list[int] | None:
    """The first numbers of a command, each with the letter L before it."""
    if len(content) < 5 * count or any(content[5 * i] != ord("L") for i in range(count)):
        return None
    return [int.from_bytes(content[5 * i + 1:5 * i + 5], "big") for i in range(count)]


Value = int | bytes | bool | dict[bytes, bytes] | None


def _values(content: bytes) -> list[Value]:
    """All parts of a command (PulseAudio's tagstruct); ValueError if it is none."""
    at = 0

    def take(length: int) -> bytes:
        nonlocal at
        if at + length > len(content):
            raise ValueError("command cut off")
        at += length
        return content[at - length:at]

    def text() -> bytes:
        nonlocal at
        end = content.index(0, at)
        part, at = content[at:end], end + 1
        return part

    def properties() -> dict[bytes, bytes]:
        found = {}
        while (kind := take(1)) == b"t":
            key = text()
            length, again = take(5), take(5)
            if length[:1] != b"L" or again[:1] != b"x" or length[1:] != again[1:]:
                raise ValueError("no property")
            found[key] = take(int.from_bytes(length[1:], "big"))
        if kind != b"N":
            raise ValueError("no properties")
        return found

    def value() -> Value:
        kind = take(1)
        if kind in b"LV":
            return int.from_bytes(take(4), "big")
        if kind in b"RrTU":
            return int.from_bytes(take(8), "big")
        if kind == b"B":
            return take(1)[0]
        if kind in b"10":
            return kind == b"1"
        if kind == b"N":
            return None
        if kind == b"t":
            return text()
        if kind == b"a":                                    # the format of the samples
            return take(6)
        if kind in b"mv":                                   # the channels' places, their volumes
            return take(take(1)[0] * (1 if kind == b"m" else 4))
        if kind == b"x":
            return take(int.from_bytes(take(4), "big"))
        if kind == b"P":
            return properties()
        if kind == b"f":                                    # a format: its encoding and its properties
            value()
            value()
            return None
        raise ValueError("unknown part")

    values = []
    while at < len(content):
        values.append(value())
    return values


def _of_microphone(values: list[Value]) -> bool:
    """Does a CREATE_RECORD_STREAM ask for no more than a microphone? Its parts: command, tag, sample format, channels,
    number and name of the source; later the properties, and behind them the number of a program's sound to record."""
    if len(values) < 6 or values[4] != ANY:
        return False
    name = values[5]
    if name is not None and (not isinstance(name, bytes) or name.endswith(MONITOR) or name.startswith(b"@DEFAULT_MONITOR")):
        return False
    for i, part in enumerate(values):
        if isinstance(part, dict):
            return i + 1 < len(values) and values[i + 1] == ANY
    return True


def _packets(sock: socket.socket) -> Iterator[list[bytes]]:
    """What has arrived, in whole packets: each with its head."""
    waiting = bytearray()
    while data := sock.recv(CHUNK):
        waiting += data
        out, start = [], 0
        while len(waiting) - start >= HEAD.size:
            length, channel = struct.unpack_from(">2I", waiting, start)
            if length > (MAX_COMMAND if channel == COMMAND else MAX_SOUND):
                raise ValueError("packet too long")
            end = start + HEAD.size + length
            if end > len(waiting):
                break
            out.append(bytes(waiting[start:end]))
            start = end
        del waiting[:start]
        if out:
            yield out


class _Client:
    def __init__(self, app: socket.socket, server_: socket.socket, microphone: Callable[[], bool]):
        self.app, self.server, self.microphone = app, server_, microphone
        self.to_app = threading.Lock()                      # refusals come between the server's packets
        self.asked: dict[int, set[int]] = {}                # a new stream's request -> where its number goes
        self.playback: set[int] = set()
        self.record: set[int] = set()
        self.named: set[int] = set()                        # requests to record a source that the app names

    def run(self) -> None:
        threading.Thread(target=self._pass, args=(self._from_server,), daemon=True).start()
        self._pass(self._from_app)

    def _pass(self, direction: Callable[[], None]) -> None:
        try:
            direction()
        except (OSError, ValueError):
            pass
        for sock in (self.app, self.server):
            try:
                sock.shutdown(socket.SHUT_RDWR)             # also ends the other direction
            except OSError:
                pass

    def _from_app(self) -> None:
        for packets in _packets(self.app):
            out = []
            for packet in packets:
                _length, channel, _high, _low, flags = HEAD.unpack_from(packet)
                if channel != COMMAND:
                    if flags & ~SEEK_MODE:
                        raise ValueError("shared memory")
                    out.append(packet)
                elif (checked := self._checked(packet)) is not None:
                    out.append(checked)
            self.server.sendall(b"".join(out))

    def _checked(self, packet: bytes) -> bytes | None:
        content = packet[HEAD.size:]
        numbers = _numbers(content, 2)
        if numbers is None:
            raise ValueError("no command")
        command, tag = numbers
        if command == AUTH:
            version = _numbers(content, 3)
            if version is None:
                raise ValueError("no version")
            return packet[:HEAD.size + 11] + (version[2] & VERSION).to_bytes(4, "big") + packet[HEAD.size + 15:]
        if not self._allowed(command, content):
            if tag != NO_ANSWER:
                refusal = b"".join(b"L" + n.to_bytes(4, "big") for n in (ERROR, tag, ACCESS))
                with self.to_app:
                    self.app.sendall(HEAD.pack(len(refusal), COMMAND, 0, 0, 0) + refusal)
            return None
        if command in (CREATE_PLAYBACK, CREATE_RECORD):
            if command == CREATE_RECORD and _values(content)[5] not in (None, b"@DEFAULT_SOURCE@"):
                self.named.add(tag)
            self.asked[tag] = self.playback if command == CREATE_PLAYBACK else self.record
        return packet

    def _allowed(self, command: int, content: bytes) -> bool:
        if command in OWN_PLAYBACK or command in OWN_RECORD:
            numbers = _numbers(content, 3)
            return numbers is not None and numbers[2] in (self.playback if command in OWN_PLAYBACK else self.record)
        if command in DESCRIBES:
            values = _values(content)
            if any(not key.startswith(PROPERTIES) for part in values if isinstance(part, dict) for key in part) or \
                    command == CREATE_RECORD and not _of_microphone(values):
                return False
        return command in ALLOWED or command in MICROPHONE and self.microphone()

    def _from_server(self) -> None:
        for packets in _packets(self.server):
            if self.asked:
                for packet in packets:
                    self._new_stream(packet)
            with self.to_app:
                self.app.sendall(b"".join(packets))

    def _new_stream(self, packet: bytes) -> None:
        content = packet[HEAD.size:]
        if HEAD.unpack_from(packet)[1] != COMMAND or (numbers := _numbers(content, 2)) is None:
            return
        if numbers[0] in (ERROR, REPLY) and (streams := self.asked.pop(numbers[1], None)) is not None \
                and numbers[0] == REPLY and (stream := _numbers(content, 4)) is not None:
            streams.add(stream[3])                          # its channel, its number
            if numbers[1] in self.named:                    # a name can also mean the sound of a sink or a program
                self.named.discard(numbers[1])
                source = _values(content)[9:10]             # behind the sizes, the sample format and the channels
                if not source or not isinstance(source[0], bytes) or source[0].endswith(MONITOR):
                    raise ValueError("not a microphone")


class Sound:
    """Listens at `path` for the app, for as long as it runs. `microphone`: may it record now?"""

    def __init__(self, path: Path, real: Path, microphone: Callable[[], bool]):
        self.real, self.microphone = real, microphone
        self._listening = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM | socket.SOCK_CLOEXEC)
        self._listening.bind(str(path))
        self._listening.listen(8)
        threading.Thread(target=self._serve, daemon=True).start()

    def close(self) -> None:
        self._listening.close()

    def _serve(self) -> None:
        while True:
            try:
                app, _address = self._listening.accept()
            except OSError:
                return
            threading.Thread(target=self._handle, args=(app,), daemon=True).start()

    def _handle(self, app: socket.socket) -> None:
        with app, socket.socket(socket.AF_UNIX, socket.SOCK_STREAM | socket.SOCK_CLOEXEC) as real:
            try:
                real.connect(str(self.real))
                # The server lets in the user it runs for, whom the kernel names with each message. Just after it took the
                # connection the server is not ready to be told, unless this side asks for it as well.
                real.setsockopt(socket.SOL_SOCKET, socket.SO_PASSCRED, 1)
            except OSError:
                return
            _Client(app, real, self.microphone).run()
