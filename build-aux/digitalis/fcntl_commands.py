#!/usr/bin/env python3
"""fcntl_commands.py libberberis_arm64.so: lets ARM code use every command of fcntl(), in place.

GuestFcntl() (kernel_api/fcntl_emulation.cc) passes on the commands it knows and answers all others with ENOSYS. It does
not know the locks that belong to an open file (F_OFD_SETLK and the like), which SQLite written in Go takes: "disk I/O
error", and the app ends (ArrowLoop). On 64-bit ARM and x86 the commands have the same numbers and the same structures,
so what the function does not know can go to the system as it is; the kernel refuses what does not exist."""
import sys

ADDRESS = 0x284DA8                                      # default: if (tracing) Trace("Unknown fcntl command: %d")
BEFORE = b"\x48\x8b\x05\xf9\x95\x05\x00\x83\x38\xff"    # mov 0x595f9(%rip),%rax; cmpl $-1,(%rax)
AFTER = b"\x31\xc0\xeb\xdf"                             # xor %eax,%eax; jmp 0x284d8b: return fcntl(fd, cmd, arg_3)
TAIL = b"\x48\x83\xc4\x08\x5b\x5d\xe9"                  # what stands there


def main(path: str) -> None:
    data = open(path, "rb").read()
    if data[ADDRESS:ADDRESS + len(BEFORE)] != BEFORE or data[0x284D8B:0x284D8B + len(TAIL)] != TAIL:
        raise SystemExit(f"{path}: not the expected code at {ADDRESS:#x}; has Digitalis changed?")
    with open(path, "r+b") as file:
        file.seek(ADDRESS)
        file.write(AFTER)


main(sys.argv[1])
