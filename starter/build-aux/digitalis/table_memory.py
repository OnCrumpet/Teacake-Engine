#!/usr/bin/env python3
"""table_memory.py libberberis_arm64.so: makes the table of Digitalis' translation cache small, in place.

TableOfTables (runtime_primitives/table_of_tables.h) finds the translation of every ARM address. Two things in it
cost memory in each process with ARM code, which a computer with 4 GB cannot spare for a browser with five of them:

It fills two memory files of kMemfdRegionSize with the default entry when the process starts and maps its tables onto
them piece by piece. Digitalis raised that size from 16 to 64 MB to save mappings: 128 MB, and the time to write them,
before any ARM code runs. Here it is 2 MB: 4 MB in all, for 9 mappings per 16 MB of ARM code instead of one. The
kernel allows a process 65530.

It has an entry of 4 bytes for every byte of ARM code, though an instruction starts at every fourth byte only: a page
of the table, 4 KB, served 1 KB of code and was three quarters empty. Here an entry starts at the byte of the table
that has the instruction's number instead of four times that number, so the table is a quarter as long."""
import sys

REGION = (1 << 21).to_bytes(4, "little")                # kMemfdRegionSize
CHILD = ((1 << 24) + (1 << 21)).to_bytes(4, "little")   # kChildTableBytes; the last entries may reach over 16 MB
OLD = (1 << 26).to_bytes(4, "little")                   # both

PATCHES = [  # (address, before, after)
    # new child table: CreateMemfdBackedMapOrDie(fd, kChildTableBytes, kMemfdRegionSize)
    (0x8559B, b"\xbe" + OLD, b"\xbe" + CHILD),
    (0x855A0, b"\xba" + OLD, b"\xba" + REGION),
    (0x856AF, b"\xbe" + OLD, b"\xbe" + REGION),         # CreateAndFillMemfd("child", kMemfdRegionSize, value)
    # TableOfTables(): the default child table, CreateAndFillMemfd("main", kMemfdRegionSize, ...), the main table
    (0x268F01, b"\xbe" + OLD, b"\xbe" + CHILD),
    (0x268F06, b"\xba" + OLD, b"\xba" + REGION),
    (0x268F20, b"\xbe" + OLD, b"\xbe" + REGION),
    (0x268F35, b"\xba" + OLD, b"\xba" + REGION),
    (0x268F70, b"\xbe" + OLD, b"\xbe" + CHILD),         # MprotectOrDie(default_table_, kChildTableBytes, PROT_READ)
    # &main_table_[high][low]: scale 1 instead of 4
    (0x854CB, b"\x42\x8b\x34\xb0", b"\x42\x8b\x34\x30"),            # ExecuteGuest: mov (%rax,%r14,4),%esi
    (0x870AC, b"\x42\x8b\x04\xb8", b"\x42\x8b\x04\x38"),            # translator: mov (%rax,%r15,4),%eax
    (0x1870D5, b"\x4a\x8d\x14\xb0", b"\x4a\x8d\x14\x30"),           # EmitDirectDispatch: lea (%rax,%r14,4),%rdx
    (0x1D90DC, b"\x42\x8b\x04\xa0", b"\x42\x8b\x04\x20"),           # InterpretBatch: mov (%rax,%r12,4),%eax
    (0x26901B, b"\x4e\x8d\x2c\xb8", b"\x4e\x8d\x2c\x38"),           # AddAndLockForTranslation: lea (%rax,%r15,4),%r13
    (0x269686, b"\x4e\x8d\x3c\xa0", b"\x4e\x8d\x3c\x20"),           # AddAndLockForWrapping: lea (%rax,%r12,4),%r15
    (0x26A330, b"\xf0\x42\x0f\xb1\x34\xa2", b"\xf0\x42\x0f\xb1\x34\x22"),  # SetStop: lock cmpxchg %esi,(%rdx,%r12,4)
    # EmitIndirectDispatch: Movl(scratch2, {.base, .index, .scale = kTimesFour}), the scale in bits 16 to 23
    (0x186D71, b"\x48\x81\xc2\x00\x00\x02\x00", b"\x48\x81\xc2\x00\x00\x00\x00"),
]


def main(path: str) -> None:
    data = bytearray(open(path, "rb").read())
    for address, before, after in PATCHES:              # the code's addresses are its places in the file
        if data[address:address + len(before)] != before:
            raise SystemExit(f"{path}: not the expected code at {address:#x}; has Digitalis changed?")
        data[address:address + len(after)] = after
    with open(path, "r+b") as file:
        file.write(data)


main(sys.argv[1])
