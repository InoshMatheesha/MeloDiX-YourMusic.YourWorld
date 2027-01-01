// Windows pieces: tray icon, media keys, start with Windows, one running copy.
use crate::model::Track;
use crossbeam_channel::{Receiver, Sender, unbounded};
use egui::{Context, IconData};
use raw_window_handle::{HasWindowHandle, RawWindowHandle};
use souvlaki::{MediaControlEvent, MediaControls, MediaMetadata, MediaPlayback, MediaPosition, PlatformConfig, SeekDirection};
use std::ffi::c_void;
use std::time::Duration;
use tray_icon::menu::{Menu, MenuEvent, MenuItem, PredefinedMenuItem};
use tray_icon::{Icon, MouseButton, MouseButtonState, TrayIcon, TrayIconBuilder, TrayIconEvent};
use windows::Data::Xml::Dom::XmlDocument;
use windows::Foundation::TypedEventHandler;
use windows::UI::Notifications::{ToastNotification, ToastNotificationManager};
use windows::Win32::Foundation::{ERROR_ALREADY_EXISTS, GetLastError, HANDLE, HWND, RECT};
use windows::Win32::Graphics::Dwm::{DWMWA_WINDOW_CORNER_PREFERENCE, DwmSetWindowAttribute};
use windows::Win32::Graphics::Gdi::{GetMonitorInfoW, MONITOR_DEFAULTTONEAREST, MONITOR_DEFAULTTONULL, MONITORINFO, MonitorFromWindow};
use windows::Win32::System::Registry::{HKEY_CURRENT_USER, REG_DWORD, REG_SZ, RRF_RT_DWORD, RRF_RT_REG_SZ, RegDeleteKeyValueW, RegGetValueW, RegSetKeyValueW};
use windows::Win32::System::Threading::{CreateEventW, INFINITE, ProcessExtensionPointDisablePolicy, SetEvent, SetProcessMitigationPolicy, WaitForSingleObject};
use windows::Win32::UI::Shell::SetCurrentProcessExplicitAppUserModelID;
use windows::Win32::UI::WindowsAndMessaging::{GetWindowRect, SW_HIDE, SW_RESTORE, SW_SHOW, SWP_NOACTIVATE, SWP_NOZORDER, SetForegroundWindow, SetWindowPos, ShowWindow};
use windows::core::{HSTRING, PCWSTR, w};

// What the system asks of the player.
#[derive(Clone, Debug)]
pub enum Ask {
    Show,
    Quit,
    Toggle,
    Play,
    Pause,
    Next,
    Prev,
    SeekTo(f64),
    SeekBy(f64),
}

pub struct Win {
    pub hwnd: HWND,
    pub asks: Receiver<Ask>,
    tray: Option<TrayIcon>,
    media: Option<MediaControls>,
    told: String,
    told_at: std::time::Instant,
    tx: Sender<Ask>,
    ctx: Context,
}

// True when this is the only copy; otherwise the running one is asked to show itself.
pub fn only_copy(ctx_tx: &Sender<Ask>, wake: std::sync::Arc<std::sync::OnceLock<Context>>) -> bool {
    // A moved data folder counts as a separate app, so tests do not disturb the real one.
    let tag = crate::util::sha1_hex(crate::store::data_dir().to_string_lossy().to_lowercase().as_bytes());
    let name = HSTRING::from(format!("MelodixNative-{}", &tag[..12]));
    unsafe {
        let Ok(ev) = CreateEventW(None, false, false, &name) else { return true };
        if GetLastError() == ERROR_ALREADY_EXISTS {
            let _ = SetEvent(ev);
            return false;
        }
        let (tx, raw) = (ctx_tx.clone(), ev.0 as usize);
        std::thread::spawn(move || {
            loop {
                WaitForSingleObject(HANDLE(raw as *mut c_void), INFINITE);
                let _ = tx.send(Ask::Show);
                if let Some(c) = wake.get() {
                    c.request_repaint();
                }
            }
        });
    }
    true
}

