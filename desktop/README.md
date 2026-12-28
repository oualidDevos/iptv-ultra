# Iptv Ultra for computers

The same player for macOS and Windows, with a mouse and a keyboard. It shares `core`, the translations (`Words.kt`), the fonts and the saved state with the Android app, so a backup file from the phone opens here and the other way round.

The screens are Compose Multiplatform. Video is played by libVLC 3, which reads what providers send (MPEG-TS, HLS, MKV, AC-3, E-AC-3, DTS, HEVC) on every system. Its pictures are drawn by the app itself (`Frames.kt`), so that controls can lie over them. `Vlc.kt` calls libVLC directly through JNA.

## Build

This folder is a Gradle build of its own and needs no Android SDK, only JDK 21.

    ./gradlew -p desktop test
    ./gradlew -p desktop run

From the source code it uses the VLC that is installed (on Linux), or the folder named in `ULTRA_VLC`, with `lib` and `plugins` in it (on Windows, the folder of VLC). `ULTRA_HOME` keeps the app's data somewhere else.

Installers can only be made on their own system. `.github/workflows/desktop.yml` makes them for Macs with Apple chips, Macs with Intel chips and Windows, puts libVLC inside, and then runs the finished app with `--check`, which plays a few files and fails when no picture comes out. The results are attached to the run.

A commit whose message contains `[publish desktop]` also puts the installers on the releases page, as `desktop-v` and the version. Raise `appVersion` in `build.gradle.kts` first.

The app is not signed with a paid certificate, so macOS and Windows warn when it is opened for the first time.

libVLC is under the LGPL 2.1 or later, and some of its plugins under the GPL 2 or later. Its licence is in the `vlc` folder inside the app, and its source code is on [videolan.org](https://www.videolan.org/vlc/download-sources.html).
