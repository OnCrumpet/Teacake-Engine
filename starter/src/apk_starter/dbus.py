"""A small D-Bus client for the few calls that the Starter makes while an app starts.

GNOME's bindings (gi) take longer to load than all the rest of the Starter together: 0.3 s on an old server, and more
than a second on a slow phone. Everything that shows a window or runs in the background uses them as before."""
import os
import socket
import struct
from collections.abc import Sequence
from urllib.parse import unquote

RETURN, ERROR, SIGNAL = 2, 3, 4
PATH, INTERFACE, MEMBER, REPLY, DESTINATION, SENDER, SIGNATURE, FDS = 1, 2, 3, 5, 6, 7, 8, 9
ALIGNED = {"y": 1, "g": 1, "v": 1, "b": 4, "u": 4, "h": 4, "s": 4, "o": 4, "a": 4, "(": 8, "{": 8}
MAX_MESSAGE = 1 << 27


class Error(OSError):
    """What the other side, or the bus, says is wrong."""


def _types(signature: str) -> list[str]:
    """The complete types of a signature: "ua{ss}v" holds "u", "a{ss}" and "v"."""
    out, start, depth = [], 0, 0
    for i, c in enumerate(signature):
        depth += (c in "({") - (c in ")}")
        if depth == 0 and c != "a":
            out.append(signature[start:i + 1])
            start = i + 1
    return out


def _put(out: bytearray, kind: str, value) -> None:
    c = kind[0]
    out.extend(bytes(-len(out) % ALIGNED[c]))
    if c == "y":
        out.append(value)
    elif c in "buh":
        out.extend(struct.pack("<I", value))
    elif c in "so":
        raw = os.fsencode(value)
        out.extend(struct.pack("<I", len(raw)) + raw + b"\0")
    elif c == "g":
        out.extend(bytes([len(value)]) + value.encode() + b"\0")
    elif c == "v":
        inner, content = value
        _put(out, "g", inner)
        _put(out, inner, content)
    elif c == "a":
        out.extend(bytes(4))
        size = len(out) - 4
        out.extend(bytes(-len(out) % ALIGNED[kind[1]]))         # not part of the length
        start = len(out)
        if kind == "ay":
            out.extend(value)
        else:
            for item in value.items() if kind[1] == "{" else value:
                _put(out, kind[1:], item)
        struct.pack_into("<I", out, size, len(out) - start)
    else:
        for inner, item in zip(_types(kind[1:-1]), value, strict=True):
            _put(out, inner, item)


def _take(data: bytes, at: int, kind: str) -> tuple:
    """(the value, where the next one may start)"""
    c = kind[0]
    at += -at % ALIGNED[c]
    if c == "y":
        return data[at], at + 1
    if c in "buh":
        return struct.unpack_from("<I", data, at)[0], at + 4
    if c in "so":
        end = at + 4 + struct.unpack_from("<I", data, at)[0]
        return os.fsdecode(data[at + 4:end]), end + 1
    if c == "g":
        end = at + 1 + data[at]
        return data[at + 1:end].decode(), end + 1
    if c == "v":
        inner, at = _take(data, at, "g")
        return _take(data, at, inner)
    if c == "a":
        size = struct.unpack_from("<I", data, at)[0]
        at += 4
        at += -at % ALIGNED[kind[1]]
        end, items = at + size, []
        while at < end:
            item, at = _take(data, at, kind[1:])
            items.append(item)
        return items, at
    values = []
    for inner in _types(kind[1:-1]):
        value, at = _take(data, at, inner)
        values.append(value)
    return tuple(values), at