// The same id as the Start menu shortcut, so Windows groups them and allows notifications.
const APP_ID: &str = "io.github.inoshmatheesha.moodex";
static NOTE: std::sync::Mutex<Option<ToastNotification>> = std::sync::Mutex::new(None);

pub fn identity() {
    let key = HSTRING::from(format!("Software\\Classes\\AppUserModelId\\{APP_ID}"));
    let name = HSTRING::from("Melodix");
    unsafe {
        let _ = SetCurrentProcessExplicitAppUserModelID(&HSTRING::from(APP_ID));
        let _ = RegSetKeyValueW(HKEY_CURRENT_USER, &key, w!("DisplayName"), REG_SZ.0, Some(name.as_ptr() as *const c_void), (name.len() as u32 + 1) * 2);
    }
}

// Keeps frame counters such as RivaTuner from drawing over the window.
pub fn no_overlays() {
    let on = 1u32;
    if let Err(e) = unsafe { SetProcessMitigationPolicy(ProcessExtensionPointDisablePolicy, &on as *const u32 as *const c_void, 4) } {
        log::warn!("overlays: {e}");
    }
}

const RUN: PCWSTR = w!("Software\\Microsoft\\Windows\\CurrentVersion\\Run");
// The name the earlier versions used, so there is only ever one entry.
const NAME: PCWSTR = w!("MelodixTauri");

// Adds or removes the start-with-Windows entry.
pub fn launch(on: bool) -> bool {
    unsafe {
        if !on {
            let _ = RegDeleteKeyValueW(HKEY_CURRENT_USER, RUN, NAME);
            return true;
        }
        let Ok(exe) = std::env::current_exe() else { return false };
        let v = HSTRING::from(format!("\"{}\" --startup", exe.display()));
        RegSetKeyValueW(HKEY_CURRENT_USER, RUN, NAME, REG_SZ.0, Some(v.as_ptr() as *const c_void), (v.len() as u32 + 1) * 2).is_ok()
    }
}

pub fn launches() -> bool {
    unsafe { RegGetValueW(HKEY_CURRENT_USER, RUN, NAME, RRF_RT_REG_SZ, None, None, None).is_ok() }
}

// Whether Windows apps use the light look.
pub fn light_mode() -> bool {
    let (mut v, mut n) = (0u32, 4u32);
    let key = w!("Software\\Microsoft\\Windows\\CurrentVersion\\Themes\\Personalize");
    let _ = REG_DWORD;
    unsafe { RegGetValueW(HKEY_CURRENT_USER, key, w!("AppsUseLightTheme"), RRF_RT_DWORD, None, Some(&mut v as *mut u32 as *mut c_void), Some(&mut n)).is_ok() && v == 1 }
}

fn tray_icon(i: &IconData) -> Option<Icon> {
    Icon::from_rgba(i.rgba.clone(), i.width, i.height).ok()
}

