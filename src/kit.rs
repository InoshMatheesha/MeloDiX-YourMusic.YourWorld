// Shared controls: buttons, switches, sliders, menus, scrolling, track rows and cards.
use crate::gfx::*;
use crate::model::*;
use crate::player::*;
use crate::theme::Theme;
use crate::theme::*;
use egui::*;
use std::collections::HashMap;
use std::hash::Hash;
use std::path::PathBuf;

// Anything that can name a control.
pub trait Named: Hash + std::fmt::Debug {}
impl<T: Hash + std::fmt::Debug> Named for T {}

#[derive(Clone, PartialEq, Debug)]
pub enum Page {
    Home,
    Search,
    Queue,
    Downloads,
    Liked,
    Local,
    Albums,
    Wrapped,
    Settings,
    Radio,
    Playlist(String),
    Album,
    Artist,
}

#[derive(Clone, Copy, PartialEq)]
pub enum Float {
    None,
    Queue,
    Audio,
}

pub enum Dialog {
    NewPlaylist(String, Option<Track>),
    RenamePlaylist(String, String),
    DeletePlaylist(String),
    RenameTrack(Box<Track>, String, String),
    Lyrics(String),
    ClearCache,
    ResetStats,
    DeleteFile(Box<Track>),
}

pub enum File {
    AddTracks(Vec<PathBuf>),
    AddFolder(PathBuf),
    DownloadDir(PathBuf),
    Export(PathBuf),
    Import(PathBuf),
    Banner(PathBuf),
    Back(PathBuf),
    // A banner for the song whose sheet is open.
    SongBanner(PathBuf),
    Lists(Vec<PathBuf>),
}

// What the interface asks for; carried out after the frame is drawn.
pub enum Act {
    Play(Vec<Track>, usize),
    Radio(Track),
    // Tune to a radio station.
    Tune(crate::model::Station),
    Core(Box<dyn FnOnce(&mut Core)>),
    Open(Page),
    OpenAlbum(Album),
    OpenArtist(String, String),
    Back,
    Search(String),
    Mini,
    MiniLyrics(bool),
    Minimize,
    Maximize,
    Close,
    Icon,
    Launch(bool),
    Pick(u8),
    // Close and let the new version take over.
    Restart,
}

pub struct Menu {
    pub id: Id,
    pub at: Rect,
    pub items: Vec<String>,
    pub sel: usize,
}

#[derive(Clone)]
pub struct TrackMenu {
    pub at: Pos2,
    pub t: Track,
    pub sub: bool,
    // Set when opened from the queue or a playlist, so it can be taken out.
    pub from: From,
}

#[derive(Clone, PartialEq)]
pub enum From {
    Other,
    Queue(usize),
    Playlist(String),
    Downloads,
    Local,
}

#[derive(Default, Clone, Copy)]
pub struct Scroll {
    pub pos: f32,
    pub goal: f32,
    pub max: f32,
}

pub struct View {
    pub t: Theme,
    pub from_t: Theme,
    pub blend_at: f64,
    pub acts: Vec<Act>,
    pub page: Page,
    pub scroll: HashMap<String, Scroll>,
    pub query: String,
    pub asked: String,
    pub typed_at: f64,
    pub focus_search: bool,
    pub suggest_open: bool,
    pub suggest_sel: Option<usize>,
    pub chip: usize,
    pub popup: Float,
    pub audio_tab: usize,
    pub drawer: bool,
    pub menu: Option<Menu>,
    pub picked: Option<(Id, usize)>,
    pub track_menu: Option<TrackMenu>,
    pub dialog: Option<Dialog>,
    pub fresh_dialog: bool,
    pub sheet: Option<crate::sheets::Sheet>,
    pub full: bool,
    pub mini: bool,
    pub wrapped_tab: usize,
    pub set_tab: usize,
    pub set_query: String,
    pub local_query: String,
    pub artist_tab: usize,
    pub spec: crate::dsp::Spectrum,
    pub bands: [f32; 96],
    pub wash: [(String, f64); 2],
    pub seek_drag: Option<f32>,
    // The row being carried to another place.
    pub carry: Option<crate::liquid::Carry>,
    pub blobs: crate::liquid::Blobs,
    // The glass highlight of the sidebar, and the song menu that opens like a drop.
    pub lens: std::cell::RefCell<crate::lens::Lens>,
    pub spill: crate::lens::Spill,
    // Reduce motion or performance mode: things change without moving.
    pub calm: bool,
    // Performance mode.
    pub lite: bool,
    // Clock for decoration; it stands still while calm.
    pub flow: f64,
    pub lyric_y: HashMap<String, (f32, f64, f64)>,
    pub devices: Vec<String>,
    pub time: f64,
    pub dt: f32,
    pub isle: crate::updates::Isle,
    pub viz: std::cell::RefCell<crate::viz::Memory>,
    // The full-screen record and the music around it.
    pub disc: crate::disc::Disc,
}

