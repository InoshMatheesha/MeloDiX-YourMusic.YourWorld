//! Windows taskbar integration, Spotify-style:
//! - Previous / Play-Pause / Next buttons under the taskbar thumbnail preview.
//!   A click sends the same "media-control" event the tray menu sends.
//! - A progress bar on the taskbar button while an update downloads.
//!
//! Everything here runs on the main (UI) thread: the window subclass, the
//! ITaskbarList3 object and the icons live in thread-locals there. Callers on
//! other threads go through `AppHandle::run_on_main_thread`.

use std::cell::{Cell, RefCell};
use std::sync::atomic::{AtomicBool, AtomicIsize, AtomicU32, Ordering};
use std::sync::OnceLock;

use tauri::Emitter;
use windows::core::w;
use windows::Win32::Foundation::{HWND, LPARAM, LRESULT, WPARAM};
use windows::Win32::Graphics::Gdi::{
    CreateBitmap, CreateDIBSection, DeleteObject, BITMAPINFO, BITMAPINFOHEADER, BI_RGB, DIB_RGB_COLORS,
};
use windows::Win32::System::Com::{CoCreateInstance, CLSCTX_INPROC_SERVER};
use windows::Win32::UI::Shell::{
    DefSubclassProc, ITaskbarList3, SetWindowSubclass, TaskbarList, THBF_DISABLED, THBF_ENABLED, THBN_CLICKED,
    THB_FLAGS, THB_ICON, THB_TOOLTIP, THUMBBUTTON, TBPF_NOPROGRESS, TBPF_NORMAL,
};
use windows::Win32::UI::WindowsAndMessaging::{
    CreateIconIndirect, GetSystemMetrics, RegisterWindowMessageW, HICON, ICONINFO, SM_CXSMICON, WM_COMMAND,
};

const ID_PREV: u32 = 1;
const ID_PLAY: u32 = 2;
const ID_NEXT: u32 = 3;
const SUBCLASS_ID: usize = 0x4D45_4C4F; // "MELO"

static HWND_RAW: AtomicIsize = AtomicIsize::new(0);
static CREATED_MSG: AtomicU32 = AtomicU32::new(0);
static PLAYING: AtomicBool = AtomicBool::new(false);
static HAS_TRACK: AtomicBool = AtomicBool::new(false);
static APP: OnceLock<tauri::AppHandle> = OnceLock::new();

struct Icons {
    prev: HICON,
    play: HICON,
    pause: HICON,
    next: HICON,
}

thread_local! {
    static TASKBAR: RefCell<Option<ITaskbarList3>> = const { RefCell::new(None) };
    static ICONS: RefCell<Option<Icons>> = const { RefCell::new(None) };
    static BUTTONS_ADDED: Cell<bool> = const { Cell::new(false) };
}

fn hwnd() -> Option<HWND> {
    let raw = HWND_RAW.load(Ordering::SeqCst);
    (raw != 0).then(|| HWND(raw as *mut core::ffi::c_void))
}

/// Hooks the main window. Call once from setup (main thread), before the
/// window is first shown: Windows announces the taskbar button with the
/// "TaskbarButtonCreated" message, and the buttons are added then.
pub fn install(app: &tauri::AppHandle, win: &tauri::WebviewWindow) {
    let Ok(h) = win.hwnd() else { return };
    let raw = h.0 as isize;
    HWND_RAW.store(raw, Ordering::SeqCst);
    let _ = APP.set(app.clone());
    unsafe {
        CREATED_MSG.store(RegisterWindowMessageW(w!("TaskbarButtonCreated")), Ordering::SeqCst);
        let _ = SetWindowSubclass(HWND(raw as *mut core::ffi::c_void), Some(subclass_proc), SUBCLASS_ID, 0);
    }
}