impl Win {
    pub fn new(frame: &impl HasWindowHandle, ctx: &Context, tx: Sender<Ask>, asks: Receiver<Ask>, icon: Option<IconData>) -> Option<Win> {
        let RawWindowHandle::Win32(h) = frame.window_handle().ok()?.as_raw() else { return None };
        let hwnd = HWND(h.hwnd.get() as *mut c_void);
        unsafe {
            // 2 asks Windows 11 for its round corners.
            let round = 2i32;
            let _ = DwmSetWindowAttribute(hwnd, DWMWA_WINDOW_CORNER_PREFERENCE, &round as *const i32 as *const c_void, 4);
        }

        screens::start(hwnd);
        thumbs::start(hwnd, tx.clone(), ctx.clone());
        let (t, c) = (tx.clone(), ctx.clone());
        let media = MediaControls::new(PlatformConfig { dbus_name: "melodix", display_name: "Melodix", hwnd: Some(hwnd.0) })
            .and_then(|mut m| {
                m.attach(move |e| {
                    let dir = |d: SeekDirection| if d == SeekDirection::Forward { 1.0 } else { -1.0 };
                    let a = match e {
                        MediaControlEvent::Play => Ask::Play,
                        MediaControlEvent::Pause | MediaControlEvent::Stop => Ask::Pause,
                        MediaControlEvent::Toggle => Ask::Toggle,
                        MediaControlEvent::Next => Ask::Next,
                        MediaControlEvent::Previous => Ask::Prev,
                        MediaControlEvent::Seek(d) => Ask::SeekBy(10.0 * dir(d)),
                        MediaControlEvent::SeekBy(d, by) => Ask::SeekBy(by.as_secs_f64() * dir(d)),
                        MediaControlEvent::SetPosition(p) => Ask::SeekTo(p.0.as_secs_f64()),
                        MediaControlEvent::Raise => Ask::Show,
                        _ => return,
                    };
                    let _ = t.send(a);
                    c.request_repaint();
                })?;
                Ok(m)
            })
            .map_err(|e| log::warn!("media keys: {e:?}"))
            .ok();

        let menu = Menu::new();
        let item = |s: &str, id: &str| MenuItem::with_id(id, s, true, None);
        let _ = menu.append_items(&[
            &item("Open Melodix", "show"),
            &PredefinedMenuItem::separator(),
            &item("Play / Pause", "toggle"),
            &item("Next", "next"),
            &item("Previous", "prev"),
            &PredefinedMenuItem::separator(),
            &item("Quit", "quit"),
        ]);
        let mut b = TrayIconBuilder::new().with_tooltip("Melodix").with_menu(Box::new(menu)).with_menu_on_left_click(false);
        if let Some(i) = icon.as_ref().and_then(tray_icon) {
            b = b.with_icon(i);
        }
        let tray = b.build().map_err(|e| log::warn!("tray: {e}")).ok();
        let (t, c) = (tx.clone(), ctx.clone());
        MenuEvent::set_event_handler(Some(move |e: MenuEvent| {
            let a = match e.id.0.as_str() {
                "show" => Ask::Show,
                "toggle" => Ask::Toggle,
                "next" => Ask::Next,
                "prev" => Ask::Prev,
                _ => Ask::Quit,
            };
            let _ = t.send(a);
            c.request_repaint();
        }));
        let (t, c) = (tx.clone(), ctx.clone());
        TrayIconEvent::set_event_handler(Some(move |e: TrayIconEvent| {
            if let TrayIconEvent::Click { button: MouseButton::Left, button_state: MouseButtonState::Up, .. } = e {
                let _ = t.send(Ask::Show);
                c.request_repaint();
            }
        }));
        Some(Win { hwnd, asks, tray, media, told: String::new(), told_at: std::time::Instant::now(), tx, ctx: ctx.clone() })
    }

    // A Windows notification; a click on it brings the window back.
    pub fn notify(&self, title: &str, body: &str) {
        let (t, c) = (self.tx.clone(), self.ctx.clone());
        let show = || -> windows::core::Result<()> {
            let esc = |s: &str| s.replace('&', "&amp;").replace('<', "&lt;").replace('>', "&gt;");
            let doc = XmlDocument::new()?;
            doc.LoadXml(&HSTRING::from(format!("<toast><visual><binding template=\"ToastGeneric\"><text>{}</text><text>{}</text></binding></visual></toast>", esc(title), esc(body))))?;
            let n = ToastNotification::CreateToastNotification(&doc)?;
            n.Activated(&TypedEventHandler::new(move |_, _| {
                let _ = t.send(Ask::Show);
                c.request_repaint();
                Ok(())
            }))?;
            ToastNotificationManager::CreateToastNotifierWithId(&HSTRING::from(APP_ID))?.Show(&n)?;
            // Kept, so the click still reaches us later.
            *NOTE.lock().unwrap() = Some(n);
            Ok(())
        };
        if let Err(e) = show() {
            log::warn!("notification: {e}");
        }
    }

