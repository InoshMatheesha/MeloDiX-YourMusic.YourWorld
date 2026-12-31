// Melodix: Your Music. Your World. The native Rust edition.
#![cfg_attr(not(debug_assertions), windows_subsystem = "windows")]
#![allow(clippy::too_many_arguments, clippy::wrong_self_convention)]

mod account;
mod app;
#[cfg(feature = "tour")]
mod audit;
mod audio;
mod cloud;
mod disc;
mod discord;
mod dsp;
mod gfx;
mod glass;
mod icons;
mod imports;
mod kit;
mod lastfm;
mod lens;
mod liquid;
mod lyrics;
mod media;
mod model;
mod net;
mod packs;
mod pages;
mod player;
mod popups;
mod radio;
mod settings;
mod sheets;
mod shell;
mod store;
mod stream;
mod sync;
mod theme;
mod tongue;
#[cfg(feature = "tour")]
mod tour;
mod updates;
mod util;
mod viz;
mod win;

use eframe::egui::{ViewportBuilder, pos2, vec2};

fn main() -> eframe::Result {
    env_logger::Builder::from_env(env_logger::Env::default().default_filter_or("warn,melodix=info")).init();
    win::no_overlays();
    win::identity();
    let (tx, rx) = win::channel();
    let wake = std::sync::Arc::new(std::sync::OnceLock::new());
    let s = store::load().settings;
    if !win::only_copy(&tx, wake.clone()) && !s.multi {
        return Ok(());
    }
    let quiet = s.start_min && std::env::args().any(|a| a == "--startup" || a == "--autostart");
    let mut v = ViewportBuilder::default()
        .with_title("Melodix")
        .with_app_id("melodix-native")
        .with_decorations(false)
        .with_inner_size(vec2(1280.0, 820.0))
        .with_min_inner_size(vec2(900.0, 600.0))
        .with_visible(!quiet);
    if let Some(i) = gfx::window_icon() {
        v = v.with_icon(i);
    }
    let mut centered = true;
    if let Some(w) = s.window.filter(|w| s.remember_window && w[2] >= 400.0 && w[3] >= 300.0) {
        v = v.with_inner_size(vec2(w[2], w[3])).with_position(pos2(w[0], w[1])).with_maximized(w[4] > 0.5);
        centered = false;
    }
    let opt = eframe::NativeOptions { viewport: v, centered, multisampling: 0, ..Default::default() };
    eframe::run_native(
        "melodix-native",
        opt,
        Box::new(move |cc| {
            let _ = wake.set(cc.egui_ctx.clone());
            Ok(Box::new(app::App::new(cc, tx, rx, quiet)))
        }),
    )
}
