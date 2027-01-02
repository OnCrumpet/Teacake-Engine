# Teacake's engine: how to work here

Several people and Claude sessions change this repository at the same time. What each folder is, is in
[README.md](README.md). This page says how to try a change without waiting for a build, and which traps cost others hours.

## Try a change with the smallest step that shows it

| You changed | Step | Takes |
|---|---|---|
| Java in `translation-layer/src/api-impl` | `tools/try-java.py --since COMMIT` | 10 seconds, no build needed |
| C or C++ in `translation-layer`, `native-loader`, `opensles` | `tools/try-build.py WORK` | 40 seconds, after one whole build (2 minutes the first time) |
| `starter` (Python) | `cd starter && python3 -m pytest -q tests/test_NAME.py` | seconds |
| `runtime`, `doctor`, or anything, finally | `./build.py WORK engine.flatpak` | half an hour on 4 processors the first time, later only what changed |

Before a pull request that touches `starter`, run all of its tests once (30 seconds). Those of `test_manifest.py` and
`test_native_pins.py` that look for the parts' old addresses fail since the parts are folders here, and some need PyGObject.

COMMIT is the one that the installed engine was built from. Classes from a much newer source than the engine's fail with
`NoSuchMethodError`.

Then use an app with Teacake's repository beside this one: `tests/apps/here.sh --engine engine.flatpak "An app"`, or without
`--engine` after one of the two `try` tools. [Its CLAUDE.md](https://github.com/OnCrumpet/Teacake/blob/main/CLAUDE.md)
says more about the app tests.

When it works: commit here and push your branch, then put the commit into `COMMIT` in Teacake's `engine/build.py` together
with the app test that shows the change, and start Teacake's workflow "Apps" on that branch. It builds both processors and
uses all apps. Merge here with a merge commit, never squashed: Teacake names exact commits.

## Before you write code

- Android's own source is the answer to what something should do. Where its class fits, take it instead of writing our own,
  with its license header. `runtime` is compiled by `dx`, which knows Java 8 only: no `var`, switch expressions or `instanceof`
  patterns there.
- A new Java file must be in the list in `translation-layer/src/api-impl/meson.build`. Without it the build leaves it out
  and says nothing.
- `translation-layer/src/api-impl-jni/generated_headers` is written by `javac`. Commit it when a native method changes, and
  never copy it over a build's own.
- A fault that one app shows is mostly one of many apps. Fix what Android does differently, not the app.
- Everything must work on x86-64 and 64-bit ARM, without a graphics card, and on slow phones.

## Find out what an app does

- `TEACAKE_LOG=log.txt teacake open app.apk` keeps what the engine and the app said. The log has binary bytes: read it with
  `grep -a`. Its last lines come only when the app closes by itself or by its window's button.
- A page that stays blank is often an exception that the app or its toolkit caught. `pkill -QUIT -f ^android-translation-layer`
  writes what every thread is doing into the log.
- `ATL_VIEWDUMP` writes the tree of views ([doctor/docs/atlviewdump.md](doctor/docs/atlviewdump.md)). Other switches:
  [translation-layer/doc/Envs.md](translation-layer/doc/Envs.md). Which thread may do what:
  [translation-layer/doc/threading.md](translation-layer/doc/threading.md).
- Rust apps (Tauri, Slint) write their errors to Android's log socket: `strace -f -e trace=write,writev` shows them.

## Traps

- C: bionic's mutexes are aligned to 4 bytes, so 64-bit atomics on them work on x86 and crash on ARM (SIGBUS).
- C: GTK and Pango objects belong to the main thread, and even the reference count of a `GskPath` is not atomic, while apps
  draw from several threads.
- C: waiting for the main thread from an app's thread can stop both for good.
- `runtime`: the numbers of virtual methods of String, Object, Class and Reference are written down in
  `art/runtime/mirror/*-inl.h`. A method more in `libcore` without a change there makes every app black.
- After a failed `javac`, a build in the same folder can miss classes (`NoClassDefFoundError`). Remove `hax.jar*` there.

## Commits

- The subject says what is different for an app or its user, and names an app that shows it. One fault, one commit: changes from
  the original projects are merged into these folders, and small commits make that bearable.
- This repository is public. Put no personal or unannounced matters into it, and commit as Teacake:
  `git config user.name Teacake; git config user.email teacake@oncrumpet.com`.
