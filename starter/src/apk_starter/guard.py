"""Before Linux 7.1 Landlock lets a process connect to any socket it can name, also to the Flatpak's own session bus,
where org.freedesktop.portal.Flatpak starts programs outside of the app's area (confine.py). So there the kernel hands
each connect() of the app to the Starter (seccomp's user notification), which makes the connection itself, on the app's
socket, or refuses it. The app cannot exchange the address after the check, since the Starter works with its own copy.

A connection takes some 0.1 ms longer; nothing else gets slower. For the other side the Starter is the one that connects
(SO_PEERCRED): the same user, the same Flatpak, another process ID."""
import array
import ctypes
import errno
import os
import re
import select
import socket
import stat
import struct
import threading
from collections.abc import Iterable
from pathlib import Path

# linux/seccomp.h
SECCOMP = {"x86_64": 317, "aarch64": 277}                           # the system call
CONNECT = {"x86_64": 42, "aarch64": 203}
PRCTL = {"x86_64": 157, "aarch64": 167}
PR_SET_DUMPABLE = 4
SET_MODE_FILTER, NEW_LISTENER, WAIT_KILLABLE = 1, 1 << 3, 1 << 5    # the last one from Linux 5.19 on
USER_NOTIF = 0x7FC00000                                             # SECCOMP_RET_USER_NOTIF
RECV, SEND, ID_VALID = 0xC0502100, 0xC0182101, 0x40082102           # SECCOMP_IOCTL_NOTIF_...
REQUEST, REPLY = "=QIIiIQ6Q", "=QqiI"                               # struct seccomp_notif, seccomp_notif_resp
PIDFD_OPEN, PIDFD_GETFD = 434, 438
ADDRESS_MAX = 128                                                   # sizeof(struct sockaddr_storage)
X11 = b"/tmp/.X11-unix/X"

_libc = ctypes.CDLL(None, use_errno=True)


def _call(result: int) -> int:
    if result < 0:
        error = ctypes.get_errno()
        raise OSError(error, os.strerror(error))
    return result


