// Ties the player and the interface together, once per frame.
use crate::gfx;
use crate::gfx::Look;
use crate::kit::*;
use crate::player::*;
use crate::shell::*;
use crate::theme::Theme;
use crate::theme::*;
use crate::updates;
use crate::updates::Stage;
use crate::util;
use crate::win;
use crate::win::{Ask, Win};
use crossbeam_channel::{Receiver, Sender, unbounded};
use egui::*;
use std::time::{Duration, Instant};

pub struct App {
    pub core: Core,
    pub view: View,
    win: Option<Win>,
    files: (Sender<File>, Receiver<File>),
    back: Vec<(Page, Option<Opened>)>,
    goal: Theme,
    accent: Option<Color32>,
    sys_light: bool,
    light_at: f64,
    hidden: bool,
    quit: bool,
    // Start of the last frame, for the limit in performance mode.
    drawn: Instant,
    // When to look for a new version next.
    look_at: Instant,
    // The typeface in use, and whether SF Pro is on its way.
    font: String,
    font_job: Option<Receiver<bool>>,
    // Place and size before the mini player, and whether it was maximized.
    before: Option<([i32; 4], bool)>,
    #[cfg(feature = "tour")]
    tour: crate::tour::Tour,
    #[cfg(feature = "tour")]
    audit: crate::audit::Audit,
}

impl App {
    pub fn new(cc: &eframe::CreationContext, tx: Sender<Ask>, rx: Receiver<Ask>, hidden: bool) -> App {
        gfx::start_loader(&cc.egui_ctx);
        cc.egui_ctx.options_mut(|o| {
            // Ctrl with plus and minus would fight the scale setting.
            o.zoom_with_keyboard = false;
            o.theme_preference = ThemePreference::Dark;
        });
        let core = Core::new(&cc.egui_ctx);
        let s = &core.lib.settings;
        gfx::install_fonts(&cc.egui_ctx, &s.font);
        crate::tongue::set(&s.lang);
        let sys_light = win::light_mode();
        let t = Theme::new(s, None, sys_light);
        let icon = gfx::logo_icon(&s.app_icon);
        if let Some(i) = &icon {
            cc.egui_ctx.send_viewport_cmd(ViewportCommand::Icon(Some(std::sync::Arc::new(i.clone()))));
        }
        let font = s.font.clone();
        let win = Win::new(cc, &cc.egui_ctx, tx, rx, icon);
        if let Some(w) = &win {
            w.on_screen();
        }
        App {
            core,
            view: View::new(t),
            win,
            files: unbounded(),
            back: vec![],
            goal: t,
            accent: None,
            sys_light,
            light_at: 0.0,
            hidden,
            quit: false,
            drawn: Instant::now(),
            look_at: Instant::now() + Duration::from_secs(5),
            before: None,
            font,
            font_job: None,
            #[cfg(feature = "tour")]
            tour: Default::default(),
            #[cfg(feature = "tour")]
            audit: Default::default(),
        }
    }

    fn hide(&mut self) {
        if let Some(w) = &self.win {
            w.hide();
            self.hidden = true;
        }
    }

    fn show(&mut self, ctx: &Context) {
        self.hidden = false;
        ctx.send_viewport_cmd(ViewportCommand::Visible(true));
        ctx.send_viewport_cmd(ViewportCommand::Minimized(false));
        if let Some(w) = &self.win {
            w.show();
        }
        ctx.request_repaint();
    }

    fn answer(&mut self, ctx: &Context, a: Ask) {
        let c = &mut self.core;
        match a {
            Ask::Show => self.show(ctx),
            Ask::Quit => {
                self.quit = true;
                ctx.send_viewport_cmd(ViewportCommand::Close);
            }
            Ask::Toggle => c.toggle(),
            Ask::Play if !c.playing => c.toggle(),
            Ask::Pause => c.pause(),
            Ask::Next => c.skip(),
            Ask::Prev => c.back(),
            Ask::SeekTo(t) => c.seek(t),
            Ask::SeekBy(d) => c.seek((c.position() + d).max(0.0)),
            _ => {}
        }
        if let Some(w) = &mut self.win {
            w.retell();
        }
    }

