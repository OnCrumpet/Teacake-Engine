"""Compile ahead of time, like Android's install dexopt (installd/dex2oat, NativeLibraryHelper).

Without this, ART does all of it inside the first start of an app (8.4 s for JW Library): it generates the
boot image, compiles ATL's jars and the app (filter speed), and ATL unpacks the native libraries.
Here the same files are put where ART and ATL look for them, so the first start only loads them:

- runtime (shared by all apps, once per Flatpak build, unless the build brought it along): ART itself (`dalvikvm`, same image location and
  class path as ATL) checks the boot image and api-impl.jar and generates them if missing or invalid;
  ghax.jar is compiled with dex2oat.
- app: dex2oat with the class loader context ATL loads it with (its PathClassLoader, then api-impl.jar), written to a
  temporary directory and renamed into place, so a running app keeps its mapped files.
- native libraries: lib/<abi>/* to <data>/<pkg>/<pkg>.apk_/lib/<instruction set>/, newer than the APK, so ATL skips them.

Every path and argument is spelled exactly as ART/ATL spell them (see rundgang/startzeit-2026-11-01):
ART only takes a file whose name and recorded class loader context match its own."""
import configparser
import contextlib
import dataclasses
import fcntl
import hashlib
import json
import os
import platform
import shutil
import signal
import struct
import subprocess
import tempfile
import time
import zipfile
import zlib
from collections.abc import Callable, Iterator, Mapping
from pathlib import Path, PurePosixPath
from typing import IO

from . import splits
from .errors import StarterError
from .i18n import _
from .paths import Paths

FLATPAK_INFO = Path("/.flatpak-info")
# ART's instruction set for this computer's processor (platform.machine()) and the features ART passes for it to
# dex2oat (Runtime::AddCurrentRuntimeFeaturesAsDex2OatArguments: InstructionSetFeatures::FromCppDefines() of its build)
ISAS = {"x86_64": ("x86_64", "-ssse3,-sse4.1,-sse4.2,-avx,-avx2,-popcnt"),
        "aarch64": ("arm64", "a53,-crc,-lse,-fp16,-dotprod")}
FULL = "speed"          # what ART uses without a filter, i.e. the code quality apps had so far
PROFILED = "speed-profile"  # in place of FULL for an app that brings a baseline profile, as on Android
QUICK = "verify"        # Android's install filter without a profile: no AOT code, 6x faster to make
STALE_TMP_S = 3600
PAUSE_POLL_S = 0.2      # how often a running compile looks whether an app is being started


class DexoptError(StarterError):
    log = ""     # everything the compiler wrote, where it is known


def _dex_dir(paths: Paths) -> str:
    # ATL and ART find their jars relative to libart.so: dladdr() path + "/../java/dex", not normalised
    return f"{paths.prefix}/lib/art/../java/dex"


def jar(paths: Paths, name: str) -> str:
    return f"{_dex_dir(paths)}/android_translation_layer/{name}"


def boot_image(paths: Paths) -> str:
    return f"{_dex_dir(paths)}/art/oat/boot.art"


def app_context(paths: Paths) -> str:
    """ATLLoadedApp: PathClassLoader(app.apk[:parts]) whose parent loads api-impl.jar; ghax.jar comes first only with
    ATL_GHAX=1 (ATLToggles, off since ATL 2ed45fdd), which the starter never sets. Another context makes ART reject
    the compiled code and compile the app again at its start."""
    return f"PCL[];PCL[{jar(paths, 'api-impl.jar')}]"


def dalvik_cache(paths: Paths, env: Mapping[str, str] | None = None) -> Path:
    """art_standalone GetDalvikCache(): $ANDROID_DATA/dalvik-cache, else $XDG_CACHE_HOME/art."""
    data = (env if env is not None else os.environ).get("ANDROID_DATA")
    return (Path(data) / "dalvik-cache" if data else paths.cache_home / "art") / ISAS[platform.machine()][0]


