use std::io::{BufRead, BufReader, Read, Write};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};
use tauri::menu::{Menu, MenuItem, PredefinedMenuItem};
use tauri::tray::{MouseButton, MouseButtonState, TrayIconBuilder, TrayIconEvent};
use tauri::{Emitter, Manager, RunEvent, WebviewUrl, WebviewWindowBuilder};

#[cfg(windows)]
mod taskbar;
#[cfg(windows)]
mod media;
#[cfg(windows)]
mod notify;
mod discord;

const DEFAULT_PORT: u16 = 38472;

// WebView2 arguments for every window (they share one environment, so they
// must match). wry's defaults, plus HardwareMediaKeyHandling off: WebView2's
// own Windows media session came from msedgewebview2.exe and showed as
// "Unknown app"; Melodix registers its own instead (media.rs).
const WEBVIEW_ARGS: &str = "--disable-features=msWebOOUI,msPdfOOUI,msSmartScreenProtection,HardwareMediaKeyHandling";

#[cfg(windows)]
const CREATE_NO_WINDOW: u32 = 0x0800_0000;

struct AppState {
    token: String,
    child: Mutex<Option<std::process::Child>>,
    port: Arc<Mutex<Option<u16>>>,
    // Set by check_for_updates, read by update_action.
    update_info: Mutex<Option<serde_json::Value>>,
    // Set once update_action finishes downloading; read by install_update_now.
    installer_path: Mutex<Option<PathBuf>>,
    // Splash -> main hand-off: when the splash opened, whether to maximize, and a once-guard.
    splash_started: Mutex<Option<std::time::Instant>>,
    reveal_maximized: AtomicBool,
    revealed: AtomicBool,
}

// Minimum time the splash stays up so its intro animation can finish.
const SPLASH_MIN_MS: u64 = 1700;
// Show the main window anyway if the renderer never reports ready.
const SPLASH_MAX_MS: u64 = 15000;

// Fade the splash out and show the main window (runs once).
fn reveal_main(app: &tauri::AppHandle) {
    let Some(state) = app.try_state::<AppState>() else { return };
    if state.revealed.swap(true, Ordering::SeqCst) {
        return;
    }
    let started = *state.splash_started.lock().unwrap();
    let maximize = state.reveal_maximized.load(Ordering::SeqCst);
    let app = app.clone();
    std::thread::spawn(move || {
        // Started hidden in the tray: no splash, nothing to show.
        let Some(t0) = started else { return };
        let elapsed = t0.elapsed().as_millis() as u64;
        if elapsed < SPLASH_MIN_MS {
            std::thread::sleep(std::time::Duration::from_millis(SPLASH_MIN_MS - elapsed));
        }
        if let Some(s) = app.get_webview_window("splash") {
            let _ = s.emit("splash-done", ());
        }
        // Let the splash play its finish animation before the hand-off.
        std::thread::sleep(std::time::Duration::from_millis(520));
        if let Some(w) = app.get_webview_window("main") {
            set_eco(&w, false);
            if maximize {
                let _ = w.maximize();
            }
            let _ = w.show();
            let _ = w.set_focus();
        }
        std::thread::sleep(std::time::Duration::from_millis(260));
        if let Some(s) = app.get_webview_window("splash") {
            let _ = s.close();
        }
    });
}

// Set once the page has loaded; the self-heal check below looks for it.
static PAGE_READY: AtomicBool = AtomicBool::new(false);

#[tauri::command]
fn app_ready(app: tauri::AppHandle) {
    PAGE_READY.store(true, Ordering::SeqCst);
    reveal_main(&app);
}

// ---------- paths ----------

fn local_app_data() -> PathBuf {
    if let Ok(local) = std::env::var("LOCALAPPDATA") {
        if !local.trim().is_empty() {
            return PathBuf::from(local);
        }
    }
    dirs::data_local_dir().unwrap_or_else(|| PathBuf::from("."))
}

// User data lives in %LOCALAPPDATA%\Melodix\Data, beside the install. The
// uninstaller only deletes its own files there, so this folder survives
// uninstalls and updates. The sidecar gets the same path via MOODEX_DATA_DIR.
fn data_dir() -> PathBuf {
    local_app_data().join("Melodix").join("Data")
}

// Copy a file or folder tree; used when a rename is blocked by a locked file.
fn copy_tree(from: &Path, to: &Path) -> std::io::Result<()> {
    if from.is_dir() {
        std::fs::create_dir_all(to)?;
        for e in std::fs::read_dir(from)?.flatten() {
            copy_tree(&e.path(), &to.join(e.file_name()))?;
        }
        Ok(())
    } else {
        std::fs::copy(from, to).map(|_| ())
    }
}

/// One-time move from the old %LOCALAPPDATA%\Moodex folder. That folder is
/// shared with the separate MooDeX game library, so its `v2` folder stays put
/// and only Melodix's own items move. Safe to run every launch: it only acts
/// while the new folder has no storage.json and never overwrites anything.
fn migrate_legacy_data() {
    let old = local_app_data().join("Moodex");
    let new = data_dir();
    if !old.join("storage.json").exists() || new.join("storage.json").exists() {
        return;
    }
    if std::fs::create_dir_all(&new).is_err() {
        return;
    }
    let Ok(entries) = std::fs::read_dir(&old) else { return };
    let mut moved = 0;
    for e in entries.flatten() {
        let name = e.file_name();
        if name.to_string_lossy().eq_ignore_ascii_case("v2") {
            continue;
        }
        let dest = new.join(&name);
        if dest.exists() {
            continue;
        }
        let src = e.path();
        if std::fs::rename(&src, &dest).is_ok() || copy_tree(&src, &dest).is_ok() {
            moved += 1;
        }
    }
    launch_log(&format!("[melodix] moved {moved} item(s) from {:?} to {:?}", old, new));
}

fn config_path() -> PathBuf {
    data_dir().join("config.json")
}

fn read_config() -> serde_json::Value {
    std::fs::read_to_string(config_path())
        .ok()
        .and_then(|s| serde_json::from_str(&s).ok())
        .unwrap_or_else(|| serde_json::json!({}))
}

fn write_config(cfg: &serde_json::Value) {
    let dir = data_dir();
    let _ = std::fs::create_dir_all(&dir);
    if let Ok(s) = serde_json::to_string_pretty(cfg) {
        let _ = std::fs::write(config_path(), s);
    }
}

fn storage_path() -> PathBuf {
    data_dir().join("storage.json")
}

fn read_storage_value() -> serde_json::Value {
    std::fs::read_to_string(storage_path())
        .ok()
        .and_then(|s| {
            let t = s.trim().to_string();
            if t.is_empty() {
                None
            } else {
                serde_json::from_str::<serde_json::Value>(&t).ok()
            }
        })
        .unwrap_or(serde_json::Value::Null)
}

// ---------- desktop settings (tray, startup, window) ----------

fn desktop_path() -> PathBuf {
    data_dir().join("melodix-desktop.json")
}

fn read_desktop() -> serde_json::Value {
    std::fs::read_to_string(desktop_path())
        .ok()
        .and_then(|s| serde_json::from_str::<serde_json::Value>(&s).ok())
        .filter(|v| v.is_object())
        .unwrap_or_else(|| serde_json::json!({}))
}

fn write_desktop(cfg: &serde_json::Value) {
    let _ = std::fs::create_dir_all(data_dir());
    if let Ok(s) = serde_json::to_string_pretty(cfg) {
        let _ = std::fs::write(desktop_path(), s);
    }
}

/// Close-to-tray, window memory, update checks and update notifications are on
/// by default; the rest start off.
fn desktop_flag(key: &str) -> bool {
    read_desktop()
        .get(key)
        .and_then(|v| v.as_bool())
        .unwrap_or(matches!(key, "trayOnClose" | "rememberWindow" | "autoCheckUpdates" | "notifyUpdates"))
}

#[cfg(windows)]
const RUN_KEY: &str = r"Software\Microsoft\Windows\CurrentVersion\Run";
#[cfg(windows)]
const RUN_NAME: &str = "MelodixTauri";

#[cfg(windows)]
fn autostart_enabled() -> bool {
    use winreg::{enums::HKEY_CURRENT_USER, RegKey};
    RegKey::predef(HKEY_CURRENT_USER)
        .open_subkey(RUN_KEY)
        .and_then(|k| k.get_value::<String, _>(RUN_NAME))
        .is_ok()
}

