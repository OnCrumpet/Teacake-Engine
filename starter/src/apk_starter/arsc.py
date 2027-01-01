"""resources.arsc reader: resolve a resource id to its string values per configuration."""
import struct
from collections.abc import Sequence
from dataclasses import dataclass

from .errors import ApkError
from .i18n import _
from .resbin import Data, StringPool, chunk_header

MAX_DEPTH = 8
MAX_STEPS = 10000


@dataclass(frozen=True)
class Config:
    language: str
    density: int
    sdk: int


class ResourceTable:
    """Reads only the entries that are asked for: the tables of large apps have a million of them."""

    def __init__(self, data: Data, strings: Sequence[str], types: dict[int, list["_Type"]]):
        self._data = data
        self._strings = strings
        self._types = types         # package and type of the resource id -> one per configuration

    def _values(self, res_id: int) -> list[tuple[Config, int, int]]:
        try:
            found = [(t.config, t.value(self._data, res_id & 0xFFFF)) for t in self._types.get(res_id >> 16, [])]
        except (struct.error, IndexError) as e:
            raise ApkError(_("corrupt resources.arsc")) from e
        return [(config, *value) for config, value in found if value]

    def resolve_strings(self, res_id: int) -> list[tuple[Config, str]]:
        steps = [0]
        return self._resolve(res_id, 0, steps)

    def resolve_values(self, res_id: int) -> list[tuple[Config, int, int, str | None]]:
        """Every value of the resource after following references: (config, data type, data, string or None)."""
        out: list[tuple[Config, int, int, str | None]] = []
        todo, seen = [res_id], set()
        while todo and len(seen) < MAX_STEPS:
            rid = todo.pop(0)
            if rid in seen:
                continue
            seen.add(rid)
            for cfg, dtype, data in self._values(rid):
                if dtype == 0x01:
                    todo.append(data)
                else:
                    out.append((cfg, dtype, data,
                                self._strings[data] if dtype == 0x03 and data < len(self._strings) else None))
        return out

    def _resolve(self, res_id: int, depth: int, steps: list[int]) -> list[tuple[Config, str]]:
        if depth > MAX_DEPTH:
            raise ApkError(_("resource reference loop"))
        out: list[tuple[Config, str]] = []
        for cfg, dtype, data in self._values(res_id):
            steps[0] += 1
            if steps[0] > MAX_STEPS:
                raise ApkError(_("resource reference loop"))
            if dtype == 0x03 and data < len(self._strings):
                out.append((cfg, self._strings[data]))
            elif dtype == 0x01:
                out.extend(self._resolve(data, depth + 1, steps))
        return out


def _config(data: Data, pos: int) -> Config:
    size = struct.unpack_from("<I", data, pos)[0]
    lang = ""
    if size >= 10:
        raw = bytes(data[pos + 8:pos + 10])
        if len(raw) == 2 and all(0x61 <= b <= 0x7A or 0x41 <= b <= 0x5A for b in raw):
            lang = raw.decode("ascii")
    density = struct.unpack_from("<H", data, pos + 14)[0] if size >= 16 else 0
    sdk = struct.unpack_from("<H", data, pos + 24)[0] if size >= 26 else 0
    return Config(lang, density, sdk)


@dataclass(frozen=True)
class _Type:
    """A type chunk: the values of one resource type for one configuration."""
    config: Config
    offsets: int            # where the list of offsets begins
    count: int
    flags: int
    entries: int
    end: int

    def _offset(self, data: Data, index: int) -> int | None:
        if self.flags & 0x01:       # sparse: (index u16, offset/4 u16), sorted by index
            low, high = 0, self.count
            while low < high:
                mid = (low + high) // 2
                i, offset = struct.unpack_from("<HH", data, self.offsets + 4 * mid)
                if i == index:
                    return offset * 4
                low, high = (mid + 1, high) if i < index else (low, mid)
            return None
        if index >= self.count:
            return None
        if self.flags & 0x02:       # offset16
            offset = struct.unpack_from("<H", data, self.offsets + 2 * index)[0]
            return None if offset == 0xFFFF else offset * 4
        offset = struct.unpack_from("<I", data, self.offsets + 4 * index)[0]
        return None if offset == 0xFFFFFFFF else offset

    def value(self, data: Data, index: int) -> tuple[int, int] | None:
        """(data type, data) of a simple entry"""
        offset = self._offset(data, index)
        if offset is None:
            return None
        e = self.entries + offset
        if e + 8 > self.end:
            raise ApkError(_("corrupt resources.arsc"))
        size, flags = struct.unpack_from("<HH", data, e)
        if flags & 0x08:            # compact
            return flags >> 8, struct.unpack_from("<I", data, e + 4)[0]
        if flags & 0x01:            # map entry
            return None
        if e + size + 8 > self.end:
            raise ApkError(_("corrupt resources.arsc"))
        return data[e + size + 3], struct.unpack_from("<I", data, e + size + 4)[0]


def parse_table(data: Data) -> ResourceTable:
    try:
        return _parse(data)
    except (struct.error, IndexError) as e:
        raise ApkError(_("corrupt resources.arsc")) from e


def _parse(data: Data) -> ResourceTable:
    ctype, hsize, size = chunk_header(data, 0)
    if ctype != 0x0002:
        raise ApkError(_("corrupt resources.arsc"))
    strings: Sequence[str] = ()
    types: dict[int, list[_Type]] = {}
    pos = hsize
    while pos + 8 <= size:
        t, hs, sz = chunk_header(data, pos)
        if t == 0x0001 and not strings:
            strings = StringPool(data, pos)
        elif t == 0x0200:
            _package(data, pos, hs, sz, types)
        pos += sz
    return ResourceTable(data, strings, types)


def _package(data: Data, pos: int, hs: int, sz: int, types: dict[int, list[_Type]]) -> None:
    pkg_id = struct.unpack_from("<I", data, pos + 8)[0]
    p = pos + hs
    end = pos + sz
    while p + 8 <= end:
        t, ths, tsz = chunk_header(data, p)
        if p + tsz > end:
            raise ApkError(_("corrupt resources.arsc"))
        if t == 0x0201:
            type_id, chunk = _type(data, p, ths, tsz)
            types.setdefault(pkg_id << 8 | type_id, []).append(chunk)
        p += tsz


def _type(data: Data, pos: int, hs: int, sz: int) -> tuple[int, _Type]:
    type_id, flags = struct.unpack_from("<BB", data, pos + 8)
    n, estart = struct.unpack_from("<II", data, pos + 12)
    width = 2 if flags & 0x02 and not flags & 0x01 else 4
    if estart > sz or estart < hs or hs + n * width > sz:
        raise ApkError(_("corrupt resources.arsc"))
    return type_id, _Type(_config(data, pos + 20), pos + hs, n, flags, pos + estart, pos + sz)
