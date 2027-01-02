#!/usr/bin/env python3
"""Builds what changed in translation-layer or native-loader into the installed engine.

    tools/try-build.py WORK_FOLDER [translation-layer | native-loader | opensles]

WORK_FOLDER is the one of a finished build.py, whose parts it uses. The first call
builds the whole part, later ones only the changed files. For Java code alone,
tools/try-java.py is faster and needs no build.

Only for a look at a change: the engine runs the Android layer slower than after
build.py, and keeps what was tried until an engine is installed again
(flatpak install --user --reinstall --bundle engine.flatpak).
"""

import filecmp
import json
import os
import platform
import shutil
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
ID = "io.github.Jimbambuli.ApkStarter"
MANIFEST = ROOT / "starter" / f"{ID}.teacake.json"
MODULES = {"translation-layer": "android_translation_layer", "native-loader": "bionic_translation", "opensles": "libopensles-standalone"}


def sync(folder, source):
    """Brings the source here up to date, and leaves the time of files that did not change."""
    # what the build writes, though Git has an older state of it
    names = subprocess.run(["git", "ls-files", "-z", "-co", "--exclude-standard"], cwd=ROOT / folder, check=True, stdout=subprocess.PIPE, text=True).stdout
    names = {name for name in names.split("\0") if name and "generated_headers/" not in name and (ROOT / folder / name).is_file()}
    listed = source.parent / "files"
    for gone in set(listed.read_text().split("\n")) - names if listed.exists() else ():
        (source / gone).unlink(missing_ok=True)
    for name in names:
        old, new = source / name, ROOT / folder / name
        if not old.exists() or not filecmp.cmp(old, new, shallow=False):
            old.parent.mkdir(parents=True, exist_ok=True)
            shutil.copy(new, old)
    listed.write_text("\n".join(sorted(names)))


def main():
    if len(sys.argv) not in (2, 3) or sys.argv[1].startswith("-"):
        sys.exit(__doc__)
    work = Path(sys.argv[1]).resolve()
    folder = sys.argv[2] if len(sys.argv) > 2 else "translation-layer"
    place = subprocess.run(["flatpak", "info", "--user", "--show-location", ID, "teacake"], stdout=subprocess.PIPE, text=True)
    if place.returncode or not (work / "state").is_dir() or not MANIFEST.exists():
        sys.exit("this needs an installed engine and the work folder of a finished build.py")
    engine = Path(place.stdout.strip()) / "files"
    manifest = json.loads(MANIFEST.read_text())
    module = next(module for module in manifest["modules"] if module["name"] == MODULES[folder])
    here = work / "try" / folder
    source, tree, made = here / "source", here / "app", here / "made"
    source.mkdir(parents=True, exist_ok=True)
    # `flatpak kill` of an app test would end a build that it finds here.
    runtime = work / "run"
    runtime.mkdir(mode=0o700, exist_ok=True)
    env = os.environ | {"XDG_RUNTIME_DIR": str(runtime)}

    if not (tree / "metadata").exists():
        # the engine as it is before this part, from what build.py kept
        subprocess.run(["flatpak-builder", "--user", "--force-clean", "--disable-rofiles-fuse", "--ccache", f"--state-dir={work / 'state'}",
                        f"--stop-at={module['name']}", tree, MANIFEST], check=True, env=env, stdout=subprocess.DEVNULL)
    sync(folder, source)
    options = manifest["build-options"]
    settings = {"PATH": "/app/bin:/usr/bin" + "".join(f":{path}" for path in options.get("append-path", "").split(":") if path),
                "PKG_CONFIG_PATH": "/app/lib/pkgconfig:/app/share/pkgconfig:/usr/lib/pkgconfig:/usr/share/pkgconfig",
                "CFLAGS": "-O2 -g", "CXXFLAGS": "-O2 -g", **options.get("env", {})}
    setup = module.get("config-opts", []) + module.get("build-options", {}).get("arch", {}).get(platform.machine(), {}).get("config-opts", [])
    shutil.rmtree(made, ignore_errors=True)
    # After a failed javac the folder of classes is not complete, and the next build would believe it was.
    subprocess.run(["flatpak", "build", f"--filesystem={here}", *(f"--env={key}={value}" for key, value in settings.items()), tree,
                    "sh", "-ec", 'cd "$1"; made=$2; shift 2; [ -d _b ] || meson setup _b --prefix=/app --libdir=lib "$@"; '
                    "ninja -C _b || { rm -rf _b/src/api-impl/hax.jar*; exit 1; }; "
                    "DESTDIR=$made meson install -C _b --no-rebuild --quiet --strip", "-", source, made, *setup], check=True, env=env)

    subprocess.run(["flatpak", "kill", ID], stderr=subprocess.DEVNULL)
    changed = []
    if not (made / "app").is_dir():
        sys.exit(f"the build left nothing in {made}")
    for new in sorted((made / "app").rglob("*")):
        old = engine / new.relative_to(made / "app")
        # The engine does without headers and such. Its files are hard links into Flatpak's repository, so each gets a new one.
        if new.is_file() and not new.is_symlink() and old.is_file() and not filecmp.cmp(new, old, shallow=False):
            fresh = old.with_name(old.name + ".new")
            shutil.copy(new, fresh)
            os.replace(fresh, old)
            changed.append(str(old.relative_to(engine)))
    if changed:
        (engine / "lib/java/dex/android_translation_layer/api-impl.original").unlink(missing_ok=True)  # of try-java.py
        shutil.rmtree(Path.home() / ".var/app" / ID / "cache/art", ignore_errors=True)
    print("new in the engine:", ", ".join(changed) or "nothing")


if __name__ == "__main__":
    main()