    fn file(&mut self, f: File) {
        let c = &mut self.core;
        match f {
            File::AddTracks(v) => c.add_files(v),
            File::AddFolder(d) => {
                let d = d.to_string_lossy().to_string();
                if !c.lib.settings.scan_folders.contains(&d) {
                    c.lib.settings.scan_folders.push(d);
                }
                c.lib.settings.scan_on = true;
                c.touch();
                c.scan(true);
            }
            File::DownloadDir(d) => {
                c.lib.settings.download_dir = d.to_string_lossy().to_string();
                c.touch();
            }
            File::Export(p) => c.export(p),
            File::Import(p) => c.import(p),
            File::Banner(p) => {
                c.lib.settings.banner_media = p.to_string_lossy().into();
                c.lib.settings.banner_on = true;
                c.touch();
            }
            File::Back(p) => {
                c.lib.settings.bg_media = p.to_string_lossy().into();
                c.touch();
            }
            File::SongBanner(p) => {
                if let Some(crate::sheets::Sheet::Banner(t)) = &self.view.sheet {
                    c.lib.settings.banner_on = true;
                    c.set_banner(t, |b| b.path = p.to_string_lossy().into());
                }
            }
            File::Lists(l) => {
                if let Some(crate::sheets::Sheet::Import(i)) = &mut self.view.sheet {
                    i.files = l;
                }
            }
        }
    }

    // File windows run on their own thread so the music and the interface go on.
    fn pick(&self, ctx: &Context, what: u8) {
        let (tx, ctx) = (self.files.0.clone(), ctx.clone());
        util::go(move || {
            let d = rfd::FileDialog::new();
            let media = || -> Vec<&str> { crate::media::PICTURES.iter().chain(&crate::media::VIDEOS).copied().collect() };
            let f = match what {
                0 => d.add_filter("Music", &["mp3", "m4a", "flac", "wav", "ogg", "opus", "aac", "mp4"]).pick_files().map(File::AddTracks),
                1 => d.pick_folder().map(File::AddFolder),
                2 => d.pick_folder().map(File::DownloadDir),
                3 => d.add_filter("JSON", &["json"]).set_file_name("melodix-playlists.json").save_file().map(File::Export),
                4 => d.add_filter("JSON", &["json"]).pick_file().map(File::Import),
                5 => d.add_filter("Pictures and videos", &media()).pick_file().map(File::Banner),
                6 => d.add_filter("Pictures and videos", &media()).pick_file().map(File::Back),
                7 => d.add_filter("Pictures and videos", &media()).pick_file().map(File::SongBanner),
                _ => d.add_filter("Export files", &["json", "csv", "tsv", "txt", "xml", "m3u", "m3u8"]).pick_files().map(File::Lists),
            };
            if let Some(f) = f {
                let _ = tx.send(f);
                ctx.request_repaint();
            }
        });
    }

    fn go(&mut self, p: Page, was: (Page, Option<Opened>)) {
        if was.0 != p || matches!(p, Page::Album | Page::Artist) {
            self.back.push(was);
            if self.back.len() > 40 {
                self.back.remove(0);
            }
        }
        match &p {
            Page::Settings => {
                self.view.devices.clear();
                self.core.measure();
            }
            Page::Album => self.view.to_top("album-tracks"),
            Page::Artist => {
                self.view.artist_tab = 0;
                self.view.to_top("artist");
            }
            Page::Search => self.view.to_top("search"),
            _ => {}
        }
        self.view.page = p;
        self.view.local_query.clear();
        self.view.drawer = false;
        self.view.full = false;
        self.view.menu = None;
    }