#[cfg(windows)]
fn set_autostart(on: bool) -> bool {
    use winreg::{enums::HKEY_CURRENT_USER, RegKey};
    let Ok((key, _)) = RegKey::predef(HKEY_CURRENT_USER).create_subkey(RUN_KEY) else {
        return false;
    };
    if !on {
        let _ = key.delete_value(RUN_NAME);
        return true;
    }
    let Ok(exe) = std::env::current_exe() else {
        return false;
    };
    let cmd = format!("\"{}\" --autostart", strip_verbatim(exe).display());
    key.set_value(RUN_NAME, &cmd).is_ok()
}

#[cfg(not(windows))]
fn autostart_enabled() -> bool {
    false
}

#[cfg(not(windows))]
fn set_autostart(_on: bool) -> bool {
    false
}

/// Remember size, position and maximized state for the next launch.
// ---------- mini player ----------
// Mini mode shrinks the main window (the page switches to its mini layout at
// <=520 CSS px), keeps it on top and docks it bottom-right. MINI_PREV holds
// the normal position/size (x, y, w, h, maximized) to return to.
static MINI_ON: AtomicBool = AtomicBool::new(false);
static MINI_PREV: Mutex<Option<(i32, i32, u32, u32, bool)>> = Mutex::new(None);
static MINI_LYRICS_H: Mutex<Option<f64>> = Mutex::new(None);

/// Dock a window of the given logical size in the bottom-right of its monitor's work area.
fn dock_bottom_right(window: &tauri::WebviewWindow, w: f64, h: f64) {
    if let Ok(Some(m)) = window.current_monitor() {
        let scale = m.scale_factor();
        let area = m.work_area();
        let margin = (16.0 * scale) as i32;
        let x = area.position.x + area.size.width as i32 - (w * scale) as i32 - margin;
        let y = area.position.y + area.size.height as i32 - (h * scale) as i32 - margin;
        let _ = window.set_position(tauri::PhysicalPosition::new(x, y));
    }
}

#[tauri::command]
fn toggle_mini_window(window: tauri::WebviewWindow) -> bool {
    if !MINI_ON.load(Ordering::SeqCst) {
        let maximized = window.is_maximized().unwrap_or(false);
        let prev = match (window.outer_position(), window.inner_size()) {
            (Ok(p), Ok(s)) => Some((p.x, p.y, s.width, s.height, maximized)),
            _ => None,
        };
        *MINI_PREV.lock().unwrap() = prev;
        *MINI_LYRICS_H.lock().unwrap() = None;
        if maximized {
            let _ = window.unmaximize();
        }
        MINI_ON.store(true, Ordering::SeqCst);
        let _ = window.set_min_size(Some(tauri::LogicalSize::new(280.0, 115.0)));
        let _ = window.set_size(tauri::LogicalSize::new(380.0, 160.0));
        dock_bottom_right(&window, 380.0, 160.0);
        let _ = window.set_always_on_top(true);
        true
    } else {
        let _ = window.set_always_on_top(false);
        let _ = window.set_min_size(Some(tauri::LogicalSize::new(900.0, 600.0)));
        match MINI_PREV.lock().unwrap().take() {
            Some((x, y, w, h, maximized)) => {
                let _ = window.set_size(tauri::PhysicalSize::new(w.max(900), h.max(600)));
                let _ = window.set_position(tauri::PhysicalPosition::new(x, y));
                if maximized {
                    let _ = window.maximize();
                }
            }
            None => {
                let _ = window.set_size(tauri::LogicalSize::new(1200.0, 800.0));
                let _ = window.center();
            }
        }
        MINI_ON.store(false, Ordering::SeqCst);
        false
    }
}

/// Mini lyrics: grow the mini window to at least 360px tall (kept on screen), or shrink back.
#[tauri::command]
fn set_mini_lyrics(window: tauri::WebviewWindow, enabled: bool) -> bool {
    if !MINI_ON.load(Ordering::SeqCst) {
        return false;
    }
    let scale = window.scale_factor().unwrap_or(1.0);
    let Ok(size) = window.inner_size() else { return false };
    let (w, h) = (size.width as f64 / scale, size.height as f64 / scale);
    if enabled {
        let mut saved = MINI_LYRICS_H.lock().unwrap();
        if saved.is_none() {
            *saved = Some(h);
        }
        let _ = window.set_min_size(Some(tauri::LogicalSize::new(320.0, 240.0)));
        let target = h.max(360.0);
        let _ = window.set_size(tauri::LogicalSize::new(w, target));
        dock_bottom_right(&window, w, target);
    } else {
        let back = MINI_LYRICS_H.lock().unwrap().take().unwrap_or(160.0);
        let _ = window.set_min_size(Some(tauri::LogicalSize::new(280.0, 115.0)));
        let _ = window.set_size(tauri::LogicalSize::new(w, back));
        dock_bottom_right(&window, w, back);
    }
    true
}

fn save_geometry(w: &tauri::WebviewWindow) {
    // The mini player's size is temporary; never remember it as the window size.
    if MINI_ON.load(Ordering::SeqCst) {
        return;
    }
    if !desktop_flag("rememberWindow")
        || w.is_minimized().unwrap_or(false)
        || !w.is_visible().unwrap_or(true)
    {
        return;
    }
    let mut cfg = read_desktop();
    let maximized = w.is_maximized().unwrap_or(false);
    cfg["maximized"] = serde_json::Value::Bool(maximized);
    if !maximized {
        if let (Ok(p), Ok(s)) = (w.outer_position(), w.inner_size()) {
            cfg["window"] = serde_json::json!({ "x": p.x, "y": p.y, "w": s.width, "h": s.height });
        }
    }
    write_desktop(&cfg);
}

/// Put the window back where it was, but only onto a monitor that still exists.
fn restore_geometry(w: &tauri::WebviewWindow) -> bool {
    let cfg = read_desktop();
    if !desktop_flag("rememberWindow") {
        return false;
    }
    if let Some(g) = cfg.get("window") {
        let num = |k: &str| g.get(k).and_then(|v| v.as_i64());
        if let (Some(x), Some(y), Some(width), Some(height)) = (num("x"), num("y"), num("w"), num("h")) {
            if width >= 600 && height >= 400 {
                let _ = w.set_size(tauri::PhysicalSize::new(width as u32, height as u32));
                let (x, y) = (x as i32, y as i32);
                let on_screen = w
                    .available_monitors()
                    .map(|ms| {
                        ms.iter().any(|m| {
                            let (p, s) = (m.position(), m.size());
                            x + 60 >= p.x
                                && y + 10 >= p.y
                                && x + 60 < p.x + s.width as i32
                                && y + 10 < p.y + s.height as i32
                        })
                    })
                    .unwrap_or(false);
                if on_screen {
                    let _ = w.set_position(tauri::PhysicalPosition::new(x, y));
                }
            }
        }
    }
    cfg.get("maximized").and_then(|v| v.as_bool()).unwrap_or(false)
}

fn show_main(app: &tauri::AppHandle) {
    // Asked for the window mid-splash (tray / second launch): skip the hand-off.
    if let Some(state) = app.try_state::<AppState>() {
        state.revealed.store(true, Ordering::SeqCst);
    }
    if let Some(s) = app.get_webview_window("splash") {
        let _ = s.close();
    }
    if let Some(w) = app.get_webview_window("main") {
        set_eco(&w, false);
        let _ = w.unminimize();
        let _ = w.show();
        let _ = w.set_focus();
    }
}

fn toggle_main(app: &tauri::AppHandle) {
    if let Some(w) = app.get_webview_window("main") {
        if w.is_visible().unwrap_or(false) && !w.is_minimized().unwrap_or(false) {
            save_geometry(&w);
            let _ = w.hide();
            set_eco(&w, true);
        } else {
            show_main(app);
        }
    }
}

fn kill_sidecar(app: &tauri::AppHandle) {
    if let Some(state) = app.try_state::<AppState>() {
        if let Some(mut child) = state.child.lock().unwrap().take() {
            let _ = child.kill();
        }
    }
}

fn quit_app(app: &tauri::AppHandle) {
    if let Some(w) = app.get_webview_window("main") {
        save_geometry(&w);
    }
    kill_sidecar(app);
    app.exit(0);
}

