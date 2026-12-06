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

> **This is the Rust / Tauri rewrite of Melodix.** Same UI, same search/streaming
> backend, now a native Tauri shell instead of Electron - about 150-250 MB RAM in
> use instead of 600 MB-1 GB, and a ~10 MB installer plus a bundled Node runtime
> instead of ~150 MB. There is also an **Android app**: since
> **3.0** a native phone app of its own (see [Melodix on Android](#melodix-on-android)). Google/YouTube
> Music sign-in, the mini player and lyrics overlay windows, and themes/plugins
> management are still being ported - see [BUILD.md](BUILD.md) for the staged roadmap. Both apps
> update themselves from this repo's releases.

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
playback into one place. Search across YouTube Music, YouTube, SoundCloud, Spotify and Yandex Music,
play what you find, build playlists, read synced lyrics, and keep a library of your
own files - all in one Material Design 3 app.

There is no account, no sign-up, and no telemetry. Your playlists, settings and
downloads stay on your device.

> **Note on streaming sources.** Melodix searches public catalogues and plays
> publicly available audio streams. It is a player, not a subscription service, and
> it does not bypass paid tiers or DRM. Please respect the terms of service of each
> platform and the rights of the artists you listen to.

---

## Core features

| | |
| :-- | :-- |
| **Multi-source search** | One search bar over YouTube Music, YouTube, SoundCloud, Spotify and Yandex Music. Pick your default engine in Settings. |
| **Local library** | Point Melodix at a music folder and it indexes your own files alongside everything else. Albums, artists and a dedicated **My files** tab. |
| **Home page** | Rows that fill themselves from your listening: *For you* mixes, *Because you listened to…*, *On repeat*, your top artists and artists you might like, plus *New releases*, regional charts and genre shelves. |
| **Playlists & queue** | Create and delete playlists, and drag tracks to reorder them in playlists, Liked songs and the queue. Right-click any song (long-press on a phone) for **Play next** or **Add to queue**. |
| **Import & export** | Import playlists from **Spotify**, **Apple Music**, a plain link, or JSON. Export all playlists to JSON, or your whole profile as a portable `.mdacc` account file. |
| **Synced lyrics** | Online lyric lookup with auto-scroll, word-by-word highlighting, a **custom lyrics editor**, and auto-translation into your language. |
| **TV Karaoke mode** | Full-screen karaoke with word highlighting and an optional visualizer behind the words. |
| **Downloads** | Save tracks as **MP3**, **FLAC** or **M4A**, with a *Trim best part* mode for clips. Downloads keep their cover art and show it in the list and the player. Choose your own download folder. |
| **Offline library** | Keep downloaded tracks available with no connection at all. |
| **My Wave** | Recommendations built from what you actually listen to, plus a personal **Wrapped** view with top tracks and artists, and the time you actually spent listening. |
| **Mini player** | A compact, always-handy player - press <kbd>P</kbd>. |
| **Discord Rich Presence** | Show what you are playing on your Discord profile, with an option to include the artist (Windows). |
| **Last.fm scrobbling** | Scrobble your listens to Last.fm. |
| **Sleep timer** | Fade out and stop after a set time. |
| **Tray & media keys** | Minimize to tray on close, and full media-key support, including a legacy capture mode for Windows. On Android: lock-screen and notification controls. |
| **Blocklist** | Mute artists and tracks you never want to hear again. |
| **In-app updates** | Melodix checks for new releases in the background and shows a small **Update available** pill on Home. One click downloads it, installs it quietly and reopens Melodix on the new version. On Android the update downloads in the app and Android asks you to confirm the install. |

---

## Built-in audio suite

Melodix ships a full Web Audio processing chain, so you can shape the sound without
any external tools.

- **10-band equalizer** - 32 Hz to 16 kHz, with savable, renamable custom presets and smooth preset transitions.
- **High Quality mode** - a mastering chain with **Bass Depth**, **Vocal Clarity**, **High-End Air**, saturation and a limiter.
- **Effects** - Reverb, Echo, Distortion, and independent **Speed**, **Tempo** and **Pitch** control.
- **Volume normalization** - even out loudness across tracks, with its own limiter.
- **Crossfade** - every song plays to its very end; over its last seconds the next one fades in (6 s by default).
- **Volume gain** - push past 100% when a track is mastered quietly.
- **Audio output device** - send playback to a specific output.
- **Live visualizer** - pick from `bars`, `liquid`, `mirror`, `peaks`, `LED`, `neon`, `aurora` and `orbit`. Each band of the music moves on its own (bass, vocals, highs), bars jump with the beat and settle smoothly, and colours come from your theme. Under **Settings → Tracks → Visualizer & cover tuning** you can set opacity, sensitivity and smoothness, plus the playbar visualizer's **height**, **gap**, **number of bars** and **colours** (*Gradient*, *Solid* or *Rainbow*).

---

## Material Design 3 Expressive UI

The interface is built on Material Design 3 and is unusually deep in what it lets
you change:

- **Theme** - light / dark / system, a custom **accent color**, palette style, hue, brightness and intensity.
- **Dynamic color** - a mesh gradient and ambient light that can take their colors from the current cover art.
- **Banners** - per-track banners with blur, fade, fit, opacity and custom effects; use images or video as background media.
- **Covers** - eleven cover shapes (morph, circle, squircle, cookie, flower, star, heart and more) for the bottom bar, Now Playing and karaoke.
- **Settings** - grouped into *Personalize*, *Listening*, *Connections* and *System*, with a search box that finds any option.
- **Layout** - rearrange the sidebar and home page, switch to a classic sidebar, move the search bar, hide the titlebar, or hide the engine buttons.
- **Typography & scale** - interface font, font scale and overall UI scale.
- **Progress bar** - wavy or plain, with custom knob and background styling.
- **Accessibility** - reduce motion, a **Performance mode** for lower-end machines, a *No-Hand* cursor mode, interface opacity, and full right-to-left layout support.
- **132 interface languages** - the UI auto-translates, including RTL languages such as Arabic, Persian, Hebrew and Urdu.
- **CSS editor** - a built-in editor under **Settings → Advanced** for live-tweaking the interface.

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
  <img src="github/readme/HomePage.png" alt="Melodix home page with For you mixes, liked songs and the lyrics panel" width="92%">
</p>
<p align="center">
  <b>Home</b> - <i>For you</i> and Daily Mixes built from your listening, with the lyrics panel docked beside the player.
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
  <img src="github/readme/About.png" alt="Settings About page styled as vinyl liner notes" width="92%">
</p>
<p align="center">
  <b>Settings</b> - the About page, styled as a record sleeve, with updates, shortcuts, diagnostics and your listening stats.
</p>

---

## Download and install

Grab the latest build from the
**[Releases page](https://github.com/InoshMatheesha/MeloDiX-YourMusic.YourWorld/releases/latest)**,
or from the website: **[getmelodix.vercel.app](https://getmelodix.vercel.app)**. Its download button
always points at the newest installer, and you can try the visualizers and audio suite right on the page.

| Platform | File | Notes |
| :-- | :-- | :-- |
| **Windows** (x64) | `Melodix_<version>_x64-setup.exe` | One-click installer. Your data is kept if you reinstall or update. |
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

> **Settings → Required tools → Install**

Melodix downloads both into its own folder and verifies the checksum. If you would
rather manage them yourself, put the binaries on your `PATH` or drop them into the
app's `bin/` folder.

### Where your data lives

| OS | Location |
| :-- | :-- |
| Windows | `%LOCALAPPDATA%\Moodex` |
| Android | The app's own storage, downloads included. Export a copy any time from **Settings → Import & export**. |

On Windows, change it any time from **Settings -> Storage -> Data location**.

---

## Keyboard shortcuts

| Action | Shortcut |
| :-- | :-- |
| Play / Pause | <kbd>Space</kbd> |
| Next / Previous | <kbd>Ctrl</kbd> + <kbd>→</kbd> / <kbd>←</kbd> |
| Seek ±5 s | <kbd>Shift</kbd> + <kbd>→</kbd> / <kbd>←</kbd> |
| Volume ±5% | <kbd>Ctrl</kbd> + <kbd>↑</kbd> / <kbd>↓</kbd> |
| Mute / Unmute | <kbd>M</kbd> |
| Shuffle | <kbd>H</kbd> |
| Repeat | <kbd>R</kbd> |
| Lyrics | <kbd>L</kbd> |
| TV Karaoke | <kbd>F</kbd> |
| Mini player | <kbd>P</kbd> |
| Search | <kbd>/</kbd> or <kbd>Ctrl</kbd> + <kbd>K</kbd> |
| Close / Blur | <kbd>Esc</kbd> |

---

## Customizing with CSS

For your own tweaks, use the built-in **CSS editor** in **Settings → Advanced**. Melodix sets its colours from
JavaScript, so add `!important` to override them:

```css
:root { --md-sys-color-primary: #8EEDD8 !important; }
```

If a tweak breaks the layout, <kbd>Ctrl</kbd> + <kbd>Shift</kbd> + <kbd>R</kbd>
turns all custom CSS off.

---

## Build from source

You need the **Rust** GNU toolchain (`stable-x86_64-pc-windows-gnu`), a GNU linker
(this project builds with **MSYS2 mingw64**), and **Node.js** (only to run the
Tauri CLI - the app bundles its own `node.exe` for the search/streaming backend).

```powershell
git clone https://github.com/InoshMatheesha/MeloDiX-YourMusic.YourWorld.git
cd MeloDiX-YourMusic.YourWorld
$env:Path = "$env:USERPROFILE\.cargo\bin;C:\msys64\mingw64\bin;$env:Path"
powershell -ExecutionPolicy Bypass -File scripts\fetch-node.ps1   # bundled Node runtime
npm install
npx tauri dev      # run from source
npx tauri build    # release build + NSIS installer (signed when a certificate is set up)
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

See [BUILD.md](BUILD.md) for the full architecture notes and the staged roadmap
of what still needs porting from the Electron build.

### Publishing a release

```powershell
npx tauri build
gh release create v<version> --latest --title "Melodix v<version>" --notes "..." `
  src-tauri/target/release/bundle/nsis/Melodix_<version>_x64-setup.exe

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
available* pill on Home), or straight away from **Settings -> About -> Check for
updates**.

### Project layout

```
src-tauri/    Rust shell - window, tray, startup/update settings, the updater
webroot/      The UI - app.js, audio.js (Web Audio chain), shapes.js, styles.css
sidecar/      Local backend (Node) - search, streaming, yt-dlp/ffmpeg management
android/      Android app - native Kotlin + Jetpack Compose (Media3 player, updater, import & export)
scripts/      fetch-node.ps1 (bundled Node runtime), sign.ps1 (code signing)
site/         The website (getmelodix.vercel.app), plain HTML/CSS/JS
github/       README images
```

---

## FAQ

<details>
<summary><b>Do I need an account?</b></summary>

No. There is no sign-up and no login. Spotify and Apple Music are used only to
*import* playlists you already have.
</details>

<details>
<summary><b>Does Melodix track me?</b></summary>

No telemetry, no analytics, no ads. Playlists, settings and downloads are stored
locally. The only network traffic is to the music sources, lyric providers, and the
GitHub releases endpoint for updates - plus Discord and Last.fm if you turn those on.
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

On Windows, almost always missing or outdated tools. Open **Settings → Required tools** and
reinstall **yt-dlp** and **ffmpeg** - yt-dlp in particular needs regular updates as
sites change. If a specific source is blocked on your network, try the
**In-app proxy** option in Settings.
</details>

<details>
<summary><b>The app feels slow or stutters.</b></summary>

Turn on **Performance mode** and **Reduce motion** in Settings, and lower or disable
the visualizer, mesh gradient and banner effects.
</details>

<details>
<summary><b>How do I move my library to another machine?</b></summary>

**Settings → Export Melodix account (.mdacc)**, then import that file on the other
machine. Playlists alone can be exported as JSON.
</details>

---

## Contributing

Issues and pull requests are welcome.

1. Open an [issue](https://github.com/InoshMatheesha/MeloDiX-YourMusic.YourWorld/issues) first for anything substantial - there are bug report and feature request templates.
2. Fork, branch, and keep changes focused.
3. Make sure `npx tauri build` (and `./gradlew assembleDebug` in `android/`, if you touched it) succeeds before opening a PR, and fill in the pull request template.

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

- [Tauri](https://tauri.app/) - the Rust desktop shell, on top of Windows' own WebView2
- [Jetpack Compose](https://developer.android.com/compose) - the Android app's UI
- [AndroidX Media3](https://developer.android.com/media/media3) - Android playback, controls and the media notification
- [NewPipe Extractor](https://github.com/TeamNewPipe/NewPipeExtractor) - YouTube Music and SoundCloud on Android
- [hls.js](https://github.com/video-dev/hls.js) - adaptive streaming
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