class Bus:
    """One connection of its own. Only one thread may use it."""

    def __init__(self, address: str, timeout: float | None = None):
        self.signals: list[tuple[str, str, tuple]] = []         # sender, member, values: what has arrived so far
        self._serial = 0
        self._read = bytearray()
        self.socket = self._connect(address, timeout)
        try:
            self._send(b"\0AUTH EXTERNAL " + str(os.geteuid()).encode().hex().encode() + b"\r\n")
            self._expect(b"OK ")
            self._send(b"NEGOTIATE_UNIX_FD\r\n")
            self._expect(b"AGREE_UNIX_FD")
            self._send(b"BEGIN\r\n")
            self.call("org.freedesktop.DBus", "/org/freedesktop/DBus", "org.freedesktop.DBus", "Hello")
        except BaseException:
            self.close()
            raise

    def __enter__(self) -> "Bus":
        return self

    def __exit__(self, *_exc) -> None:
        self.close()

    def close(self) -> None:
        self.socket.close()

    @staticmethod
    def _connect(address: str, timeout: float | None) -> socket.socket:
        error: OSError = Error(f"not an address of a bus: {address}")
        for one in address.split(";"):
            kind, _, rest = one.partition(":")
            parts = dict(p.split("=", 1) for p in rest.split(",") if "=" in p)
            path = unquote(parts["path"]) if "path" in parts else "\0" + unquote(parts.get("abstract", ""))
            if kind != "unix" or path == "\0":
                continue
            s = socket.socket(socket.AF_UNIX)
            s.settimeout(timeout)
            try:
                s.connect(path)
                return s
            except OSError as e:
                s.close()
                error = e
        raise error

    def _send(self, data: bytes, fds: Sequence[int] = ()) -> None:
        with_files = [(socket.SOL_SOCKET, socket.SCM_RIGHTS, struct.pack(f"{len(fds)}i", *fds))] if fds else []
        sent = self.socket.sendmsg([data], with_files)
        self.socket.sendall(data[sent:])

    def _more(self) -> None:
        if not (new := self.socket.recv(65536)):
            raise Error("the bus closed the connection")
        self._read += new

    def _expect(self, start: bytes) -> None:
        while b"\r\n" not in self._read:
            self._more()
        line, _, rest = bytes(self._read).partition(b"\r\n")
        self._read = bytearray(rest)
        if not line.startswith(start):
            raise Error(f"the bus refuses: {line.decode(errors='replace')}")

    def call(self, destination: str, path: str, interface: str, member: str, signature: str = "", values: Sequence = (),
             fds: Sequence[int] = ()) -> tuple[str, tuple]:
        """(who answered, the answer's values)"""
        self._serial += 1
        serial = self._serial
        body = bytearray()
        for kind, value in zip(_types(signature), values, strict=True):
            _put(body, kind, value)
        fields = [(PATH, ("o", path)), (INTERFACE, ("s", interface)), (MEMBER, ("s", member)),
                  (DESTINATION, ("s", destination))]
        if signature:
            fields.append((SIGNATURE, ("g", signature)))
        if fds:
            fields.append((FDS, ("u", len(fds))))
        head = bytearray(struct.pack("<cBBBII", b"l", 1, 0, 1, len(body), serial))
        _put(head, "a(yv)", fields)
        head.extend(bytes(-len(head) % 8))
        self._send(bytes(head + body), fds)
        while True:
            kind, fields, answer = self._message()
            if kind in (RETURN, ERROR) and fields.get(REPLY) == serial:
                if kind == ERROR:
                    raise Error(str(answer[0]) if answer else "the call failed")
                return fields.get(SENDER, ""), answer

    def receive(self) -> None:
        """Waits for one message; a signal is in signals afterwards."""
        self._message()

    def pending(self) -> bool:
        """Whether a message has arrived whole: the socket would not show it any more."""
        return len(self._read) >= 16 and len(self._read) >= self._size()

    def _size(self) -> int:
        body, _serial, fields = struct.unpack_from("<III" if self._read[:1] == b"l" else ">III", self._read, 4)
        size = 16 + fields + -fields % 8 + body
        if size > MAX_MESSAGE:
            raise Error("a message too long")
        return size

    def _message(self) -> tuple[int, dict, tuple]:
        while not self.pending():
            self._more()
        size = self._size()
        data = bytes(self._read[:size])
        del self._read[:size]
        if data[:1] != b"l":                                    # from a program of the other byte order: none that we ask
            return 0, {}, ()
        (_order, kind, _flags, _version, length, _serial, fields), _end = _take(data, 0, "(yyyyuua(yv))")
        named = dict(fields)
        values, at, body = [], 0, data[size - length:]
        for one in _types(named.get(SIGNATURE, "")):
            value, at = _take(body, at, one)
            values.append(value)
        if kind == SIGNAL:
            self.signals.append((named.get(SENDER, ""), named.get(MEMBER, ""), tuple(values)))
        return kind, named, tuple(values)