fn build_tray(app: &tauri::App) -> tauri::Result<()> {
    let show = MenuItem::with_id(app, "show", "Show Melodix", true, None::<&str>)?;
    let play = MenuItem::with_id(app, "play-pause", "Play / Pause", true, None::<&str>)?;
    let next = MenuItem::with_id(app, "next", "Next", true, None::<&str>)?;
    let prev = MenuItem::with_id(app, "prev", "Previous", true, None::<&str>)?;
    let quit = MenuItem::with_id(app, "quit", "Quit Melodix", true, None::<&str>)?;
    let menu = Menu::with_items(
        app,
        &[
            &show,
            &PredefinedMenuItem::separator(app)?,
            &play,
            &next,
            &prev,
            &PredefinedMenuItem::separator(app)?,
            &quit,
        ],
    )?;
    let mut tray = TrayIconBuilder::with_id("main")
        .tooltip("Melodix")
        .menu(&menu)
        .show_menu_on_left_click(false)
        .on_menu_event(|app, event| match event.id.as_ref() {
            "show" => show_main(app),
            "quit" => quit_app(app),
            action => {
                let _ = app.emit("media-control", action.to_string());
            }
        })
        .on_tray_icon_event(|tray, event| {
            if let TrayIconEvent::Click {
                button: MouseButton::Left,
                button_state: MouseButtonState::Up,
                ..
            } = event
            {
                toggle_main(tray.app_handle());
            }
        });
    if let Some(icon) = app.default_window_icon() {
        tray = tray.icon(icon.clone());
    }
    tray.build(app)?;
    Ok(())
}

/// Turn off WebView2's browser shortcuts (F5 reload, Ctrl+P print, Ctrl+F find, zoom keys).
#[cfg(windows)]
fn disable_browser_keys(win: &tauri::WebviewWindow) {
    let _ = win.with_webview(|wv| unsafe {
        use webview2_com::Microsoft::Web::WebView2::Win32::ICoreWebView2Settings3;
        use windows_core::Interface;
        if let Ok(core) = wv.controller().CoreWebView2() {
            if let Ok(settings) = core.Settings() {
                if let Ok(s3) = settings.cast::<ICoreWebView2Settings3>() {
                    let _ = s3.SetAreBrowserAcceleratorKeysEnabled(false);
                }
            }
        }
    });
}

#[cfg(not(windows))]
fn disable_browser_keys(_win: &tauri::WebviewWindow) {}

// Eco mode: while Melodix is minimized or in the tray, WebView2 is told it is
// not visible (no painting, animation frames stop) and to aim for low memory
// use (caches trimmed). Audio keeps playing. Undone the moment it is shown.
static ECO_ON: AtomicBool = AtomicBool::new(false);

#[cfg(windows)]
fn set_eco(win: &tauri::WebviewWindow, on: bool) {
    if ECO_ON.swap(on, Ordering::SeqCst) == on {
        return;
    }
    let _ = win.with_webview(move |wv| unsafe {
        use webview2_com::Microsoft::Web::WebView2::Win32::{
            ICoreWebView2_19, COREWEBVIEW2_MEMORY_USAGE_TARGET_LEVEL_LOW,
            COREWEBVIEW2_MEMORY_USAGE_TARGET_LEVEL_NORMAL,
        };
        use windows_core::Interface;
        let controller = wv.controller();
        let _ = controller.SetIsVisible(!on);
        if let Ok(core) = controller.CoreWebView2() {
            if let Ok(c19) = core.cast::<ICoreWebView2_19>() {
                let level = if on { COREWEBVIEW2_MEMORY_USAGE_TARGET_LEVEL_LOW } else { COREWEBVIEW2_MEMORY_USAGE_TARGET_LEVEL_NORMAL };
                let _ = c19.SetMemoryUsageTargetLevel(level);
            }
        }
    });
}

#[cfg(not(windows))]
fn set_eco(_win: &tauri::WebviewWindow, _on: bool) {}

/// Eco on when the window is hidden or minimized, off otherwise.
fn sync_eco(win: &tauri::WebviewWindow) {
    let away = !win.is_visible().unwrap_or(true) || win.is_minimized().unwrap_or(false);
    set_eco(win, away);
}

fn launch_log(msg: &str) {
    let dir = data_dir();
    let _ = std::fs::create_dir_all(&dir);
    let path = dir.join("melodix-launch.log");
    use std::io::Write;
    if let Ok(mut f) = std::fs::OpenOptions::new().create(true).append(true).open(path) {
        let _ = writeln!(f, "{msg}");
    }
}

/// Candidate `sidecar/` roots, most-specific first: bundled resources, the
/// folder next to the executable, then the dev tree next to the Cargo manifest.
fn sidecar_roots(app: &tauri::AppHandle) -> Vec<PathBuf> {
    let mut roots = Vec::new();
    if let Ok(res) = app.path().resource_dir() {
        roots.push(res.join("sidecar"));
    }
    if let Ok(exe) = std::env::current_exe() {
        if let Some(dir) = exe.parent() {
            roots.push(dir.join("sidecar"));
        }
    }
    roots.push(
        Path::new(env!("CARGO_MANIFEST_DIR"))
            .join("..")
            .join("sidecar"),
    );
    roots
}

/// Strip a Windows verbatim (`\\?\`) prefix. Node.js cannot resolve its main
/// script or `require()` targets from a verbatim path (it fails with
/// `EISDIR ... lstat 'D:'`), so paths handed to the sidecar must be plain.
fn strip_verbatim(p: PathBuf) -> PathBuf {
    let s = p.to_string_lossy();
    match s.strip_prefix(r"\\?\UNC\") {
        Some(rest) => PathBuf::from(format!(r"\\{rest}")),
        None => match s.strip_prefix(r"\\?\") {
            Some(rest) => PathBuf::from(rest),
            None => p,
        },
    }
}

/// Resolve a path inside the first `sidecar/` root that actually contains it.
fn sidecar_path(app: &tauri::AppHandle, rel: &str) -> PathBuf {
    for root in sidecar_roots(app) {
        let p = root.join(rel);
        if p.exists() {
            return strip_verbatim(p);
        }
    }
    // Fall back to the dev tree path even if missing (so logs show the attempt).
    strip_verbatim(
        Path::new(env!("CARGO_MANIFEST_DIR"))
            .join("..")
            .join("sidecar")
            .join(rel),
    )
}

// ---------- node sidecar ----------

/// Parse the listening port out of a sidecar stdout line such as
/// "devsize internal server running on http://127.0.0.1:38472".
fn parse_port(line: &str) -> Option<u16> {
    let marker = "127.0.0.1:";
    let idx = line.find(marker)? + marker.len();
    let digits: String = line[idx..].chars().take_while(|c| c.is_ascii_digit()).collect();
    digits.parse::<u16>().ok()
}

