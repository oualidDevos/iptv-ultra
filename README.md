# Iptv Ultra

A personal IPTV player for Android phones and Android TV, in one app. It is a player only and comes with no channels: you add your own playlist.

## What it does

- Playlists: Xtream Codes login, M3U link or M3U file, several at once, with an offline copy of each
- Live TV with number keys, channel up and down, favorites, recent channels and automatic reconnecting
- TV guide (XMLTV, also gzipped) with now, next and a 24 hour grid
- Movies and series with description, cast and rating, that resume where you stopped
- Previous, next, 10 seconds back and forward (or tap twice on a side), and the next episode by itself
- Sound track, subtitle and picture shape selection
- Search by text or voice across channels, programmes, movies and series
- Catch-up: past programmes, where the provider keeps them
- Hiding groups, favorites and sorting for channels, movies and series
- Subtitle files (SRT, VTT, ASS) from the device, with timing, and a remembered subtitle and sound language
- Search inside a category, or for a category by name
- The channel list over the picture, and a jump back to the last channel
- Suggestions from what was watched, worked out on the device (`Taste.kt`), and "More like this" on each page
- Pausing and rewinding live channels (`Tape.kt`), the same loudness on every channel, and a TV's refresh rate matched to the video
- A Home screen, and descriptions, posters, cast, trailers and suggestions from TMDB with your own free key (`Tmdb.kt`)
- New versions from this repository's releases, installed from inside the app (`Release.kt`)
- Recording live channels, now or planned from the guide (`Recorder.kt`, `Recording.kt`)
- Profiles: own favorites, history and suggestions for each person (`Profiles.kt`)
- Watched marks on movies and episodes
- Copying everything from the phone to the TV by QR code, and a backup file
- Subtitle search on opensubtitles.com, with your own key
- Downloads of movies and episodes, Chromecast, programme reminders
- On a TV, adding a playlist from a phone by QR code
- English, French and Arabic (`Words.kt`; a test fails when a text has no translation)
- The phone as remote and keyboard for the TV, paired by QR code or a typed code, with every message encrypted (`Remote.kt`)
- Phone and TV in sync over the same link: favorites, watched marks and positions, merged change by change, only after a yes on the TV (`Sync.kt`)
- Backup channels: another copy of a channel takes over when it fails or keeps freezing (`Copies.kt`)
- Sleep timer, playback speed, subtitle size, opening a stream in another app
- PIN lock that hides groups
- Picture in picture and background sound on phones
- Every screen works with a TV remote

## Code

- `core`: reading playlists, guides and Xtream accounts, and the saved state. Plain Kotlin, no Android.
- `app`: the player (Media3 ExoPlayer) and the screens (Jetpack Compose).

## Build

Needs JDK 17 or later and the Android SDK.

    ./gradlew :core:test :app:testDebugUnitTest
    ./gradlew :app:assembleRelease

The screen tests save pictures of each screen to `app/build/screens`.

A release build is signed when `signing.properties` exists in the project root, with `storeFile`, `storePassword`, `keyAlias` and `keyPassword`. That file and the key stay out of git. An update only installs over the app when it is signed with the same key.

The app offers the latest GitHub release when its tag (`v0.14`) is newer than its own version and an `.apk` is attached to it. It also looks at `latest.json` on the branch `app`, which has the same form (`tag_name`, `body`, `assets` with `name`, `size`, `digest`, `browser_download_url`). The text (`body`) is shown in the app.

## Known limits

- Dolby (AC-3, E-AC-3) and DTS sound play only on devices that can decode or pass them through.
- The font is Sofia Sans, under the SIL Open Font License (`app/src/main/assets/sofia-sans-license.txt`).
