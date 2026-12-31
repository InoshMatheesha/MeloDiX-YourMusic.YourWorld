# Melodix for Android

Melodix for Android, version 3: a 100% native app in Kotlin, Jetpack Compose and
Material 3. No WebView, no Node, no Python. It keeps the look and layout of the
earlier Melodix app (search pill on top, glass tab bar with Home … More, round covers,
pill buttons, glass sheets), and is much faster and smoother.

It replaces the earlier WebView app (2.x) under the same app id and signing key, so it
installs over it as a normal update and brings its music along (see below).

## Status

| Milestone | What | State |
|---|---|---|
| M1 | Project, modules, theme, app shell, Baseline Profile, CI | done |
| M2 | Music sources + background playback with notification controls | done |
| M3 | Now Playing, mini player, queue (drag reorder) | done |
| M4 | Home feed with cache + skeletons, collapsing header, shrinking bar | done |
| M5 | Library, playlists, likes, history, local files, downloads | done |
| M6 | Lyrics + Wrapped | done |
| M7 | Settings, updater, import from the old app | done |
| M8 | Performance pass, Baseline Profile, Import & export, taking over from 2.x | done |

### Numbers (Pixel emulator, release build)

| | Target | Measured |
|---|---|---|
| Cold start | under 1.5 s | 0.66–0.76 s to first frame, 0.68–0.80 s fully drawn |
| Warm start | under 0.5 s | 0.42–0.47 s |
| Tap to play | under 1.5 s | 0.37–0.56 s for songs on screen (their links are fetched ahead); about 2 s for a song that was not |
| Memory while playing | under 200 MB | 96–123 MB (PSS) |
| APK | under 25 MB | 4.9 MB |
| Frames | 120 fps | the emulator's GPU is capped near 60 Hz; check on a phone (see below) |

Baseline Profile and R8 full mode are on in release builds.

## Modules

```
app                 the shell: activity, navigation, tab bar, More sheet
baselineprofile     Baseline Profile generator + Macrobenchmarks (startup, frames)
build-logic         Gradle convention plugins shared by all modules
core/model          plain Kotlin data types (Track, ...)
core/ui             theme (colours, Inter + Sora, shapes, spacing, spring motion, glass)
                    and shared components (PillButton, GlassSheet, TrackRow, CoverImage,
                    SectionHeader, MiniPlayer, BottomBar, SearchPill, skeletons)
core/data           settings (SharedPreferences), the updater, the old-app import, repositories (search, Home, play history, liked songs, playlists, albums,
                    local files from MediaStore), downloads (WorkManager, ranged pieces),
                    DataStore, Room (history, Home cache, library, lyrics cache, Wrapped daily
                    stats; migrations by hand), LRCLIB lyrics (synced first, plain as a fallback)
core/player         Media3 ExoPlayer in a MediaSessionService (background play, notification,
                    autoplay radio, offline files first) + PlayerConnection, the app's handle
                    on it; BassMeter (the bass of the app's own audio, for the cover pulse);
                    Crossfader (songs overlap at the change, each still plays to its end),
                    SleepTimer (stops at a time after a soft fade, or at the end of the song)
core/sources        MusicSource interface; YouTube Music (main) and SoundCloud (fallback)
                    through NewPipe Extractor; stream-link cache; original-first ranking;
                    the shared OkHttp client
feature/home        Home
feature/search      Search: suggestions, recent searches, results (All / Songs / Artists / Albums)
feature/player      Now Playing (the cover pulses with the bass; lyrics on/off, big cover when off; progress line, volume gauge, like,
                    synced lyrics that fill line by line, scroll along and seek on tap), Sound (every
                    preset is a record to swipe to, or an own mix), Sleep timer (a moon dial) and the queue
                    (drag to reorder, swipe to remove), as a card in Now Playing and as the Queue page
feature/library     Liked, Playlists (create, rename, delete, reorder), a playlist's page,
                    Local files, Downloads, Albums, History, Artists, and the song menu
                    (long press or ⋮ on any song: play next, queue, like, playlist, download, share)
feature/wrapped     Wrapped: Today / Month / Year / All time from the daily stats (plays and time
                    really listened per song per day), stat cards, top tracks and artists
feature/settings    Settings (accent from the cover or a fixed colour, reduce motion, lyrics, cover
                    pulse, audio quality, data saver, crossfade, clear cache), Updates (GitHub
                    Releases: notes, download, checked install) and Import & export (Spotify,
                    YouTube Music and YouTube playlist links; Melodix files in and out)
```

## Build

Needs Android Studio's JDK (or any JDK 17+) and Android SDK platform 37.2.

```sh
./gradlew assembleDebug                 # debug APK ("Melodix Dev", installs next to release)
./gradlew assembleRelease               # release APK, R8 full mode, signed if a key is set up
./gradlew testDebugUnitTest :core:model:test   # unit tests
./gradlew :app:connectedDebugAndroidTest       # UI tests (online; note: uninstalls the app afterwards)
./gradlew :feature:player:connectedDebugAndroidTest   # queue reorder UI tests (no internet needed)
./gradlew :core:data:connectedDebugAndroidTest       # database tests: history, library, Wrapped stats, upgrades, import, settings

# Checks the real YouTube Music (search, stream link, radio, album) from your PC:
./gradlew :core:sources:testDebugUnitTest -Pmelodix.live=true --tests "*LiveSourcesTest*"
# Reads a real Spotify playlist and finds its songs (prints any left out):
./gradlew :core:sources:testDebugUnitTest -Pmelodix.live=true --tests "*LivePlaylistLinkTest*"
```

`connectedDebugAndroidTest` uninstalls the app when it ends. To keep it, install the
test APK and run `adb shell am instrument -w <package>.test/androidx.test.runner.AndroidJUnitRunner`.