pub enum Btn {
    Primary,
    Soft,
}

impl View {
    pub fn new(t: Theme) -> View {
        View {
            t,
            from_t: t,
            blend_at: -10.0,
            acts: vec![],
            page: Page::Home,
            scroll: HashMap::new(),
            query: String::new(),
            asked: String::new(),
            typed_at: 0.0,
            focus_search: false,
            suggest_open: false,
            suggest_sel: None,
            chip: 0,
            popup: Float::None,
            audio_tab: 0,
            drawer: false,
            menu: None,
            picked: None,
            track_menu: None,
            dialog: None,
            fresh_dialog: false,
            sheet: None,
            full: false,
            mini: false,
            wrapped_tab: 1,
            set_tab: 0,
            set_query: String::new(),
            local_query: String::new(),
            artist_tab: 0,
            spec: crate::dsp::Spectrum::new(),
            bands: [0.0; 96],
            wash: [(String::new(), -10.0), (String::new(), -10.0)],
            seek_drag: None,
            carry: None,
            blobs: Default::default(),
            lens: Default::default(),
            spill: Default::default(),
            calm: false,
            lite: false,
            flow: 0.0,
            lyric_y: HashMap::new(),
            devices: vec![],
            time: 0.0,
            dt: 0.016,
            isle: Default::default(),
            viz: Default::default(),
            disc: Default::default(),
        }
    }

    pub fn core(&mut self, f: impl FnOnce(&mut Core) + 'static) {
        self.acts.push(Act::Core(Box::new(f)));
    }

    // Changes a setting and saves it.
    pub fn set(&mut self, f: impl FnOnce(&mut Settings) + 'static) {
        self.core(move |c| {
            f(&mut c.lib.settings);
            c.touch();
        });
    }

    pub fn ask(&mut self, d: Dialog) {
        self.dialog = Some(d);
        self.fresh_dialog = true;
    }

    // ---------- buttons ----------

    // A round icon button; `bg` is the resting fill.
    pub fn round(&self, ui: &Ui, r: Rect, key: impl Named, name: &str, size: f32, bg: Color32, fg: Color32) -> Response {
        let x = hit(ui, r, key);
        let h = ui.ctx().animate_bool_with_time(x.id.with("h"), x.hovered(), 0.16);
        let k = press(ui, &x);
        let b = Rect::from_center_size(r.center(), r.size() * k);
        let round = b.width().min(b.height()) / 2.0;
        fill(ui.painter(), b, round, bg);
        fill(ui.painter(), b, round, self.t.veil(0.08 * h));
        icon(ui.painter(), name, b.center(), size * k, mix(fg, self.t.on, h * 0.6));
        x
    }

    // Width of a text button with this label.
    pub fn btn_w(&self, ui: &Ui, label: &str, size: f32) -> f32 {
        line(ui.painter(), label, &st(size, 500, self.t.on)).size().x + if size < 15.0 { 28.0 } else { 40.0 }
    }

