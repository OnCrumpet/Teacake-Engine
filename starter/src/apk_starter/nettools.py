"""Android's network programs that the runtime does not have, for apps that start them and read what they print:
ip (addr, link, route), ifconfig and ping. Run as a program of its own: nettools.py NAME ARGUMENTS."""
from __future__ import annotations

import ctypes
import ipaddress
import os
import select
import signal
import socket
import struct
import sys
import time

# linux/if.h
FLAGS = {1 << 0: "UP", 1 << 1: "BROADCAST", 1 << 3: "LOOPBACK", 1 << 4: "POINTOPOINT", 1 << 7: "NOARP",
         1 << 12: "MULTICAST", 1 << 16: "LOWER_UP"}
RUNNING, SIOCGIFMTU = 1 << 6, 0x8921


class _Sockaddr(ctypes.Structure):
    _fields_ = [("family", ctypes.c_ushort), ("data", ctypes.c_ubyte * 26)]


class _Ifaddrs(ctypes.Structure):
    pass


_Ifaddrs._fields_ = [("next", ctypes.POINTER(_Ifaddrs)), ("name", ctypes.c_char_p), ("flags", ctypes.c_uint),
                     ("addr", ctypes.POINTER(_Sockaddr)), ("netmask", ctypes.POINTER(_Sockaddr)),
                     ("other", ctypes.POINTER(_Sockaddr)), ("data", ctypes.c_void_p)]


def _address(at) -> ipaddress.IPv4Address | ipaddress.IPv6Address | None:
    if at and at.contents.family == socket.AF_INET:
        return ipaddress.IPv4Address(bytes(at.contents.data[2:6]))
    if at and at.contents.family == socket.AF_INET6:
        return ipaddress.IPv6Address(bytes(at.contents.data[6:22]))
    return None


def interfaces() -> dict[str, tuple[int, list]]:
    """Name: flags and [(address, prefix length, broadcast or other end)]. No hardware addresses: Android keeps
    those from apps."""
    libc = ctypes.CDLL(None, use_errno=True)
    first = ctypes.POINTER(_Ifaddrs)()
    if libc.getifaddrs(ctypes.byref(first)) != 0:
        return {}
    found: dict[str, tuple[int, list]] = {}
    entry = first
    while entry:
        e = entry.contents
        _flags, addresses = found.setdefault(os.fsdecode(e.name), (e.flags, []))
        address, mask = _address(e.addr), _address(e.netmask)
        if address and mask:
            addresses.append((address, int(mask).bit_count(), _address(e.other)))
        entry = e.next
    libc.freeifaddrs(first)
    return found


def _mtu(name: str) -> int:
    import fcntl
    with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as s:
        try:
            return struct.unpack_from("16xi", fcntl.ioctl(s, SIOCGIFMTU, struct.pack("16s24x", name.encode()[:15])))[0]
        except OSError:
            return 1500


def _index(name: str) -> int:
    try:
        return socket.if_nametoindex(name)
    except OSError:
        return 0


def _scope(address) -> str:
    return "host" if address.is_loopback else "link" if address.is_link_local else "global"


def ip(args: list[str]) -> int:
    family = 0
    while args and args[0].startswith("-"):
        option = args.pop(0)
        family = {"-4": 4, "-6": 6}.get(option, family)
        if option in ("-f", "-family") and args:
            family = {"inet": 4, "inet6": 6}.get(args.pop(0), 0)
    what = args.pop(0) if args else ""
    if args and args[0] in ("show", "list", "sh", "ls", "l", "s"):
        args.pop(0)
    if args and args[0] == "dev":
        args.pop(0)
    device = args[0] if args else None
    if what and "address".startswith(what) or what and "link".startswith(what):
        return _ip_address(family, device, addresses="address".startswith(what))
    if what and "route".startswith(what):
        return _ip_route(family)
    if what in ("rule", "neigh", "neighbor", "neighbour", "n"):
        print("request send failed: Permission denied", file=sys.stderr)    # as for every app on Android
        return 2
    print("Usage: ip [ -4 | -6 ] { address | link | route } [ show ] [ dev NAME ]", file=sys.stderr)
    return 255


def _ip_address(family: int, device: str | None, addresses: bool) -> int:
    known = interfaces()
    if device and device not in known:
        print(f'Device "{device}" does not exist.', file=sys.stderr)
        return 1
    for name, (flags, all_of_it) in sorted(known.items(), key=lambda i: _index(i[0])):
        its = [a for a in all_of_it if family in (0, a[0].version)]
        if device not in (None, name) or (family and addresses and not its):
            continue
        shown = ",".join(text for bit, text in FLAGS.items() if flags & bit)
        if flags & RUNNING and "LOWER_UP" not in shown:
            shown += ",LOWER_UP"
        state = "UNKNOWN" if "LOOPBACK" in shown else "UP" if flags & RUNNING else "DOWN"
        print(f"{_index(name)}: {name}: <{shown}> mtu {_mtu(name)} qdisc noqueue state {state} group default qlen 1000")
        for address, prefix, other in its if addresses else ():
            tail = f" brd {other}" if other and address.version == 4 and not address.is_loopback else ""
            word = "inet" if address.version == 4 else "inet6"
            label = f" {name}" if address.version == 4 else ""
            print(f"    {word} {address}/{prefix}{tail} scope {_scope(address)}{label}")
            print("       valid_lft forever preferred_lft forever")
    return 0


