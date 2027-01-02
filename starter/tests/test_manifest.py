import re
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
MANIFEST = ROOT / "io.github.Jimbambuli.ApkStarter.yml"


def manifest_commits() -> dict[str, str]:
    """Module name -> pinned commit of its (first) git source (regex, no YAML library)."""
    pins: dict[str, str] = {}
    module = None
    for line in MANIFEST.read_text(encoding="utf-8").splitlines():
        m = re.match(r"\s*- name: (\S+)", line)
        if m:
            module = m.group(1)
        m = re.match(r"\s*commit: (\S+)", line)
        if m and module is not None:
            pins.setdefault(module, m.group(1))
    return pins


def finish_args() -> set[str]:
    text = MANIFEST.read_text(encoding="utf-8")
    block = re.search(r"^finish-args:\n((?:  [-#].*\n)+)", text, re.M)       # comment lines in between
    return {l.strip()[2:] for l in block.group(1).splitlines() if l.strip().startswith("- ")}


def module(name: str) -> str:
    text = MANIFEST.read_text(encoding="utf-8")
    return re.search(rf"^  - name: {name}\n((?:    .*\n|\n)+)", text, re.M).group(1)


def test_build_info_matches_manifest():
    """The commits in it are those of the original projects that the folders of this repository started from."""
    bi = dict(l.split("=", 1) for l in (ROOT / "data/build-info").read_text().split())
    assert all(re.fullmatch(r"[0-9a-f]{40}", bi[c]) for c in ("atl_commit", "art_commit", "bionic_commit", "atl_doctor_commit"))
    assert f"digitalis-bundle-{bi['digitalis_bundle']}.tar.gz" in MANIFEST.read_text()


def test_finish_args_exact():
    assert finish_args() == {"--socket=wayland", "--socket=fallback-x11", "--device=dri",
                             # game controllers (evdev, force feedback)
                             "--device=input",
                             "--socket=pulseaudio", "--share=network", "--share=ipc",
                             # the desktop's GTK 4 settings and colours, read only (Spec 14, README «Permissions»)
                             "--filesystem=xdg-config/gtk-4.0:ro",
                             # the GTK 4 themes the user installed (the desktop's choice), read only
                             "--filesystem=xdg-data/themes:ro", "--filesystem=~/.themes:ro",
                             # the pictures of the KWin window buttons for ATL's title bar, read only
                             "--filesystem=xdg-config/gtk-3.0/assets:ro",
                             # KWin's title font/decoration/button size for the title bar's height, read only
                             "--filesystem=xdg-config/kdeglobals:ro", "--filesystem=xdg-config/kwinrc:ro",
                             "--filesystem=xdg-config/breezerc:ro",
                             # the apps' media in the desktop's media controls (MPRIS)
                             "--own-name=org.mpris.MediaPlayer2.*",
                             # the desktop's or phone's hardware services on the system bus (ATL's WifiManager,
                             # android.bluetooth, telephony, biometrics, NFC, sensors) and Bluetooth sockets
                             "--system-talk-name=org.freedesktop.NetworkManager", "--system-talk-name=org.bluez",
                             "--allow=bluetooth", "--system-talk-name=org.freedesktop.ModemManager1",
                             "--system-talk-name=net.reactivated.Fprint", "--system-talk-name=org.neard",
                             "--system-talk-name=net.hadess.SensorProxy",
                             # the on-screen keyboard of Phosh
                             "--talk-name=sm.puri.OSK0",
                             # «Open with» an app for a file there (standard folders, read only;
                             # saving goes through the file chooser portal); Downloads writable for
                             # MediaStore.Downloads
                             "--filesystem=xdg-download", "--filesystem=xdg-pictures:ro",
                             "--filesystem=xdg-documents:ro", "--filesystem=xdg-music:ro",
                             "--filesystem=xdg-videos:ro"}


def test_all_git_sources_pinned():
    pins = manifest_commits()
    assert "wolfssl" in pins
    assert all(re.fullmatch(r"[0-9a-f]{40}", c) for c in pins.values())
    text = MANIFEST.read_text(encoding="utf-8")
    assert len(re.findall(r"^\s+- type: git$", text, re.M)) == len(re.findall(r"^\s+commit: ", text, re.M))


def test_own_parts_come_from_this_repository():
    """The parts that Teacake changes are the folders next to this one, never downloads of the original projects."""
    parts = {"android_translation_layer": "translation-layer", "art_standalone": "runtime", "bionic_translation": "native-loader",
             "libopensles-standalone": "opensles", "atl-doctor": "doctor"}
    for name, folder in parts.items():
        assert f"- type: dir\n        path: ../{folder}\n" in module(name)
        assert (ROOT.parent / folder).is_dir()
        assert f"Jimbambuli/{name}.git" not in MANIFEST.read_text(encoding="utf-8")
    # the stub list is made from the very source that runs, and the JVMTI plugin from the same atl-doctor
    assert "path: ../translation-layer\n" in module("atl-doctor")
    assert "path: ../doctor\n" in module("art_standalone") and "libopenjdkjvmti.so" in module("art_standalone")


def test_digitalis_only_on_x86_64():
    """aarch64 runs arm64-v8a natively: the bridge module and ATL's bridge options are x86_64 only."""
    text = MANIFEST.read_text(encoding="utf-8")
    assert re.search(r"only-arches:\n\s+- x86_64\n", module("digitalis"))
    atl = re.search(r"^  - name: android_translation_layer\n((?:    .*\n)+)", text, re.M).group(1)
    assert re.search(r"arch:\n\s+x86_64:\n\s+config-opts:\n\s+- -Dnative_bridge=", atl)



def test_vixl_only_on_aarch64():
    """ART links the system libvixl only for its arm/arm64 code (not in the SDK); x86_64 builds stay without it."""
    text = MANIFEST.read_text(encoding="utf-8")
    module = re.search(r"^  - name: vixl\n((?:    .*\n|\n)+?)(?=^  - name: )", text, re.M).group(1)
    assert re.search(r"only-arches:\n\s+- aarch64\n", module)


def test_breeze_gtk4_theme_is_bundled():
    """gtk-theme-name=Breeze from the desktop works in the sandbox: the generated GTK 4 part and its assets."""
    text = MANIFEST.read_text(encoding="utf-8")
    assert "data/themes/Breeze " in text and "breeze-gtk-LICENSE-BSD-3-Clause.txt" in text
    themes = ROOT / "data/themes"
    css = (themes / "Breeze/gtk-4.0/gtk.css").read_text() + (themes / "Breeze-Dark/gtk-4.0/gtk.css").read_text()
    for name in set(re.findall(r"\.\./assets/([A-Za-z0-9._-]+)", css)):
        assert (themes / "Breeze/assets" / name).is_file(), name