fn spawn_sidecar(
    app: &tauri::AppHandle,
    token: &str,
    port_slot: Arc<Mutex<Option<u16>>>,
) -> Option<std::process::Child> {
    let node = sidecar_path(app, "runtime/node.exe");
    let server = sidecar_path(app, "server/server.js");
    launch_log(&format!(
        "[melodix] resolving sidecar\n  node   = {:?} (exists={})\n  server = {:?} (exists={})",
        node,
        node.exists(),
        server,
        server.exists()
    ));
    if !node.exists() {
        launch_log(&format!("[melodix] ERROR: node.exe not found at {:?}", node));
    }
    if !server.exists() {
        launch_log(&format!("[melodix] ERROR: server.js not found at {:?}", server));
    }
    let mut cmd = std::process::Command::new(&node);
    // The backend mostly waits on the network, so trade a little JS speed for a
    // smaller heap; --expose-gc lets its 5-minute housekeeping actually collect.
    cmd.arg("--optimize-for-size");
    cmd.arg("--expose-gc");
    cmd.arg(&server);
    cmd.env("MOODEX_TOKEN", token);
    cmd.env("MOODEX_SIDECAR", "1");
    // The sidecar exits by itself once this process is gone.
    cmd.env("MELODIX_PARENT_PID", std::process::id().to_string());
    // Keep the sidecar on the shell's data folder unless the user moved it in Settings.
    let custom = read_config().get("dataDir").and_then(|v| v.as_str()).map(|s| !s.trim().is_empty()).unwrap_or(false);
    if !custom {
        cmd.env("MOODEX_DATA_DIR", data_dir());
    }
    cmd.env("NODE_ENV", "production");
    cmd.stdout(std::process::Stdio::piped());
    cmd.stderr(std::process::Stdio::piped());
    #[cfg(windows)]
    {
        use std::os::windows::process::CommandExt;
        cmd.creation_flags(CREATE_NO_WINDOW);
    }
    match cmd.spawn() {
        Ok(mut child) => {
            launch_log(&format!("[melodix] sidecar started (pid {})", child.id()));
            if let Some(out) = child.stdout.take() {
                let app = app.clone();
                let slot = port_slot;
                std::thread::spawn(move || {
                    let reader = BufReader::new(out);
                    for line in reader.lines().map_while(Result::ok) {
                        if let Some(p) = parse_port(&line) {
                            *slot.lock().unwrap() = Some(p);
                            let _ = app.emit("server-ready", p);
                            launch_log(&format!("[melodix] sidecar listening on port {p}"));
                        }
                    }
                });
            }
            if let Some(err) = child.stderr.take() {
                std::thread::spawn(move || {
                    let reader = BufReader::new(err);
                    for line in reader.lines().map_while(Result::ok) {
                        eprintln!("[melodix:sidecar] {line}");
                    }
                });
            }
            Some(child)
        }
        Err(e) => {
            launch_log(&format!("[melodix] failed to start sidecar: {e}"));
            None
        }
    }
}

// ---------- commands ----------

#[tauri::command]
async fn get_server_port(state: tauri::State<'_, AppState>) -> Result<u16, ()> {
    // Wait up to ~10s for the sidecar to announce its listening port.
    let slot = state.port.clone();
    for _ in 0..100 {
        if let Some(p) = *slot.lock().unwrap() {
            return Ok(p);
        }
        let _ = tauri::async_runtime::spawn_blocking(|| {
            std::thread::sleep(std::time::Duration::from_millis(100))
        })
        .await;
    }
    Ok(DEFAULT_PORT)
}

#[tauri::command]
fn get_server_token(state: tauri::State<AppState>) -> String {
    state.token.clone()
}

#[tauri::command]
fn get_app_version(app: tauri::AppHandle) -> String {
    app.package_info().version.to_string()
}

#[tauri::command]
fn minimize_window(window: tauri::WebviewWindow) {
    if desktop_flag("minimizeToTray") {
        save_geometry(&window);
        let _ = window.hide();
    } else {
        let _ = window.minimize();
    }
    set_eco(&window, true);
}

/// Real WebView2 zoom (CSS zoom on <body> left gaps and let the page scroll).
#[tauri::command]
fn set_zoom(window: tauri::WebviewWindow, factor: f64) {
    if factor.is_finite() && (0.3..=3.0).contains(&factor) {
        let _ = window.set_zoom(factor);
    }
}

#[tauri::command]
fn get_desktop_settings() -> serde_json::Value {
    serde_json::json!({
        "trayOnClose": desktop_flag("trayOnClose"),
        "minimizeToTray": desktop_flag("minimizeToTray"),
        "startMinimized": desktop_flag("startMinimized"),
        "rememberWindow": desktop_flag("rememberWindow"),
        "multiInstance": desktop_flag("multiInstance"),
        "autoCheckUpdates": desktop_flag("autoCheckUpdates"),
        "autoDownloadUpdates": desktop_flag("autoDownloadUpdates"),
        "notifyUpdates": desktop_flag("notifyUpdates"),
        "launchAtStartup": autostart_enabled(),
    })
}

#[tauri::command]
fn set_desktop_setting(key: String, value: bool) -> serde_json::Value {
    const KEYS: [&str; 8] = [
        "trayOnClose",
        "minimizeToTray",
        "startMinimized",
        "rememberWindow",
        "multiInstance",
        "autoCheckUpdates",
        "autoDownloadUpdates",
        "notifyUpdates",
    ];
    if key == "launchAtStartup" {
        set_autostart(value);
    } else if KEYS.contains(&key.as_str()) {
        let mut cfg = read_desktop();
        cfg[key.as_str()] = serde_json::Value::Bool(value);
        write_desktop(&cfg);
    }
    get_desktop_settings()
}

#[tauri::command]
fn set_tray_tooltip(app: tauri::AppHandle, text: String) {
    if let Some(tray) = app.tray_by_id("main") {
        let tip = if text.trim().is_empty() { "Melodix".to_string() } else { text };
        let _ = tray.set_tooltip(Some(tip));
    }
}

// ---------- Discord Rich Presence (see discord.rs) ----------
// All of these only hand a message to the Discord worker thread.

#[tauri::command]
fn discord_update(track: serde_json::Value) {
    discord::update(track);
}
#[tauri::command]
fn discord_clear() {
    discord::clear();
}
#[tauri::command]
fn discord_set_enabled(enabled: bool) {
    discord::set_enabled(enabled);
}
#[tauri::command]
fn discord_get_enabled() -> bool {
    discord::enabled()
}
#[tauri::command]
fn discord_get_connected() -> bool {
    discord::connected()
}
#[tauri::command]
fn discord_reconnect() -> bool {
    discord::reconnect();
    true
}

/// Now-playing state for the taskbar, Spotify-style: the thumbnail's
/// play/pause button follows it, and while a song plays the window title (taskbar
/// hover, Alt+Tab) is "Song - Artist". Plain command, so it runs on the main
/// thread, where the taskbar objects live.
#[tauri::command]
fn set_taskbar_media(
    window: tauri::WebviewWindow,
    playing: bool,
    has_track: bool,
    title: String,
    artist: Option<String>,
    thumbnail: Option<String>,
) {
    let artist = artist.unwrap_or_default();
    #[cfg(windows)]
    {
        taskbar::set_state(playing, has_track);
        media::update(playing, has_track, title.trim(), artist.trim(), thumbnail.as_deref().unwrap_or(""));
    }
    let full = [title.trim(), artist.trim()].iter().filter(|s| !s.is_empty()).cloned().collect::<Vec<_>>().join(" - ");
    let text = if playing && !full.is_empty() { full.chars().take(120).collect::<String>() } else { "Melodix".to_string() };
    let _ = window.set_title(&text);
}

#[tauri::command]
fn toggle_maximize(window: tauri::WebviewWindow) {
    match window.is_maximized() {
        Ok(true) => {
            let _ = window.unmaximize();
        }
        _ => {
            let _ = window.maximize();
        }
    }
}

#[tauri::command]
fn close_window(window: tauri::WebviewWindow) {
    let _ = window.close();
}

#[tauri::command]
fn start_drag(window: tauri::WebviewWindow) {
    let _ = window.start_dragging();
}

#[tauri::command]
fn restart_app(app: tauri::AppHandle) {
    if !relaunch_after_exit(&app, None) {
        // Helper could not start: fall back to an in-place restart.
        kill_sidecar(&app);
        app.restart();
    }
}

/// Relaunch when the UI thread may be stuck: start the helper, stop the
/// sidecar and end this process directly (app.exit needs a free event loop).
fn relaunch_hard(app: &tauri::AppHandle, arg: &str) {
    if spawn_relaunch_helper(Some(arg)) {
        kill_sidecar(app);
        std::process::exit(0);
    }
}

/// Quit, then start Melodix again once this process has fully exited. Starting
/// the new copy straight away (app.restart) raced the old WebView2 engine while
/// it shut down, and the new window could come up blank.
fn relaunch_after_exit(app: &tauri::AppHandle, extra_arg: Option<&str>) -> bool {
    if spawn_relaunch_helper(extra_arg) {
        quit_app(app);
        true
    } else {
        false
    }
}

