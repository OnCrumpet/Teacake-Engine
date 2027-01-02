#!/usr/bin/env python3
"""Puts changed Java classes of translation-layer into the installed engine, without a build.

    tools/try-java.py [--since COMMIT] [FILE.java...]
    tools/try-java.py --undo

Takes some seconds, where the first whole build takes half an hour. Without files: all
Java files of translation-layer/src/api-impl that differ from COMMIT, which is
HEAD unless given. Give the commit that the installed engine was built from, and
it has all Java changes since then. Each call starts from the engine's original
classes. Needs the Flatpak engine with the branch "teacake" and a JDK from 11 to 21.

Only for a look at a change: the engine runs the Android layer slower than after a
build, and C code, upcalls.h and resources stay as they were. Build before you push.
"""

import argparse
import io
import os
import shutil
import subprocess
import sys
import tempfile
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
SOURCES = ROOT / "translation-layer/src/api-impl"
ID = "io.github.Jimbambuli.ApkStarter"


def run(*command):
    done = subprocess.run([str(part) for part in command], stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
    if done.returncode:
        errors = [line for line in done.stdout.splitlines() if not line.startswith(("Picked up ", "warning: ", "Note: "))]
        sys.exit("\n".join(errors[:60]))
    return done.stdout


def engine():
    place = subprocess.run(["flatpak", "info", "--user", "--show-location", ID, "teacake"], stdout=subprocess.PIPE, text=True)
    if place.returncode:
        sys.exit("the engine is not installed for this user")
    return Path(place.stdout.strip()) / "files/lib/java"


def changed(since):
    names = run("git", "-C", ROOT, "diff", "--name-only", "--diff-filter=d", since, "--", SOURCES).splitlines()
    names += run("git", "-C", ROOT, "ls-files", "--others", "--exclude-standard", "--full-name", "--", SOURCES).splitlines()
    return [ROOT / name for name in names if name.endswith(".java")]


def replace(jar, data):
    """A new file in the old one's place: Flatpak's files are hard links into its repository."""
    new = jar.with_suffix(".new")
    new.write_bytes(data)
    os.replace(new, jar)


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--since", default="HEAD", metavar="COMMIT")
    parser.add_argument("--undo", action="store_true", help="bring the engine's own classes back")
    parser.add_argument("files", nargs="*", type=Path)
    options = parser.parse_args()
    java = engine()
    jar = java / "dex/android_translation_layer/api-impl.jar"
    original = jar.with_suffix(".original")
    compiled = Path.home() / ".var/app" / ID / "cache/art"  # the apps' code, made for the classes as they were
    if options.undo:
        if original.exists():
            os.replace(original, jar)
            shutil.rmtree(compiled, ignore_errors=True)
        return
    files = [path.resolve() for path in options.files] or changed(options.since)
    if not files:
        sys.exit(f"no Java file differs from {options.since}")

    with tempfile.TemporaryDirectory() as folder:
        # As meson.build compiles them, with all other classes from the sources here.
        run("javac", "-nowarn", "-bootclasspath", java / "core-all_classes.jar", "-source", "1.8", "-target", "1.8",
            "-encoding", "UTF-8", "-parameters", "-implicit:none", "-proc:none", "-sourcepath", SOURCES, "-d", f"{folder}/classes", *files)
        run("java", "-cp", java / "dx.jar", "com.android.dx.command.Main", "--dex", "--min-sdk-version=26",
            f"--output={folder}/classes.dex", f"{folder}/classes")
        dex = Path(folder, "classes.dex").read_bytes()

    if not original.exists():
        shutil.copy2(jar, original)
    new = io.BytesIO()
    with zipfile.ZipFile(original) as old, zipfile.ZipFile(new, "w", zipfile.ZIP_DEFLATED) as out:
        # A class is taken from the first file that has it.
        out.writestr("classes.dex", dex)
        for name in old.namelist():
            if name.startswith("classes") and name.endswith(".dex"):
                number = int(name[len("classes"):-len(".dex")] or 1)
                out.writestr(f"classes{number + 1}.dex", old.read(name))
            elif not name.endswith("/"):
                out.writestr(name, old.read(name))
    subprocess.run(["flatpak", "kill", ID], stderr=subprocess.DEVNULL)
    replace(jar, new.getvalue())
    shutil.rmtree(compiled, ignore_errors=True)
    print(f"{len(files)} files are in the engine; --undo takes them out")


if __name__ == "__main__":
    main()