    pub fn button(&self, ui: &Ui, r: Rect, key: impl Named, label: &str, size: f32, kind: Btn) -> Response {
        let x = hit(ui, r, key);
        let h = ui.ctx().animate_bool_with_time(x.id.with("h"), x.hovered(), 0.16);
        let b = Rect::from_center_size(r.center(), r.size() * press(ui, &x));
        let k = b.height() / 2.0;
        let p = ui.painter();
        let fg = match kind {
            Btn::Primary => {
                shadow(p, b, k, 2.0, 16.0, 0.0, fade(NEON[1], 0.3 + 0.2 * h));
                fill(p, b, k, mix(self.t.primary, Color32::WHITE, 0.1 * h));
                self.t.on_primary
            }
            Btn::Soft => {
                fill(p, b, k, self.t.raised());
                fill(p, b, k, self.t.veil(0.07 * h));
                mix(self.t.on_var, self.t.on, h)
            }
        };
        text(p, b.center(), Align2::CENTER_CENTER, label, st(size, 500, fg));
        x
    }

    // A soft button placed by its right edge; returns the response and its left edge.
    // The key must be unique on the page: buttons that share one share an id and lose their clicks.
    pub fn button_right(&self, ui: &Ui, key: impl Named, right: f32, cy: f32, label: &str, size: f32, kind: Btn) -> (Response, f32) {
        let w = self.btn_w(ui, label, size);
        let r = rr(right - w, cy - 20.0, w, 40.0);
        (self.button(ui, r, key, label, size, kind), r.left())
    }

    // A box that opens a list; answers with the new choice.
    pub fn dropdown(&mut self, ui: &Ui, r: Rect, key: impl Named, items: &[String], sel: usize) -> Option<usize> {
        #[cfg(feature = "tour")]
        crate::audit::seen(&key, r);
        let x = hit(ui, r, key);
        let open = self.menu.as_ref().is_some_and(|m| m.id == x.id);
        let h = ui.ctx().animate_bool_with_time(x.id.with("h"), x.hovered() || open, 0.15);
        let p = ui.painter();
        fill(p, r, 12.0, fade(self.t.highest, self.t.alpha));
        fill(p, r, 12.0, self.t.veil(0.05 * h));
        let label = items.get(sel).map(String::as_str).unwrap_or("");
        let g = lay(p, label, &st(16.625, 500, self.t.on), r.width() - 50.0, 1, None, Align::LEFT);
        p.galley(pos2(r.left() + 14.0, r.center().y - g.size().y / 2.0), g, self.t.on);
        icon(p, if open { "up" } else { "chev" }, pos2(r.right() - 21.0, r.center().y), 18.0, self.t.on_var);
        if x.clicked() {
            // Long lists open at the current choice.
            let top = (sel as f32 * 40.0 - 120.0).max(0.0);
            self.scroll.insert("drop".into(), Scroll { pos: top, goal: top, max: top });
            self.menu = if open { None } else { Some(Menu { id: x.id, at: r, items: items.to_vec(), sel }) };
        }
        match self.picked {
            Some((id, i)) if id == x.id => {
                self.picked = None;
                Some(i)
            }
            _ => None,
        }
    }

    pub fn field(&self, ui: &mut Ui, r: Rect, key: impl Named, s: &mut String, hint: &str, size: f32, w: u16) -> Response {
        self.field_with(ui, r, key, s, hint, size, w, false)
    }

    // `dots` hides what is typed.
    pub fn field_with(&self, ui: &mut Ui, r: Rect, key: impl Named, s: &mut String, hint: &str, size: f32, w: u16, dots: bool) -> Response {
        let id = ui.scope_id().with(key);
        let e = TextEdit::singleline(s)
            .password(dots)
            .id(id)
            .frame(Frame::NONE)
            .margin(Margin::ZERO)
            .font(font(size, w))
            .text_color(self.t.on)
            .hint_text(RichText::new(crate::tongue::say(hint)).font(font(size, w)).color(fade(self.t.on_var, 0.62)))
            .align(Align2::LEFT_CENTER)
            .desired_width(r.width());
        let x = ui.put(r, e);
        edit_menu(&x, s, true, dots);
        x
    }

    // ---------- scrolling ----------