/// Hidden PowerShell helper: wait for this process to exit, pause, start Melodix.
fn spawn_relaunch_helper(extra_arg: Option<&str>) -> bool {
    let Ok(exe) = std::env::current_exe().map(strip_verbatim) else { return false };
    let pid = std::process::id();
    let args = extra_arg.map(|a| format!(" -ArgumentList '{}'", a.replace('\'', "''"))).unwrap_or_default();
    let script = format!(
        "Wait-Process -Id {pid} -ErrorAction SilentlyContinue; \
         Start-Sleep -Milliseconds 1500; \
         Start-Process -FilePath '{exe}'{args}",
        exe = exe.to_string_lossy().replace('\'', "''"),
    );
    let mut cmd = std::process::Command::new("powershell.exe");
    cmd.args(["-NoProfile", "-WindowStyle", "Hidden", "-Command", &script]);
    #[cfg(windows)]
    {
        use std::os::windows::process::CommandExt;
        cmd.creation_flags(CREATE_NO_WINDOW);
    }
    match cmd.spawn() {
        Ok(_) => true,
        Err(e) => {
            launch_log(&format!("[melodix] relaunch helper failed: {e}"));
            false
        }
    }
}

#[tauri::command]
fn open_external(url: String) {
    let _ = open::that(url);
}

#[tauri::command]
fn open_folder(path: String) {
    let p = if path.is_empty() {
        data_dir()
    } else {
        PathBuf::from(path)
    };
    let _ = std::fs::create_dir_all(&p);
    let _ = open::that(p);
}

#[tauri::command]
fn get_default_music_dir() -> String {
    dirs::audio_dir()
        .or_else(dirs::home_dir)
        .map(|p| p.to_string_lossy().to_string())
        .unwrap_or_default()
}

#[tauri::command]
fn get_data_dir() -> String {
    data_dir().to_string_lossy().to_string()
}

#[tauri::command]
fn set_data_dir(dir: String) -> String {
    let mut cfg = read_config();
    if dir.trim().is_empty() {
        if let Some(obj) = cfg.as_object_mut() {
            obj.remove("dataDir");
        }
    } else {
        cfg["dataDir"] = serde_json::Value::String(dir.clone());
    }
    write_config(&cfg);
    dir
}

#[tauri::command]
fn get_download_dir() -> String {
    read_config()
        .get("downloadDir")
        .and_then(|v| v.as_str())
        .unwrap_or("")
        .to_string()
}

#[tauri::command]
fn set_download_dir(dir: Option<String>, reset: Option<bool>) -> String {
    let mut cfg = read_config();
    if reset.unwrap_or(false) || dir.as_deref().unwrap_or("").trim().is_empty() {
        if let Some(obj) = cfg.as_object_mut() {
            obj.remove("downloadDir");
        }
        write_config(&cfg);
        return String::new();
    }
    let d = dir.unwrap();
    cfg["downloadDir"] = serde_json::Value::String(d.clone());
    write_config(&cfg);
    d
}

fn dir_size(path: &Path) -> u64 {
    let mut total = 0u64;
    if let Ok(entries) = std::fs::read_dir(path) {
        for e in entries.flatten() {
            let p = e.path();
            if p.is_dir() {
                total += dir_size(&p);
            } else if let Ok(m) = e.metadata() {
                total += m.len();
            }
        }
    }
    total
}

// `async`: plain commands run on the main thread, and walking or deleting a
// large cache folder there froze the window until it finished.
#[tauri::command(async)]
fn get_cache_size() -> u64 {
    let base = data_dir();
    let mut total = 0u64;
    for sub in ["tracks", "thumbnails", "lyrics"] {
        total += dir_size(&base.join(sub));
    }
    total
}

#[tauri::command(async)]
fn clear_cache() -> bool {
    let base = data_dir();
    for sub in ["tracks", "thumbnails"] {
        let p = base.join(sub);
        if p.exists() {
            let _ = std::fs::remove_dir_all(&p);
            let _ = std::fs::create_dir_all(&p);
        }
    }
    true
}

// Highest save sequence written so far. Saves run on worker threads, so an
// older one can finish after a newer one; it is dropped instead of winning.
static STORAGE_SEQ: Mutex<u64> = Mutex::new(0);

/// Writes the settings store (already JSON text) atomically. `seq` 0 always writes.
fn write_storage_text(json: &str, seq: u64) -> bool {
    if !json.trim_start().starts_with('{') {
        return false;
    }
    // Held for the whole write: one writer at a time, so the .tmp file is never shared.
    let mut last = STORAGE_SEQ.lock().unwrap_or_else(|e| e.into_inner());
    if seq != 0 && seq < *last {
        return true;
    }
    let _ = std::fs::create_dir_all(data_dir());
    let path = storage_path();
    let tmp = path.with_extension("json.tmp");
    let ok = std::fs::write(&tmp, json).is_ok() && std::fs::rename(&tmp, &path).is_ok();
    if ok && seq > *last {
        *last = seq;
    }
    ok
}

/// The renderer's settings store. It used to arrive as a parsed object on the
/// main thread for every single localStorage write, then got pretty-printed and
/// written to disk there, stalling the window. Now the page batches writes and
/// sends the JSON text, and the disk write happens on a worker thread.
#[tauri::command]
async fn storage_save_text(json: String, seq: u64) -> bool {
    tauri::async_runtime::spawn_blocking(move || write_storage_text(&json, seq))
        .await
        .unwrap_or(false)
}

/// Older form (parsed object), kept for compatibility; also off the main thread.
#[tauri::command]
async fn storage_save(data: serde_json::Value) -> bool {
    if !data.is_object() {
        return false;
    }
    tauri::async_runtime::spawn_blocking(move || match serde_json::to_string(&data) {
        Ok(s) => write_storage_text(&s, 0),
        Err(_) => false,
    })
    .await
    .unwrap_or(false)
}

#[tauri::command]
fn get_diagnostics(app: tauri::AppHandle) -> serde_json::Value {
    serde_json::json!({
        "app": "Melodix",
        "version": app.package_info().version.to_string(),
        "runtime": "tauri",
        "webview": "WebView2",
        "dataDir": data_dir().to_string_lossy().to_string(),
        "os": std::env::consts::OS,
        "arch": std::env::consts::ARCH,
    })
}

#[tauri::command]
async fn pick_files(audio_only: Option<bool>) -> Vec<String> {
    let mut dlg = rfd::AsyncFileDialog::new();
    if audio_only.unwrap_or(true) {
        dlg = dlg.add_filter(
            "Audio",
            &["mp3", "m4a", "aac", "flac", "wav", "ogg", "opus", "wma", "aiff", "alac"],
        );
    }
    match dlg.pick_files().await {
        Some(files) => files
            .into_iter()
            .map(|f| f.path().to_string_lossy().to_string())
            .collect(),
        None => Vec::new(),
    }
}

#[tauri::command]
async fn pick_folder() -> String {
    match rfd::AsyncFileDialog::new().pick_folder().await {
        Some(d) => d.path().to_string_lossy().to_string(),
        None => String::new(),
    }
}

/// Open dialog for a Melodix account file (.mdacc, or a plain .json export).
#[tauri::command]
async fn pick_account_file() -> String {
    match rfd::AsyncFileDialog::new()
        .set_title("Import Melodix account")
        .add_filter("Melodix account", &["mdacc", "json"])
        .pick_file()
        .await
    {
        Some(f) => f.path().to_string_lossy().to_string(),
        None => String::new(),
    }
}

/// Save dialog for an account export; the sidecar writes the encrypted file.
#[tauri::command]
async fn pick_account_save_path() -> String {
    match rfd::AsyncFileDialog::new()
        .set_title("Export Melodix account")
        .set_file_name("melodix-account.mdacc")
        .add_filter("Melodix account", &["mdacc"])
        .save_file()
        .await
    {
        Some(f) => {
            let mut p = f.path().to_path_buf();
            if p.extension().map(|e| !e.eq_ignore_ascii_case("mdacc")).unwrap_or(true) {
                p.set_extension("mdacc");
            }
            p.to_string_lossy().to_string()
        }
        None => String::new(),
    }
}

/// Like storage_save, but awaited by the account import before it restarts.
#[tauri::command]
async fn storage_replace(data: serde_json::Value) -> bool {
    storage_save(data).await
}

#[tauri::command]
async fn save_file(default_name: Option<String>, contents: String) -> bool {
    let mut dlg = rfd::AsyncFileDialog::new();
    if let Some(name) = default_name {
        dlg = dlg.set_file_name(name);
    }
    if let Some(handle) = dlg.save_file().await {
        return std::fs::write(handle.path(), contents).is_ok();
    }
    false
}

// ---------- updates ----------

const UPDATE_REPO: &str = "InoshMatheesha/MeloDiX-YourMusic.YourWorld";

