# Teacake's engine

Runs Android apps on Linux without an Android system: each app is an ordinary
program in its own window. [Teacake](https://github.com/OnCrumpet/Teacake)
installs it and opens apps with it.

| Folder | What it is | Comes from |
|---|---|---|
| `starter` | installs and starts apps, keeps them apart | [APK Starter](https://github.com/Jimbambuli/apk-starter) |
| `translation-layer` | answers what apps ask of Android | [Jimbambuli's fork](https://github.com/Jimbambuli/android_translation_layer) of [Android Translation Layer](https://gitlab.com/android_translation_layer/android_translation_layer) |
| `runtime` | ART, which runs the apps' Java and Kotlin code | [art_standalone](https://github.com/Jimbambuli/art_standalone) |
| `native-loader` | loads the apps' native code | [bionic_translation](https://github.com/Jimbambuli/bionic_translation) |
| `opensles` | sound for native code | [libopensles-standalone](https://github.com/Jimbambuli/libopensles-standalone) |
| `doctor` | finds what an app needs and the engine lacks | [atl-doctor](https://github.com/Jimbambuli/atl-doctor) |

The history of every part is here, with its authors. Each part keeps its own
license file; APK Starter and with it the whole engine are GPL-3.0-or-later.

## Build

    ./build.py WORK_FOLDER engine.flatpak

It needs git, flatpak, flatpak-builder and python3-yaml. The first build takes
about an hour, later ones only build what changed.

## Take in changes from where a part comes from

    git subtree pull --prefix=translation-layer https://gitlab.com/android_translation_layer/android_translation_layer.git master