    // Runs `body` with the top of the content; it answers with the content height.
    pub fn scrolled(&mut self, ui: &mut Ui, area: Rect, clip: Rect, key: &str, bar_x: Option<f32>, body: impl FnOnce(&mut View, &mut Ui, f32) -> f32) {
        let s = self.scroll.get(key).copied().unwrap_or_default();
        let mut c = ui.new_child(UiBuilder::new().max_rect(area).id_salt(key));
        c.set_clip_rect(clip.intersect(ui.clip_rect()));
        let h = body(self, &mut c, area.top() - s.pos);
        let mut s = self.scroll.get(key).copied().unwrap_or(s);
        s.max = (h - area.height()).max(0.0);
        if over(ui, clip) && s.max > 0.0 {
            let d = ui.input(|i| if i.modifiers.any() { 0.0 } else { i.smooth_scroll_delta.y });
            if d != 0.0 {
                s.goal = s.pos - d * 1.15;
                s.pos = s.goal;
                self.menu = None;
            }
        }
        if let Some(x) = bar_x
            && s.max > 1.0
        {
            let track = Rect::from_min_max(pos2(x, clip.top() + 20.0), pos2(x + 4.0, clip.bottom() - 24.0));
            let len = (track.height() * area.height() / h).clamp(40.0, track.height());
            let top = track.top() + (track.height() - len) * (s.pos / s.max).clamp(0.0, 1.0);
            let thumb = rr(x, top, 4.0, len);
            let b = ui.interact(thumb.expand2(vec2(6.0, 0.0)), ui.scope_id().with((key, "bar")), Sense::drag());
            if b.dragged() {
                s.pos += b.drag_delta().y / (track.height() - len).max(1.0) * s.max;
                s.goal = s.pos;
            }
            let hot = ui.ctx().animate_bool_with_time(b.id, b.hovered() || b.dragged(), 0.15);
            vgrad(ui.painter(), thumb.expand2(vec2(hot, 0.0)), 2.0 + hot, &[(0.0, fade(NEON[1], 0.72 + 0.28 * hot)), (1.0, fade(NEON[0], 0.6 + 0.4 * hot))]);
        }
        s.goal = s.goal.clamp(0.0, s.max);
        s.pos = s.pos.clamp(0.0, s.max);
        glide(ui, &mut s.pos, s.goal, self.dt);
        self.scroll.insert(key.to_string(), s);
    }

    pub fn to_top(&mut self, key: &str) {
        self.scroll.remove(key);
    }

    // Glides back to the top instead of jumping there.
    pub fn glide_top(&mut self, key: &str) {
        if let Some(s) = self.scroll.get_mut(key) {
            s.goal = 0.0;
        }
    }

    // A sideways row of equal cards. `card` draws one at the given rect.
    pub fn shelf(&mut self, ui: &mut Ui, key: &str, view: Rect, n: usize, w: f32, gap: f32, mut card: impl FnMut(&mut View, &mut Ui, Rect, usize)) {
        let mut s = self.scroll.get(key).copied().unwrap_or_default();
        s.max = (n as f32 * (w + gap) - gap - view.width()).max(0.0);
        if over(ui, view) && view.intersects(ui.clip_rect()) {
            let d = ui.input(|i| if i.modifiers.shift { i.smooth_scroll_delta.x + i.smooth_scroll_delta.y } else { i.smooth_scroll_delta.x });
            if d != 0.0 {
                s.pos = (s.pos - d).clamp(0.0, s.max);
                s.goal = s.pos;
            }
        }
        s.goal = s.goal.clamp(0.0, s.max);
        glide(ui, &mut s.pos, s.goal, self.dt);
        self.scroll.insert(key.into(), s);
        if !view.intersects(ui.clip_rect()) {
            return;
        }
        let mut c = ui.new_child(UiBuilder::new().max_rect(view).id_salt(("shelf", key)));
        // Glows and shadows may pass the top and bottom, not the sides.
        c.set_clip_rect(view.expand2(vec2(0.0, 14.0)).intersect(ui.clip_rect()));
        for i in 0..n {
            let r = rr(view.left() + i as f32 * (w + gap) - s.pos, view.top(), w, view.height());
            if r.right() > view.left() && r.left() < view.right() {
                card(self, &mut c, r, i);
            }
        }
    }

