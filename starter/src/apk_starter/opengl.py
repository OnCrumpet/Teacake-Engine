"""Whether this computer's graphics chip can draw for GTK, which needs OpenGL 3.3 or OpenGL ES 3.0.

Older chips (the PinePhone's Mali-400, Intel's before 2010) have a driver but not that. GTK then draws with the
processor, as it does without a card, but the apps would not know and would prepare their pictures for a card. The same
goes for a computer whose only driver is Mesa's imitation of one, as in a virtual machine.

The answer is asked from the driver in a process of its own, once for each build of the engine and each driver."""
import ctypes
import os
import subprocess
import sys
from collections.abc import Mapping
from pathlib import Path

from .dexopt import _write, runtime_key
from .paths import Paths

SURFACELESS = 0x31DD                                    # EGL_PLATFORM_SURFACELESS_MESA: needs no window
API_ES, API_GL, GL_RENDERER = 0x30A0, 0x30A2, 0x1F01
MAJOR, MINOR, NONE = 0x3098, 0x30FB, 0x3038
IMITATIONS = (b"llvmpipe", b"softpipe", b"swrast")


def drivers(sys_drm: Path = Path("/sys/class/drm")) -> str:
    """The kernel's drivers of the graphics chips, which change with the hardware."""
    return " ".join(sorted({(d / "device/driver").resolve().name for d in sys_drm.glob("renderD*")}))


def too_old(paths: Paths, env: Mapping[str, str]) -> bool:
    """False as well when the driver gives no clear answer: GTK finds its own way then."""
    answer = paths.cache_home / "apk-starter" / "opengl"
    key = f"{runtime_key(paths)} {drivers()}"
    try:
        known, _, result = answer.read_text(encoding="utf-8").partition("\n")
        if known == key:
            return result == "old"
    except (OSError, UnicodeError):
        pass
    code = str(Path(__file__).resolve().parent.parent)
    try:
        done = subprocess.run([sys.executable, "-m", "apk_starter.opengl"], timeout=20, stdin=subprocess.DEVNULL,
                              stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, env={**env, "PYTHONPATH": code})
        result = done.stdout.decode(errors="replace").strip() if done.returncode == 0 else ""
    except (OSError, subprocess.SubprocessError):
        result = ""
    try:
        _write(answer, f"{key}\n{result}")
    except OSError:
        pass
    return result == "old"


def _ask() -> str:
    """"old", "new", or "" where no OpenGL of any age answers."""
    egl = ctypes.CDLL("libEGL.so.1")
    pointer, attributes = ctypes.c_void_p, ctypes.POINTER(ctypes.c_int)
    for name, result, arguments in (
            ("eglGetPlatformDisplay", pointer, [ctypes.c_uint, pointer, pointer]),
            ("eglInitialize", ctypes.c_uint, [pointer, pointer, pointer]),
            ("eglBindAPI", ctypes.c_uint, [ctypes.c_uint]),
            ("eglCreateContext", pointer, [pointer, pointer, pointer, attributes]),
            ("eglMakeCurrent", ctypes.c_uint, [pointer, pointer, pointer, pointer]),
            ("eglGetProcAddress", pointer, [ctypes.c_char_p])):
        function = getattr(egl, name)
        function.restype, function.argtypes = result, arguments
    display = egl.eglGetPlatformDisplay(SURFACELESS, None, None)
    if not display or not egl.eglInitialize(display, None, None):
        return ""

    def context(api: int, major: int, minor: int) -> int | None:
        egl.eglBindAPI(api)
        return egl.eglCreateContext(display, None, None, (ctypes.c_int * 5)(MAJOR, major, MINOR, minor, NONE))

    if not (found := context(API_GL, 3, 3) or context(API_ES, 3, 0)):
        return "old" if context(API_ES, 2, 0) else ""
    address = egl.eglGetProcAddress(b"glGetString")
    if not address or not egl.eglMakeCurrent(display, None, None, found):
        return ""
    renderer = ctypes.CFUNCTYPE(ctypes.c_char_p, ctypes.c_uint)(address)(GL_RENDERER) or b""
    return "old" if renderer.startswith(IMITATIONS) else "new"


if __name__ == "__main__":
    print(_ask())
    sys.stdout.flush()
    os._exit(0)                                         # a driver's clean-up is of no use here
