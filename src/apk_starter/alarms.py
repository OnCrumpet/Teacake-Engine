"""Alarms of apps that are not open.

ATL writes the alarms an app has set to the file atl_alarms in the app's data directory (AlarmManager.java). When an
app ends and any app has an alarm that is to wake the device (alarm clocks, reminders), the process that started it
goes on as this one, which only waits: it needs a small part of the memory of an app. There is one for all apps. It
starts the app without a window when the alarm is due.

Only the standard library's small modules here, and nothing of the starter, to keep the waiting process small.
"""
import fcntl
import json
import os
import re
import subprocess
import sys
import time

FILE = "atl_alarms"
MAX_FILE = 1 << 20          # an app writes the file
LOOK_AGAIN_S = 30           # for new alarms, and since the computer may have slept meanwhile
START_AGAIN_S = 60          # the same app at most once in this time
TOO_LATE_MS = 24 * 3600 * 1000
PACKAGE_RE = re.compile(r"[A-Za-z0-9_.]{1,255}")


def next_alarm(file: str, now: int) -> int | None:
    """The time (ms since 1970) of the next alarm in the file that starts its app."""
    try:
        with open(file, encoding="utf-8") as f:
            lines = f.read(MAX_FILE).splitlines()
    except (OSError, UnicodeError):
        return None
    times = []
    for line in lines:
        try:
            alarm = json.loads(line)
            if alarm["wake"] is True and alarm["at"] > now - TOO_LATE_MS:
                times.append(int(alarm["at"]))
        except (ValueError, KeyError, TypeError, OverflowError):
            continue
    return min(times, default=None)


def pending(data: str, apps: str, now: int) -> dict[str, int]:
    """Installed package -> its next alarm."""
    found = {}
    try:
        packages = os.listdir(data)
    except OSError:
        return found
    for pkg in packages:
        if PACKAGE_RE.fullmatch(pkg) and os.path.isfile(os.path.join(apps, pkg + ".json")):
            at = next_alarm(os.path.join(data, pkg, pkg + ".apk_", FILE), now)
            if at is not None:
                found[pkg] = at
    return found


def hold(lock: str):
    """The locked file, None while another process has it."""
    os.makedirs(os.path.dirname(lock), exist_ok=True)
    f = open(lock, "a")
    try:
        fcntl.flock(f, fcntl.LOCK_EX | fcntl.LOCK_NB)
    except OSError:
        f.close()
        return None
    return f


def start_at_login(yes: bool, locks: str) -> None:
    """Whether the desktop starts the waiting (apk-starter --wait-alarms) at the next login, so that alarms also come
    after a restart of the computer. The desktop's Background portal does it for a Flatpak; the user can forbid it
    in the desktop's settings."""
    done = os.path.join(locks, "alarms.login")
    if yes == os.path.exists(done) or not os.path.exists("/.flatpak-info"):
        return
    options = "{'autostart': <%s>, 'commandline': <['apk-starter', '--wait-alarms']>}" % ("true" if yes else "false")
    try:
        subprocess.run(["gdbus", "call", "--session", "--timeout", "10", "--dest", "org.freedesktop.portal.Desktop",
                        "--object-path", "/org/freedesktop/portal/desktop",
                        "--method", "org.freedesktop.portal.Background.RequestBackground", "", options],
                       stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, check=True)
    except (OSError, subprocess.SubprocessError):
        return
    if yes:
        open(done, "w").close()
    else:
        os.unlink(done)


def wait(data: str, apps: str, locks: str, program: str) -> None:
    waiting = hold(os.path.join(locks, "alarms"))
    if waiting is None:
        return                      # another process waits for the alarms of all apps
    started: dict[str, float] = {}
    children: list[subprocess.Popen] = []
    while True:
        now = int(time.time() * 1000)
        alarms = pending(data, apps, now)
        children = [c for c in children if c.poll() is None]
        if not alarms and not children:
            start_at_login(False, locks)
            return
        start_at_login(True, locks)
        sleep = LOOK_AGAIN_S
        for pkg, at in alarms.items():
            if at > now:
                sleep = min(sleep, (at - now) / 1000)
            elif time.monotonic() - started.get(pkg, -START_AGAIN_S) >= START_AGAIN_S:
                running = hold(os.path.join(locks, pkg + ".running"))
                if running is None:
                    continue        # the open app sees to its alarms itself
                running.close()
                started[pkg] = time.monotonic()
                children.append(subprocess.Popen([program, "--alarm", pkg], stdin=subprocess.DEVNULL))
        time.sleep(max(sleep, 0.2))


if __name__ == "__main__":
    wait(*sys.argv[1:5])