    // The two arrows over a shelf; `right` is the edge they end at.
    pub fn arrows(&mut self, ui: &Ui, key: &str, right: f32, cy: f32, page: f32) {
        let Some(mut s) = self.scroll.get(key).copied() else { return };
        for (dir, name, x) in [(-1.0, "left", right - 54.0), (1.0, "right", right - 16.0)] {
            let dead = if dir < 0.0 { s.goal <= 4.0 } else { s.goal >= s.max - 4.0 };
            let r = Rect::from_center_size(pos2(x, cy), vec2(32.0, 32.0));
            if dead {
                icon(ui.painter(), name, r.center(), 18.0, fade(self.t.on, 0.35));
                continue;
            }
            if self.round(ui, r, (key, name), name, 18.0, self.t.raised(), self.t.on).clicked() {
                s.goal = (s.goal + dir * (page * 0.85).max(200.0)).clamp(0.0, s.max);
                self.scroll.insert(key.into(), s);
            }
        }
    }

    // ---------- music pieces ----------

    pub fn open_track_menu(&mut self, at: Pos2, t: &Track, from: From) {
        self.track_menu = Some(TrackMenu { at, t: t.clone(), sub: false, from });
    }

    // One song in a list.
    pub fn row(&mut self, ui: &mut Ui, core: &Core, r: Rect, num: usize, t: &Track, o: &RowLook) -> Hit {
        let x = ui.interact(r, ui.scope_id().with(("row", num, o.key)), Sense::click_and_drag());
        let now = core.current().is_some_and(|c| c.same(t));
        let hov = ui.rect_contains_pointer(r) && over(ui, r) && !self.carrying();
        let h = ui.ctx().animate_bool_with_time(x.id.with("h"), hov, 0.15);
        let cy = r.center().y;
        if let Some((l, i)) = &o.rail {
            self.row_grab(ui, l, *i, &x, || t.key());
            let up = self.row_lift(l, *i);
            if up > 0.0 {
                shadow(ui.painter(), r, 20.0, 12.0 * up, 30.0, -4.0, black(0.5 * up));
                fill(ui.painter(), r, 20.0, fade(mix(self.t.highest, self.t.primary, 0.1), up));
                stroke(ui.painter(), r, 20.0, 1.0, fade(self.t.primary, 0.4 * up));
            }
            if *i >= l.lock {
                self.grip(ui.painter(), pos2(r.left() + 11.0, cy), 0.6 * h.max(up));
            }
        }
        if now {
            fill(ui.painter(), r, 14.0, fade(self.t.primary, 0.14 + 0.06 * h));
            let side = ui.painter().with_clip_rect(ui.painter().clip_rect().intersect(rr(r.left(), r.top(), 11.0, r.height())));
            stroke(&side, r.with_max_x(r.right() + 4.0), 14.0, 2.0, self.t.primary);
        } else {
            fill(ui.painter(), r, 20.0, self.t.veil(0.045 * h));
        }
        let nx = r.left() + 30.0;
        if o.plain {
            // Plain rows start with the cover.
        } else if now && core.playing {
            self.eq_bars(ui, pos2(nx, cy), 16.0, self.t.primary);
        } else if hov {
            icon(ui.painter(), "play", pos2(nx, cy), 16.0, self.t.on);
        } else {
            text(ui.painter(), pos2(nx, cy), Align2::CENTER_CENTER, &num.to_string(), st(15.0, 500, self.t.outline));
        }
        let lead = if o.plain { 0.0 } else { 58.0 };
        let th = Rect::from_center_size(pos2(r.left() + lead + o.thumb / 2.0, cy), vec2(o.thumb, o.thumb));
        if o.thumb > 0.0 {
            cover(ui.painter(), &t.thumbnail, th, if o.square { 8.0 } else { o.thumb / 2.0 }, &self.t);
            if o.plain && (hov || now) {
                fill(ui.painter(), th, 8.0, black(0.45));
                if now && core.playing {
                    self.eq_bars(ui, th.center(), 18.0, Color32::WHITE);
                } else {
                    icon(ui.painter(), "play", th.center(), 22.0, Color32::WHITE);
                }
            }
        }
        let tx = if o.thumb > 0.0 { th.right() + 16.0 } else { r.left() + lead };
        let dur_right = r.right() - if o.plain { 52.0 } else if o.extra.is_empty() { 70.0 } else { 110.0 };
        let width = (dur_right - 70.0 - tx).max(60.0);
        let on = if now { self.t.primary } else { self.t.on };
        text_dots(ui.painter(), pos2(tx, cy - 21.0), width, &t.title, st(16.625, if now { 700 } else { 500 }, on));
        let mut ax = tx;
        if t.explicit {
            let b = rr(ax, cy + 5.0, 14.0, 14.0);
            fill(ui.painter(), b, 3.5, fade(self.t.on, 0.82));
            text(ui.painter(), b.center(), Align2::CENTER_CENTER, "E", st(9.0, 700, self.t.panel));
            ax += 20.0;
        }
        let ar = text_dots(ui.painter(), pos2(ax, cy + 2.5), width - (ax - tx), &t.artist, st(14.25, 400, self.t.on_var));
        if ui.rect_contains_pointer(ar) && hov && !t.is_local() {
            ui.painter().hline(ar.x_range(), ar.bottom() - 1.0, Stroke::new(1.0, self.t.on_var));
            ui.ctx().set_cursor_icon(CursorIcon::PointingHand);
        }
        if t.duration > 0.0 {
            text(ui.painter(), pos2(dur_right, cy), Align2::RIGHT_CENTER, &clock(t.duration), st(15.0, 400, self.t.outline));
        }
        let liked = core.lib.is_liked(t);
        let mut used = None;
        let spot = |i: f32| Rect::from_center_size(pos2(r.right() - 36.0 - 40.0 * i, cy), vec2(36.0, 36.0));
        let heart = spot(if o.extra.is_empty() { 0.0 } else { 1.0 });
        if (hov || liked) && !o.plain {
            let (name, c) = if liked { ("heart-fill", self.t.primary) } else { ("heart", self.t.on_var) };
            let bg = if hov { self.t.raised() } else { Color32::TRANSPARENT };
            if self.round(ui, heart, ("like", num, o.key), name, 16.0, bg, c).clicked() {
                used = Some(Hit::None);
                let t2 = t.clone();
                self.core(move |c| c.like(&t2));
            }
        }
        if (hov || o.plain) && !o.extra.is_empty() && self.round(ui, if o.plain { spot(0.0).translate(vec2(18.0, 0.0)) } else { spot(0.0) }, ("extra", num, o.key), o.extra, 16.0, self.t.raised(), self.t.on_var).clicked() {
            used = Some(Hit::Extra);
        }
        if let Some(u) = used {
            return u;
        }
        if x.secondary_clicked() {
            let at = ui.ctx().pointer_interact_pos().unwrap_or(r.center());
            self.open_track_menu(at, t, o.from.clone());
        }
        if x.clicked() {
            let at = x.interact_pointer_pos().unwrap_or_default();
            if ar.contains(at) && !t.is_local() {
                self.acts.push(Act::OpenArtist(t.artist.clone(), String::new()));
                return Hit::None;
            }
            return Hit::Play;
        }
        Hit::None
    }

