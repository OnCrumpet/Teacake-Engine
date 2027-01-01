"""The process that waits for the alarms of closed apps (alarms.py)."""
import json
import os
import subprocess
import sys
import time
from pathlib import Path

from apk_starter import alarms


def _app(tmp_path: Path, pkg: str, *lines) -> None:
    (tmp_path / "apps").mkdir(exist_ok=True)
    (tmp_path / "apps" / f"{pkg}.json").write_text("{}")
    folder = tmp_path / "data" / pkg / f"{pkg}.apk_"
    folder.mkdir(parents=True)
    (folder / alarms.FILE).write_text("\n".join(x if isinstance(x, str) else json.dumps(x) for x in lines))


def test_next_alarm(tmp_path):
    now = int(time.time() * 1000)
    _app(tmp_path, "org.a", {"at": now + 9000, "wake": True}, {"at": now + 5000, "wake": True}, {"at": now + 1, "wake": False})
    _app(tmp_path, "org.b", {"at": now + 1, "wake": False})
    _app(tmp_path, "org.broken", "{", "[]", "7", {"at": "x", "wake": True}, {"wake": True}, {"at": None, "wake": True})
    _app(tmp_path, "org.late", {"at": now - alarms.TOO_LATE_MS - 1, "wake": True})
    _app(tmp_path, "org.removed", {"at": now + 1, "wake": True})
    (tmp_path / "apps" / "org.removed.json").unlink()
    assert alarms.pending(str(tmp_path / "data"), str(tmp_path / "apps"), now) == {"org.a": now + 5000}


def test_wait(tmp_path):
    """Starts the app once when its alarm is due, and not while the app is open; ends when there is nothing to wait for."""
    now = int(time.time() * 1000)
    _app(tmp_path, "org.a", {"at": now + 300, "wake": True})
    _app(tmp_path, "org.open", {"at": now + 300, "wake": True})
    app = tmp_path / "app"                      # does what an app does with its alarm: it takes it off the list
    app.write_text(f'#!/bin/sh\necho "$@" >> {tmp_path}/started\n: > {tmp_path}/data/$2/$2.apk_/{alarms.FILE}\n')
    app.chmod(0o755)
    is_open = alarms.hold(str(tmp_path / "locks" / "org.open.running"))
    env = {**os.environ, "PYTHONPATH": str(Path(alarms.__file__).parents[1])}
    code = "from apk_starter import alarms; import sys; alarms.LOOK_AGAIN_S = 0.2; alarms.wait(*sys.argv[1:])"
    args = [sys.executable, "-c", code, *(str(tmp_path / x) for x in ("data", "apps", "locks", "app"))]
    waiting = subprocess.Popen(args, env=env)
    try:
        time.sleep(1.5)
        assert (tmp_path / "started").read_text() == "--alarm org.a\n"
        assert subprocess.run(args, env=env, timeout=5).returncode == 0     # one process waits for all
        (tmp_path / "data" / "org.open" / "org.open.apk_" / alarms.FILE).unlink()
        assert waiting.wait(5) == 0
    finally:
        waiting.kill()
        is_open.close()


def test_start_at_login(tmp_path, monkeypatch):
    """The desktop is asked once to start the waiting at login, and once to stop that."""
    calls = []
    monkeypatch.setattr(alarms.subprocess, "run", lambda command, **_: calls.append(command[-1]))
    exists = alarms.os.path.exists
    monkeypatch.setattr(alarms.os.path, "exists", lambda path: path == "/.flatpak-info" or exists(path))
    for yes in (False, True, True, False, False):
        alarms.start_at_login(yes, str(tmp_path))
    assert ["<true>" in call for call in calls] == [True, False]