    pub fn set_icon(&self, i: &IconData) {
        if let Some(t) = &self.tray {
            let _ = t.set_icon(tray_icon(i));
        }
    }

    pub fn hide(&self) {
        unsafe {
            let _ = ShowWindow(self.hwnd, SW_HIDE);
        }
    }

    pub fn show(&self) {
        unsafe {
            let _ = ShowWindow(self.hwnd, SW_SHOW);
            let _ = SetForegroundWindow(self.hwnd);
        }
    }

    pub fn restore(&self) {
        unsafe {
            let _ = ShowWindow(self.hwnd, SW_RESTORE);
        }
    }

    // Window place in real pixels: x, y, width, height.
    pub fn place(&self) -> [i32; 4] {
        let mut r = RECT::default();
        unsafe {
            let _ = GetWindowRect(self.hwnd, &mut r);
        }
        [r.left, r.top, r.right - r.left, r.bottom - r.top]
    }

    pub fn set_place(&self, p: [i32; 4]) {
        unsafe {
            let _ = SetWindowPos(self.hwnd, None, p[0], p[1], p[2], p[3], SWP_NOZORDER | SWP_NOACTIVATE);
        }
    }

    // Brings the window back when the screen it was on is gone.
    pub fn on_screen(&self) {
        if unsafe { MonitorFromWindow(self.hwnd, MONITOR_DEFAULTTONULL) }.is_invalid() {
            let (p, a) = (self.place(), self.work_area());
            let (w, h) = (p[2].min(a[2] - a[0]), p[3].min(a[3] - a[1]));
            self.set_place([(a[0] + a[2] - w) / 2, (a[1] + a[3] - h) / 2, w, h]);
        }
    }

    // The free part of this monitor: left, top, right, bottom.
    pub fn work_area(&self) -> [i32; 4] {
        let mut m = MONITORINFO { cbSize: size_of::<MONITORINFO>() as u32, ..Default::default() };
        unsafe {
            let _ = GetMonitorInfoW(MonitorFromWindow(self.hwnd, MONITOR_DEFAULTTONEAREST), &mut m);
        }
        [m.rcWork.left, m.rcWork.top, m.rcWork.right, m.rcWork.bottom]
    }

    // Tells Windows what is playing.
    pub fn now(&mut self, t: Option<&Track>, playing: bool, pos: f64, dur: f64) {
        thumbs::playing(playing);
        let key = format!("{}|{playing}|{:.0}", t.map(|t| t.key()).unwrap_or_default(), dur);
        // The position is refreshed now and then so the system timeline stays right.
        if key == self.told && (!playing || self.told_at.elapsed() < Duration::from_secs(5)) {
            return;
        }
        let Some(m) = &mut self.media else { return };
        self.told_at = std::time::Instant::now();
        if key != self.told {
            if let Some(t) = t {
                let cover = t.thumbnail.starts_with("http").then_some(t.thumbnail.as_str());
                let _ = m.set_metadata(MediaMetadata { title: Some(&t.title), artist: Some(&t.artist), album: Some(&t.album), cover_url: cover, duration: (dur > 0.0).then(|| Duration::from_secs_f64(dur)) });
                if let Some(i) = &self.tray {
                    // Windows cuts tray hints at 127 characters.
                    let s: String = format!("{} - {}", t.title, t.artist).chars().take(120).collect();
                    let _ = i.set_tooltip(Some(s));
                }
            }
            self.told = key;
        }
        let progress = Some(MediaPosition(Duration::from_secs_f64(pos.max(0.0))));
        let _ = m.set_playback(match (t, playing) {
            (None, _) => MediaPlayback::Stopped,
            (_, true) => MediaPlayback::Playing { progress },
            _ => MediaPlayback::Paused { progress },
        });
    }