    // Little bars that follow the sound beside the playing song.
    pub fn eq_bars(&self, ui: &Ui, c: Pos2, h: f32, color: Color32) {
        for i in 0..4 {
            let v = self.bands[[3, 12, 26, 44][i]].clamp(0.0, 1.0);
            let k = (0.2 + v * 0.8) * h;
            fill(ui.painter(), rr(c.x - 9.0 + i as f32 * 5.0, c.y + h / 2.0 - k, 3.0, k), 1.5, color);
        }
    }

    // Cover, title and one line below; answers (opened, play pressed).
    pub fn card(&mut self, ui: &mut Ui, r: Rect, key: impl Named, arts: &[String], title: &str, sub: &str, rows: usize) -> (Response, bool) {
        let side = r.width();
        let art = Rect::from_min_size(r.min, vec2(side, side));
        let x = hit(ui, r, (&key, "card"));
        let h = ui.ctx().animate_bool_with_time(x.id.with("h"), ui.rect_contains_pointer(r) && over(ui, r), 0.2);
        let p = ui.painter();
        if h > 0.0 {
            shadow(p, art, 14.0, 10.0, 26.0, -6.0, black(0.4 * h));
        }
        if arts.len() >= 4 {
            let s = (side - 6.0) / 2.0;
            for (i, a) in arts.iter().take(4).enumerate() {
                let q = rr(art.left() + 2.0 + (i % 2) as f32 * (s + 2.0), art.top() + 2.0 + (i / 2) as f32 * (s + 2.0), s, s);
                cover(p, a, q, 5.0, &self.t);
            }
        } else {
            cover(p, arts.first().map(String::as_str).unwrap_or(""), art, 14.0, &self.t);
        }
        fill(p, art, 14.0, black(0.18 * h));
        let mut play = false;
        if h > 0.02 {
            let b = Rect::from_center_size(art.right_bottom() - vec2(30.0, 30.0 - 8.0 * (1.0 - h)), vec2(44.0, 44.0));
            let y = hit(ui, b, (&key, "go"));
            let p = ui.painter();
            shadow(p, b, 22.0, 4.0, 16.0, 0.0, black(0.45 * h));
            fill(p, b, 22.0, fade(mix(self.t.primary, Color32::WHITE, if y.hovered() { 0.15 } else { 0.0 }), h));
            icon(p, "play", b.center() + vec2(1.0, 0.0), 20.0, fade(self.t.on_primary, h));
            play = y.clicked();
        }
        let p = ui.painter();
        let ty = art.bottom() + 9.0;
        let mut sy = ty + 20.0;
        if rows > 1 {
            let g = lay(p, title, &st(15.0, 600, self.t.on), side, rows, None, Align::LEFT);
            sy = ty + g.size().y + 1.0;
            p.galley(pos2(r.left(), ty), g, self.t.on);
        } else {
            text_fade(p, pos2(r.left(), ty), side, 28.0, title, st(15.0, 600, self.t.on));
        }
        if rows > 1 {
            let g = lay(p, sub, &st(13.0, 400, self.t.on_var), side, 2, None, Align::LEFT);
            p.galley(pos2(r.left(), sy + 1.0), g, self.t.on_var);
        } else {
            text_fade(p, pos2(r.left(), sy), side, 28.0, sub, st(13.0, 400, self.t.on_var));
        }
        (x, play)
    }