class Guard:
    """`closed`: the sockets the app must not reach. `private`: a folder with sockets of which it may use `own` only."""

    def __init__(self, closed: Iterable[Path], private: Path, own: Iterable[Path]):
        self.closed = {(s.st_dev, s.st_ino) for s in (os.stat(p) for p in closed if p.exists())}
        self.private, self.own = private.resolve(), {private.resolve() / p.name for p in own}
        self._ours, self.childs = socket.socketpair(socket.AF_UNIX, socket.SOCK_SEQPACKET)
        threading.Thread(target=self._listeners, daemon=True).start()

    def close(self) -> None:
        self._ours.shutdown(socket.SHUT_RDWR)       # first: the thread closes it once the other end is gone
        self.childs.close()

    def hand_over(self, listener: int) -> None:
        """In the app's process, before exec()."""
        self.childs.sendmsg([b"x"], [(socket.SOL_SOCKET, socket.SCM_RIGHTS, struct.pack("i", listener))])

    def _listeners(self) -> None:
        with self._ours:
            while True:                                             # one for each start of the app (run.EXIT_RESTART)
                fds = array.array("i")
                data, extra, _flags, _from = self._ours.recvmsg(1, socket.CMSG_SPACE(4), socket.MSG_CMSG_CLOEXEC)
                if not data:
                    return
                for _level, _type, content in extra:
                    fds.frombytes(content)
                for fd in fds:
                    threading.Thread(target=self._watch, args=(fd,), daemon=True).start()

    def _watch(self, listener: int) -> None:
        poll = select.poll()
        poll.register(listener, select.POLLIN)
        try:
            while True:
                if not poll.poll()[0][1] & select.POLLIN:
                    return                                          # the last process with the filter has ended
                request = ctypes.create_string_buffer(struct.calcsize(REQUEST))
                if _libc.ioctl(listener, ctypes.c_ulong(RECV), request) < 0:
                    continue                                        # it has ended meanwhile
                own = os.dup(listener)
                # connect() may take minutes
                threading.Thread(target=self._answer, args=(own, struct.unpack(REQUEST, request.raw)), daemon=True).start()
        finally:
            os.close(listener)

    def _answer(self, listener: int, request: tuple) -> None:
        number, tid = request[0], request[1]
        fd, address, length = (request[6 + i] for i in range(3))
        try:
            try:
                self._connect(listener, number, tid, ctypes.c_int(fd & 0xFFFFFFFF).value, address, length & 0xFFFFFFFF)
                error = 0
            except OSError as e:
                error = e.errno or errno.EACCES
            _libc.ioctl(listener, ctypes.c_ulong(SEND), struct.pack(REPLY, number, 0, -error, 0))
        finally:
            os.close(listener)

    def _connect(self, listener: int, number: int, tid: int, fd: int, address: int, length: int) -> None:
        if not 2 <= length <= ADDRESS_MAX:
            raise OSError(errno.EINVAL, "address length")
        memory = os.open(f"/proc/{tid}/mem", os.O_RDONLY | os.O_CLOEXEC)
        try:
            content = os.pread(memory, length, address)
        except OSError:
            raise OSError(errno.EFAULT, "address") from None
        finally:
            os.close(memory)
        with open(f"/proc/{tid}/status", encoding="ascii", errors="replace") as f:
            pid = int(re.search(r"^Tgid:\s*(\d+)", f.read(), re.M)[1])
        process = _call(_libc.syscall(PIDFD_OPEN, pid, 0))
        try:
            # still the process that asked, and not another one that got its number?
            _call(_libc.ioctl(listener, ctypes.c_ulong(ID_VALID), struct.pack("Q", number)))
            its_socket = _call(_libc.syscall(PIDFD_GETFD, process, fd, 0))
        finally:
            os.close(process)
        try:
            if len(content) == length and content[:2] == struct.pack("H", socket.AF_UNIX) and length > 2:
                self._connect_unix(its_socket, content, pid, tid)
            else:
                _call(_libc.connect(its_socket, content, len(content)))
        finally:
            os.close(its_socket)

    def _connect_unix(self, its_socket: int, content: bytes, pid: int, tid: int) -> None:
        if content[2] == 0:                                         # a name instead of a file
            self._check_name(its_socket, content)
            _call(_libc.connect(its_socket, content, len(content)))
            return
        path = content[2:].partition(b"\0")[0]
        # as the app sees it
        for own, its in ((b"/proc/self/", b"/proc/%d/" % pid), (b"/proc/thread-self/", b"/proc/%d/task/%d/" % (pid, tid))):
            if path.startswith(own):
                path = its + path[len(own):]
        if not path.startswith(b"/"):
            path = b"/proc/%d/cwd/" % tid + path
        target = os.open(path, os.O_PATH | os.O_CLOEXEC)
        try:
            found = os.fstat(target)
            real = Path(os.readlink(f"/proc/self/fd/{target}"))
            if (found.st_dev, found.st_ino) in self.closed or real.parent == self.private and real not in self.own:
                raise OSError(errno.EACCES, "closed to the app")
            if not stat.S_ISSOCK(found.st_mode):
                raise OSError(errno.ECONNREFUSED, "no socket")
            checked = struct.pack("H", socket.AF_UNIX) + b"/proc/self/fd/%d\0" % target
            _call(_libc.connect(its_socket, checked, len(checked)))
        finally:
            os.close(target)

    @staticmethod
    def _check_name(its_socket: int, content: bytes) -> None:
        """The names of sockets are the whole computer's where the Flatpak has its network: from outside of the
        Flatpak only X11 is for the app, as on the file system."""
        if content[3:].startswith(X11):
            return
        with socket.socket(fileno=os.dup(its_socket)) as like, socket.socket(socket.AF_UNIX, like.type) as probe:
            _call(_libc.connect(probe.fileno(), content, len(content)))
            if like.type != socket.SOCK_DGRAM:
                pid = struct.unpack("3i", probe.getsockopt(socket.SOL_SOCKET, socket.SO_PEERCRED, 12))[0]
                if pid == 0:                                        # not one of this Flatpak's processes
                    raise OSError(errno.EACCES, "outside of the Flatpak")