    pub fn retell(&mut self) {
        self.told.clear();
    }
}

pub fn channel() -> (Sender<Ask>, Receiver<Ask>) {
    unbounded()
}

// Encrypts for the signed-in Windows user, so a copied file is of no use elsewhere.
pub fn seal(data: &[u8]) -> Option<Vec<u8>> {
    crypt(data, true)
}

pub fn unseal(data: &[u8]) -> Option<Vec<u8>> {
    crypt(data, false)
}

fn crypt(data: &[u8], lock: bool) -> Option<Vec<u8>> {
    use windows::Win32::Foundation::{HLOCAL, LocalFree};
    use windows::Win32::Security::Cryptography::{CRYPT_INTEGER_BLOB, CRYPTPROTECT_UI_FORBIDDEN, CryptProtectData, CryptUnprotectData};
    let src = CRYPT_INTEGER_BLOB { cbData: data.len() as u32, pbData: data.as_ptr() as *mut u8 };
    let mut out = CRYPT_INTEGER_BLOB::default();
    unsafe {
        if lock {
            CryptProtectData(&src, PCWSTR::null(), None, None, None, CRYPTPROTECT_UI_FORBIDDEN, &mut out).ok()?;
        } else {
            CryptUnprotectData(&src, None, None, None, None, CRYPTPROTECT_UI_FORBIDDEN, &mut out).ok()?;
        }
        let v = std::slice::from_raw_parts(out.pbData, out.cbData as usize).to_vec();
        LocalFree(Some(HLOCAL(out.pbData as *mut c_void)));
        Some(v)
    }
}

#[cfg(test)]
mod tests {
    #[test]
    fn sealed_data_comes_back() {
        let s = super::seal(b"secret").unwrap();
        assert!(!s.windows(6).any(|w| w == b"secret"));
        assert_eq!(super::unseal(&s).unwrap(), b"secret");
        assert!(super::unseal(b"nonsense").is_none());
    }
}

// ---------- screens with different scaling ----------
// Crossing to a screen with another scale, Windows says where the resized window goes.
// winit picks a place of its own, which makes Windows switch the scale straight back, and
// the window jumps back to the first screen. So the place Windows gave is put in again.

mod screens {
    use std::cell::Cell;
    use windows::Win32::Foundation::{HWND, LPARAM, LRESULT, RECT, WPARAM};
    use windows::Win32::UI::Shell::{DefSubclassProc, SetWindowSubclass};
    use windows::Win32::UI::WindowsAndMessaging::{IsZoomed, SWP_NOMOVE, SWP_NOSIZE, WINDOWPOS, WM_DPICHANGED, WM_WINDOWPOSCHANGING};

    // Where the window goes while the scale is changing.
    thread_local!(static GOAL: Cell<Option<RECT>> = const { Cell::new(None) });

    pub(super) fn follow(p: &mut WINDOWPOS, r: RECT) {
        // Only a full placement is corrected; anything else is not about the new screen.
        if (p.flags & (SWP_NOMOVE | SWP_NOSIZE)).0 == 0 {
            (p.x, p.y, p.cx, p.cy) = (r.left, r.top, r.right - r.left, r.bottom - r.top);
        }
    }

    unsafe extern "system" fn proc(hwnd: HWND, msg: u32, wp: WPARAM, lp: LPARAM, _id: usize, _data: usize) -> LRESULT {
        unsafe {
            // A maximized window is sized by Windows itself.
            if msg == WM_DPICHANGED && !IsZoomed(hwnd).as_bool() {
                let before = GOAL.replace(Some(*(lp.0 as *const RECT)));
                let out = DefSubclassProc(hwnd, msg, wp, lp);
                GOAL.set(before);
                return out;
            }
            if msg == WM_WINDOWPOSCHANGING
                && let Some(r) = GOAL.get()
            {
                follow(&mut *(lp.0 as *mut WINDOWPOS), r);
            }
            DefSubclassProc(hwnd, msg, wp, lp)
        }
    }