    // Big empty-page message.
    pub fn empty(&self, ui: &Ui, r: Rect, name: &str, title: &str, sub: &str) {
        let p = ui.painter();
        let c = pos2(r.center().x, r.top() + 150.0);
        p.circle_filled(c, 44.0, self.t.veil(0.04));
        icon(p, name, c, 36.0, fade(self.t.on_var, 0.75));
        text(p, c + vec2(0.0, 74.0), Align2::CENTER_CENTER, title, st(19.0, 600, self.t.on));
        text(p, c + vec2(0.0, 102.0), Align2::CENTER_CENTER, sub, st(14.25, 400, self.t.on_var));
    }

    pub fn spinner(&self, ui: &Ui, c: Pos2, rad: f32, color: Color32) {
        let t = self.time as f32;
        let span = 1.2 + (t * 2.0).sin() * 0.9 + 1.1;
        let pts = (0..=36).map(|i| c + Vec2::angled(t * 5.0 + span * i as f32 / 36.0) * rad).collect::<Vec<_>>();
        ui.painter().add(epaint::PathShape::line(pts, Stroke::new((rad / 6.0).max(2.0), color)));
        ui.ctx().request_repaint();
    }
}

#[derive(Clone)]
pub struct RowLook<'a> {
    pub key: u64,
    pub thumb: f32,
    pub square: bool,
    pub from: From,
    // Icon of a second button, empty for none.
    pub extra: &'static str,
    // No number; the cover comes first.
    pub plain: bool,
    // The list this row can be moved in, and its place there.
    pub rail: Option<(crate::liquid::Rail<'a>, usize)>,
}

#[derive(PartialEq, Clone, Copy)]
pub enum Hit {
    None,
    Play,
    Extra,
}