def _ip_route(family: int) -> int:
    if family == 6:
        return 0
    try:
        with open("/proc/net/route", encoding="ascii") as f:
            rows = [line.split() for line in f][1:]
    except OSError:
        return 0
    own = {name: next((a for a, _p, _o in its if a.version == 4), None) for name, (_f, its) in interfaces().items()}

    def number(text: str) -> ipaddress.IPv4Address:
        return ipaddress.IPv4Address(struct.pack("=I", int(text, 16)))
    for name, target, gateway, flags, _ref, _use, metric, mask, *_more in rows:
        if not int(flags, 16) & 1:
            continue
        prefix = int(number(mask)).bit_count()
        line = "default" if prefix == 0 else f"{number(target)}/{prefix}"
        if int(flags, 16) & 2:
            line += f" via {number(gateway)} dev {name}"
        else:
            line += f" dev {name} proto kernel scope link" + (f" src {own[name]}" if own.get(name) else "")
        print(line + (f" metric {metric}" if metric != "0" else ""))
    return 0


def ifconfig(args: list[str]) -> int:
    known = interfaces()
    wanted = next((a for a in args if not a.startswith("-")), None)
    if wanted and wanted not in known:
        print(f"ifconfig: {wanted}: No such device", file=sys.stderr)
        return 1
    for name, (flags, addresses) in sorted(known.items(), key=lambda i: _index(i[0])):
        if wanted not in (None, name) or not (wanted or "-a" in args or flags & 1):
            continue
        print(f"{name:<9} Link encap:{'Local Loopback' if flags & 8 else 'UNSPEC'}")
        for address, prefix, other in addresses:
            if address.version == 4:
                net = ipaddress.ip_network((address, prefix), strict=False)
                cast = f"  Bcast:{other}" if other and not address.is_loopback else ""
                print(f"          inet addr:{address}{cast}  Mask:{net.netmask}")
            else:
                print(f"          inet6 addr: {address}/{prefix} Scope: {_scope(address).capitalize()}")
        words = [w for bit, w in ((1, "UP"), (2, "BROADCAST"), (8, "LOOPBACK"), (64, "RUNNING"), (4096, "MULTICAST"))
                 if flags & bit]
        print(f"          {' '.join(words)}  MTU:{_mtu(name)}  Metric:1\n")
    return 0


