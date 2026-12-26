#!/usr/bin/env python3
"""guest_libart.py libnativehelper.so libart.so: the library in which arm64 code looks for Android's Java machine.

Rust code without a JNI_OnLoad() of its own (the crate jvm-getter, in Matrix clients) goes through the loaded libraries
for a libart.so and reads JNI_GetCreatedJavaVMs() from the symbol table of its file. Digitalis' libnativehelper.so for
arm64 has that function; its copy gets the dynamic symbols listed as the symbol table that such code reads."""
import struct
import sys

SHT_SYMTAB, SHT_DYNSYM = 2, 11


def main(source: str, target: str) -> None:
    data = bytearray(open(source, "rb").read())
    shoff, = struct.unpack_from("<Q", data, 40)
    shentsize, shnum = struct.unpack_from("<HH", data, 58)
    types = {offset: struct.unpack_from("<I", data, offset + 4)[0] for offset in range(shoff, shoff + shnum * shentsize, shentsize)}
    assert b"\0JNI_GetCreatedJavaVMs\0" in data
    if SHT_SYMTAB not in types.values():
        offset, = [offset for offset, kind in types.items() if kind == SHT_DYNSYM]
        struct.pack_into("<I", data, offset + 4, SHT_SYMTAB)
    open(target, "wb").write(data)


main(sys.argv[1], sys.argv[2])