impl RowLook<'_> {
    pub fn new(key: u64, from: From) -> Self {
        RowLook { key, thumb: 44.0, square: false, from, extra: "", plain: false, rail: None }
    }
}

pub fn hit(ui: &Ui, r: Rect, key: impl Named) -> Response {
    ui.interact(r, ui.scope_id().with(key), Sense::click()).on_hover_cursor(CursorIcon::PointingHand)
}

// Shrinks a little while held down.
pub fn press(ui: &Ui, x: &Response) -> f32 {
    1.0 - 0.06 * ui.ctx().animate_bool_with_time(x.id.with("p"), x.is_pointer_button_down_on(), 0.09)
}

// True when the pointer is here and nothing floats above.
pub fn over(ui: &Ui, r: Rect) -> bool {
    ui.ctx().pointer_hover_pos().is_some_and(|q| r.contains(q) && ui.ctx().layer_id_at(q).is_none_or(|l| l == ui.layer_id()))
}

pub fn glide(ui: &Ui, pos: &mut f32, goal: f32, dt: f32) {
    let d = goal - *pos;
    if d.abs() < 0.4 {
        *pos = goal;
    } else {
        *pos += d * (1.0 - (-dt * 13.0).exp());
        ui.ctx().request_repaint();
    }
}

// A floating layer above the page; clicks on it do not fall through.
pub fn layer<R>(ctx: &Context, name: &str, order: Order, r: Rect, body: impl FnOnce(&mut Ui) -> R) -> R {
    Area::new(Id::unique(name))
        .order(order)
        .fixed_pos(r.min)
        .constrain(false)
        .fade_in(false)
        .show(ctx, |ui| {
            ui.allocate_exact_size(r.size(), Sense::click_and_drag());
            ui.set_clip_rect(ctx.content_rect());
            body(ui)
        })
        .inner
}

// Cut, copy, paste and select all on a right click, like any other text box.
// `hidden` is a password field: nothing can be copied out of it.
pub fn edit_menu(x: &Response, s: &mut String, single: bool, hidden: bool) {
    let ctx = x.ctx.clone();
    let id = x.id;
    x.context_menu(|ui| {
        let mut state = text_edit::TextEditState::load(&ctx, id).unwrap_or_default();
        let n = s.chars().count();
        let (c0, c1) = state.cursor.char_range().map_or((n, n), |r| {
            let r = r.as_sorted_char_range();
            (usize::from(r.start).min(n), usize::from(r.end).min(n))
        });
        let byte = |c: usize| s.char_indices().nth(c).map_or(s.len(), |(b, _)| b);
        let (a, b) = (byte(c0), byte(c1));
        let some = a < b && !hidden;
        let mut put = None;
        if ui.add_enabled(some, Button::new("Cut")).clicked() {
            ctx.copy_text(s[a..b].to_string());
            s.replace_range(a..b, "");
            put = Some(c0);
            ui.close();
        }
        if ui.add_enabled(some, Button::new("Copy")).clicked() {
            ctx.copy_text(s[a..b].to_string());
            ui.close();
        }
        if ui.button("Paste").clicked() {
            if let Some(t) = arboard::Clipboard::new().ok().and_then(|mut c| c.get_text().ok()) {
                let t = if single { t.trim_matches(['\r', '\n']).replace("\r\n", " ").replace(['\r', '\n'], " ") } else { t.replace("\r\n", "\n") };
                s.replace_range(a..b, &t);
                put = Some(c0 + t.chars().count());
            }
            ui.close();
        }
        ui.separator();
        if ui.add_enabled(!s.is_empty(), Button::new("Select all")).clicked() {
            state.cursor.set_char_range(Some(text::CCursorRange::two(text::CCursor::new(0), text::CCursor::new(s.chars().count()))));
            state.clone().store(&ctx, id);
            ctx.memory_mut(|m| m.request_focus(id));
            ui.close();
        }
        if let Some(c) = put {
            state.cursor.set_char_range(Some(text::CCursorRange::one(text::CCursor::new(c))));
            state.store(&ctx, id);
            ctx.memory_mut(|m| m.request_focus(id));
        }
    });
}
