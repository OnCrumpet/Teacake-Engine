"""GTK's shaders for this computer's graphics, compiled once by the Starter.

The graphics driver compiles them for the first window of a program, which takes seconds on a slow computer, and then
keeps them in the program's cache folder. The apps have a cache each: what one app wrote there would be run by all the
others. So the Starter makes one that no app can write, by drawing the usual things once without showing them, and a new
app gets a copy."""
import os
import shutil
import subprocess
import sys
from collections.abc import Mapping
from pathlib import Path

from .dexopt import _write, runtime_key
from .paths import Paths

NAME = "mesa_shader_cache"


def _folder(paths: Paths) -> Path:
    return paths.cache_home / "apk-starter" / "shaders"


def _key(paths: Paths, env: Mapping[str, str]) -> str:
    return f"{runtime_key(paths)} {env.get('GSK_RENDERER', '')}"


def _current(paths: Paths, env: Mapping[str, str]) -> bool:
    try:
        return (_folder(paths) / "key").read_text(encoding="utf-8") == _key(paths, env)
    except OSError:
        return False


def copy_to(paths: Paths, env: Mapping[str, str], cache: Path) -> None:
    """Into the cache folder of an app that has no shaders yet."""
    target = cache / NAME
    if target.exists() or not _current(paths, env):
        return
    tmp = cache / f"{NAME}.{os.getpid()}.tmp"
    try:
        shutil.copytree(_folder(paths) / NAME, tmp)
        os.replace(tmp, target)
    except OSError:
        shutil.rmtree(tmp, ignore_errors=True)


def make(paths: Paths, env: Mapping[str, str]) -> None:
    """In the background, while the first app runs."""
    if _current(paths, env):
        return
    folder = _folder(paths)
    shutil.rmtree(folder, ignore_errors=True)
    folder.mkdir(parents=True)
    code = str(Path(__file__).resolve().parent.parent)
    try:
        done = subprocess.run([sys.executable, "-m", "apk_starter.shaders"], timeout=120, preexec_fn=lambda: os.nice(19),
                              env={**env, "XDG_CACHE_HOME": str(folder), "PYTHONPATH": code},
                              stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    except (OSError, subprocess.SubprocessError):
        return
    if done.returncode == 0:
        (folder / NAME).mkdir(exist_ok=True)            # a driver without such a cache
        _write(folder / "key", _key(paths, env))


def _draw() -> None:
    import gi
    for name, version in (("Gtk", "4.0"), ("Gdk", "4.0"), ("Gsk", "4.0"), ("Graphene", "1.0"), ("Pango", "1.0")):
        gi.require_version(name, version)
    from gi.repository import Gdk, GLib, Graphene, Gsk, Gtk, Pango
    window = Gtk.Window(default_width=400, default_height=400)
    window.realize()                                    # chooses GTK's renderer for this display; shows nothing
    renderer = window.get_renderer()

    def color(text: str) -> Gdk.RGBA:
        rgba = Gdk.RGBA()
        rgba.parse(text)
        return rgba

    def rect(x: float, y: float, w: float, h: float) -> Graphene.Rect:
        return Graphene.Rect().init(x, y, w, h)

    def rounded(bounds: Graphene.Rect, radius: float) -> Gsk.RoundedRect:
        outline = Gsk.RoundedRect()
        outline.init_from_rect(bounds, radius)
        return outline

    pixels = GLib.Bytes.new(bytes(range(256)) * 16)
    textures = [Gdk.MemoryTexture.new(32, 32, kind, pixels, 128) for kind in
                (Gdk.MemoryFormat.B8G8R8A8_PREMULTIPLIED, Gdk.MemoryFormat.R8G8B8A8_PREMULTIPLIED,
                 Gdk.MemoryFormat.R8G8B8A8)]
    text = window.create_pango_layout("Aa 1 \u2764\ufe0f")
    text.set_font_description(Pango.FontDescription.from_string("sans 14"))

    def gradient(*colors: str) -> list[Gsk.ColorStop]:
        stops = [Gsk.ColorStop() for _ in colors]
        for i, (stop, name) in enumerate(zip(stops, colors)):
            stop.offset, stop.color = i / (len(colors) - 1), color(name)
        return stops

    stops, solid = gradient("red", "#0000ff80"), gradient("#eee", "#ddd")

    def shapes(s: Gtk.Snapshot) -> None:
        area = rect(10.5, 10.5, 60, 40)
        s.append_color(color("white"), rect(0, 0, 200, 200))
        s.append_color(color("#0008"), area)
        for texture in textures:
            s.append_texture(texture, area)
            for scale in (Gsk.ScalingFilter.NEAREST, Gsk.ScalingFilter.TRILINEAR):
                s.append_scaled_texture(texture, scale, area)
        s.append_layout(text, color("black"))
        s.append_linear_gradient(area, Graphene.Point().init(0, 0), Graphene.Point().init(50, 50), stops)
        s.append_border(rounded(area, 8), [1] * 4, [color("gray")] * 4)
        s.append_outset_shadow(rounded(area, 8), color("#0004"), 0, 2, 1, 4)
        s.append_inset_shadow(rounded(area, 8), color("#0004"), 0, 2, 1, 4)

    for scale in (1, 1.5):
        s = Gtk.Snapshot()
        s.scale(scale, scale)
        shapes(s)
        grey = Graphene.Matrix().init_from_float([0.3, 0.3, 0.3, 0] * 3 + [0, 0, 0, 1])     # symbolic icons
        s.push_color_matrix(grey, Graphene.Vec4().init(0, 0, 0, 0))
        s.append_texture(textures[0], rect(10, 10, 32, 32))
        s.pop()
        for radius in (4, 20):                              # a filled round shape, with a colour and a gradient
            s.push_rounded_clip(rounded(rect(10, 10, 40, 40), radius))
            s.append_color(color("teal"), rect(10, 10, 40, 40))
            s.pop()
            s.push_rounded_clip(rounded(rect(10, 10, 40, 40), radius))
            s.append_linear_gradient(rect(0, 0, 90, 90), Graphene.Point().init(0, 0), Graphene.Point().init(0, 50), stops)
            s.append_linear_gradient(rect(0, 0, 90, 90), Graphene.Point().init(0, 0), Graphene.Point().init(0, 50), solid)
            s.pop()
        for bounds in (rounded(rect(5, 5, 90, 90), 12), rounded(rect(5.5, 5.5, 90, 90), 0)):
            s.push_rounded_clip(bounds)
            shapes(s)
            s.pop()
        s.push_clip(rect(3.5, 3.5, 80, 80))
        shapes(s)
        s.pop()
        s.push_opacity(0.5)
        shapes(s)
        s.pop()
        s.save()
        s.rotate(30)
        shapes(s)
        s.restore()
        renderer.render_texture(s.to_node(), rect(0, 0, 400, 400))
    window.destroy()


if __name__ == "__main__":
    _draw()