// Same rule as the renderer's isNewerVersion: compare dotted numeric parts.
fn version_newer(latest: &str, current: &str) -> bool {
    let parts = |s: &str| -> Vec<u64> {
        s.trim_start_matches(|c: char| c == 'v' || c == 'V')
            .split('.')
            .map(|p| p.parse::<u64>().unwrap_or(0))
            .collect()
    };
    let (a, b) = (parts(latest), parts(current));
    for i in 0..a.len().max(b.len()) {
        let (x, y) = (a.get(i).copied().unwrap_or(0), b.get(i).copied().unwrap_or(0));
        if x != y {
            return x > y;
        }
    }
    false
}

// Windows x64 NSIS installer only; that's the only target this app builds.
fn find_installer_asset(release: &serde_json::Value) -> Option<(String, String)> {
    release.get("assets")?.as_array()?.iter().find_map(|a| {
        let name = a.get("name")?.as_str()?;
        if name.ends_with("-setup.exe") {
            let url = a.get("browser_download_url")?.as_str()?.to_string();
            Some((url, name.to_string()))
        } else {
            None
        }
    })
}

// The newest release that has a Windows installer in it. Windows and Android
// are released separately: a release with only APKs (an Android update) is
// not an update for this app, so it is skipped rather than announced, and the
// newest release that does carry a setup.exe is the one compared.
fn fetch_latest_release() -> Result<serde_json::Value, String> {
    let url = format!("https://api.github.com/repos/{UPDATE_REPO}/releases?per_page=30");
    let res = ureq::get(&url)
        .set("User-Agent", "Melodix-Updater")
        .timeout(std::time::Duration::from_secs(12))
        .call()
        .map_err(|e| e.to_string())?;
    let list = res.into_json::<serde_json::Value>().map_err(|e| e.to_string())?;
    let mut best: Option<serde_json::Value> = None;
    let mut best_ver = String::new();
    for r in list.as_array().cloned().unwrap_or_default() {
        let skip = r.get("draft").and_then(|v| v.as_bool()).unwrap_or(false)
            || r.get("prerelease").and_then(|v| v.as_bool()).unwrap_or(false)
            || find_installer_asset(&r).is_none();
        if skip {
            continue;
        }
        let ver = release_version(&r);
        if best.is_none() || version_newer(&ver, &best_ver) {
            best_ver = ver;
            best = Some(r);
        }
    }
    best.ok_or_else(|| "no Windows release found".to_string())
}

// "v2.1.14" -> "2.1.14" (also "windows-v2.1.14" and the like).
fn release_version(release: &serde_json::Value) -> String {
    let tag = release.get("tag_name").and_then(|v| v.as_str()).unwrap_or("");
    tag.trim_start_matches(|c: char| !c.is_ascii_digit()).to_string()
}

/// Checks GitHub for a newer release and emits the event the renderer listens for:
/// update-available / update-not-available / update-error. Never returns an error
/// itself so the shim's checkForUpdates() always resolves; the real result travels
/// as an event, same shape the Electron build used.
#[tauri::command]
async fn check_for_updates(app: tauri::AppHandle, state: tauri::State<'_, AppState>) -> Result<(), ()> {
    let current = app.package_info().version.to_string();
    let result = tauri::async_runtime::spawn_blocking(fetch_latest_release)
        .await
        .map_err(|e| e.to_string())
        .and_then(|r| r);

    match result {
        Ok(release) => {
            let version = release_version(&release);
            if version_newer(&version, &current) {
                let asset = find_installer_asset(&release);
                let info = serde_json::json!({
                    "version": version,
                    "releaseNotes": release.get("body").and_then(|v| v.as_str()).unwrap_or(""),
                    "publishedAt": release.get("published_at").and_then(|v| v.as_str()).unwrap_or(""),
                    "htmlUrl": release.get("html_url").and_then(|v| v.as_str()).unwrap_or(""),
                    "assetUrl": asset.as_ref().map(|a| a.0.clone()).unwrap_or_default(),
                    "assetName": asset.as_ref().map(|a| a.1.clone()).unwrap_or_default(),
                    "canInstall": asset.is_some(),
                });
                *state.update_info.lock().unwrap() = Some(info.clone());
                let _ = app.emit("update-available", info);
            } else {
                let _ = app.emit("update-not-available", ());
            }
        }
        Err(e) => {
            launch_log(&format!("[melodix] update check failed: {e}"));
            let _ = app.emit("update-error", serde_json::json!({ "message": e }));
        }
    }
    Ok(())
}

/// Same check as the check_for_updates command, run from a plain thread at
/// startup. Silent on both outcomes - no update-not-available / update-error
/// events here, so a background miss never pops up a toast of its own.
fn background_check_for_updates(app: &tauri::AppHandle) {
    let current = app.package_info().version.to_string();
    let Ok(release) = fetch_latest_release() else { return };
    let version = release_version(&release);
    if !version_newer(&version, &current) {
        return;
    }
    let asset = find_installer_asset(&release);
    let info = serde_json::json!({
        "version": version,
        "releaseNotes": release.get("body").and_then(|v| v.as_str()).unwrap_or(""),
        "publishedAt": release.get("published_at").and_then(|v| v.as_str()).unwrap_or(""),
        "htmlUrl": release.get("html_url").and_then(|v| v.as_str()).unwrap_or(""),
        "assetUrl": asset.as_ref().map(|a| a.0.clone()).unwrap_or_default(),
        "assetName": asset.as_ref().map(|a| a.1.clone()).unwrap_or_default(),
        "canInstall": asset.is_some(),
    });
    let Some(state) = app.try_state::<AppState>() else { return };
    *state.update_info.lock().unwrap() = Some(info.clone());
    let _ = app.emit("update-available", info.clone());
    notify_update(app, &version, false);

    // "Download updates in the background": fetch the installer now so the
    // Home button can offer a one-click restart.
    let already = state.installer_path.lock().unwrap().as_ref().map(|p| p.exists()).unwrap_or(false);
    if desktop_flag("autoDownloadUpdates") && !already {
        let asset_url = info.get("assetUrl").and_then(|v| v.as_str()).unwrap_or("").to_string();
        let asset_name = info.get("assetName").and_then(|v| v.as_str()).unwrap_or("melodix-setup.exe").to_string();
        if asset_url.is_empty() {
            return;
        }
        let dest = std::env::temp_dir().join(format!("melodix-update-{}", asset_name));
        match download_verified(app, &asset_url, &dest) {
            Ok(()) => {
                *state.installer_path.lock().unwrap() = Some(dest);
                let _ = app.emit("update-ready", info);
                notify_update(app, &version, true);
            }
            Err(e) => {
                launch_log(&format!("[melodix] background update download failed: {e}"));
                let _ = std::fs::remove_file(&dest);
            }
        }
    }
}

/// While Melodix is minimized or in the tray the update island cannot be seen,
/// so a Windows notification says a new version is out (or, once it has been
/// downloaded in the background, that it is ready). Each one is shown once per
/// version, never again on the next check six hours later. Clicking it brings
/// the window back, where the island waits with its Update / Restart button.
fn notify_update(app: &tauri::AppHandle, version: &str, ready: bool) {
    if !desktop_flag("notifyUpdates") {
        return;
    }
    let Some(w) = app.get_webview_window("main") else { return };
    let away = !w.is_visible().unwrap_or(true) || w.is_minimized().unwrap_or(false);
    if !away {
        return; // the island shows it
    }
    let mark = format!("{}{}", version, if ready { ":ready" } else { "" });
    let mut cfg = read_desktop();
    if cfg.get("notifiedUpdate").and_then(|v| v.as_str()) == Some(mark.as_str()) {
        return;
    }
    let (title, body) = if ready {
        (format!("Melodix {version} is ready"), "Open Melodix and press Restart to install it.".to_string())
    } else {
        (format!("Melodix {version} is out"), "Open Melodix to see what's new and update.".to_string())
    };
    #[cfg(windows)]
    {
        let app2 = app.clone();
        match notify::show(&title, &body, move || show_main(&app2)) {
            Ok(()) => {
                cfg["notifiedUpdate"] = serde_json::Value::String(mark);
                write_desktop(&cfg);
            }
            Err(e) => launch_log(&format!("[melodix] update notification failed: {e}")),
        }
    }
    #[cfg(not(windows))]
    let _ = (title, body, cfg, mark);
}

