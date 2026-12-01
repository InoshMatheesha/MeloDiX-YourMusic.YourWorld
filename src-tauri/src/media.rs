//! Windows media controls (the media pop-up in Quick Settings / volume flyout,
//! the lock screen, and the keyboard's media keys), owned by Melodix itself.
//!
//! WebView2 used to provide these from its own msedgewebview2.exe process,
//! which has no app identity, so Windows labelled it "Unknown app". Now:
//! - the process declares Melodix's AppUserModelID, the same ID the installer
//!   puts on the Start Menu / desktop shortcuts, so Windows shows "Melodix"
//!   with its icon;
//! - the main window registers its own System Media Transport Controls
//!   session with title, artist, cover art and Previous / Play-Pause / Next;
//! - WebView2's own session is switched off (see WEBVIEW_ARGS in lib.rs).
//!
//! Buttons and media keys send the same "media-control" events as the tray.

use std::cell::RefCell;
use std::sync::OnceLock;

use tauri::Emitter;
use windows::core::{factory, HSTRING};
use windows::Foundation::{TypedEventHandler, Uri};
use windows::Media::{
    MediaPlaybackStatus, MediaPlaybackType, SystemMediaTransportControls, SystemMediaTransportControlsButton,
    SystemMediaTransportControlsButtonPressedEventArgs,
};
use windows::Storage::Streams::RandomAccessStreamReference;
use windows::Win32::Foundation::HWND;
use windows::Win32::System::WinRT::ISystemMediaTransportControlsInterop;
use windows::Win32::UI::Shell::SetCurrentProcessExplicitAppUserModelID;

/// Must match tauri.conf.json "identifier": the installer stamps it on the shortcuts.
pub const APP_ID: &str = "io.github.inoshmatheesha.moodex";

static APP: OnceLock<tauri::AppHandle> = OnceLock::new();

thread_local! {
    static SMTC: RefCell<Option<SystemMediaTransportControls>> = const { RefCell::new(None) };
    static LAST: RefCell<String> = const { RefCell::new(String::new()) };
}

/// Call first thing at startup, before any window exists.
pub fn set_app_id() {
    unsafe {
        let _ = SetCurrentProcessExplicitAppUserModelID(&HSTRING::from(APP_ID));
    }
}

/// Registers the media session for the main window (main thread).
pub fn install(app: &tauri::AppHandle, win: &tauri::WebviewWindow) {
    let Ok(h) = win.hwnd() else { return };
    let hwnd = HWND(h.0 as *mut core::ffi::c_void);
    let _ = APP.set(app.clone());
    let smtc = (|| -> windows::core::Result<SystemMediaTransportControls> {
        let interop = factory::<SystemMediaTransportControls, ISystemMediaTransportControlsInterop>()?;
        let smtc: SystemMediaTransportControls = unsafe { interop.GetForWindow(hwnd)? };
        smtc.SetIsEnabled(true)?;
        smtc.SetIsPlayEnabled(true)?;
        smtc.SetIsPauseEnabled(true)?;
        smtc.SetIsNextEnabled(true)?;
        smtc.SetIsPreviousEnabled(true)?;
        smtc.SetPlaybackStatus(MediaPlaybackStatus::Closed)?;
        smtc.ButtonPressed(&TypedEventHandler::<
            SystemMediaTransportControls,
            SystemMediaTransportControlsButtonPressedEventArgs,
        >::new(|_, args| {
            if let Some(args) = args.as_ref() {
                let action = match args.Button()? {
                    SystemMediaTransportControlsButton::Play
                    | SystemMediaTransportControlsButton::Pause => Some("play-pause"),
                    SystemMediaTransportControlsButton::Next => Some("next"),
                    SystemMediaTransportControlsButton::Previous => Some("prev"),
                    _ => None,
                };
                if let (Some(action), Some(app)) = (action, APP.get()) {
                    let _ = app.emit("media-control", action);
                }
            }
            Ok(())
        }))?;
        Ok(smtc)
    })();
    if let Ok(smtc) = smtc {
        SMTC.with(|s| *s.borrow_mut() = Some(smtc));
    }
}

/// Now-playing info for the media pop-up (main thread). Only touches Windows
/// when something changed.
pub fn update(playing: bool, has_track: bool, title: &str, artist: &str, thumbnail: &str) {
    let sig = format!("{playing}|{has_track}|{title}|{artist}|{thumbnail}");
    if LAST.with(|l| *l.borrow() == sig) {
        return;
    }
    LAST.with(|l| *l.borrow_mut() = sig);
    SMTC.with(|s| {
        let Some(smtc) = s.borrow().clone() else { return };
        let _ = (|| -> windows::core::Result<()> {
            if !has_track {
                smtc.SetPlaybackStatus(MediaPlaybackStatus::Closed)?;
                smtc.DisplayUpdater()?.ClearAll()?;
                return Ok(());
            }
            smtc.SetPlaybackStatus(if playing { MediaPlaybackStatus::Playing } else { MediaPlaybackStatus::Paused })?;
            let du = smtc.DisplayUpdater()?;
            du.SetType(MediaPlaybackType::Music)?;
            let music = du.MusicProperties()?;
            music.SetTitle(&HSTRING::from(title))?;
            music.SetArtist(&HSTRING::from(artist))?;
            if thumbnail.starts_with("https://") || thumbnail.starts_with("http://") {
                if let Ok(uri) = Uri::CreateUri(&HSTRING::from(thumbnail)) {
                    if let Ok(r) = RandomAccessStreamReference::CreateFromUri(&uri) {
                        let _ = du.SetThumbnail(&r);
                    }
                }
            }
            du.Update()
        })();
    });
}