    fn act(&mut self, ctx: &Context, a: Act, was: &(Page, Option<Opened>)) {
        let max = ctx.input(|i| i.viewport().maximized.unwrap_or(false));
        match a {
            Act::Play(l, i) => self.core.play_list(l, i),
            Act::Radio(t) => self.core.play_radio(t),
            Act::Tune(s) => self.core.tune(s),
            Act::Core(f) => f(&mut self.core),
            Act::Open(p) => self.go(p, was.clone()),
            Act::OpenAlbum(a) => {
                self.core.open_album_page(a);
                self.go(Page::Album, was.clone());
            }
            Act::OpenArtist(name, id) => {
                if name.trim().is_empty() {
                    return;
                }
                self.core.open_artist_page(&name, &id);
                self.go(Page::Artist, was.clone());
            }
            Act::Back => {
                let (p, d) = self.back.pop().unwrap_or((Page::Home, None));
                if let Some(what) = d {
                    self.core.detail = Some(Detail { what, busy: false, error: String::new() });
                }
                self.view.page = p;
            }
            Act::Search(q) => {
                self.core.search(&q);
                self.go(Page::Search, was.clone());
            }
            Act::Mini => self.mini(ctx, max),
            Act::MiniLyrics(on) => self.mini_size(ctx, if on { 360.0 } else { 160.0 }),
            Act::Minimize if self.core.lib.settings.tray_min => self.hide(),
            Act::Minimize => ctx.send_viewport_cmd(ViewportCommand::Minimized(true)),
            Act::Maximize => ctx.send_viewport_cmd(ViewportCommand::Maximized(!max)),
            Act::Close => ctx.send_viewport_cmd(ViewportCommand::Close),
            Act::Icon => {
                if let Some(i) = gfx::logo_icon(&self.core.lib.settings.app_icon) {
                    if let Some(w) = &self.win {
                        w.set_icon(&i);
                    }
                    ctx.send_viewport_cmd(ViewportCommand::Icon(Some(std::sync::Arc::new(i))));
                }
            }
            Act::Launch(on) => {
                if win::launch(on) {
                    self.core.lib.settings.launch = on;
                    self.core.touch();
                } else {
                    self.core.say(Tone::Bad, "Windows did not accept the startup entry");
                }
            }
            Act::Pick(n) => self.pick(ctx, n),
            Act::Restart => {
                if updates::install() {
                    self.quit = true;
                    ctx.send_viewport_cmd(ViewportCommand::Close);
                } else {
                    self.core.say(Tone::Bad, "The update could not be started");
                }
            }
        }
    }

    // Looks for a new version now and then, and tells Windows when nobody sees the window.
    fn updates(&mut self, ctx: &Context) {
        let s = &self.core.lib.settings;
        let now = Instant::now();
        if now >= self.look_at {
            self.look_at = now + Duration::from_secs(6 * 3600);
            if s.update_auto {
                updates::check(ctx, false, s.update_load);
            }
        }
        #[cfg(feature = "tour")]
        if std::env::var_os("MELODIX_TEST_UPDATE").is_some() && matches!(updates::state().stage, Stage::Ready(_)) {
            self.view.acts.push(Act::Restart);
        }
        let away = self.hidden || ctx.input(|i| i.viewport().minimized.unwrap_or(false));
        if !away || !s.update_notify {
            return;
        }
        let u = updates::state();
        let Some(v) = u.info.map(|i| i.version) else { return };
        let (mark, title, body) = match u.stage {
            Stage::Available => (v.clone(), format!("Melodix {v} is out"), "Open Melodix to see what's new and update."),
            Stage::Ready(_) => (format!("{v}:ready"), format!("Melodix {v} is ready"), "Open Melodix and press Restart to install it."),
            _ => return,
        };
        // Each one is shown once per version.
        if s.notified != mark
            && let Some(w) = &self.win
        {
            w.notify(&title, body);
            self.core.lib.settings.notified = mark;
            self.core.touch();
        }
    }