def cache_file(paths: Paths, location: str, env: Mapping[str, str] | None = None) -> Path:
    """GetDalvikCacheFilename()."""
    name = location[1:]
    if not name.endswith((".dex", ".art", ".oat")):
        name += "/classes.dex"
    return dalvik_cache(paths, env) / name.replace("/", "@")


def _vdex(oat: Path) -> Path:
    return oat.with_name(oat.name[:-len(oat.suffix)] + ".vdex")


def runtime_key(paths: Paths) -> str:
    """Changes with every Flatpak build (the commit); outside a Flatpak with the build-info file."""
    cp = configparser.ConfigParser(interpolation=None, strict=False)
    try:
        cp.read(FLATPAK_INFO, encoding="utf-8")
        commit = cp.get("Instance", "app-commit", fallback="")
    except (OSError, configparser.Error, UnicodeError):
        commit = ""
    if commit:
        return commit
    try:
        raw = paths.build_info().read_bytes()
    except OSError:
        raw = b""
    return "build-info-" + hashlib.sha256(raw).hexdigest()[:16]


def _state_dir(paths: Paths) -> Path:
    return paths.cache_home / "apk-starter" / "dexopt"


def _marker(paths: Paths) -> Path:
    return _state_dir(paths) / "runtime"


def _state_file(paths: Paths, location: str) -> Path:
    return _state_dir(paths) / (cache_file(paths, location).name + ".json")


@contextlib.contextmanager
def _flock(path: Path, blocking: bool = True) -> Iterator[bool]:
    path.parent.mkdir(parents=True, exist_ok=True)
    with open(path, "a") as fd:
        try:
            fcntl.flock(fd, fcntl.LOCK_EX | (0 if blocking else fcntl.LOCK_NB))
        except BlockingIOError:
            yield False
            return
        yield True


def _write(path: Path, text: str) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    tmp = path.with_name(f"{path.name}.{os.getpid()}.tmp")
    tmp.write_text(text, encoding="utf-8")
    os.replace(tmp, path)


def _urgent_dir(paths: Paths) -> Path:
    return paths.cache_home / "apk-starter" / "locks" / "urgent"


@contextlib.contextmanager
def urgent(paths: Paths, location: str) -> Iterator[None]:
    """The app at `location` is being started: every other compile (also of other Flatpak instances, which
    see each other only through files) is paused while this is held, and goes on afterwards."""
    with _flock(_urgent_dir(paths) / (cache_file(paths, location).name + ".lock"), blocking=False):
        yield


