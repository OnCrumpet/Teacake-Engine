"""Permissions per app (Spec 18, Phase 3): the dangerous ones from the manifest, by group, each with a switch;
a group switched off reaches ATL, which answers «denied»."""
from pathlib import Path

from apk_starter import permissions
from apk_starter.launch import build_env
from apk_starter.paths import Paths
from apk_starter.settings import Settings, load_settings, save_settings

ASKED = ["android.permission.INTERNET", "android.permission.ACCESS_FINE_LOCATION", "android.permission.CAMERA",
         "android.permission.POST_NOTIFICATIONS", "android.permission.RECORD_AUDIO",
         "android.permission.READ_CONTACTS", "android.permission.GET_ACCOUNTS",
         "android.permission.ACCESS_COARSE_LOCATION"]


def test_groups_in_android_order_only_dangerous_ones():
    assert permissions.groups(ASKED) == ["location", "camera", "microphone", "contacts", "accounts",
                                         "notifications"]
    assert permissions.groups(["android.permission.INTERNET"]) == []


def test_denied_groups_become_the_permissions_atl_denies():
    assert permissions.denied_permissions(["location", "nonsense"]) == [
        "android.permission.ACCESS_BACKGROUND_LOCATION", "android.permission.ACCESS_COARSE_LOCATION",
        "android.permission.ACCESS_FINE_LOCATION"]


def test_switch_is_remembered_per_app_and_reaches_atl(tmp_path):
    p = Paths(tmp_path / "d", tmp_path / "c", Path("/app"))
    assert load_settings(p.settings()).app("org.a").denied == ()           # default: as before, all allowed
    save_settings(p.settings(), Settings().with_app("org.a", denied=("camera", "location")))
    assert load_settings(p.settings()).app("org.a").denied == ("camera", "location")
    env = build_env(p, "org.a", {})
    assert env["ATL_DENIED_PERMISSIONS"].split(",") == [
        "android.permission.ACCESS_BACKGROUND_LOCATION", "android.permission.ACCESS_COARSE_LOCATION",
        "android.permission.ACCESS_FINE_LOCATION", "android.permission.CAMERA"]
    assert "ATL_DENIED_PERMISSIONS" not in build_env(p, "org.b", {"ATL_DENIED_PERMISSIONS": "x"})


STORAGE = "android.permission.READ_MEDIA_IMAGES"


def installed(tmp_path, monkeypatch, answers):
    """An app that wants the user's files, and what the user will say."""
    from types import SimpleNamespace
    from apk_starter import cli, install_request
    p = Paths(tmp_path / "d", tmp_path / "c", Path("/app"))
    p.meta("org.a").parent.mkdir(parents=True)
    p.meta("org.a").write_text("{}")
    info = SimpleNamespace(package="org.a", label="A", permissions=[STORAGE], target_sdk=36)
    monkeypatch.setattr(cli, "cached_apk_info", lambda *a: info)
    monkeypatch.setattr(install_request, "_dialog", lambda *a: answers.pop(0))
    return p, info, lambda paths, env, request, key="storage": install_request.allow(paths, env, key, request)


def test_the_users_files_are_asked_for(tmp_path, monkeypatch):
    from apk_starter.cli import _ask_later
    answers = ["no", "yes"]
    p, info, allow = installed(tmp_path, monkeypatch, answers)
    env = {}
    assert STORAGE in _ask_later(p, info, env, True) and STORAGE in env["ATL_ASK_PERMISSIONS"].split(",")
    assert "ATL_REFUSED_ONCE" not in env
    assert allow(p, {}, "org.a") == 3
    assert STORAGE in _ask_later(p, info, env, True) and STORAGE in env["ATL_REFUSED_ONCE"].split(",")
    assert allow(p, {}, "org.a@x11:1") == 0
    assert _ask_later(p, info, env, True) == [] and env == {}
    assert allow(p, {}, "org.a") == 0 and answers == []             # not asked again


def test_a_second_no_is_final(tmp_path, monkeypatch):
    from apk_starter.cli import _ask_later
    p, info, allow = installed(tmp_path, monkeypatch, ["no", "no"])
    assert [allow(p, {}, "org.a") for _ in range(3)] == [3, 3, 3]
    env = {}
    assert STORAGE in _ask_later(p, info, env, True) and env == {}     # refused, and ATL has nothing to ask


def test_only_apps_that_want_files_are_asked_about():
    def is_open(requested, allowed=(), denied=()):
        return permissions.is_open("storage", requested, allowed, denied)
    assert is_open([STORAGE]) and is_open(["android.permission.MANAGE_EXTERNAL_STORAGE"])
    assert not is_open(ASKED) and not is_open([STORAGE], ("storage",)) and not is_open([STORAGE], (), ("storage",))


def test_the_microphone_is_asked_for_apart_from_the_files(tmp_path, monkeypatch):
    from apk_starter.cli import _ask_later
    p, info, allow = installed(tmp_path, monkeypatch, ["yes"])
    record, env = "android.permission.RECORD_AUDIO", {}
    info.permissions.append(record)
    assert _ask_later(p, info, env, False) == [record] and env == {"ATL_ASK_PERMISSIONS": record}
    assert allow(p, {}, "org.a", "microphone") == 0
    denied = _ask_later(p, info, env, True)
    assert record not in denied and STORAGE in denied


def test_location_and_camera_have_a_question_each(tmp_path, monkeypatch):
    from apk_starter.cli import _ask_later
    p, info, allow = installed(tmp_path, monkeypatch, ["yes", "no", "no"])
    fine, camera, env = "android.permission.ACCESS_FINE_LOCATION", "android.permission.CAMERA", {}
    info.permissions[:] = [fine, camera]
    assert {fine, camera} <= set(_ask_later(p, info, env, True))
    assert allow(p, {}, "org.a", "location") == 0 and allow(p, {}, "org.a", "camera") == 3
    assert _ask_later(p, info, env, True) == [camera] and env == {"ATL_ASK_PERMISSIONS": camera, "ATL_REFUSED_ONCE": camera}
    assert allow(p, {}, "org.a", "camera") == 3 and _ask_later(p, info, env, True) == [camera] and env == {}


def test_an_app_asks_for_itself_only(tmp_path, monkeypatch):
    import subprocess
    from types import SimpleNamespace
    import pytest
    from apk_starter import confine
    p = Paths(tmp_path / "d", tmp_path / "c", Path("/app"))
    box = confine.Confined(p, SimpleNamespace(package="org.a", permissions=[]), "id", {}, ())
    ran = []
    monkeypatch.setattr(subprocess, "run", lambda argv, **_k: ran.append(argv) or SimpleNamespace(returncode=0))
    assert box.run_request({"argv": ["--allow-files", "org.a@x11:12"]}, [1, 2]) == 0
    assert ran == [[str(p.program()), "--allow-files", "org.a@x11:12"]]
    with pytest.raises(ValueError):
        box.run_request({"argv": ["--allow-files", "org.b"]}, [1, 2])