    // Docks the small window in the bottom right corner.
    fn mini_size(&self, ctx: &Context, h: f32) {
        let Some(w) = &self.win else { return };
        let k = ctx.pixels_per_point();
        let a = w.work_area();
        let (pw, ph, m) = ((380.0 * k) as i32, (h * k) as i32, (16.0 * k) as i32);
        w.set_place([a[2] - pw - m, a[3] - ph - m, pw, ph]);
    }

    fn mini(&mut self, ctx: &Context, max: bool) {
        let Some(w) = &self.win else { return };
        if let Some((place, was_max)) = self.before.take() {
            self.view.mini = false;
            ctx.send_viewport_cmd(ViewportCommand::WindowLevel(WindowLevel::Normal));
            w.set_place(place);
            ctx.send_viewport_cmd(ViewportCommand::MinInnerSize(vec2(900.0, 600.0)));
            if was_max {
                ctx.send_viewport_cmd(ViewportCommand::Maximized(true));
            }
            return;
        }
        if max {
            w.restore();
        }
        self.before = Some((w.place(), max));
        self.view.mini = true;
        self.view.full = false;
        self.view.popup = Float::None;
        ctx.send_viewport_cmd(ViewportCommand::MinInnerSize(vec2(280.0, 115.0)));
        ctx.send_viewport_cmd(ViewportCommand::WindowLevel(WindowLevel::AlwaysOnTop));
        self.mini_size(ctx, 160.0);
    }

    fn keys(&mut self, ctx: &Context) {
        let v = &mut self.view;
        let typing = v.dialog.is_some() || v.sheet.is_some() || ctx.memory(|m| m.focused()).is_some();
        if ctx.input_mut(|i| i.consume_key(Modifiers::CTRL, Key::K) || !typing && i.consume_key(Modifiers::NONE, Key::Slash)) {
            v.full = false;
            v.focus_search = true;
        }
        if typing {
            return;
        }
        let k = |m: Modifiers, k: Key| ctx.input_mut(|i| i.consume_key(m, k));
        let (none, ctrl, shift) = (Modifiers::NONE, Modifiers::CTRL, Modifiers::SHIFT);
        let c = &mut self.core;
        if k(ctrl, Key::ArrowRight) {
            c.skip();
        } else if k(ctrl, Key::ArrowLeft) {
            c.back();
        } else if k(shift, Key::ArrowRight) || k(none, Key::ArrowRight) {
            c.seek((c.position() + 5.0).min((c.duration() - 1.0).max(0.0)));
        } else if k(shift, Key::ArrowLeft) || k(none, Key::ArrowLeft) {
            c.seek((c.position() - 5.0).max(0.0));
        }
        if k(none, Key::Space) {
            c.toggle();
        }
        if k(ctrl, Key::ArrowUp) || k(none, Key::ArrowUp) {
            c.set_volume((c.lib.settings.volume + 0.05).min(1.0));
        }
        if k(ctrl, Key::ArrowDown) || k(none, Key::ArrowDown) {
            c.set_volume((c.lib.settings.volume - 0.05).max(0.0));
        }
        if k(none, Key::M) {
            c.mute();
        }
        if k(none, Key::H) {
            c.lib.settings.shuffle ^= true;
            c.replan();
        }
        if k(none, Key::R) {
            c.lib.settings.repeat = (c.lib.settings.repeat + 1) % 3;
            c.replan();
        }
        if k(none, Key::L) && v.full {
            v.flip_lyrics(!c.lyrics.lines.is_empty());
        } else if k(none, Key::L) && !v.mini {
            c.lib.settings.right_panel ^= true;
            c.touch();
        }
        if k(none, Key::P) {
            v.acts.push(Act::Mini);
        }
        if k(none, Key::F) && c.current().is_some() && !v.mini {
            v.full ^= true;
        }
        if v.carry.is_none() && k(none, Key::Escape) {
            if v.track_menu.is_some() {
                v.track_menu = None;
            } else if v.menu.is_some() {
                v.menu = None;
            } else if v.popup != Float::None {
                v.popup = Float::None;
            } else if v.full {
                v.full = false;
            } else if v.drawer {
                v.drawer = false;
            } else if matches!(v.page, Page::Album | Page::Artist) {
                v.acts.push(Act::Back);
            }
        }
        if ctx.input(|i| i.pointer.button_pressed(PointerButton::Extra1)) {
            v.acts.push(Act::Back);
        }
    }