/// The signer of a file as (status, thumbprint), via Windows' Authenticode
/// check. None when the file is unsigned or cannot be read.
fn authenticode_signer(path: &Path) -> Option<(String, String)> {
    let p = path.to_string_lossy().replace('\'', "''");
    let script = format!(
        "$s = Get-AuthenticodeSignature -LiteralPath '{p}'; \
         if ($s.SignerCertificate) {{ '{{0}}|{{1}}' -f $s.Status, $s.SignerCertificate.Thumbprint }}"
    );
    let mut cmd = std::process::Command::new("powershell.exe");
    cmd.args(["-NoProfile", "-NonInteractive", "-Command", &script]);
    #[cfg(windows)]
    {
        use std::os::windows::process::CommandExt;
        cmd.creation_flags(CREATE_NO_WINDOW);
    }
    let out = cmd.output().ok()?;
    let text = String::from_utf8_lossy(&out.stdout).trim().to_string();
    let (status, thumb) = text.split_once('|')?;
    if thumb.trim().is_empty() {
        return None;
    }
    Some((status.trim().to_string(), thumb.trim().to_string()))
}

/// An update is installed silently, so it must come from the same publisher:
/// signed with the same certificate as this Melodix, or with a certificate
/// Windows fully trusts (lets a later switch to a CA-issued certificate still
/// update). Unsigned development builds skip the check.
fn verify_update_signature(installer: &Path) -> Result<(), String> {
    let Ok(exe) = std::env::current_exe().map(strip_verbatim) else {
        return Ok(());
    };
    let Some((_, mine)) = authenticode_signer(&exe) else {
        return Ok(());
    };
    match authenticode_signer(installer) {
        None => Err("the downloaded update is not signed".into()),
        Some((_, thumb)) if thumb.eq_ignore_ascii_case(&mine) => Ok(()),
        Some((status, _)) if status == "Valid" => Ok(()),
        Some(_) => Err("the downloaded update is signed by a different publisher".into()),
    }
}

/// Download, then check the signature; a rejected file is deleted.
fn download_verified(app: &tauri::AppHandle, url: &str, dest: &Path) -> Result<(), String> {
    download_with_progress(app, url, dest)?;
    verify_update_signature(dest).map_err(|e| {
        let _ = std::fs::remove_file(dest);
        launch_log(&format!("[melodix] update rejected: {e}"));
        e
    })
}

fn download_with_progress(app: &tauri::AppHandle, url: &str, dest: &Path) -> Result<(), String> {
    let res = ureq::get(url)
        .set("User-Agent", "Melodix-Updater")
        .timeout(std::time::Duration::from_secs(120))
        .call()
        .map_err(|e| e.to_string())?;
    let total: u64 = res.header("Content-Length").and_then(|v| v.parse().ok()).unwrap_or(0);
    let mut reader = res.into_reader();
    let mut file = std::fs::File::create(dest).map_err(|e| e.to_string())?;
    let mut buf = [0u8; 64 * 1024];
    let mut done: u64 = 0;
    let mut last_pct = u8::MAX;
    loop {
        let n = reader.read(&mut buf).map_err(|e| e.to_string())?;
        if n == 0 {
            break;
        }
        file.write_all(&buf[..n]).map_err(|e| e.to_string())?;
        done += n as u64;
        if total > 0 {
            let pct = ((done * 100) / total).min(100) as u8;
            if pct != last_pct {
                last_pct = pct;
                let _ = app.emit("update-progress", serde_json::json!({ "percent": pct }));
                #[cfg(windows)]
                taskbar::set_progress(app, if pct >= 100 { None } else { Some(pct) });
            }
        }
    }
    #[cfg(windows)]
    taskbar::set_progress(app, None);
    Ok(())
}

/// "now": downloads the installer in the background, reporting update-progress,
/// then emits update-ready (installUpdateNow runs it) or update-error.
/// "later": nothing to do - the Home pill already stays up on its own.
#[tauri::command]
async fn update_action(app: tauri::AppHandle, state: tauri::State<'_, AppState>, action: String) -> Result<(), ()> {
    if action != "now" {
        return Ok(());
    }
    let info = state.update_info.lock().unwrap().clone();
    let Some(info) = info else {
        let _ = app.emit("update-error", serde_json::json!({ "message": "no update to install" }));
        return Ok(());
    };
    let asset_url = info.get("assetUrl").and_then(|v| v.as_str()).unwrap_or("").to_string();
    let asset_name = info.get("assetName").and_then(|v| v.as_str()).unwrap_or("melodix-setup.exe").to_string();
    if asset_url.is_empty() {
        let _ = app.emit("update-error", serde_json::json!({ "message": "no installer in this release" }));
        return Ok(());
    }

    let dest = std::env::temp_dir().join(format!("melodix-update-{}", asset_name));
    let app2 = app.clone();
    let dest2 = dest.clone();
    let result = tauri::async_runtime::spawn_blocking(move || download_verified(&app2, &asset_url, &dest2))
        .await
        .map_err(|e| e.to_string())
        .and_then(|r| r);

    match result {
        Ok(()) => {
            *state.installer_path.lock().unwrap() = Some(dest);
            let _ = app.emit("update-ready", info);
        }
        Err(e) => {
            launch_log(&format!("[melodix] update download failed: {e}"));
            let _ = std::fs::remove_file(&dest);
            let _ = app.emit("update-error", serde_json::json!({ "message": e }));
        }
    }
    Ok(())
}

/// Runs the downloaded installer silently and relaunches Melodix once it's done,
/// via a detached helper that outlives this process (installer.exe can't
/// overwrite melodix.exe while this process still has it open).
#[tauri::command]
fn install_update_now(app: tauri::AppHandle, state: tauri::State<AppState>) {
    let Some(installer) = state.installer_path.lock().unwrap().clone() else {
        let _ = app.emit("update-error", serde_json::json!({ "message": "update not downloaded yet" }));
        return;
    };
    let Ok(exe) = std::env::current_exe().map(strip_verbatim) else {
        let _ = app.emit("update-error", serde_json::json!({ "message": "could not locate Melodix.exe" }));
        return;
    };
    let pid = std::process::id();
    let script = format!(
        "Wait-Process -Id {pid} -ErrorAction SilentlyContinue; \
         Start-Process -FilePath '{inst}' -ArgumentList '/S' -Wait; \
         Start-Sleep -Milliseconds 400; \
         Start-Process -FilePath '{exe}'",
        inst = installer.to_string_lossy().replace('\'', "''"),
        exe = exe.to_string_lossy().replace('\'', "''"),
    );
    let mut cmd = std::process::Command::new("powershell.exe");
    cmd.args(["-NoProfile", "-WindowStyle", "Hidden", "-Command", &script]);
    #[cfg(windows)]
    {
        use std::os::windows::process::CommandExt;
        cmd.creation_flags(CREATE_NO_WINDOW);
    }
    match cmd.spawn() {
        Ok(_) => quit_app(&app),
        Err(e) => {
            launch_log(&format!("[melodix] relaunch helper failed: {e}"));
            let _ = app.emit("update-error", serde_json::json!({ "message": e.to_string() }));
        }
    }
}

// ---------- bootstrap ----------

fn make_token() -> String {
    use rand::RngCore;
    let mut buf = [0u8; 24];
    rand::thread_rng().fill_bytes(&mut buf);
    buf.iter().map(|b| format!("{:02x}", b)).collect()
}

fn boot_script(token: &str, version: &str) -> String {
    let storage = read_storage_value();
    let boot = serde_json::json!({
        "token": token,
        "port": DEFAULT_PORT,
        "version": version,
        "isWindows": cfg!(windows),
        "storage": storage,
    });
    format!("window.__MOODEX_BOOT__ = {};", boot)
}

