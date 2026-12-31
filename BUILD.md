# Melodix for Windows - Build Guide

Melodix 3 is one native Rust program: the interface is drawn with
[egui](https://github.com/emilk/egui) and the music is played with
[rodio](https://github.com/RustAudio/rodio) and Symphonia. There is no WebView, no
Node.js and no local server. The Android app lives in [`android/`](android) and has
its own guide.

## How it is put together

| Files in `src/` | What they do |
| :-- | :-- |
| `main.rs`, `app.rs` | Start, window, shortcuts, and the link between interface and player |
| `shell.rs`, `pages.rs`, `settings.rs`, `popups.rs`, `sheets.rs`, `account.rs` | The screens |
| `kit.rs`, `gfx.rs`, `glass.rs`, `theme.rs`, `icons.rs`, `packs.rs`, `viz.rs`, `media.rs` | Drawing: widgets, effects, colors, icons, visualizers, banners |
| `player.rs`, `audio.rs`, `dsp.rs` | Queue and library, playback, equalizer and effects |
| `net.rs`, `cloud.rs`, `stream.rs`, `imports.rs` | YouTube Music, YouTube, SoundCloud, streaming and downloads, playlist imports |
| `lastfm.rs`, `discord.rs`, `win.rs` | Last.fm, Discord, and the Windows parts (tray, media keys, startup) |
| `sync.rs` | The optional account: joins this library with the user's other devices |
| `updates.rs` | Finds, checks and installs new versions |
| `tongue.rs` | Interface languages. `build.rs` collects the words |
| `store.rs`, `model.rs`, `util.rs` | Saved data |

Pages read the player and push actions; the actions run after the frame is drawn.
Slow work runs on threads that send a message back.

Data is in `%LOCALAPPDATA%\MelodixNative`. Set `MELODIX_NATIVE_DATA` to another
folder while testing. On the first start the library of Melodix 2 is copied from
`%LOCALAPPDATA%\Melodix\Data`, which is only read.

## Prerequisites

- **Rust**, GNU toolchain: `stable-x86_64-pc-windows-gnu`
- **MSYS2 mingw64** (`C:\msys64\mingw64\bin`) for gcc and windres
- **NSIS 3**, only for the installer

## Build

```powershell
$env:Path = "$env:USERPROFILE\.cargo\bin;C:\msys64\mingw64\bin;$env:Path"
cargo run                        # run from source
cargo test                       # tests; add "-- --ignored" for the ones that use the internet
cargo clippy --all-targets
cargo build --release            # target\release\melodix.exe, needs no other files
```

`scripts\build-release.ps1` makes the release: it builds, signs `melodix.exe`, packs
it with `installer\melodix.nsi`, signs the uninstaller and the installer, and prints
the SHA-256. The result is `dist\Melodix_<version>_x64-setup.exe`. It looks for
`makensis.exe` in `MELODIX_MAKENSIS`, on `PATH` and in the usual folders.

### Pictures of every screen

```powershell
cargo build --release --features tour
$env:MELODIX_NATIVE_DATA = 'C:\test\data'; $env:MELODIX_TOUR = 'C:\test\shots'
$env:MELODIX_ONLY = 'home,search'   # optional
target\release\melodix.exe
```

It plays at volume 0 and closes itself. Never release a build with this feature: it
also lets `MELODIX_RELEASES` point the updater at a test server.

## Signing in with Google

The optional account keeps the Windows and Android apps the same through a hidden folder
in the user's own Google Drive (`drive.appdata`, which cannot see other files). There is no
Melodix server. A build shows it only when it knows Google's client for this app:

```powershell
$env:MELODIX_GOOGLE_ID = '....apps.googleusercontent.com'   # client of the type "Desktop app"
$env:MELODIX_GOOGLE_SECRET = '...'
```

For releases put both lines in `signing/local.ps1` (git-ignored); never commit them. The
Android side, and how the Google Cloud project is set up, is in
[android/README.md](android/README.md#signing-in).

To try it without Google, run `python scripts/pretend_drive.py` and start a debug build (or
one with the feature `tour`) with `MELODIX_PRETEND_DRIVE=http://127.0.0.1:8765/`.

How libraries join is written twice, in `src/sync.rs` and in the Android app's
`SyncRules.kt`. Both are tested against the same examples
(`android/core/data/src/test/resources/sync/examples.json`), so change them together.

## Code signing

`scripts\sign.ps1` signs one file with SHA-256 and a timestamp, so the signature
stays valid after the certificate expires. The certificate is found in this order:

1. `MELODIX_SIGN_PFX` (+ `MELODIX_SIGN_PASSWORD`): a .pfx file
2. `MELODIX_SIGN_THUMBPRINT`: a certificate in `Cert:\CurrentUser\My`
3. a code-signing certificate for `CN=MoOdY69` in `Cert:\CurrentUser\My`

With none available the build still succeeds, unsigned, with a warning. Settings for
one computer (signtool path, thumbprint) go in `signing/local.ps1`, which is
git-ignored. Never commit `.pfx` files or passwords.

The current certificate is self-signed (`CN=MoOdY69`). Files are signed and
tamper-evident, but SmartScreen still shows "Unknown publisher" until a CA-issued
certificate is used.

**The updater only installs a file signed with the certificate named by `SIGNER` in
`src/updates.rs`.** Before moving to another certificate, release a version that
accepts both, signed with the old one.

## The installer

- Installs to `%LOCALAPPDATA%\Melodix`, for the current user, without admin rights.
- `/S` installs quietly, `/R` starts Melodix afterwards. The updater uses both, and
  Melodix 2 uses `/S`, so keep the NSIS format and the `-setup.exe` name.
- It waits up to 20 seconds for Melodix to close, and removes the parts of version 2
  that are no longer used. Libraries and settings are never deleted.
- `/DNAME=MelodixTest /DTEST` builds one that installs beside the real app.

## Release checklist

1. Raise the version in `Cargo.toml` and run `cargo build` so `Cargo.lock` follows.
2. Run the tests and clippy, then `scripts\build-release.ps1`, and check the
   signature it prints.
3. Try the installer, then publish it with its SHA-256:

   ```powershell
   gh release create v<version> --latest --title "Melodix v<version>" --notes-file notes.md dist\Melodix_<version>_x64-setup.exe
   ```