    // Borderless windows need their own edges to grab.
    fn edges(&self, ctx: &Context) {
        if ctx.input(|i| i.viewport().maximized.unwrap_or(false)) {
            return;
        }
        let Some(q) = ctx.pointer_hover_pos() else { return };
        let r = ctx.content_rect();
        let m = 6.0;
        let (l, rt, t, b) = (q.x < r.left() + m, q.x > r.right() - m, q.y < r.top() + m, q.y > r.bottom() - m);
        let (d, c) = match (l, rt, t, b) {
            (true, _, true, _) => (ResizeDirection::NorthWest, CursorIcon::ResizeNwSe),
            (_, true, _, true) => (ResizeDirection::SouthEast, CursorIcon::ResizeNwSe),
            (_, true, true, _) => (ResizeDirection::NorthEast, CursorIcon::ResizeNeSw),
            (true, _, _, true) => (ResizeDirection::SouthWest, CursorIcon::ResizeNeSw),
            (true, ..) => (ResizeDirection::West, CursorIcon::ResizeHorizontal),
            (_, true, ..) => (ResizeDirection::East, CursorIcon::ResizeHorizontal),
            (_, _, true, _) => (ResizeDirection::North, CursorIcon::ResizeVertical),
            (_, _, _, true) => (ResizeDirection::South, CursorIcon::ResizeVertical),
            _ => return,
        };
        ctx.set_cursor_icon(c);
        if ctx.input(|i| i.pointer.primary_pressed()) {
            ctx.send_viewport_cmd(ViewportCommand::BeginResize(d));
        }
    }

    fn theme(&mut self, ctx: &Context) {
        let now = self.view.time;
        let s = &self.core.lib.settings;
        if s.preset == "system" && now - self.light_at > 3.0 {
            self.light_at = now;
            self.sys_light = win::light_mode();
        }
        if let Some((_, _, c)) = self.core.current().and_then(|t| gfx::pic(ctx, &t.thumbnail, Look::Wash)) {
            self.accent = Some(c);
        }
        let goal = Theme::new(s, self.accent, self.sys_light);
        if goal != self.goal {
            self.goal = goal;
            self.view.from_t = self.view.t;
            self.view.blend_at = now;
        }
        let k = ((now - self.view.blend_at) / 0.45).clamp(0.0, 1.0) as f32;
        self.view.t = if k < 1.0 { blend(&self.view.from_t, &self.goal, ease(k)) } else { self.goal };
        if k < 1.0 {
            ctx.request_repaint();
        }
    }

    // Follows the chosen typeface, icons and language.
    fn looks(&mut self, ctx: &Context) {
        let s = &self.core.lib.settings;
        gfx::set_pack(&s.icon_pack);
        crate::tongue::set(&s.lang);
        crate::tongue::pump(ctx);
        if self.font != s.font {
            self.font = s.font.clone();
            self.font_job = None;
            if s.font == "sf" {
                let (tx, rx) = unbounded();
                let ctx = ctx.clone();
                self.font_job = Some(rx);
                util::go(move || {
                    let r = gfx::fetch_sf();
                    if let Err(e) = &r {
                        log::warn!("font: {e:#}");
                    }
                    let _ = tx.send(r.is_ok());
                    ctx.request_repaint();
                });
            } else {
                gfx::install_fonts(ctx, &s.font);
            }
        }
        if let Some(ok) = self.font_job.as_ref().and_then(|r| r.try_recv().ok()) {
            self.font_job = None;
            if ok {
                gfx::install_fonts(ctx, "sf");
            } else {
                self.core.say(Tone::Bad, "SF Pro could not be loaded. Check your internet and try again.");
                self.core.lib.settings.font = "google".into();
            }
        }
        if let Some(s) = crate::media::trouble() {
            self.core.say(Tone::Bad, s);
        }
    }