def _checksum(data: bytes) -> int:
    total = sum(struct.unpack(f"!{len(data) // 2}H", data[:len(data) // 2 * 2]))
    total += data[-1] << 8 if len(data) % 2 else 0
    while total >> 16:
        total = (total & 0xffff) + (total >> 16)
    return ~total & 0xffff


def ping(args: list[str], six: bool = False) -> int:
    count, interval, wait, deadline, size, hops, quiet, host = 0, 1.0, 10.0, 0.0, 56, 0, False, None
    values = {"-c", "-i", "-W", "-w", "-s", "-t", "-I", "-p", "-Q", "-S", "-l", "-M", "-m", "-T"}
    rest = list(args)
    while rest:
        arg = rest.pop(0)
        if not arg.startswith("-") or arg == "-":
            host = arg
            continue
        option, value = arg[:2], arg[2:]
        if option in values and not value:
            if not rest:
                print(f"ping: option requires an argument -- '{option[1:]}'", file=sys.stderr)
                return 2
            value = rest.pop(0)
        try:
            if option == "-c":
                count = int(value)
            elif option == "-i":
                interval = max(0.2, float(value))
            elif option == "-W":
                wait = max(0.01, float(value))
            elif option == "-w":
                deadline = float(value)
            elif option == "-s":
                size = min(65507, max(0, int(value)))
            elif option == "-t":
                hops = int(value)
            elif arg == "-6":
                six = True
            elif arg == "-4":
                six = False
            elif "q" in arg:
                quiet = True
        except ValueError:
            print(f"ping: invalid argument: '{value}'", file=sys.stderr)
            return 1
    if host is None:
        print("ping: usage error: Destination address required", file=sys.stderr)
        return 2
    six = six or ":" in host
    family = socket.AF_INET6 if six else socket.AF_INET
    try:
        target = socket.getaddrinfo(host, None, family, socket.SOCK_DGRAM)[0][4]
    except OSError:
        print(f"ping: unknown host {host}", file=sys.stderr)
        return 2
    sock = None
    try:
        # the kind of ICMP socket that needs no rights, as on Android
        sock = socket.socket(family, socket.SOCK_DGRAM, socket.IPPROTO_ICMPV6 if six else socket.IPPROTO_ICMP)
        if hops:
            sock.setsockopt(*((socket.IPPROTO_IPV6, socket.IPV6_UNICAST_HOPS) if six
                              else (socket.IPPROTO_IP, socket.IP_TTL)), hops)
        if not six:
            sock.setsockopt(socket.IPPROTO_IP, socket.IP_RECVTTL if hasattr(socket, "IP_RECVTTL") else 12, 1)
    except PermissionError:
        pass                                               # net.ipv4.ping_group_range allows nobody: see _knock()
    except OSError as e:
        print(f"ping: socket: {e.strerror}", file=sys.stderr)
        return 2
    print(f"PING {host} ({target[0]}) {size}({size + 28}) bytes of data.", flush=True)
    start, sent, times = time.monotonic(), 0, []

    def stop(*_unused) -> None:
        raise KeyboardInterrupt
    signal.signal(signal.SIGTERM, stop)
    try:
        while (not count or sent < count) and not (deadline and time.monotonic() - start >= deadline):
            sent += 1
            if sock is None:
                begun = time.monotonic()
                if _knock(family, target, wait):
                    times.append((time.monotonic() - begun) * 1000)
                    if not quiet:
                        print(f"{size + 8} bytes from {target[0]}: icmp_seq={sent} ttl=64 time={times[-1]:.3g} ms",
                              flush=True)
                if not (count and sent == count):
                    time.sleep(max(0.0, interval - (time.monotonic() - begun)))
                continue
            body = bytes(i & 0xff for i in range(size))
            head = struct.pack("!BBHHH", 128 if six else 8, 0, 0, 0, sent & 0xffff)
            if not six:
                head = struct.pack("!BBHHH", 8, 0, _checksum(head + body), 0, sent & 0xffff)
            begun = time.monotonic()
            try:
                sock.sendto(head + body, target)
            except OSError as e:
                print(f"ping: sendmsg: {e.strerror}", flush=True)
            answered = _answer(sock, sent, begun, wait, target[0], quiet, times)
            if not (count and sent == count):
                time.sleep(max(0.0, interval - (time.monotonic() - begun) if answered else 0.0))
    except KeyboardInterrupt:
        pass
    lost = round(100 * (sent - len(times)) / sent) if sent else 0
    print(f"\n--- {host} ping statistics ---\n{sent} packets transmitted, {len(times)} received, {lost}% packet loss, "
          f"time {round((time.monotonic() - start) * 1000)}ms")
    if times:
        mean = sum(times) / len(times)
        spread = (sum((t - mean) ** 2 for t in times) / len(times)) ** .5
        print(f"rtt min/avg/max/mdev = {min(times):.3f}/{mean:.3f}/{max(times):.3f}/{spread:.3f} ms")
    return 0 if times else 1


def _knock(family: int, target: tuple, wait: float) -> bool:
    """Like InetAddress.isReachable() without ICMP: a computer that is there takes or refuses a connection."""
    with socket.socket(family, socket.SOCK_STREAM) as s:
        s.settimeout(wait)
        try:
            s.connect((target[0], 7, *target[2:]))
        except ConnectionRefusedError:
            pass
        except OSError:
            return False
    return True


def _answer(sock: socket.socket, number: int, begun: float, wait: float, target: str, quiet: bool,
            times: list[float]) -> bool:
    while (left := begun + wait - time.monotonic()) > 0:
        if not select.select([sock], [], [], left)[0]:
            return False
        try:
            data, extra, _flags, sender = sock.recvmsg(65535, 256)
        except OSError as e:                               # told through the socket: no route, port or host
            print(f"From {target} icmp_seq={number} {e.strerror}", flush=True)
            return True
        took = (time.monotonic() - begun) * 1000
        if len(data) < 8 or data[0] not in (0, 129) or struct.unpack_from("!H", data, 6)[0] != number & 0xffff:
            continue
        times.append(took)
        ttl = next((struct.unpack_from("=i", d)[0] for level, kind, d in extra
                    if level == socket.IPPROTO_IP and kind == socket.IP_TTL and len(d) >= 4), 64)
        if not quiet:
            print(f"{len(data)} bytes from {sender[0]}: icmp_seq={number} ttl={ttl} time={took:.3g} ms", flush=True)
        return True
    return False


PROGRAMS = {"ip": ip, "ifconfig": ifconfig, "ping": ping, "ping6": lambda args: ping(args, six=True)}


if __name__ == "__main__":
    try:
        sys.exit(PROGRAMS[sys.argv[1]](sys.argv[2:]))
    except BrokenPipeError:
        os._exit(1)
