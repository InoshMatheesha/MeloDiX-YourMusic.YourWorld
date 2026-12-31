// Development aid: presses every control in Settings and checks that each setting does something.
// Build with --features tour and set MELODIX_AUDIT to "controls", "looks" or "drag".
use crate::kit::*;
use crate::model::*;
use crate::player::*;
use crate::tour::{CLICKS, click};
use egui::*;
use serde_json::Value;
use std::sync::{Arc, Mutex};

// Controls drawn in the last frame.
pub static SEEN: Mutex<Vec<(String, Rect)>> = Mutex::new(vec![]);

pub fn seen(key: &impl std::fmt::Debug, r: Rect) {
    SEEN.lock().unwrap().push((format!("{key:?}"), r));
}

#[derive(Default)]
pub struct Audit {
    at: f64,
    started: bool,
    down: f32,
    done: Vec<String>,
    now: Option<(String, Value)>,
    menu: bool,
    i: usize,
    phase: u8,
    first: Option<Arc<ColorImage>>,
    got: Arc<Mutex<Option<Arc<ColorImage>>>>,
    order: Vec<String>,
}

type Look = (&'static str, fn(&mut Core, &mut View), fn(&mut Settings));

fn none(_: &mut Core, _: &mut View) {}
fn queue(_: &mut Core, v: &mut View) {
    v.page = Page::Queue;
}
fn full(_: &mut Core, v: &mut View) {
    v.full = true;
}
fn search(_: &mut Core, v: &mut View) {
    v.page = Page::Search;
}
fn banner(c: &mut Core, _: &mut View) {
    c.lib.settings.banner_media = std::env::var("MELODIX_TOUR_BANNER").unwrap_or_default();
}
fn back(c: &mut Core, _: &mut View) {
    c.lib.settings.bg_media = std::env::var("MELODIX_TOUR_BACK").unwrap_or_default();
}

const LOOKS: &[Look] = &[
    ("nothing (noise)", none, |_| {}),
    ("ui_scale", none, |s| s.ui_scale = 90.0),
    ("font_scale", none, |s| s.font_scale = 110.0),
    ("font", none, |s| s.font = "system".into()),
    ("icon_pack", none, |s| s.icon_pack = "solar".into()),
    ("search_pos left", none, |s| s.search_pos = "left".into()),
    ("search_pos right", none, |s| s.search_pos = "right".into()),
    ("sidebar_collapsed", none, |s| s.sidebar_collapsed = false),
    ("right_panel", none, |s| s.right_panel = false),
    ("sb_surface solid", none, |s| s.sb_surface = "solid".into()),
    ("sb_surface clear", none, |s| s.sb_surface = "clear".into()),
    ("preset classic", none, |s| s.preset = "classic".into()),
    ("preset black", none, |s| s.preset = "black".into()),
    ("preset grey", none, |s| s.preset = "grey".into()),
    ("preset light", none, |s| s.preset = "light".into()),
    ("preset album", none, |s| s.preset = "album".into()),
    ("palette vibrant", none, |s| s.palette = "vibrant".into()),
    ("palette expressive", none, |s| s.palette = "expressive".into()),
    ("palette tonal-spot", none, |s| s.palette = "tonal-spot".into()),
    ("accent", none, |s| s.accent = "#ef5350".into()),
    ("intensity", none, |s| s.intensity = 0.0),
    ("brightness", none, |s| s.brightness = 80.0),
    ("accent_from_cover", none, |s| s.accent_from_cover = true),
    ("tint_bg", none, |s| s.tint_bg = true),
    ("contrast", none, |s| s.contrast = true),
    ("bar full", none, |s| s.bar = "full".into()),
    ("banner_on", none, |s| s.banner_on = false),
    ("banner_blur", none, |s| s.banner_blur = 0.0),
    ("banner_opacity", none, |s| s.banner_opacity = 20.0),
    ("banner_fade", none, |s| s.banner_fade = 0.0),
    ("banner_media", none, |s| s.banner_media = std::env::var("MELODIX_TOUR_BANNER").unwrap_or_default()),
    ("banner_fit fit", banner, |s| s.banner_fit = "fit".into()),
    ("banner_fit stretch", banner, |s| s.banner_fit = "stretch".into()),
    ("bg_media", none, |s| s.bg_media = std::env::var("MELODIX_TOUR_BACK").unwrap_or_default()),
    ("bg_opacity", back, |s| s.bg_opacity = 30.0),
    ("bg_blur", back, |s| s.bg_blur = 25.0),
    ("cover_bg_on", none, |s| s.cover_bg_on = false),
    ("cover_bg", none, |s| s.cover_bg = 100.0),
    ("search_artists", search, |s| s.search_artists = false),
    ("show_local", none, |s| s.show_local = false),
    ("lyrics_mode", none, |s| s.lyrics_mode = "line".into()),
    ("progress wave", none, |s| s.progress_style = "wave".into()),
    ("progress line", none, |s| s.progress_style = "line".into()),
    ("progress dots", none, |s| s.progress_style = "dots".into()),
    ("progress pulse", none, |s| s.progress_style = "pulse".into()),
    ("progress_knob", none, |s| s.progress_knob = true),
    ("cover_shape", none, |s| s.cover_shape = "clover".into()),
    ("viz_on", none, |s| s.viz_on = false),
    ("viz_style", none, |s| s.viz_style = "liquid".into()),
    ("viz_colors solid", none, |s| s.viz_colors = "solid".into()),
    ("viz_colors rainbow", none, |s| s.viz_colors = "rainbow".into()),
    ("viz_height", none, |s| s.viz_height = 120.0),
    ("viz_bars", none, |s| s.viz_bars = 40.0),
    ("viz_gap", none, |s| s.viz_gap = 70.0),
    ("viz_sens", none, |s| s.viz_sens = 200.0),
    ("viz_opacity", none, |s| s.viz_opacity = 30.0),
    ("kara_viz", full, |s| s.kara_viz = false),
    ("full_lyrics", full, |s| s.full_lyrics = false),
    ("panel_lyrics", none, |s| s.panel_lyrics = false),
    ("autohide_time", none, |s| s.autohide_time = false),
    ("ui_alpha", queue, |s| s.ui_alpha = 100.0),
    ("perf", none, |s| s.perf = true),
];

impl Audit {
    pub fn step(&mut self, ctx: &Context, core: &mut Core, view: &mut View) {
        let Ok(what) = std::env::var("MELODIX_AUDIT") else { return };
        ctx.request_repaint();
        let now = view.time;
        if !self.started {
            self.started = true;
            self.at = now + 6.0;
            core.set_volume(0.0);
            crate::discord::set_enabled(false);
            ctx.send_viewport_cmd(ViewportCommand::InnerSize(vec2(1483.0, 954.0)));
            ctx.send_viewport_cmd(ViewportCommand::OuterPosition(pos2(10.0, 10.0)));
            core.lib.settings = Settings { volume: 0.0, ..Settings::default() };
            if core.lib.queue.len() < 8 {
                core.lib.queue = core.lib.history.iter().take(14).cloned().collect();
                core.lib.queue_pos = 0;
            }
            core.back();
            log::info!("audit: {what}, {} songs in the queue", core.lib.queue.len());
            return;
        }
        if self.at - now > 2.0 {
            return;
        }
        match what.as_str() {
            "controls" => self.controls(ctx, core, view, now),
            "looks" => self.looks(ctx, core, view, now),
            _ => self.drags(ctx, core, view, now),
        }
    }

    // Presses each switch, slider and list and says which setting it changed.
    fn controls(&mut self, ctx: &Context, core: &mut Core, v: &mut View, now: f64) {
        let shown = std::mem::take(&mut *SEEN.lock().unwrap());
        // The last event still has to reach the interface.
        if !CLICKS.lock().unwrap().is_empty() {
            self.at = now + 0.3;
            return;
        }
        if now < self.at {
            return;
        }
        let json = |c: &Core| {
            let mut j = serde_json::to_value(&c.lib.settings).unwrap_or_default();
            j.as_object_mut().map(|o| o.remove("window"));
            j
        };
        if let Some((name, was)) = self.now.clone() {
            // A list needs one more step: choose another line.
            if !self.menu
                && let Some(m) = v.menu.take()
            {
                v.picked = Some((m.id, if m.sel == 0 { m.items.len() - 1 } else { 0 }));
                self.menu = true;
                self.at = now + 0.3;
                return;
            }
            let is = json(core);
            let diff: Vec<String> = is.as_object().into_iter().flatten().filter(|(k, x)| was.get(k) != Some(x)).map(|(k, x)| format!("{k} {} -> {x}", was[k])).collect();
            log::info!("audit: {} {name} => {}", if diff.is_empty() { "DEAD" } else { "ok" }, diff.join(", "));
            core.lib.settings = Settings { volume: 0.0, launch: true, ..Settings::default() };
            core.lib.settings.bg_media = std::env::var("MELODIX_TOUR_BACK").unwrap_or_default();
            self.now = None;
            self.menu = false;
            self.at = now + 0.5;
            return;
        }
        if v.page != Page::Settings {
            v.page = Page::Settings;
            v.set_tab = 0;
            core.lib.settings.launch = true;
            core.lib.settings.bg_media = std::env::var("MELODIX_TOUR_BACK").unwrap_or_default();
            self.at = now + 0.8;
            return;
        }
        let low = ctx.content_rect().bottom() - 215.0;
        let next = shown.iter().find(|(k, r)| {
            let mine = format!("{}/{k}", v.set_tab);
            // The startup entry is the user's own, so it is left alone.
            r.top() > 150.0 && r.bottom() < low && k.contains("\"set\"") && !k.contains("Launch at startup") && !self.done.contains(&mine)
        });
        if let Some((k, r)) = next {
            self.done.push(format!("{}/{k}", v.set_tab));
            self.now = Some((format!("tab {} {k}", v.set_tab), json(core)));
            // Off the middle, so a slider at 50% still moves.
            let x = if r.width() > 300.0 { r.left() + r.width() * 0.83 } else { r.center().x };
            click(x, r.center().y);
            self.at = now + 0.2;
            return;
        }
        let key = format!("set-{}", v.set_tab);
        let end = v.scroll.get(&key).map(|s| s.max).unwrap_or(0.0);
        if self.down < end {
            self.down += 420.0;
            v.scroll.insert(key, Scroll { pos: self.down.min(end), goal: self.down.min(end), max: end });
        } else if v.set_tab < 7 {
            v.set_tab += 1;
            self.down = 0.0;
        } else {
            log::info!("audit: {} controls pressed", self.done.len());
            ctx.send_viewport_cmd(ViewportCommand::Close);
        }
        self.at = now + 0.4;
    }

    // Changes one setting at a time and counts how many pixels move.
    fn looks(&mut self, ctx: &Context, core: &mut Core, v: &mut View, now: f64) {
        // A still scene: no clock, and the same sound levels every frame.
        v.flow = 3.0;
        v.bands = std::array::from_fn(|i| 0.35 + 0.3 * (i as f32 * 0.7).sin());
        let len = core.duration();
        if core.playing && core.position() > 20.0 {
            core.pause();
        } else if !core.playing && core.position() < 5.0 && len > 60.0 {
            core.toggle();
            core.seek(20.5);
        }
        let Some((name, set_up, change)) = LOOKS.get(self.i) else {
            ctx.send_viewport_cmd(ViewportCommand::Close);
            return;
        };
        let shot = self.got.lock().unwrap().take();
        match self.phase {
            0 => {
                core.lib.settings = Settings { volume: 0.0, ..Settings::default() };
                v.full = false;
                v.page = Page::Home;
                core.toasts.clear();
                set_up(core, v);
                self.phase = 1;
                self.at = now + if self.i == 0 { 8.0 } else { 1.5 };
            }
            1 | 3 if now > self.at => {
                let got = self.got.clone();
                ctx.send_viewport_cmd(ViewportCommand::Screenshot(ScreenshotCallback::new(move |i| *got.lock().unwrap() = Some(i))));
                self.phase += 1;
            }
            2 => {
                if let Some(s) = shot {
                    self.first = Some(s);
                    change(&mut core.lib.settings);
                    self.phase = 3;
                    self.at = now + 1.5;
                }
            }
            4 => {
                if let Some((b, a)) = shot.and_then(|b| Some((b, self.first.take()?))) {
                    let n = a.pixels.iter().zip(&b.pixels).filter(|(a, b)| a.r().abs_diff(b.r()).max(a.g().abs_diff(b.g())).max(a.b().abs_diff(b.b())) > 6).count();
                    log::info!("audit: {name}: {:.2}% of the picture", n as f64 * 100.0 / a.pixels.len() as f64);
                    if let Some(dir) = std::env::var_os("MELODIX_TOUR") {
                        let rgba: Vec<u8> = b.pixels.iter().flat_map(|c| [c.r(), c.g(), c.b(), 255]).collect();
                        let _ = image::save_buffer(std::path::Path::new(&dir).join(format!("look_{}.png", name.replace(' ', "_"))), &rgba, b.size[0] as u32, b.size[1] as u32, image::ColorType::Rgba8);
                    }
                    self.i += 1;
                    self.phase = 0;
                }
            }
            _ => {}
        }
    }

    // Carries rows with a simulated mouse and checks the new order.
    fn drags(&mut self, ctx: &Context, core: &mut Core, v: &mut View, now: f64) {
        let shot = self.got.lock().unwrap().take();
        if let (Some(b), Some(dir)) = (shot, std::env::var_os("MELODIX_TOUR")) {
            let rgba: Vec<u8> = b.pixels.iter().flat_map(|c| [c.r(), c.g(), c.b(), 255]).collect();
            let _ = image::save_buffer(std::path::Path::new(&dir).join(format!("drag{}.png", self.i)), &rgba, b.size[0] as u32, b.size[1] as u32, image::ColorType::Rgba8);
        }
        let left = CLICKS.lock().unwrap().len();
        if left == 30 {
            let got = self.got.clone();
            ctx.send_viewport_cmd(ViewportCommand::Screenshot(ScreenshotCallback::new(move |i| *got.lock().unwrap() = Some(i))));
        }
        if now < self.at || left > 0 {
            return;
        }
        let names = |l: &[Track]| -> Vec<String> { l.iter().map(|t| t.title.clone()).collect() };
        let list = |c: &Core, i: usize| match i {
            2 | 3 => names(&c.lib.playlists.iter().find(|p| p.id == "audit").map(|p| p.tracks.clone()).unwrap_or_default()),
            4 => c.lib.playlists.iter().map(|p| p.name.clone()).collect(),
            _ => names(&c.lib.queue),
        };
        if self.phase == 1 {
            let is = list(core, self.i);
            let at = |s: &String| is.iter().position(|x| x == s);
            let moved: Vec<String> = self.order.iter().enumerate().filter(|(i, s)| at(s) != Some(*i)).map(|(i, s)| format!("{s:.18} {i}->{:?}", at(s))).collect();
            log::info!("audit: drag {} moved {}: {}", self.i, moved.len(), moved.join(", "));
            self.i += 1;
            self.phase = 0;
            self.at = now + 0.6;
            return;
        }
        let m = v.lay(ctx, core);
        // Songs of a list start here and are 68 points apart.
        let row = |top: f32, i: f32| pos2(m.main.left() + 300.0, top + 32.0 + i * 68.0);
        let q = m.main.top() + 28.0 + 56.0;
        let pl = m.main.top() + 28.0 + 196.0;
        self.phase = 1;
        v.popup = Float::None;
        v.full = false;
        let (a, b) = match self.i {
            0 => {
                if v.page != Page::Queue {
                    v.page = Page::Queue;
                    self.phase = 0;
                    self.at = now + 1.0;
                    return;
                }
                (row(q, 1.0), row(q, 4.2))
            }
            // The playing song may not be moved.
            1 => (row(q, 0.0), row(q, 3.0)),
            2 | 3 => {
                let id = Page::Playlist("audit".into());
                if v.page != id {
                    for n in 0..3 {
                        let id = if n == 0 { "audit".to_string() } else { format!("audit{n}") };
                        core.lib.playlists.retain(|p| p.id != id);
                        core.lib.playlists.push(Playlist { id, name: format!("List {n}"), tracks: core.lib.history.iter().take(20).cloned().collect(), ..Default::default() });
                    }
                    v.page = id;
                    self.phase = 0;
                    self.at = now + 1.0;
                    return;
                }
                // The second one waits at the bottom so the list scrolls along.
                if self.i == 2 { (row(pl, 4.0), row(pl, 1.0)) } else { (row(pl, 2.0), pos2(m.main.left() + 300.0, m.main.bottom() - 12.0)) }
            }
            4 => {
                if !v.drawer {
                    v.drawer = true;
                    self.phase = 0;
                    self.at = now + 1.0;
                    return;
                }
                let y = |i: f32| pos2(m.side.right() + 100.0, crate::shell::TOP + 68.0 + 28.0 + i * 60.0);
                let n = core.lib.playlists.len() as f32;
                (y(n - 1.0), y(n - 3.0))
            }
            5 => {
                v.drawer = false;
                v.popup = Float::Queue;
                if self.menu {
                    let hgt = 560f32.min(m.h - 160.0);
                    let (x, top) = (m.w - 584.0 + 200.0, m.h - 118.0 - hgt + 175.0 + 2.0 + 27.0);
                    (pos2(x, top + 54.0), pos2(x, top + 54.0 * 4.0))
                } else {
                    self.menu = true;
                    self.phase = 0;
                    self.at = now + 1.0;
                    return;
                }
            }
            6 => {
                v.full = true;
                v.popup = Float::Queue;
                if self.down == 0.0 {
                    self.down = 1.0;
                    self.phase = 0;
                    self.at = now + 1.6;
                    return;
                }
                let y = |d: f32| pos2(m.w * 0.62, m.h / 2.0 + d);
                (y(0.0), y(150.0))
            }
            _ => {
                core.lib.playlists.retain(|p| !p.id.starts_with("audit"));
                ctx.send_viewport_cmd(ViewportCommand::Close);
                return;
            }
        };
        self.order = list(core, self.i);
        drag(a, b);
        self.at = now + 0.5;
    }
}

// Press, move in small steps, rest there a while and let go.
fn drag(a: Pos2, b: Pos2) {
    let btn = |pos, pressed| Event::PointerButton { pos, button: PointerButton::Primary, pressed, modifiers: Modifiers::NONE };
    let mut l = vec![Event::PointerMoved(a); 12];
    l.push(btn(a, true));
    l.extend((1..=45).map(|i| Event::PointerMoved(a + (b - a) * (i as f32 / 45.0))));
    l.extend((0..60).map(|i| Event::PointerMoved(b + vec2((i % 2) as f32, 0.0))));
    l.push(btn(b, false));
    l.extend((0..3).map(|_| Event::PointerMoved(b)));
    l.reverse();
    CLICKS.lock().unwrap().extend(l);
}