    fn bands(&mut self, ctx: &Context) {
        let v = &mut self.view;
        let live = self.core.playing && self.core.eng.loaded();
        if v.lite {
            // No analysis: small bars stand still and only the words ask for frames.
            v.bands = std::array::from_fn(|i| if live { 0.4 + 0.25 * (i as f32 * 1.7).sin() } else { 0.0 });
            let s = &self.core.lib.settings;
            let words = self.core.lyrics.synced && (v.full && s.full_lyrics || !v.full && s.right_panel && s.panel_lyrics);
            if live && words {
                ctx.request_repaint_after(Duration::from_millis(33));
            }
            return;
        }
        let raw = if live { v.spec.bands(&self.core.eng.samples(4096), self.core.eng.rate(), v.dt) } else { [0.0; 96] };
        let smooth = self.core.lib.settings.viz_smooth / 100.0;
        let f = v.dt * 60.0;
        let (up, down) = (1.0 - 0.38f32.powf(f), 1.0 - (1.0 - ((1.0 - smooth) * 0.55).max(0.05)).powf(f));
        let mut moving = live;
        for (b, r) in v.bands.iter_mut().zip(raw) {
            *b += (r - *b) * if r > *b { up } else { down };
            moving |= *b > 0.004;
        }
        if moving {
            ctx.request_repaint_after(Duration::from_millis(14));
        }
    }

    fn remember_place(&mut self, ctx: &Context) {
        if self.before.is_some() || self.hidden {
            return;
        }
        let z = ctx.zoom_factor();
        let got = ctx.input(|i| {
            let v = i.viewport();
            (v.outer_rect, v.inner_rect, v.maximized.unwrap_or(false), v.minimized.unwrap_or(false))
        });
        let (Some(o), Some(r), max, false) = got else { return };
        let s = &mut self.core.lib.settings;
        let now = match (max, s.window) {
            // Keep the normal size while maximized.
            (true, Some(w)) => [w[0], w[1], w[2], w[3], 1.0],
            _ => [o.left() * z, o.top() * z, r.width() * z, r.height() * z, max as u8 as f32],
        };
        if s.window != Some(now) {
            s.window = Some(now);
            self.core.touch();
        }
    }
}

impl eframe::App for App {
    #[cfg(feature = "tour")]
    fn raw_input_hook(&mut self, _: &Context, raw: &mut RawInput) {
        raw.events.extend(crate::tour::CLICKS.lock().unwrap().pop());
    }

    fn logic(&mut self, ctx: &Context, _frame: &mut eframe::Frame) {
        self.core.tick();
        while let Some(a) = self.win.as_ref().and_then(|w| w.asks.try_recv().ok()) {
            self.answer(ctx, a);
        }
        while let Ok(f) = self.files.1.try_recv() {
            self.file(f);
        }
        if ctx.input(|i| i.viewport().close_requested()) && self.core.lib.settings.tray_close && !self.quit {
            ctx.send_viewport_cmd(ViewportCommand::CancelClose);
            self.hide();
        }
        self.updates(ctx);
        let (playing, pos, dur) = (self.core.playing, self.core.position(), self.core.duration());
        if let Some(w) = &mut self.win {
            w.now(self.core.current(), playing, pos, dur);
        }
        ctx.request_repaint_after(Duration::from_millis(if playing { 250 } else { 2000 }));
    }