pub fn run() {
    // Melodix's app identity for Windows (media pop-up name and icon).
    #[cfg(windows)]
    media::set_app_id();
    // Before anything reads settings from the data folder.
    migrate_legacy_data();
    let token = make_token();
    let port_slot: Arc<Mutex<Option<u16>>> = Arc::new(Mutex::new(None));

    let mut builder = tauri::Builder::default();
    // A second launch just brings the running window forward (unless multiple instances are allowed).
    if !desktop_flag("multiInstance") {
        builder = builder.plugin(tauri_plugin_single_instance::init(|app, _args, _cwd| {
            show_main(app);
        }));
    }

    builder
        .manage(AppState {
            token: token.clone(),
            child: Mutex::new(None),
            port: port_slot.clone(),
            update_info: Mutex::new(None),
            installer_path: Mutex::new(None),
            splash_started: Mutex::new(None),
            reveal_maximized: AtomicBool::new(false),
            revealed: AtomicBool::new(false),
        })
        .invoke_handler(tauri::generate_handler![
            get_server_port,
            get_server_token,
            get_app_version,
            minimize_window,
            toggle_maximize,
            close_window,
            start_drag,
            restart_app,
            open_external,
            open_folder,
            get_default_music_dir,
            get_data_dir,
            set_data_dir,
            get_download_dir,
            set_download_dir,
            get_cache_size,
            clear_cache,
            storage_save,
            storage_save_text,
            set_taskbar_media,
            discord_update,
            discord_clear,
            discord_set_enabled,
            discord_get_enabled,
            discord_get_connected,
            discord_reconnect,
            get_diagnostics,
            pick_files,
            pick_folder,
            save_file,
            set_zoom,
            get_desktop_settings,
            set_desktop_setting,
            set_tray_tooltip,
            check_for_updates,
            update_action,
            install_update_now,
            app_ready,
            pick_account_file,
            pick_account_save_path,
            storage_replace,
            toggle_mini_window,
            set_mini_lyrics,
        ])
        .setup(move |app| {
            let handle = app.handle().clone();

            // Self-heal: WebView2 sometimes never finishes starting (seen right after
            // a previous copy exited), leaving a blank window. Armed before any window
            // is built, so it still fires if that creation hangs. Relaunches once;
            // --webview-retry stops it looping.
            if !std::env::args().any(|a| a == "--webview-retry") {
                let app_for_heal = handle.clone();
                std::thread::spawn(move || {
                    std::thread::sleep(std::time::Duration::from_secs(25));
                    if !PAGE_READY.load(Ordering::SeqCst) {
                        launch_log("[melodix] page did not load in 25s - relaunching once");
                        relaunch_hard(&app_for_heal, "--webview-retry");
                    }
                });
            }
            let version = app.package_info().version.to_string();

            // Launched by Windows at sign-in with "Start minimized" on: stay in the tray.
            let autostarted = std::env::args().any(|a| a == "--autostart");
            let start_hidden = autostarted && desktop_flag("startMinimized");

            // Separate launch window, shown first while the main window loads hidden.
            if !start_hidden {
                let splash_js = format!(
                    "window.__SPLASH__ = {};",
                    serde_json::json!({ "version": version })
                );
                match WebviewWindowBuilder::new(
                    app,
                    "splash",
                    WebviewUrl::App("src/renderer/splash.html".into()),
                )
                .title("Melodix")
                .inner_size(560.0, 340.0)
                .resizable(false)
                .maximizable(false)
                .minimizable(false)
                .decorations(false)
                .transparent(true)
                .shadow(false)
                .always_on_top(true)
                .center()
                .additional_browser_args(WEBVIEW_ARGS)
                .initialization_script(&splash_js)
                .build()
                {
                    Ok(_) => {
                        let state = app.state::<AppState>();
                        *state.splash_started.lock().unwrap() = Some(std::time::Instant::now());
                    }
                    Err(e) => launch_log(&format!("[melodix] splash failed: {e}")),
                }
            }

            // Start the Node sidecar (search / streaming / lyrics backend).
            if let Some(child) = spawn_sidecar(&handle, &token, port_slot.clone()) {
                let state = app.state::<AppState>();
                *state.child.lock().unwrap() = Some(child);
            }

            // Build the main window with the injected bootstrap + Electron shim glue.
            let script = boot_script(&token, &version);
            // WebView2 refuses to start (0x8007139F) while browser processes
            // from a Melodix that used other WebView2 arguments are still
            // closing, e.g. the first start right after an update. They exit
            // within moments, so wait and retry instead of failing to start.
            let mut attempt = 0;
            let win = loop {
                let built = WebviewWindowBuilder::new(
                    app,
                    "main",
                    WebviewUrl::App("src/renderer/index.html".into()),
                )
                .title("Melodix")
                .inner_size(1200.0, 800.0)
                .min_inner_size(900.0, 600.0)
                .decorations(false)
                .background_color(tauri::window::Color(11, 11, 15, 255))
                .visible(false)
                .additional_browser_args(WEBVIEW_ARGS)
                .initialization_script(&script)
                .build();
                match built {
                    Ok(w) => break w,
                    Err(e) if attempt < 12 => {
                        attempt += 1;
                        launch_log(&format!("[melodix] main window not ready (attempt {attempt}): {e}"));
                        if let Some(stale) = app.get_webview_window("main") {
                            let _ = stale.destroy();
                        }
                        std::thread::sleep(std::time::Duration::from_millis(700));
                    }
                    Err(e) => return Err(e.into()),
                }
            };

            disable_browser_keys(&win);
            // Taskbar thumbnail buttons; hooked before the window is first shown.
            #[cfg(windows)]
            taskbar::install(app.handle(), &win);
            #[cfg(windows)]
            media::install(app.handle(), &win);
            if let Err(e) = build_tray(app) {
                launch_log(&format!("[melodix] tray failed: {e}"));
            }
            // Keep the startup entry pointing at this exe if Melodix was reinstalled elsewhere.
            if autostart_enabled() {
                set_autostart(true);
            }

            // The main window stays hidden until the renderer calls app_ready.
            let maximized = restore_geometry(&win);
            if !start_hidden {
                let state = app.state::<AppState>();
                state.reveal_maximized.store(maximized, Ordering::SeqCst);
                if state.splash_started.lock().unwrap().is_none() {
                    // Splash failed to open: show the main window straight away.
                    state.revealed.store(true, Ordering::SeqCst);
                    if maximized {
                        let _ = win.maximize();
                    }
                    let _ = win.show();
                } else {
                    let app_for_reveal = app.handle().clone();
                    std::thread::spawn(move || {
                        std::thread::sleep(std::time::Duration::from_millis(SPLASH_MAX_MS));
                        reveal_main(&app_for_reveal);
                    });
                }
            }

            // Quiet background update check, a few seconds after launch so it
            // never competes with the sidecar for the first paint. Only the
            // Home pill reacts to it; the renderer opens the sheet itself for
            // a manual click. A plain OS thread (not async) so the 5s wait
            // costs nothing and needs no extra runtime.
            {
                let app_for_update = app.handle().clone();
                std::thread::spawn(move || {
                    // First check shortly after launch, then every 6 hours while running.
                    let mut wait = std::time::Duration::from_secs(5);
                    loop {
                        std::thread::sleep(wait);
                        if desktop_flag("autoCheckUpdates") {
                            background_check_for_updates(&app_for_update);
                        }
                        wait = std::time::Duration::from_secs(6 * 60 * 60);
                    }
                });
            }

            // Safety net: re-check eco mode every few seconds (e.g. started in the tray).
            {
                let w = win.clone();
                std::thread::spawn(move || loop {
                    std::thread::sleep(std::time::Duration::from_secs(3));
                    sync_eco(&w);
                });
            }

            {
                let w = win.clone();
                win.on_window_event(move |event| match event {
                    // Used by the renderer's pause-on-hide logic.
                    tauri::WindowEvent::Focused(focused) => {
                        let _ = w.emit("window-visibility", *focused);
                        if *focused {
                            set_eco(&w, false);
                        }
                    }
                    // Minimize and restore both arrive as a resize.
                    tauri::WindowEvent::Resized(_) => sync_eco(&w),
                    tauri::WindowEvent::CloseRequested { api, .. } => {
                        save_geometry(&w);
                        if desktop_flag("trayOnClose") {
                            api.prevent_close();
                            let _ = w.hide();
                            set_eco(&w, true);
                        }
                    }
                    _ => {}
                });
            }

            Ok(())
        })
        .build(tauri::generate_context!())
        .expect("error while building Melodix")
        .run(|app_handle, event| {
            if let RunEvent::ExitRequested { .. } | RunEvent::Exit = event {
                kill_sidecar(app_handle);
            }
        });
}