    pub fn start(hwnd: HWND) {
        if !unsafe { SetWindowSubclass(hwnd, Some(proc), 0x4d59, 0) }.as_bool() {
            log::warn!("screens: the window could not be followed");
        }
    }

    #[cfg(test)]
    mod tests {
        use super::*;

        #[test]
        fn the_place_from_windows_wins() {
            let r = RECT { left: -865, top: 329, right: 415, bottom: 1149 };
            let mut p = WINDOWPOS { x: -798, y: 329, cx: 1280, cy: 820, ..Default::default() };
            follow(&mut p, r);
            assert_eq!((p.x, p.y, p.cx, p.cy), (-865, 329, 1280, 820));
            let mut p = WINDOWPOS { flags: SWP_NOMOVE | SWP_NOSIZE, ..Default::default() };
            follow(&mut p, r);
            assert_eq!((p.x, p.y, p.cx, p.cy), (0, 0, 0, 0));
        }
    }
}

// ---------- taskbar buttons ----------
// Previous, play or pause, and next under the window's taskbar preview.

mod thumbs {
    use super::Ask;
    use crossbeam_channel::Sender;
    use egui::Context;
    use std::cell::RefCell;
    use std::sync::OnceLock;
    use std::sync::atomic::{AtomicU32, Ordering::Relaxed};
    use windows::Win32::Foundation::{HWND, LPARAM, LRESULT, WPARAM};
    use windows::Win32::System::Com::{CLSCTX_INPROC_SERVER, COINIT_APARTMENTTHREADED, CoCreateInstance, CoInitializeEx};
    use windows::Win32::UI::Shell::{DefSubclassProc, ITaskbarList3, SetWindowSubclass, TaskbarList, THB_FLAGS, THB_ICON, THB_TOOLTIP, THBF_ENABLED, THBN_CLICKED, THUMBBUTTON};
    use windows::Win32::UI::WindowsAndMessaging::{CreateIcon, GetSystemMetrics, HICON, RegisterWindowMessageW, SM_CXSMICON, WM_COMMAND};
    use windows::core::w;

    const PREV: u32 = 1;
    const TOGGLE: u32 = 2;
    const NEXT: u32 = 3;

    struct Bar {
        hwnd: HWND,
        list: ITaskbarList3,
        // Previous, play, pause, next.
        icons: [HICON; 4],
        playing: bool,
    }

    // The bar lives on the window's own thread, as the window does.
    thread_local!(static BAR: RefCell<Option<Bar>> = const { RefCell::new(None) });
    static TELL: OnceLock<(Sender<Ask>, Context)> = OnceLock::new();
    static CREATED: AtomicU32 = AtomicU32::new(0);

    // A white icon from the app's own shapes, at the size Windows asks for.
    fn icon(name: &str) -> Option<HICON> {
        let px = unsafe { GetSystemMetrics(SM_CXSMICON) }.clamp(16, 64) as u32;
        let svg = crate::icons::markup(name, "")?;
        let tree = resvg::usvg::Tree::from_str(&svg, &resvg::usvg::Options::default()).ok()?;
        let mut pm = resvg::tiny_skia::Pixmap::new(px, px)?;
        let k = px as f32 / tree.size().width().max(tree.size().height());
        resvg::render(&tree, resvg::tiny_skia::Transform::from_scale(k, k), &mut pm.as_mut());
        // The shape is white, so only its coverage matters.
        let bgra: Vec<u8> = pm.pixels().iter().flat_map(|p| [255, 255, 255, p.alpha()]).collect();
        let mask = vec![0u8; (px.div_ceil(32) * 4 * px) as usize];
        unsafe { CreateIcon(None, px as i32, px as i32, 1, 32, mask.as_ptr(), bgra.as_ptr()) }.ok()
    }

