#!/usr/bin/env python3
"""What an app saves in Music/, Pictures/, ... goes to its own folder, and the user's files stay (saved_files.c)."""
import os
import subprocess
import sys
import tempfile
from pathlib import Path

APP = r'''
import errno, os
def fails(function, *args):
    try:
        function(*args)
    except OSError as e:
        return errno.errorcode[e.errno]
assert sorted(os.listdir("Music")) == ["Album", "song.mp3"]
assert open("Music/song.mp3").read() == "song"
assert os.path.basename(os.getcwd()) == "app"
# the user's files are for reading
assert fails(os.unlink, "Music/song.mp3") == "EROFS"
assert fails(os.rename, "Music/song.mp3", "Music/other") == "EROFS"
assert fails(os.mkdir, "Music/Album") == "EEXIST"
# new files and folders
open("Music/recording", "w").write("sound")
assert fails(os.rename, "Music/recording", "Music/song.mp3") == "EROFS"
new = os.O_CREAT | os.O_EXCL | os.O_WRONLY
os.close(os.open("Music/new", new))
assert fails(os.open, "Music/new", new) == "EEXIST"
os.mkdir("Pictures/Shots/")
open("Pictures/Shots/1.png", "w").write("1")
open("private", "w").write("moved")
os.rename("private", "Documents/moved")
os.rename("Music/recording", "Music/renamed")
os.rename("Music/new", "back")
assert not os.path.islink("back")
assert sorted(os.listdir("Music")) == ["Album", "renamed", "song.mp3"]
'''
DELETE = '''
import os
os.unlink("Music/renamed"); os.unlink("Documents/moved"); os.unlink("Pictures/Shots/1.png"); os.rmdir("Pictures/Shots")
assert not os.listdir("Pictures")
'''


def main(library: str) -> None:
    with tempfile.TemporaryDirectory() as tmp:
        home, app = Path(tmp, "home"), Path(tmp, "app")
        for folder in (home / ".config", home / "Music/Album", home / "Pictures", home / "Documents", home / "Downloads", app):
            folder.mkdir(parents=True)
        (home / "Music/song.mp3").write_text("song")
        (home / ".config/user-dirs.dirs").write_text("".join(
            f'XDG_{name}_DIR="$HOME/{folder}"\n' for name, folder in
            (("MUSIC", "Music"), ("PICTURES", "Pictures"), ("DOCUMENTS", "Documents"), ("DOWNLOAD", "Downloads"))))
        saved = home / "Downloads/App"
        env = {**os.environ, "HOME": str(home), "XDG_CONFIG_HOME": str(home / ".config"), "TEST_APP_DIR": str(app),
               "ATL_SAVE_DIR": str(saved), "LD_PRELOAD": library}

        def run(script: str) -> None:
            subprocess.run([sys.executable, "-c", script], cwd=app, env=env, check=True)

        run(APP)
        files = {str(p.relative_to(saved)): p.read_text() for p in saved.rglob("*") if p.is_file()}
        assert files == {"Music/renamed": "sound", "Pictures/Shots/1.png": "1", "Documents/moved": "moved"}, files
        run(DELETE)
        assert not list(saved.rglob("*"))
        assert (home / "Music/song.mp3").read_text() == "song"
        # what the user changes shows at the next start
        (home / "Music/song.mp3").rename(home / "Music/new name.mp3")
        run('import os; assert sorted(os.listdir("Music")) == ["Album", "new name.mp3"]')


if __name__ == "__main__":
    main(sys.argv[1])