unsafe extern "system" fn subclass_proc(
    hwnd: HWND,
    msg: u32,
    wparam: WPARAM,
    lparam: LPARAM,
    _id: usize,
    _data: usize,
) -> LRESULT {
    let created = CREATED_MSG.load(Ordering::Relaxed);
    if created != 0 && msg == created {
        // New taskbar button (first show, or Explorer restarted): start over.
        TASKBAR.with(|t| *t.borrow_mut() = None);
        BUTTONS_ADDED.with(|b| b.set(false));
        add_buttons(hwnd);
    } else if msg == WM_COMMAND {
        let code = ((wparam.0 >> 16) & 0xFFFF) as u32;
        let id = (wparam.0 & 0xFFFF) as u32;
        if code == THBN_CLICKED {
            let action = match id {
                ID_PREV => Some("prev"),
                ID_PLAY => Some("play-pause"),
                ID_NEXT => Some("next"),
                _ => None,
            };
            if let (Some(action), Some(app)) = (action, APP.get()) {
                let _ = app.emit("media-control", action);
                return LRESULT(0);
            }
        }
    }
    DefSubclassProc(hwnd, msg, wparam, lparam)
}

fn taskbar() -> Option<ITaskbarList3> {
    TASKBAR.with(|t| {
        if t.borrow().is_none() {
            let tb: ITaskbarList3 = unsafe { CoCreateInstance(&TaskbarList, None, CLSCTX_INPROC_SERVER) }.ok()?;
            unsafe { tb.HrInit() }.ok()?;
            *t.borrow_mut() = Some(tb);
        }
        t.borrow().clone()
    })
}

fn button(id: u32, icon: HICON, tip: &str, enabled: bool) -> THUMBBUTTON {
    let mut b = THUMBBUTTON {
        dwMask: THB_ICON | THB_TOOLTIP | THB_FLAGS,
        iId: id,
        hIcon: icon,
        dwFlags: if enabled { THBF_ENABLED } else { THBF_DISABLED },
        ..Default::default()
    };
    for (i, c) in tip.encode_utf16().take(b.szTip.len() - 1).enumerate() {
        b.szTip[i] = c;
    }
    b
}

fn current_buttons() -> [THUMBBUTTON; 3] {
    ICONS.with(|cell| {
        if cell.borrow().is_none() {
            *cell.borrow_mut() = Some(make_icons());
        }
        let icons = cell.borrow();
        let icons = icons.as_ref().unwrap();
        let playing = PLAYING.load(Ordering::SeqCst);
        let has = HAS_TRACK.load(Ordering::SeqCst);
        [
            button(ID_PREV, icons.prev, "Previous", has),
            if playing {
                button(ID_PLAY, icons.pause, "Pause", true)
            } else {
                button(ID_PLAY, icons.play, "Play", true)
            },
            button(ID_NEXT, icons.next, "Next", has),
        ]
    })
}

fn add_buttons(hwnd: HWND) {
    let Some(tb) = taskbar() else { return };
    let btns = current_buttons();
    if unsafe { tb.ThumbBarAddButtons(hwnd, &btns) }.is_ok() {
        BUTTONS_ADDED.with(|b| b.set(true));
    }
}

/// Play/pause state and whether a song is loaded. Main thread only.
pub fn set_state(playing: bool, has_track: bool) {
    let changed = PLAYING.swap(playing, Ordering::SeqCst) != playing
        | (HAS_TRACK.swap(has_track, Ordering::SeqCst) != has_track);
    let Some(h) = hwnd() else { return };
    if !BUTTONS_ADDED.with(|b| b.get()) {
        add_buttons(h); // fails quietly until the taskbar button exists
        return;
    }
    if changed {
        if let Some(tb) = taskbar() {
            let btns = current_buttons();
            let _ = unsafe { tb.ThumbBarUpdateButtons(h, &btns) };
        }
    }
}

/// Taskbar progress (update downloads). None clears it. Any thread.
pub fn set_progress(app: &tauri::AppHandle, percent: Option<u8>) {
    let _ = app.run_on_main_thread(move || {
        let (Some(h), Some(tb)) = (hwnd(), taskbar()) else { return };
        unsafe {
            match percent {
                Some(p) => {
                    let _ = tb.SetProgressState(h, TBPF_NORMAL);
                    let _ = tb.SetProgressValue(h, u64::from(p.min(100)), 100);
                }
                None => {
                    let _ = tb.SetProgressState(h, TBPF_NOPROGRESS);
                }
            }
        }
    });
}

// ---------- icons, drawn in code so they stay sharp at any DPI ----------

