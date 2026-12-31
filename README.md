<p align="center">
  <img src="github/readme/logo.png" alt="MeloDiX - Your Music. Your World 🎧" width="180">
</p>

<p align="center">
  <h1 align="center">
  <img src="github/readme/emoj2i.gif" width="60" height="40" align="absmiddle" alt="emoji">&nbsp;Melodix
</h1>
</p>

<p align="center">
  <b>Your Music. Your World.</b><br>
  A free, open-source music player for YouTube Music, SoundCloud, and local files,<br>
  for Windows and Android, or in the browser on any phone, tablet or computer.<br>
  Built with Material Design 3, no tracking, and no account needed.<br>
  <a href="https://getmelodix.vercel.app"><b>getmelodix.vercel.app</b></a>
</p>

<p align="center">
  <a href="https://github.com/InoshMatheesha/MeloDiX-YourMusic.YourWorld/releases/latest">
    <img src="https://img.shields.io/badge/Download_for_Windows-6750A4?style=for-the-badge&logo=windows&logoColor=white" height="40" alt="Download for Windows">
  </a>
  <a href="https://getmelodix.vercel.app/#android">
    <img src="https://img.shields.io/badge/Get_it_for_Android-3DDC84?style=for-the-badge&logo=android&logoColor=white" height="40" alt="Get it for Android">
  </a>
  <a href="https://getmelodix.vercel.app">
    <img src="https://img.shields.io/badge/Website-2E9BFF?style=for-the-badge&logo=googlechrome&logoColor=white" height="40" alt="Website">
  </a>
</p>

