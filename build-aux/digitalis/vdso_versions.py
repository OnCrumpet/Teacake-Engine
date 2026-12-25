#!/usr/bin/env python3
"""vdso_versions.py libnative_bridge_vdso.so: gives Digitalis' vdso for arm64 a table of symbol versions, in place.

Go's runtime looks for the kernel's functions in the vdso of every program and reads that table without checking
whether there is one (src/runtime/vdso_linux.go: vdsoFindVersion), so a program written in Go died at start. The table
names only the library itself (VER_FLG_BASE), so that Go finds no version of the kernel and uses system calls."""
import struct
import sys

DT_FLAGS, DT_SONAME, DT_STRTAB, DT_FLAGS_1, DT_VERSYM, DT_VERDEF = 30, 14, 5, 0x6FFFFFFB, 0x6FFFFFF0, 0x6FFFFFFC


def main(path: str) -> None:
    data = bytearray(open(path, "rb").read())
    phoff, = struct.unpack_from("<Q", data, 32)
    phnum, = struct.unpack_from("<H", data, 56)
    headers = [(phoff + i * 56, *struct.unpack_from("<IIQQQQQQ", data, phoff + i * 56)) for i in range(phnum)]
    first = next(h for h in headers if h[1] == 1)
    second = next(h for h in headers if h[1] == 1 and h[3] > first[3])
    dynamic = next(h for h in headers if h[1] == 2)
    entries = {struct.unpack_from("<Q", data, o)[0]: o for o in range(dynamic[3], dynamic[3] + dynamic[6], 16)}
    if DT_VERDEF in entries:
        return
    names, = struct.unpack_from("<Q", data, entries[DT_STRTAB] + 8)
    soname, = struct.unpack_from("<Q", data, entries[DT_SONAME] + 8)
    symbols, = struct.unpack_from("<Q", data, entries[6] + 8)
    hashes, = struct.unpack_from("<Q", data, entries[4] + 8)
    base = first[4] - first[3]  # address of the file's start
    count, = struct.unpack_from("<I", data, hashes - base + 4)  # nchain: the number of symbols
    assert symbols and dynamic[3] >= second[3]

    text = data[names + soname - base:].split(b"\0", 1)[0]
    value = 0
    for c in text:  # the hash of the System V ABI
        value = (value << 4) + c
        value = (value ^ (value >> 24 & 0xF0)) & 0x0FFFFFFF
    verdef = struct.pack("<HHHHIII", 1, 1, 1, 1, value, 20, 0) + struct.pack("<II", soname, 0)
    versym = struct.pack(f"<{count}H", 0, *[1] * (count - 1))
    offset = (first[3] + first[6] + 7) & ~7  # behind the first segment, whose page has room
    table = verdef + versym
    assert offset + len(table) <= second[3] and not any(data[offset:offset + len(table)])
    data[offset:offset + len(table)] = table
    size = offset + len(table) - first[3]
    struct.pack_into("<QQ", data, first[0] + 32, size, size)
    # its flags say only that symbols are bound at once, which it has none of
    struct.pack_into("<QQ", data, entries[DT_FLAGS], DT_VERDEF, base + offset)
    struct.pack_into("<QQ", data, entries[DT_FLAGS_1], DT_VERSYM, base + offset + len(verdef))
    open(path, "wb").write(data)


main(sys.argv[1])