    fn ui(&mut self, ui: &mut Ui, _frame: &mut eframe::Frame) {
        let ctx = ui.ctx().clone();
        let s = &self.core.lib.settings;
        // 100% is drawn at nine tenths, the size Melodix always had.
        let zoom = (s.ui_scale / 100.0 * 0.9).clamp(0.5, 2.0);
        if (ctx.zoom_factor() - zoom).abs() > 0.001 {
            ctx.set_zoom_factor(zoom);
        }
        gfx::set_font_scale(s.font_scale / 100.0);
        gfx::set_lite(s.perf);
        self.view.lite = s.perf;
        self.view.calm = s.perf || s.reduce_motion;
        // Performance mode draws at most 30 frames a second.
        if s.perf {
            let left = Duration::from_millis(32).saturating_sub(self.drawn.elapsed());
            std::thread::sleep(left);
            self.drawn = Instant::now();
        }
        gfx::pump_pics(&ctx);
        self.looks(&ctx);
        self.view.dt = ctx.input(|i| i.stable_dt).min(0.05);
        self.view.time = ctx.input(|i| i.time);
        if !self.view.calm {
            self.view.flow += self.view.dt as f64;
        }
        self.theme(&ctx);
        self.bands(&ctx);
        #[cfg(feature = "tour")]
        {
            let mut t = std::mem::take(&mut self.tour);
            t.step(&ctx, &mut self.core, &mut self.view);
            self.tour = t;
            let mut a = std::mem::take(&mut self.audit);
            a.step(&ctx, &mut self.core, &mut self.view);
            self.audit = a;
        }
        self.keys(&ctx);
        self.edges(&ctx);
        if let Some(s) = self.core.lyric_edit.take() {
            self.view.ask(Dialog::Lyrics(s));
        }

        let (c, v) = (&self.core, &mut self.view);
        let l = v.lay(&ctx, c);
        if v.mini {
            v.mini_player(ui, c, l.w, l.h);
        } else {
            // Nothing under the full screen view needs drawing once it covers all.
            let covered = v.full && ctx.animate_bool_with_time(Id::unique("full"), true, 0.3) >= 1.0;
            if !covered {
                v.backdrop(ui, c, &l);
                v.main_panel(ui, c, &l);
                v.sidebar(ui, c, &l);
                v.right_panel(ui, c, &l);
                v.titlebar(ui, &l);
                v.search_bar(ui, c, &l);
                v.visualizer(ui, c, &l);
                v.playbar(ui, c, &l);
                v.playlist_drawer(ui, c, &l);
            }
            v.full_screen(&ctx, c, l.w, l.h);
            v.queue_popup(&ctx, c, l.w, l.h);
            v.audio_popup(&ctx, c, l.w, l.h);
            v.song_menu(&ctx, c, l.w, l.h);
            v.dialogs(&ctx, c, l.w, l.h);
            v.sheets(&ctx, c, l.w, l.h);
            v.drop_list(&ctx, l.h);
            v.island(&ctx, &c.lib.settings, l.side, l.w);
        }
        v.toasts(&ctx, c, &l);

        let acts = std::mem::take(&mut self.view.acts);
        if !acts.is_empty() {
            let opened = match self.view.page {
                Page::Album | Page::Artist => self.core.detail.as_ref().map(|d| d.what.clone()),
                _ => None,
            };
            let was = (self.view.page.clone(), opened);
            for a in acts {
                self.act(&ctx, a, &was);
            }
            ctx.request_repaint();
        }
        self.remember_place(&ctx);
    }

    fn clear_color(&self, _: &Visuals) -> [f32; 4] {
        self.view.t.bg.to_normalized_gamma_f32()
    }

    fn on_exit(&mut self, _gl: Option<&eframe::glow::Context>) {
        self.core.save_now();
    }
}
