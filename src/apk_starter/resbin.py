"""Shared pieces of Android binary resources: chunk header and string pool."""
import struct

from .errors import ApkError
from .i18n import _

UTF8_FLAG = 0x100
Data = bytes | memoryview


def chunk_header(data: Data, pos: int) -> tuple[int, int, int]:
    """Return (type, header_size, size) of the chunk at pos, bounds-checked."""
    if pos < 0 or pos + 8 > len(data):
        raise ApkError(_("corrupt resource chunk at {offset}").format(offset=pos))
    ctype, hsize, size = struct.unpack_from("<HHI", data, pos)
    if size < 8 or hsize < 8 or hsize > size or pos + size > len(data):
        raise ApkError(_("corrupt resource chunk at {offset}").format(offset=pos))
    return ctype, hsize, size


class StringPool:
    """The strings of a string pool chunk, each decoded when it is asked for (a table can hold a million)."""

    def __init__(self, data: Data, pos: int):
        self._data, self._pos = data, pos
        try:
            ctype, hsize, size = chunk_header(data, pos)
            if ctype != 0x0001:
                raise self._corrupt()
            self._count, _styles, flags, start = struct.unpack_from("<4I", data, pos + 8)
        except struct.error as e:
            raise self._corrupt() from e
        self._offsets, self._base, self._end = pos + hsize, pos + start, pos + size
        self._utf8 = bool(flags & UTF8_FLAG)
        if self._offsets + 4 * self._count > self._end:
            raise self._corrupt()

    def _corrupt(self) -> ApkError:
        return ApkError(_("corrupt resource chunk at {offset}").format(offset=self._pos))

    def __len__(self) -> int:
        return self._count

    def __getitem__(self, index: int) -> str:
        if not 0 <= index < self._count:
            raise IndexError(index)
        data = self._data
        try:
            o = self._base + struct.unpack_from("<I", data, self._offsets + 4 * index)[0]
            if o >= self._end:
                raise self._corrupt()
            if self._utf8:
                n = data[o]
                o += 1
                if n & 0x80:
                    o += 1
                n = data[o]
                o += 1
                if n & 0x80:
                    n = ((n & 0x7F) << 8) | data[o]
                    o += 1
                return bytes(data[o:o + n]).decode("utf-8", errors="replace")
            n = struct.unpack_from("<H", data, o)[0]
            o += 2
            if n & 0x8000:
                n = ((n & 0x7FFF) << 16) | struct.unpack_from("<H", data, o)[0]
                o += 2
            if o + 2 * n > self._end:
                raise self._corrupt()
            return bytes(data[o:o + 2 * n]).decode("utf-16le", errors="replace")
        except (struct.error, IndexError) as e:
            raise self._corrupt() from e


def read_string_pool(data: Data, pos: int) -> list[str]:
    try:
        return list(StringPool(data, pos))
    except MemoryError as e:
        raise ApkError(_("corrupt resource chunk at {offset}").format(offset=pos)) from e