def _held(marker: Path) -> bool:
    with contextlib.suppress(OSError), open(marker, "a") as fd:
        try:
            fcntl.flock(fd, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError:
            return True
    return False


def urgent_active(paths: Paths, own: str | None = None) -> bool:
    """Is an app being started, other than the one at `own`? No while that one is being started itself: its compile is
    the one that is wanted, and two apps started at the same time would stop each other for good."""
    mine = _urgent_dir(paths) / (cache_file(paths, own).name + ".lock") if own is not None else None
    if mine is not None and mine.exists() and _held(mine):
        return False
    return any(marker != mine and _held(marker) for marker in _urgent_dir(paths).glob("*.lock"))


def _run(cmd: list[str], env: Mapping[str, str], idle: bool = False,
         paused: Callable[[], bool] | None = None) -> subprocess.CompletedProcess:
    """`paused`: asked every PAUSE_POLL_S; while it says yes the program is stopped (SIGSTOP), see urgent()."""
    def lower_priority() -> None:
        with contextlib.suppress(OSError, AttributeError):
            os.sched_setscheduler(0, os.SCHED_IDLE, os.sched_param(0))
        with contextlib.suppress(OSError):
            os.nice(19)
    try:
        proc = subprocess.Popen(cmd, env=dict(env), stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL,
                                stderr=subprocess.PIPE, preexec_fn=lower_priority if idle else None)
    except OSError as e:
        raise DexoptError(_("cannot run {program}: {reason}").format(program=cmd[0], reason=e.strerror)) from None
    stopped = False
    try:
        while True:
            try:
                _out, err = proc.communicate(timeout=PAUSE_POLL_S if paused is not None else None)
                break
            except subprocess.TimeoutExpired:
                if (want := paused()) != stopped:
                    with contextlib.suppress(OSError):
                        proc.send_signal(signal.SIGSTOP if want else signal.SIGCONT)
                    stopped = want
    except BaseException:
        proc.kill()
        proc.wait()
        raise
    return subprocess.CompletedProcess(cmd, proc.returncode, b"", err)


def _failure(proc: subprocess.CompletedProcess) -> str:
    lines = [l for l in proc.stderr.decode("utf-8", "replace").splitlines() if l.strip()]
    return lines[-1].strip() if lines else f"exit {proc.returncode}"


BASELINE = "assets/dexopt/baseline.prof"
PROFILE_LIMIT = 32 << 20        # of the unpacked profile; the largest seen has under 1 MB


def baseline_profile(location: str) -> bytes | None:
    """The app's list of the methods that matter (AndroidX profileinstaller writes it for ART), as a profile of the
    APK at `location`; None if there is none for this ART (format 010).

    Its dex files are called "base.apk" or "classes2.dex" there; ART looks for "<file name of the APK>[!classes2.dex]"
    (ProfileCompilationInfo::GetProfileDexFileKey()). Everything else stays as it is, and dex2oat checks it."""
    try:
        with zipfile.ZipFile(location) as z:
            info = z.getinfo(BASELINE)
            if info.file_size > PROFILE_LIMIT:
                return None
            raw = z.read(info)
        count, unpacked, packed = struct.unpack_from("<BII", raw, 8)
        if raw[:8] != b"pro\x00010\x00" or unpacked > PROFILE_LIMIT:
            return None
        body = zlib.decompressobj().decompress(raw[17:17 + packed], PROFILE_LIMIT)
        name, pos, heads = os.path.basename(location), 0, b""
        for _index in range(count):
            size, classes, methods, checksum, ids = struct.unpack_from("<HHIII", body, pos)
            dex = body[pos + 16:pos + 16 + size].decode("utf-8").rpartition("!")[2].rpartition(":")[2]
            pos += 16 + size
            key = (name if dex == "classes.dex" or dex.endswith(".apk") else f"{name}!{dex}").encode()
            heads += struct.pack("<HHIII", len(key), classes, methods, checksum, ids) + key
        if len(body) != unpacked or pos > len(body):
            return None
    except (OSError, KeyError, ValueError, RuntimeError, EOFError, struct.error, zlib.error, zipfile.BadZipFile):
        return None
    body = heads + body[pos:]
    packed_body = zlib.compress(body, 1)
    return raw[:8] + struct.pack("<BII", count, len(body), len(packed_body)) + packed_body


def _dex2oat(paths: Paths, env: Mapping[str, str], location: str, context: str, flt: str, idle: bool,
             keep: Callable[[], bool] = lambda: True, pausable: bool = True, profile: bytes | None = None) -> bool:
    """Compile into a private directory next to the target, then rename: never rewrite a mapped file.
    False if `keep()` said no after the compile (somebody else was faster): nothing is replaced.
    `pausable`: stopped while another app is being started (urgent()); not for the runtime, which every start needs."""
    out = cache_file(paths, location, env)
    out.parent.mkdir(parents=True, exist_ok=True)
    tmp = out.parent / f".apk-starter-{os.getpid()}-{time.monotonic_ns()}"
    _clean_tmp(out.parent)
    tmp.mkdir()
    alive = open(tmp / "lock", "w")
    fcntl.flock(alive, fcntl.LOCK_EX)
    isa, features = ISAS[platform.machine()]
    jobs = len(os.sched_getaffinity(0))
    if idle:                                        # next to a running app: half of the processor, less memory
        jobs = max(1, jobs // 2)
    try:
        more = []
        if idle:                                    # as installd does: big apps' tables in a file the kernel can write out
            more.append(f"--swap-file={tmp / 'swap'}")
        if profile is not None:
            (tmp / "profile").write_bytes(profile)
            more.append(f"--profile-file={tmp / 'profile'}")
        proc = _run(["dex2oat", f"--dex-file={location}", f"--oat-file={tmp / out.name}",
                     f"--instruction-set={isa}", f"--instruction-set-features={features}", "--host",
                     f"--boot-image={boot_image(paths)}", f"--class-loader-context={context}",
                     f"--compiler-filter={flt}", f"-j{jobs}", *more],
                    env, idle, (lambda: urgent_active(paths, own=location)) if pausable else None)
        if proc.returncode != 0 or not (tmp / out.name).is_file():
            raise DexoptError(_failure(proc))
        if not keep():
            return False
        if _vdex(tmp / out.name).is_file():
            os.replace(_vdex(tmp / out.name), _vdex(out))
        os.replace(tmp / out.name, out)
        return True
    finally:
        shutil.rmtree(tmp, ignore_errors=True)
        alive.close()


def _clean_tmp(cache: Path) -> None:
    """Temp dirs of compiles that were killed (Flatpak ends all processes of an instance with its main one): nobody holds
    their lock. Up to 75 MB each, for every app that was closed while its code was still being compiled."""
    with contextlib.suppress(OSError):
        for d in cache.glob(".apk-starter-*"):
            with contextlib.suppress(OSError):
                lock = d / "lock"
                dead = not _held(lock) if lock.exists() else time.time() - d.stat().st_mtime > STALE_TMP_S
                if dead:
                    shutil.rmtree(d, ignore_errors=True)


def _shipped_files(paths: Paths) -> dict[str, Path]:
    """Where ART looks for ready-made code before the user's cache: next to the jars (GetSystemImageFilename(),
    DexLocationToOdexFilename())."""
    isa = ISAS[platform.machine()][0]
    dex = paths.prefix / "lib/java/dex"
    atl = dex / "android_translation_layer/oat" / isa
    return {boot_image(paths): dex / "art/oat" / isa / "boot.art",
            jar(paths, "api-impl.jar"): atl / "api-impl.odex", jar(paths, "ghax.jar"): atl / "ghax.odex"}


def shipped(paths: Paths) -> bool:
    """The build brought the runtime's code along (ship_runtime()). It suits every computer the build runs on:
    dex2oat gets the processor features of the build, not of the computer."""
    return all(f.is_file() for f in _shipped_files(paths).values())


def ship_runtime(paths: Paths) -> None:
    """At the end of a Flatpak build: generate the runtime's code once for everybody. On a slow computer it takes a
    minute, and 130 MB for each user."""
    with tempfile.TemporaryDirectory() as tmp:
        env = {k: v for k, v in os.environ.items() if k != "ANDROID_DATA"} | {"XDG_CACHE_HOME": tmp, "HOME": tmp}
        there = dataclasses.replace(paths, cache_home=Path(tmp))
        for f in _shipped_files(paths).values():
            shutil.rmtree(f.parent, ignore_errors=True)
        try:
            ensure_runtime(there, env, print)
        except DexoptError as e:
            # seen once on GitHub's ARM machines: the compiler ended without a readable reason
            print(f"{e}\n{e.log}\nOnce more:", flush=True)
            ensure_runtime(there, env, print)
        for location, target in _shipped_files(paths).items():
            made = cache_file(there, location, env)
            target.parent.mkdir(parents=True, exist_ok=True)
            if target.suffix == ".odex":
                shutil.move(made, target)
                shutil.move(_vdex(made), _vdex(target))
                continue
            folder = made.name[:-len(target.name)]                  # one image for each jar of the class path
            for f in list(made.parent.glob("*")):
                if f.name.startswith(folder) and f.is_file():
                    shutil.move(f, target.parent / f.name[len(folder):])


def _forget_generated(paths: Paths, env: Mapping[str, str]) -> None:
    """What an earlier build without shipped code generated; nobody reads it any more."""
    if not _marker(paths).is_file():
        return
    prefix = f"{_dex_dir(paths)}/"[1:].replace("/", "@")
    for f in list(dalvik_cache(paths, env).glob("*")):
        if f.name.startswith(prefix) and f.is_file():
            f.unlink(missing_ok=True)
    _marker(paths).unlink(missing_ok=True)


def runtime_ready(paths: Paths, env: Mapping[str, str] | None = None) -> bool:
    if shipped(paths):
        return True
    try:
        ready = _marker(paths).read_text(encoding="utf-8") == runtime_key(paths)
    except OSError:
        return False
    return ready and all(cache_file(paths, loc, env).is_file()
                         for loc in (boot_image(paths), jar(paths, "api-impl.jar"), jar(paths, "ghax.jar")))


def ensure_runtime(paths: Paths, env: Mapping[str, str], report: Callable[[str], None]) -> None:
    """Boot image + ATL's jars for this computer, once per Flatpak build; waits while another process does it."""
    if shipped(paths):
        with contextlib.suppress(OSError):
            _forget_generated(paths, env)
        return
    if runtime_ready(paths, env):
        return
    with _flock(paths.cache_home / "apk-starter" / "locks" / "runtime.lock"):
        if runtime_ready(paths, env):
            return
        report(_("Preparing the Android runtime for this computer…"))
        # ART checks what is there (checksums against the jars of this build) and generates what is missing
        # or invalid; dalvikvm then stops with "Class name required", so success is judged by the files.
        jobs = f"-j{len(os.sched_getaffinity(0))}"   # ART's dex2oat would take every CPU of the computer
        proc = _run(["dalvikvm", f"-Ximage:{boot_image(paths)}", "-Ximage-compiler-option", jobs,
                     "-Xcompiler-option", jobs,
                     "-cp", f"{jar(paths, 'api-impl.jar')}:{jar(paths, 'framework-res.apk')}"], env)
        if not (cache_file(paths, boot_image(paths), env).is_file()
                and cache_file(paths, jar(paths, "api-impl.jar"), env).is_file()):
            error = DexoptError(_failure(proc))
            error.log = f"exit {proc.returncode}\n" + proc.stderr.decode("utf-8", "replace")[-20000:]
            raise error
        # not pausable: the start that holds urgent() waits for this (before, the start stopped its own runtime compile for good)
        _dex2oat(paths, env, jar(paths, "ghax.jar"), f"PCL[];PCL[{jar(paths, 'api-impl.jar')}]", FULL, False,
                 pausable=False)
        _write(_marker(paths), runtime_key(paths))


def _apk_id(location: str) -> list[int] | None:
    try:
        st = os.stat(location)
    except OSError:
        return None
    return [st.st_size, st.st_mtime_ns]


def app_filter(paths: Paths, location: str) -> str | None:
    """Filter of the app's compiled code if it is current (same Flatpak build, same APK), else None."""
    try:
        state = json.loads(_state_file(paths, location).read_text(encoding="utf-8"))
        if (state["key"] == runtime_key(paths) and state["apk"] == _apk_id(location)
                and cache_file(paths, location).is_file()):
            return state["filter"]
    except (OSError, ValueError, KeyError, TypeError):
        pass
    return None


def compile_app(paths: Paths, env: Mapping[str, str], location: str, flt: str, idle: bool = False,
                is_urgent: bool = False) -> None:
    """dex2oat for the APK at `location` (the path ATL is given). FULL for an app with a baseline profile means the
    methods of the profile only, as on Android: a third of the work and a fifth of the disk space (K-9 Mail: 4 s of
    processor time instead of 12, 24 MB instead of 76), and ART's JIT compiles whatever else gets hot. Skipped if another process compiles it,
    unless `is_urgent` (the app is being started, inside urgent()): then the app gets its code now if it has
    none, whoever else works on it. While an app is being started, the compile of every other app is paused."""
    lock = paths.cache_home / "apk-starter" / "locks" / (cache_file(paths, location).name + ".lock")
    with _flock(lock, blocking=False) as got:
        if not got and (not is_urgent or app_filter(paths, location) is not None):
            return
        apk = _apk_id(location)
        profile = baseline_profile(location) if flt == FULL else None
        keep = (lambda: True) if got else (lambda: app_filter(paths, location) is None)
        try:
            made = _dex2oat(paths, env, location, app_context(paths), PROFILED if profile else flt, idle, keep, profile=profile)
        except DexoptError:
            if not profile:
                raise
            made = _dex2oat(paths, env, location, app_context(paths), flt, idle, keep)
        if made:
            _write(_state_file(paths, location), json.dumps({"key": runtime_key(paths), "apk": apk, "filter": flt}))


# VMRuntime.ABI_TO_INSTRUCTION_SET_MAP: Android's names for the folders of installed libraries
INSTRUCTION_SETS = {"armeabi-v7a": "arm", "arm64-v8a": "arm64"}


# Lists that Linux has and Android has not: Go libraries that bring a list of their own for Android read Linux's where there is
# one, and end the app at a line they do not understand (Status: "isis over ipv4 124" in the runtime's /etc/protocols). They open
# files with system calls of their own, so only the name in the library can be changed: to one of the same length that is never there.
LINUX_FILES = {b"/etc/protocols": b"/etc/protocol-", b"/etc/services": b"/etc/service-"}


def _copy_native(src: IO[bytes], dst: IO[bytes]) -> None:
    overlap = max(map(len, LINUX_FILES)) - 1
    rest = b""
    while chunk := src.read(1 << 20):
        data = rest + chunk
        for name, absent in LINUX_FILES.items():
            data = data.replace(name, absent)
        rest = data[-overlap:]
        dst.write(data[:-overlap])
    dst.write(rest)


def extract_natives(paths: Paths, pkg: str, apk: Path) -> None:
    """ATL's extractFromAPK("lib/<abi>/", "lib/<instruction set>/") for the ABI ATL picks (splits.primary_abi): same target, and a
    file newer than the APK is kept."""
    folder = paths.data(pkg) / f"{pkg}.apk_" / "lib"
    apk_mtime = os.stat(apk).st_mtime_ns
    try:
        with zipfile.ZipFile(apk) as z:
            native = {n.split("/")[1] for n in z.namelist() if n.startswith("lib/") and n.endswith(".so") and n.count("/") == 2}
            abi = splits.primary_abi(native)
            if abi is None:
                return
            prefix = f"lib/{abi}/"
            lib = folder / INSTRUCTION_SETS.get(abi, abi)
            for entry in z.infolist():
                rel = PurePosixPath(entry.filename[len(prefix):])
                if (not entry.filename.startswith(prefix) or entry.is_dir() or not rel.parts
                        or rel.is_absolute() or ".." in rel.parts):
                    continue
                dest = lib.joinpath(*rel.parts)
                with contextlib.suppress(OSError):
                    folder.joinpath(*rel.parts).unlink()  # where they were before
                with contextlib.suppress(OSError):
                    if dest.stat().st_mtime_ns >= apk_mtime:
                        continue
                dest.parent.mkdir(parents=True, exist_ok=True)
                tmp = dest.with_name(f"{dest.name}.{os.getpid()}.tmp")
                with z.open(entry) as src, open(tmp, "wb") as dst:
                    _copy_native(src, dst)
                os.chmod(tmp, 0o755)  # as on Android: some are programs
                os.replace(tmp, dest)
    except (zipfile.BadZipFile, zipfile.LargeZipFile, RuntimeError, EOFError, ValueError) as e:
        raise DexoptError(str(e)) from None


def remove_code(paths: Paths, *locations: Path) -> None:
    """Delete the compiled code of removed APKs, and of every file below a removed folder."""
    names = tuple(str(p)[1:].replace("/", "@") + "@" for p in locations)
    for folder in (dalvik_cache(paths), _state_dir(paths)):
        with contextlib.suppress(FileNotFoundError):
            for f in list(folder.iterdir()):
                if f.name.startswith(names) and not f.is_dir():
                    f.unlink(missing_ok=True)


def stale_installed(paths: Paths) -> list[str]:
    """Installed apps whose compiled code is missing or not FULL for this Flatpak build."""
    out = []
    for meta in sorted(paths.apps_dir().glob("*.json")):
        loc = str(paths.apps_dir() / f"{meta.stem}.apk")
        if os.path.isfile(loc) and app_filter(paths, loc) != FULL:
            out.append(loc)
    return out
