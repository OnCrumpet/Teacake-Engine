#!/usr/bin/env python3
"""table_memory.py libberberis_arm64.so: makes the tables of Digitalis' translation cache start small, in place.

TableOfTables (runtime_primitives/table_of_tables.h) fills two memory files of kMemfdRegionSize with the default entry
when a process starts and maps its tables onto them piece by piece. Digitalis raised that size from 16 to 64 MB to
save mappings, so every process with ARM code held 128 MB, and took the time to write them, before it ran anything.
Here the size is 2 MB: 4 MB in all, for 32 mappings per 16 MB of ARM code instead of one. A big browser stays below
two thousand of them; the kernel allows 65530."""
import sys

OLD, NEW = (1 << 26).to_bytes(4, "little"), (1 << 21).to_bytes(4, "little")
MAIN = (1 << 27).to_bytes(4, "little")
MOV_ESI, MOV_EDX, CALL = b"\xbe", b"\xba", b"\xe8"
PLACES = [  # (code around the size, how often it is there)
    (MOV_ESI + OLD + MOV_EDX, OLD, b"", 2),  # CreateMemfdBackedMapOrDie(fd, kChildTableBytes, size)
    (MOV_ESI + MAIN + MOV_EDX, OLD, b"", 1),  # CreateMemfdBackedMapOrDie(fd, kTableSize * sizeof(T*), size)
    (MOV_ESI, OLD, CALL, 1),  # CreateAndFillMemfd("child", size, value)
    (MOV_ESI, OLD, b"\x48\x89\xc2" + CALL, 1),  # CreateAndFillMemfd("main", size, table)
]


def main(path: str) -> None:
    data = open(path, "rb").read()
    for before, size, after, count in PLACES:
        found = data.count(before + size + after)
        if found != count:
            raise SystemExit(f"{path}: {found} places instead of {count}; has Digitalis changed?")
        data = data.replace(before + size + after, before + NEW + after)
    with open(path, "r+b") as file:
        file.write(data)


main(sys.argv[1])