fn in_triangle(px: f32, py: f32, a: (f32, f32), b: (f32, f32), c: (f32, f32)) -> bool {
    let s = |p1: (f32, f32), p2: (f32, f32)| (px - p2.0) * (p1.1 - p2.1) - (p1.0 - p2.0) * (py - p2.1);
    let (d1, d2, d3) = (s(a, b), s(b, c), s(c, a));
    let neg = d1 < 0.0 || d2 < 0.0 || d3 < 0.0;
    let pos = d1 > 0.0 || d2 > 0.0 || d3 > 0.0;
    !(neg && pos)
}

fn in_rect(x: f32, y: f32, x0: f32, x1: f32, y0: f32, y1: f32) -> bool {
    x >= x0 && x <= x1 && y >= y0 && y <= y1
}

fn shape_play(x: f32, y: f32) -> bool {
    in_triangle(x, y, (0.30, 0.18), (0.30, 0.82), (0.84, 0.50))
}
fn shape_pause(x: f32, y: f32) -> bool {
    in_rect(x, y, 0.26, 0.42, 0.20, 0.80) || in_rect(x, y, 0.58, 0.74, 0.20, 0.80)
}
fn shape_next(x: f32, y: f32) -> bool {
    in_triangle(x, y, (0.20, 0.20), (0.20, 0.80), (0.64, 0.50)) || in_rect(x, y, 0.68, 0.80, 0.20, 0.80)
}
fn shape_prev(x: f32, y: f32) -> bool {
    shape_next(1.0 - x, y)
}

/// A white glyph with 4x4 supersampled (anti-aliased) edges, as an HICON.
fn draw_icon(size: i32, shape: fn(f32, f32) -> bool) -> HICON {
    let s = size.max(16) as usize;
    let mut px = vec![0u8; s * s * 4];
    for y in 0..s {
        for x in 0..s {
            let mut cover = 0u32;
            for sy in 0..4 {
                for sx in 0..4 {
                    let fx = (x as f32 + (sx as f32 + 0.5) / 4.0) / s as f32;
                    let fy = (y as f32 + (sy as f32 + 0.5) / 4.0) / s as f32;
                    if shape(fx, fy) {
                        cover += 1;
                    }
                }
            }
            let i = (y * s + x) * 4;
            px[i] = 255;
            px[i + 1] = 255;
            px[i + 2] = 255;
            px[i + 3] = (cover * 255 / 16) as u8;
        }
    }
    unsafe {
        let bi = BITMAPINFO {
            bmiHeader: BITMAPINFOHEADER {
                biSize: std::mem::size_of::<BITMAPINFOHEADER>() as u32,
                biWidth: s as i32,
                biHeight: -(s as i32), // top-down rows
                biPlanes: 1,
                biBitCount: 32,
                biCompression: BI_RGB.0,
                ..Default::default()
            },
            ..Default::default()
        };
        let mut bits: *mut core::ffi::c_void = std::ptr::null_mut();
        let Ok(color) = CreateDIBSection(None, &bi, DIB_RGB_COLORS, &mut bits, None, 0) else {
            return HICON::default();
        };
        if !bits.is_null() {
            std::ptr::copy_nonoverlapping(px.as_ptr(), bits as *mut u8, px.len());
        }
        // Monochrome mask, all zero: the alpha channel decides transparency.
        let mask_bytes = vec![0u8; s.div_ceil(16) * 2 * s];
        let mask = CreateBitmap(s as i32, s as i32, 1, 1, Some(mask_bytes.as_ptr() as *const _));
        let info = ICONINFO {
            fIcon: true.into(),
            xHotspot: 0,
            yHotspot: 0,
            hbmMask: mask,
            hbmColor: color,
        };
        let icon = CreateIconIndirect(&info).unwrap_or_default();
        let _ = DeleteObject(color.into());
        let _ = DeleteObject(mask.into());
        icon
    }
}

fn make_icons() -> Icons {
    let size = unsafe { GetSystemMetrics(SM_CXSMICON) };
    Icons {
        prev: draw_icon(size, shape_prev),
        play: draw_icon(size, shape_play),
        pause: draw_icon(size, shape_pause),
        next: draw_icon(size, shape_next),
    }
}