Tap-to-play time is logged: `adb logcat -s MelodixPlayer`. Frame times on a phone:
`adb shell dumpsys gfxinfo io.github.inoshmatheesha.melodix`.

### Release signing

Put `signing/android.properties` in the repo root (the folder is git-ignored):

```properties
storeFile=D:/path/to/melodix-release.jks
storePassword=...
keyAlias=...
keyPassword=...
```

CI reads the same values from the secrets listed in `.github/workflows/android.yml`.

### Baseline Profile and benchmarks

With a phone or emulator connected:

```sh
./gradlew :app:generateReleaseBaselineProfile     # writes app/src/release/generated/baselineProfiles/
./gradlew :baselineprofile:connectedBenchmarkReleaseAndroidTest
```

Commit the regenerated profile after big UI changes: parts it does not name run uncompiled,
which shows as stutter. Put a few songs in the phone's `Music/` first; the recording plays them
when online search does not answer.

The profile only helps once Android has compiled the app with it, so release builds carry it
inside the APK (`EmbeddedProfile.kt` in build-logic): Android 15 and newer then compile Melodix
while installing it. On Android 9 to 14 the updater in Settings takes it out of the downloaded
APK and hands it to the installer (`DexMetadata.kt`). An APK opened by hand there is compiled
later, when the phone is idle on a charger. To check, `adb shell dumpsys package dexopt` says
`speed-profile` for compiled and `verify` for not (Android 9 always says `speed-profile`: look
at the size of `oat/<abi>/base.odex` next to the installed APK, about 12 MB against 0.2 MB).

On an emulator add
`-P android.testInstrumentationRunnerArguments.androidx.benchmark.suppressErrors=EMULATOR`
to the benchmark command (emulator numbers are only a rough guide).

## Signing in

Optional: "Continue with Google" keeps this app and Melodix for Windows the same (liked
songs, playlists, history, one Wrapped). Each device writes one file into a hidden folder in
the user's own Google Drive and reads the others' (`core/data/.../sync`). Without signing in
nothing changes. The rules for joining are shared with `src/sync.rs`; after changing them,
write the examples again and run both apps' tests:

```sh
MELODIX_WRITE_EXAMPLES=1 ./gradlew :core:data:testDebugUnitTest --tests "*SharedExamplesTest*"
```

It stays hidden until `melodix.googleSignIn=true` in `gradle.properties`. Before that, one
Google Cloud project needs:

1. the Google Drive API switched on;
2. a consent screen for external users with the scope `.../auth/drive.appdata`, published
   ("In production"; while it is "Testing", only listed testers get in, for 7 days at a time);
3. a client "Android" for `io.github.inoshmatheesha.melodix` with the release key's SHA-1, and
   one for `io.github.inoshmatheesha.melodix.debug` with the debug key's SHA-1;
4. a client "Desktop app" for Windows (see [BUILD.md](../BUILD.md#signing-in-with-google)).

All clients must be in the same project, or the apps cannot see each other's files.

### Taking signing in out again

Switch it off and release an update; don't revert the commit. The database already moved to
version 4, and an app that only knows version 3 cannot open it.

- **Android:** `melodix.googleSignIn=false` in `gradle.properties`.
- **Windows:** `MELODIX_GOOGLE_ID` empty or gone from `signing/local.ps1`.
  `scripts/build-release.ps1` says whether sign-in is on.

After that update nothing about accounts is shown and nothing syncs. Everybody keeps the
music, playlists and history on each device, and Wrapped counts that device only. The hidden
folder stays in the user's Drive until they delete it (Google Drive, Settings, Manage apps).

To try it without Google (debug builds): run `python scripts/pretend_drive.py` on the PC and

```sh
adb shell "run-as io.github.inoshmatheesha.melodix.debug sh -c 'echo http://10.0.2.2:8765/ > files/pretend-drive'"
```

## Updates, moving up from 2.x, import and export

**Updates.** The updater looks at this repo's GitHub releases for an APK whose name starts
with "Melodix", preferring the universal one (`Melodix-3.0.0-universal.apk`), then one
for the phone's CPU. The download must be signed with the same key as the installed app,
or it is not installed. Test builds (`-m8`, ...) are only offered to people on a test build.
Android releases get their own tags (`android-v3.0.0`), apart from the desktop app's;
the version is read from the tag. The 2.x app's own updater also takes the newest
release with an APK, so publishing `Melodix-3.0.0-universal.apk` moves 2.x users to this app.

**Moving up from 2.x.** On its first start after the update, the app reads what 2.x saved
(liked songs, playlists, history, Wrapped stats) and imports it. Songs 2.x had no link for
(from charts and mixes) are found on YouTube Music first, originals only. If the phone is
offline, this waits for a later start. Then 2.x's runtime (Node, Python, ffmpeg, WebView
data, song cache) is deleted, often hundreds of MB. Songs it copied into its own folder stay.

**Settings → Import & export.**
- *Add a playlist from a link*: a Spotify, YouTube Music or YouTube playlist. Spotify songs
  are found on YouTube Music one by one (originals only, never covers or remixes; a song
  with no good match is left out and counted). Spotify's public page lists at most 100 songs.
- *Import from a file*: a Melodix file, from **Export for Android** in Melodix on a computer
  or from Export here. Importing the same file twice adds nothing twice.
- *Export your music*: liked songs, playlists, history and Wrapped stats in one file.

## Network

The app only talks to the music sources, LRCLIB (lyrics), cover image hosts and
GitHub Releases (updates), plus a Spotify playlist's public page when you paste its link
and Google Drive once you sign in. Nothing else.

## Licence

MIT. Inter and Sora fonts: SIL Open Font License 1.1.
