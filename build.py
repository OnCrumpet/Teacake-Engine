#!/usr/bin/env python3
"""Builds Teacake's engine from the folders of this repository, as a Flatpak file.

    build.py WORK_FOLDER OUTPUT.flatpak

It keeps its name but gets the branch "teacake", so it can be installed next to
the original. Needs git, flatpak, flatpak-builder and python3-yaml. WORK_FOLDER
keeps what is built, so the next build only does what changed; the first one
takes about an hour.
"""

import hashlib
import json
import os
import subprocess
import sys
from pathlib import Path

import yaml

HERE = Path(__file__).resolve().parent
ID = "io.github.Jimbambuli.ApkStarter"
BRANCH = "teacake"
# The same files (their checksums are checked) at places that answer reliably.
MIRRORS = {
    "https://libbsd.freedesktop.org/releases/libmd-1.1.0.tar.xz": "http://archive.ubuntu.com/ubuntu/pool/main/libm/libmd/libmd_1.1.0.orig.tar.xz",
    "https://libbsd.freedesktop.org/releases/libbsd-0.12.2.tar.xz": "http://archive.ubuntu.com/ubuntu/pool/main/libb/libbsd/libbsd_0.12.2.orig.tar.xz",
}
# Maven Central turns busy addresses away ("429"), Google's copy of it does not.
MAVEN = "https://repo1.maven.org/maven2/"
MAVEN_MIRROR = "https://maven-central.storage-download.googleapis.com/maven2/"


def packed(folder, work):
    """A folder as an archive that is the same whenever its files are: flatpak-builder builds a plain folder anew each
    time, and everything after it. Takes the files as they are now, but nothing that Git ignores."""
    git = ["git", "-C", str(folder)]
    env = {**os.environ, "GIT_INDEX_FILE": str(work / "index")}
    for person in "AUTHOR", "COMMITTER":
        env |= {f"GIT_{person}_NAME": "-", f"GIT_{person}_EMAIL": "-", f"GIT_{person}_DATE": "@0 +0000"}

    def read(*command):
        return subprocess.run([*git, *command], check=True, env=env, stdout=subprocess.PIPE, text=True).stdout.strip()

    read("read-tree", "HEAD")
    read("add", "--all", ".")
    tree = read("write-tree", f"--prefix={read('rev-parse', '--show-prefix')}")
    archive = work / "sources" / f"{folder.name}-{tree}.tar"
    if not archive.exists():
        archive.parent.mkdir(exist_ok=True)
        for old in archive.parent.glob(f"{folder.name}-*"):
            old.unlink()
        # the files have the time of their commit, so it is one with a fixed time
        # from the top: in a folder, git archive takes only what is below that path, which this tree does not have
        top = ("-C", read("rev-parse", "--show-toplevel"))
        read(*top, "archive", "--format=tar", "--prefix=source/", "-o", str(archive), read("commit-tree", tree, "-m", "-"))
    return {"type": "archive", "path": str(archive), "sha256": hashlib.sha256(archive.read_bytes()).hexdigest()}


def run(*command, **options):
    subprocess.run([str(part) for part in command], check=True, **options)


def main():
    work, output = (Path(path).resolve() for path in sys.argv[1:3])
    source = HERE / "starter"
    work.mkdir(parents=True, exist_ok=True)

    manifest = yaml.safe_load((source / f"{ID}.yml").read_text())
    for module in manifest["modules"]:
        for part in module["sources"]:
            if mirror := MIRRORS.get(part.get("url")):
                part["mirror-urls"] = [part["url"]]
                part["url"] = mirror
            elif part.get("url", "").startswith(MAVEN):
                part["mirror-urls"] = [part["url"]]
                part["url"] = MAVEN_MIRROR + part["url"].removeprefix(MAVEN)
            if part["type"] == "dir":
                part |= packed((source / part.pop("path")).resolve(), work)
            # A commit says it all, and stays valid when its branch moves on.
            if part.get("commit"):
                part.pop("branch", None)
                part.pop("tag", None)
    # Older flatpak-builders would choose lib64, where the runtime does not look.
    manifest["build-options"]["libdir"] = "/app/lib"
    version = subprocess.run(["flatpak", "--version"], check=True, stdout=subprocess.PIPE, text=True).stdout.split()[-1]
    if tuple(map(int, version.split(".")[:3])) < (1, 15, 6):
        # Ubuntu 24.04's Flatpak would refuse it after the whole build.
        manifest["finish-args"].remove("--device=input")
        print(f"Flatpak {version} is older than 1.15.6: this engine gets no game controllers, so do not release it", flush=True)
    changed = source / f"{ID}.teacake.json"
    changed.write_text(json.dumps(manifest, indent=1))

    # Trying an app ends with `flatpak kill`, which would also end this build, as both have the engine's name.
    runtime = work / "run"
    runtime.mkdir(mode=0o700, exist_ok=True)
    run(
        *("flatpak-builder", "--user", "--force-clean", "--disable-rofiles-fuse", "--ccache"),
        *("--install-deps-from=flathub", f"--default-branch={BRANCH}", f"--repo={work / 'repo'}"),
        *(f"--state-dir={work / 'state'}", work / "app", changed),
        env={**os.environ, "XDG_RUNTIME_DIR": str(runtime)},
    )
    # The bundle says where its runtime is, so that a computer without Flathub finds it.
    flathub = "--runtime-repo=https://dl.flathub.org/repo/flathub.flatpakrepo"
    run("flatpak", "build-bundle", flathub, work / "repo", output, ID, BRANCH)


if __name__ == "__main__":
    main()