    fn buttons(b: &Bar) -> [THUMBBUTTON; 3] {
        let one = |id: u32, icon: HICON, tip: &str| {
            let mut t = THUMBBUTTON { dwMask: THB_ICON | THB_TOOLTIP | THB_FLAGS, iId: id, hIcon: icon, dwFlags: THBF_ENABLED, ..Default::default() };
            for (d, s) in t.szTip.iter_mut().zip(tip.encode_utf16()) {
                *d = s;
            }
            t
        };
        let (i, tip) = if b.playing { (b.icons[2], "Pause") } else { (b.icons[1], "Play") };
        [one(PREV, b.icons[0], "Previous"), one(TOGGLE, i, tip), one(NEXT, b.icons[3], "Next")]
    }

    // Adding works once per taskbar button; after that the buttons are only changed.
    fn show(b: &Bar) {
        let list = buttons(b);
        unsafe {
            match b.list.ThumbBarAddButtons(b.hwnd, &list) {
                Ok(()) => log::info!("taskbar buttons added"),
                Err(_) => {
                    if let Err(e) = b.list.ThumbBarUpdateButtons(b.hwnd, &list) {
                        log::info!("taskbar buttons not ready yet: {e}");
                    }
                }
            }
        }
    }

    unsafe extern "system" fn proc(hwnd: HWND, msg: u32, wp: WPARAM, lp: LPARAM, _id: usize, _data: usize) -> LRESULT {
        let created = CREATED.load(Relaxed);
        if created != 0 && msg == created {
            // Explorer made the taskbar button (again, when it restarted).
            BAR.with(|b| b.borrow().as_ref().map(show));
        } else if msg == WM_COMMAND && (wp.0 >> 16) as u32 & 0xffff == THBN_CLICKED {
            let ask = match wp.0 as u32 & 0xffff {
                PREV => Some(Ask::Prev),
                TOGGLE => Some(Ask::Toggle),
                NEXT => Some(Ask::Next),
                _ => None,
            };
            if let (Some(a), Some((tx, ctx))) = (ask, TELL.get()) {
                let _ = tx.send(a);
                ctx.request_repaint();
                return LRESULT(0);
            }
        }
        unsafe { DefSubclassProc(hwnd, msg, wp, lp) }
    }

    pub fn start(hwnd: HWND, tx: Sender<Ask>, ctx: Context) {
        let _ = TELL.set((tx, ctx));
        let made = || -> windows::core::Result<Bar> {
            unsafe {
                // The window's thread already has COM; this only makes sure.
                let _ = CoInitializeEx(None, COINIT_APARTMENTTHREADED);
                let list: ITaskbarList3 = CoCreateInstance(&TaskbarList, None, CLSCTX_INPROC_SERVER)?;
                list.HrInit()?;
                CREATED.store(RegisterWindowMessageW(w!("TaskbarButtonCreated")), Relaxed);
                let _ = SetWindowSubclass(hwnd, Some(proc), 0x4d58, 0);
                let icons = ["prev", "play", "pause", "next"].map(|n| icon(n).unwrap_or_default());
                Ok(Bar { hwnd, list, icons, playing: false })
            }
        };
        match made() {
            Ok(b) => {
                show(&b);
                BAR.with(|s| *s.borrow_mut() = Some(b));
            }
            Err(e) => log::warn!("taskbar buttons: {e}"),
        }
    }

    pub fn playing(on: bool) {
        BAR.with(|s| {
            if let Some(b) = s.borrow_mut().as_mut()
                && b.playing != on
            {
                b.playing = on;
                let list = buttons(b);
                unsafe {
                    let _ = b.list.ThumbBarUpdateButtons(b.hwnd, &list);
                }
            }
        });
    }

    #[cfg(test)]
    mod tests {
        #[test]
        fn icons_are_drawn() {
            for n in ["prev", "play", "pause", "next"] {
                assert!(super::icon(n).is_some_and(|i| !i.is_invalid()), "{n}");
            }
        }
    }
}
