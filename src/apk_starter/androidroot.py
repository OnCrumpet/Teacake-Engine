"""Android's own paths for the apps: /data/data/<package>, /storage/emulated/0, /sdcard and /system/bin.

An Android app may name them itself instead of asking for them: Termux's programs are built for
/data/data/com.termux, and every program for Android names its loader, /system/bin/linker64. The root folder of a
Flatpak's sandbox is a tmpfs of its own that the app may write to, so the paths can lead to where the files are. Each
start of an app has its own sandbox (flatpak run), so they always belong to the one app that runs in it."""
import os
from pathlib import Path

from .paths import Paths

GETPROP = """#!/bin/sh
# Android's getprop: the properties that scripts ask for
if [ $# = 0 ]; then
	for name in ro.build.version.release ro.build.version.sdk ro.product.cpu.abi; do echo "[$name]: [$("$0" $name)]"; done
	exit
fi
case $1 in
	ro.build.version.release) echo {release} ;;
	ro.build.version.sdk) echo {sdk} ;;
	ro.product.cpu.abi) case $(uname -m) in aarch64) echo arm64-v8a ;; *) uname -m ;; esac ;;
	*) echo "$2" ;;
esac
"""


def _link(link: Path, target: Path | str) -> None:
    if link.is_symlink() and os.readlink(link) == str(target):
        return
    link.unlink(missing_ok=True)
    link.parent.mkdir(parents=True, exist_ok=True)
    link.symlink_to(target)


def prepare(paths: Paths, pkg: str, sdk: int, root: Path = Path("/")) -> None:
    """Best effort: an app that never uses the paths runs without them."""
    files = paths.data(pkg) / f"{pkg}.apk_"               # ATL's data folder of the app, its external storage too
    try:
        _link(root / "data/data" / pkg, files)
        _link(root / "data/user/0", root / "data/data")
        _link(root / "storage/emulated/0", files)
        _link(root / "sdcard", files)
        programs = root / "system/bin"
        if programs.is_dir():
            return
        # Android's programs (toybox): those of the runtime have the same names
        programs.mkdir(parents=True)
        for name in os.listdir("/usr/bin"):
            (programs / name).symlink_to(f"/usr/bin/{name}")
        loader = paths.prefix / "libexec/bionic/linker64"
        if loader.is_file():
            (programs / "linker64").symlink_to(loader)
        getprop = programs / "getprop"
        getprop.unlink(missing_ok=True)
        release = sdk - 20 if sdk >= 33 else 12 if sdk >= 31 else sdk - 19 if sdk >= 28 else 8
        getprop.write_text(GETPROP.replace("{sdk}", str(sdk)).replace("{release}", str(release)), encoding="utf-8")
        getprop.chmod(0o755)
    except OSError:
        pass