> **Melodix 3 for Windows is a native Rust app.** Same interface, now drawn with
> [egui](https://github.com/emilk/egui) and played with
> [rodio](https://github.com/RustAudio/rodio): no WebView, no Node.js, one exe and an
> installer of about 7 MB. Melodix 2 updates itself to it and your library comes along.
> There is also an **Android app**, a native phone app of its own (see
> [Melodix on Android](#melodix-on-android)). Both apps update themselves from this
> repo's releases.

<p align="center">
  <a href="#core-features">Features</a> &nbsp;·&nbsp;
  <a href="#built-in-audio-suite">Audio Suite</a> &nbsp;·&nbsp;
  <a href="#material-design-3-expressive-ui">Interface</a> &nbsp;·&nbsp;
  <a href="#melodix-on-android">Android</a> &nbsp;·&nbsp;
  <a href="#download-and-install">Install</a> &nbsp;·&nbsp;
  <a href="#faq">FAQ</a> &nbsp;·&nbsp;
  <a href="https://getmelodix.vercel.app">Website</a> &nbsp;·&nbsp;
  <a href="#build-from-source">Build</a>
</p>

<p align="center">
  <a href="https://github.com/InoshMatheesha/MeloDiX-YourMusic.YourWorld/stargazers"><img src="https://img.shields.io/github/stars/InoshMatheesha/MeloDiX-YourMusic.YourWorld?style=flat-square&labelColor=16191C&color=CAD3F5" alt="Stars"></a>
  <a href="https://github.com/InoshMatheesha/MeloDiX-YourMusic.YourWorld/commits/main"><img src="https://img.shields.io/github/last-commit/InoshMatheesha/MeloDiX-YourMusic.YourWorld?style=flat-square&labelColor=16191C&color=94C9FF" alt="Last Commit"></a>
  <a href="https://github.com/InoshMatheesha/MeloDiX-YourMusic.YourWorld/blob/main/LICENSE"><img src="https://img.shields.io/github/license/InoshMatheesha/MeloDiX-YourMusic.YourWorld?style=flat-square&labelColor=16191C&color=8EEDD8" alt="License"></a>
  <a href="https://ko-fi.com/rootlesszen"><img src="https://img.shields.io/badge/Ko--fi-support-FF5E5B?style=flat-square&logo=kofi&logoColor=white&labelColor=16191C" alt="Support on Ko-fi"></a>
</p>

---

## What is Melodix?

Melodix is a music player for Windows and Android that brings streaming and local
playback into one place. Search across YouTube Music, YouTube and SoundCloud,
play what you find, build playlists, read synced lyrics, and keep a library of your
own files - all in one Material Design 3 app.

You need no account, and there is no telemetry. Your playlists, settings and downloads
stay on your device. If you like, sign in with Google to keep your phone and PC the same;
your music then also goes into a hidden folder in your own Google Drive.

> **Note on streaming sources.** Melodix searches public catalogues and plays
> publicly available audio streams. It is a player, not a subscription service, and
> it does not bypass paid tiers or DRM. Please respect the terms of service of each
> platform and the rights of the artists you listen to.

---

## Core features

| | |
| :-- | :-- |
| **Multi-source search** | One search bar over YouTube Music, YouTube and SoundCloud. Pick your search engine in **Settings → Interface**. |
| **Local library** | Point Melodix at a music folder and it indexes your own files alongside everything else. They get their own **Local** tab. |
| **Home page** | Rows that fill themselves from your listening: *For you* mixes, *Because you listened to…*, *On repeat*, your top artists and artists you might like, plus *New releases* and *Trending in Sri Lanka*. |
| **Albums** | Press the heart on an album to keep it in the **Albums** tab. |
| **Playlists & queue** | Create, rename and delete playlists, and drag tracks to reorder the queue. Right-click any song (long-press on a phone) for **Play next** or **Add to queue**. |
| **Import & export** | Import playlists from **Spotify**, **YouTube**, **YouTube Music**, **SoundCloud**, **Apple Music** and **Yandex Music** with a link, from Spotify and Exportify export files, or from JSON. Export all playlists to JSON. |
| **Synced lyrics** | Online lyric lookup with auto-scroll, word-by-word highlighting, a **custom lyrics editor**, and auto-translation into your language. Hide them with one click, in the side panel or in full screen. |
| **TV Karaoke mode** | Full-screen karaoke with word highlighting and an optional visualizer behind the words. |
| **Downloads** | Save tracks as **MP3**, **M4A**, **FLAC** or **Opus**. Downloads keep their cover art and show it in the list and the player. They go to `Downloads\Melodix`, or to any folder you choose. |
| **Offline library** | Keep downloaded tracks available with no connection at all. |
| **My Wave** | Recommendations built from what you actually listen to, plus a personal **Wrapped** view with top tracks and artists, and the time you actually spent listening. |
| **Mini player** | A compact, always-handy player - press <kbd>P</kbd>. |
| **Discord Rich Presence** | Show what you are playing on your Discord profile, with an option to include the artist (Windows). |
| **Last.fm scrobbling** | Scrobble your listens to Last.fm. |
| **Sleep timer** | Fade out and stop after a set time. |
| **Tray & media keys** | Minimize to tray on close, and full media-key support. On Android: lock-screen and notification controls. |
| **Blocklist** | Mute artists and tracks you never want to hear again. |
| **In-app updates** | Melodix checks for new releases in the background and shows a small **Update available** pill on Home. One click downloads it, installs it quietly and reopens Melodix on the new version. On Android the update downloads in the app and Android asks you to confirm the install. |

---

## Built-in audio suite

Melodix ships a full audio processing chain, so you can shape the sound without
any external tools.

- **10-band equalizer** - 32 Hz to 16 kHz, plus quick Low, Mid and High controls.
- **High Quality mode** - a mastering chain with **Bass Depth**, **Vocal Clarity**, **High-End Air**, saturation and a limiter.
- **Effects** - Reverb, Echo, Distortion. **Speed** moves tempo and pitch together, like a record; **Tempo** and **Pitch** move one each.
- **Volume normalization** - even out loudness across tracks, with its own limiter.
- **Crossfade** - every song plays to its very end; over its last seconds the next one fades in (6 s by default).
- **Volume gain** - push past 100% when a track is mastered quietly.
- **Audio output device** - send playback to a specific output.
- **Live visualizer** - pick from `bars`, `liquid`, `mirror`, `peaks`, `LED`, `neon`, `aurora` and `orbit`. Each band of the music moves on its own (bass, vocals, highs), bars jump with the beat and settle smoothly, and colours come from your theme. Under **Settings → Tracks → Visualizer** you can set opacity, sensitivity and smoothness, plus the playbar visualizer's **height**, **gap**, **number of bars** and **colours** (*Gradient*, *Solid* or *Rainbow*).
- **Full screen record** - in the full screen player the cover turns like a record with the music around it: *Halo bars*, *Aurora*, *Sunburst*, *Dot rings*, *Ripples*, *Neon ring* or *Stardust*, with a thin arc that shows how far into the song you are.

---

## Material Design 3 Expressive UI

The interface is built on Material Design 3 and is unusually deep in what it lets
you change:

- **Theme** - seven looks (light, dark, following Windows and more), with a custom **accent color**, palette style, brightness and intensity.
- **Dynamic color** - the accent and the background can take their colors from the current cover art.
- **Banners** - per-track banners with blur, fade, fit, opacity and custom effects; use images, GIFs or video, also behind the whole window.
- **Covers** - seven cover shapes (circle, square, clover and cookies) for the bottom bar, Now Playing and karaoke.
- **Settings** - grouped into *Personalize*, *Listening*, *Connections* and *System*, with a search box that finds any option.
- **Layout** - collapse the sidebar, move the search bar, show or hide the song panel, and pick a glass, solid or clear sidebar, and a floating or full width player bar. Drag songs and playlists to reorder them.
- **Typography & scale** - interface font, icon pack, font scale and overall UI scale.
- **Progress bar** - wave, line, neon, dots or pulse, with or without a knob.
- **Accessibility** - reduce motion, high contrast text and interface opacity.
- **Performance mode** - for older PCs: turns off the visualizer, blur and moving backgrounds and draws at most 30 frames a second.
- **120 interface languages** - the interface translates itself. Right-to-left languages are not supported yet.

---

## Melodix on Android

Melodix 3 for Android is a native phone app, built from the ground up in Kotlin
and Jetpack Compose. It opens quickly, starts most songs in well under a second,
uses about 100 MB of memory and is a 5 MB download.

- **One search** - YouTube Music, YouTube and SoundCloud together: songs, artists and albums. Covers, remixes and live versions don't push the original out of the top.
- **Home made from your listening** - *For you*, Daily Mixes, *Because you listened to*, your top artists and Trending in Sri Lanka (Sinhala songs).
- **Full-screen player** - tap or swipe up the mini player; swipe down to close. Lyrics that light up word by word, the queue right under the player, Like, and a volume gauge that follows your phone's buttons.
- **Mini player** - like, previous, play and next without opening the player; a ring around the cover shows how far the song has played.
- **Queue** - hold a song to move it. When the queue runs out, autoplay finds more like the last song.
- **Library** - Liked songs, playlists, history, the music already on your phone, and downloads that play without internet.
- **Wrapped** - your top song, tracks and artists, plays and time listened, for today, the month, the year or all time.
- **Import & export** - paste a Spotify or YouTube Music playlist link, or move everything between phones with a Melodix file (**Settings → Import & export**).
- **Lock screen & notification** - cover art, play/pause, skip and a seek bar, plus headphone buttons.
- **Your look** - an accent colour, or one taken from each song's cover; crossfade, audio quality, data saver and reduce motion in **Settings**.
- **Moving up from Melodix 2** - install 3.0 over 2.x (or let 2.x update itself): your liked songs, playlists, history and stats come along.

Requires Android 8.0 or newer. See [Download and install](#download-and-install).

---

## Screenshots

<p align="center">
  <img src="github/readme/HomePage.png" alt="Melodix home page with For you mixes, liked songs and the playing cover at the side" width="92%">
</p>
<p align="center">
  <b>Home</b> - <i>For you</i> and Daily Mixes built from your listening, with the lyrics panel docked beside the player.
</p>

<p align="center">
  <img src="github/readme/FullQueue.png" alt="Full screen with the cover at the left and the next songs on an arc around it" width="92%">
</p>
<p align="center">
  <b>Full screen</b> - the next songs ride on an arc around the cover. Lyrics share the same stage, or hide and leave it to the artwork.
</p>

<table>
  <tr>
    <td width="50%"><img src="github/readme/MusicCover.png" alt="Full-screen Now Playing view with large cover art"></td>
    <td width="50%"><img src="github/readme/WrappedSection.png" alt="Wrapped statistics showing tracks played, time listened, top tracks and top artists"></td>
  </tr>
  <tr>
    <td align="center"><b>Now Playing</b><br><sub>Full-screen cover view with ambient color pulled from the artwork</sub></td>
    <td align="center"><b>Wrapped</b><br><sub>A running picture of your listening - top tracks, top artists and totals</sub></td>
  </tr>
</table>

<p align="center">
  <img src="github/readme/About.png" alt="Settings About page with a turning record, the live signal path and listening stats" width="92%">
</p>
<p align="center">
  <b>Settings</b> - the About page: a record that turns with your music, the live path of the sound and your listening stats.
</p>

---

## Download and install

Grab the latest build from the
**[Releases page](https://github.com/InoshMatheesha/MeloDiX-YourMusic.YourWorld/releases/latest)**,
or from the website: **[getmelodix.vercel.app](https://getmelodix.vercel.app)**. Its download button
always points at the newest installer, and you can try the visualizers and audio suite right on the page.

| Platform | File | Notes |
| :-- | :-- | :-- |
| **Windows** (x64) | `Melodix_<version>_x64-setup.exe` | One-click installer. Your data is kept if you reinstall, update or uninstall. |
| **Android** 8.0+ | `Melodix-<version>-universal.apk` | One file for every phone, about 5 MB. Android releases are tagged `android-v<version>`. |

> **Android:** open the APK on your phone and allow your browser or file manager
> to install apps when Android asks. Updates come from inside the app: Melodix
> looks for one once a day, and **Settings → Updates** checks any time. Every
> version is signed with the same key, so an update installs over the old one
> and keeps your library; Melodix refuses a file that is not signed by its author.

> **"Windows protected your PC"?** Melodix is signed by its publisher **MoOdY69**,
> but with a self-signed certificate, which SmartScreen does not know yet. Click
> **More info → Run anyway**. To check you have the real file, right-click it →
> **Properties → Digital Signatures**: the signer should be *MoOdY69*, and the
> SHA-256 should match the one in the release notes.

### Required tools

Downloading and converting tracks needs **yt-dlp** and **ffmpeg**. The Android app
does not need them. On Windows you do not have to install them by hand:

> **Settings → Storage → Required tools → Install**

Melodix downloads both into its own folder and verifies the checksum. If you would
rather manage them yourself, put the programs on your `PATH` or drop them into
`%LOCALAPPDATA%\MelodixNative\bin`.

### Where your data lives

| OS | Location |
| :-- | :-- |
| Windows | `%LOCALAPPDATA%\MelodixNative`. Melodix 2 used `%LOCALAPPDATA%\Melodix\Data`; it is read once, on the first start, and never changed. |
| Android | The app's own storage, downloads included. Export a copy any time from **Settings → Import & export**. |

---

## Keyboard shortcuts

| Action | Shortcut |
| :-- | :-- |
| Play / Pause | <kbd>Space</kbd> |
| Next / Previous | <kbd>Ctrl</kbd> + <kbd>→</kbd> / <kbd>←</kbd> |
| Seek ±5 s | <kbd>→</kbd> / <kbd>←</kbd>, also with <kbd>Shift</kbd> |
| Volume ±5% | <kbd>↑</kbd> / <kbd>↓</kbd>, also with <kbd>Ctrl</kbd> |
| Mute / Unmute | <kbd>M</kbd> |
| Shuffle | <kbd>H</kbd> |
| Repeat | <kbd>R</kbd> |
| Song panel, or the lyrics in full screen | <kbd>L</kbd> |
| Full screen | <kbd>F</kbd> |
| Mini player | <kbd>P</kbd> |
| Search | <kbd>/</kbd> or <kbd>Ctrl</kbd> + <kbd>K</kbd> |
| Close what is open | <kbd>Esc</kbd> |

---

## Build from source

You need the **Rust** GNU toolchain (`stable-x86_64-pc-windows-gnu`) and
**MSYS2 mingw64** for the linker. The installer also needs **NSIS 3**.

```powershell
git clone https://github.com/InoshMatheesha/MeloDiX-YourMusic.YourWorld.git
cd MeloDiX-YourMusic.YourWorld
$env:Path = "$env:USERPROFILE\.cargo\bin;C:\msys64\mingw64\bin;$env:Path"
cargo build --release      # target\release\melodix.exe, needs no other files
powershell -ExecutionPolicy Bypass -File scripts\build-release.ps1   # installer in dist\
```

The Android app is in [`android/`](android): from version 3 a fully native app
(Kotlin, Jetpack Compose, Media3), with no WebView. It needs Android Studio's JDK
and SDK; see [android/README.md](android/README.md) for its modules, tests and numbers:

```bash
cd android
./gradlew assembleRelease   # one APK for every phone: app/build/outputs/apk/release/app-release.apk
```

Release APKs are signed with the key named in `signing/android.properties`
(git-ignored). Keep that keystore safe: Android only installs an update signed
with the same key.

See [BUILD.md](BUILD.md) for how the app is put together, signing and the release
checklist.

### Publishing a release

```powershell
powershell -ExecutionPolicy Bypass -File scripts\build-release.ps1
gh release create v<version> --latest --title "Melodix v<version>" --notes "..." `
  dist/Melodix_<version>_x64-setup.exe

# The Android app (its own version numbers, from 3.0.0), as one universal APK:
gh release create android-v<version> --title "Melodix for Android v<version>" --notes "..." `
  Melodix-<version>-universal.apk
```

Each app only looks at the releases meant for it: the desktop updater at releases
with a `-setup.exe`, the Android app at releases with a `Melodix-…apk` newer than
itself (it reads the version from the tag, so `android-v3.0.0` is 3.0.0). Android 2.x copies take the newest release with an APK, so a 3.x universal APK
moves them to the native app (it installs as an update and keeps their music).

Signing and the full checklist are in [BUILD.md](BUILD.md#code-signing).

Installed copies pick up the new release on their own (shown as the *Update
available* pill on Home), or straight away from **Settings -> Startup & window -> Check for
updates**.

### Project layout

```
src/          The Windows app (Rust): interface, player, search, imports, updater
assets/       Fonts and icons built into the exe
installer/    The NSIS installer script
android/      Android app - native Kotlin + Jetpack Compose (Media3 player, updater, import & export)
scripts/      build-release.ps1 (installer), sign.ps1 (code signing)
site/         The website (getmelodix.vercel.app), plain HTML/CSS/JS
github/       README images
```

---

## FAQ

<details>
<summary><b>Do I need an account?</b></summary>

No. Everything works without one. Signing in with Google is optional: it keeps your liked
songs, playlists, history and Wrapped the same on your phone and PC, through a hidden
folder in your own Google Drive ([privacy](https://getmelodix.vercel.app/privacy)).
Spotify and Apple Music are used only to *import* playlists you already have.
</details>

<details>
<summary><b>Does Melodix track me?</b></summary>

No telemetry, no analytics, no ads. Playlists, settings and downloads are stored
locally. The only network traffic is to the music sources, lyric providers, and the
GitHub releases endpoint for updates - plus Discord and Last.fm if you turn those on, and
Google Drive if you sign in.
</details>

<details>
<summary><b>Is there an Android app? How does it update?</b></summary>

Yes. Get the APK from [the website](https://getmelodix.vercel.app/#android) or the
newest `android-v…` release on the
[Releases page](https://github.com/InoshMatheesha/MeloDiX-YourMusic.YourWorld/releases)
(`Melodix-<version>-universal.apk`, one file for every phone). Melodix looks for
updates once a day and from **Settings → Updates**; an update installs over the old
version and keeps your library. Melodix 2.x updates itself to 3.0 the same way.
</details>

<details>
<summary><b>Downloads or playback fail.</b></summary>

On Windows, almost always missing or outdated tools. Open **Settings → Storage → Required
tools** and press **Update** - yt-dlp in particular needs regular updates as sites change.

If Melodix says Windows does not let it save in a folder, **Controlled folder access** in
Windows Security protects that folder. Pick another one in **Settings → Storage**, or allow
Melodix there.
</details>

<details>
<summary><b>The app feels slow or stutters.</b></summary>

Turn on **Reduce motion** in **Settings → Advanced**, and turn off the visualizer and
the cover background.
</details>

<details>
<summary><b>How do I move my library to another machine?</b></summary>

Close Melodix and copy the folder `%LOCALAPPDATA%\MelodixNative` to the other machine.
Playlists alone can be exported as JSON in **Settings → Storage**.
</details>

---

## Contributing

Issues and pull requests are welcome.

1. Open an [issue](https://github.com/InoshMatheesha/MeloDiX-YourMusic.YourWorld/issues) first for anything substantial - there are bug report and feature request templates.
2. Fork, branch, and keep changes focused.
3. Make sure `cargo clippy --all-targets` and `cargo test` (and `./gradlew assembleDebug` in `android/`, if you touched it) pass before opening a PR, and fill in the pull request template.

---

## License

Released under the [MIT License](LICENSE).

---

## Credits and thanks

Melodix would not exist without the work it is built on.

### 🙏 Thanks to the original creator

Melodix is a customized build of **[Riff](https://github.com/rootscripts/riff)** by
**[rootscripts](https://github.com/rootscripts)**, who released the source code that
made this project possible. The entire foundation of this player - its architecture,
its audio engine and its Material Design 3 interface - comes from that work.

Thank you for making it open source. 💜

> If you like Melodix, please go star the original project:
> **[github.com/rootscripts/riff](https://github.com/rootscripts/riff)**

### Built with

- [egui](https://github.com/emilk/egui) - the Windows interface
- [rodio](https://github.com/RustAudio/rodio) and [Symphonia](https://github.com/pdeljanov/Symphonia) - Windows playback and decoding
- [Jetpack Compose](https://developer.android.com/compose) - the Android app's UI
- [AndroidX Media3](https://developer.android.com/media/media3) - Android playback, controls and the media notification
- [NewPipe Extractor](https://github.com/TeamNewPipe/NewPipeExtractor) - YouTube Music and SoundCloud on Android
- [yt-dlp](https://github.com/yt-dlp/yt-dlp) and [ffmpeg](https://ffmpeg.org/) - media fetching and conversion
- [Material Design 3](https://m3.material.io/) - the design language

---

<p align="center">
  <img src="github/readme/logo.png" width="64" alt="Melodix"><br>
  <b>Melodix</b> - Your Music. Your World.<br>
  <a href="https://getmelodix.vercel.app">getmelodix.vercel.app</a><br>
  <sub>Made with 💜 by <a href="https://github.com/InoshMatheesha">Inosh Matheesha</a> · based on <a href="https://github.com/rootscripts/riff">Riff</a> by rootscripts</sub>
</p>

<p align="center">
  <a href="https://ko-fi.com/rootlesszen"><img src="https://img.shields.io/badge/Support%20on%20Ko--fi-FF5E5B?style=for-the-badge&logo=kofi&logoColor=white" alt="Ko-fi"></a>
</p>
