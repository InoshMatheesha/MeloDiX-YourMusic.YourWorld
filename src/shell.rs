// The window around the pages: backdrop, titlebar, search, sidebar, song panel and play bar.
use crate::gfx::*;
use crate::glass;
use crate::kit::*;
use crate::liquid::*;
use crate::media;
use crate::player::*;
use crate::theme::*;
use egui::*;
use std::f32::consts::{FRAC_PI_2, TAU};

pub const TOP: f32 = 98.5;

#[derive(Clone, Copy)]
pub struct Lay {
    pub w: f32,
    pub h: f32,
    pub side: Rect,
    pub main: Rect,
    pub right: Option<Rect>,
    pub bar: Rect,
    // 0 for the floating play bar, 1 for the one along the whole edge.
    pub wide: f32,
}

impl View {
    pub fn lay(&self, ctx: &Context, core: &Core) -> Lay {
        let s = &core.lib.settings;
        let full = ctx.content_rect();
        let (w, h) = (full.width(), full.height());
        let k = ctx.animate_bool_with_time(Id::unique("side-w"), !s.sidebar_collapsed, 0.28);
        let side_w = egui::lerp(80.0..=232.0, k);
        // The visualizer needs its strip above the bar; without it the panels grow.
        let room = ctx.animate_bool_with_time(Id::unique("viz-room"), s.viz_on && !s.perf, 0.25);
        let wide = smooth(ctx.animate_bool_with_time(Id::unique("bar-wide"), s.bar == "full", 0.35));
        let bottom = h - 118.0 + 10.0 * wide - room * 76.0;
        let side = Rect::from_min_max(pos2(12.0, TOP), pos2(12.0 + side_w, bottom));
        let r = ctx.animate_bool_with_time(Id::unique("right-on"), s.right_panel && w > 1080.0, 0.28);
        let rw = s.right_width.clamp(300.0, (w * 0.45).max(300.0));
        let main_right = w - 12.0 - r * (rw + 12.0);
        let main = Rect::from_min_max(pos2(side.right() + 12.0, TOP), pos2(main_right, bottom));
        let right = (r > 0.01).then(|| rr(main_right + 12.0, TOP, rw, bottom - TOP));
        Lay { w, h, side, main, right, bar: rr(12.0 * (1.0 - wide), h - 106.0 + 10.0 * wide, w - 24.0 * (1.0 - wide), 96.0), wide }
    }

    // ---------- backdrop ----------

    pub fn backdrop(&mut self, ui: &Ui, core: &Core, l: &Lay) {
        let p = ui.painter();
        let full = rr(0.0, 0.0, l.w, l.h);
        p.rect_filled(full, 0.0, self.t.bg);
        for (at, size, col) in self.tints() {
            radial(p, full, 0.0, at, size, 1.0, col);
        }
        let url = core.current().map(|t| t.thumbnail.clone()).unwrap_or_default();
        if url != self.wash[1].0 && (url.is_empty() || pic(p.ctx(), &url, Look::Wash).is_some()) {
            self.wash[0] = std::mem::replace(&mut self.wash[1], (url, self.time));
        }
        let k = ((self.time - self.wash[1].1) / 0.9).clamp(0.0, 1.0) as f32;
        if k < 1.0 {
            ui.ctx().request_repaint();
        }
        let s = &core.lib.settings;
        let op = wash_strength(s);
        let rect = Self::wash_rect(l);
        for (i, a) in [(0, 1.0 - k), (1, k)] {
            if a > 0.0
                && let Some((id, _, _)) = pic(p.ctx(), &self.wash[i].0, Look::Wash)
            {
                // The old one stays until the new one covers it.
                let a = if i == 0 && !self.wash[1].0.is_empty() { 1.0 } else { a };
                tex(p, id, rect, 0.0, Rect::from_min_max(pos2(0.0, 0.0), pos2(1.0, 1.0)), white(op * a));
            }
        }
        if s.bg_media.is_empty() {
            media::clear("back");
        } else if let Some((id, size)) = media::show(ui.ctx(), "back", &s.bg_media, s.bg_blur) {
            let (r, uv) = media::place(full, size, "zoom");
            tex(p, id, r, 0.0, uv, white(s.bg_opacity / 100.0));
        }
    }

    // Faint blue light in two corners of the window.
    fn tints(&self) -> [(Vec2, Vec2, Color32); 2] {
        [(vec2(0.1, 0.0), vec2(0.7, 0.7), fade(NEON[2], 0.035)), (vec2(0.95, 1.0), vec2(0.6, 0.6), fade(NEON[0], 0.05))]
    }

    fn wash_rect(l: &Lay) -> Rect {
        Rect::from_center_size(pos2(l.w / 2.0, l.h / 2.0), Vec2::splat(1.3 * l.w.max(l.h)))
    }

    // Repaints the backdrop outside rounded corners that content has run over.
    pub fn corners(&self, ui: &Ui, core: &Core, l: &Lay, r: Rect, round: f32) {
        let p = ui.painter().with_clip_rect(r);
        let wash = pic(p.ctx(), &self.wash[1].0, Look::Wash);
        let s = &core.lib.settings;
        let op = wash_strength(s);
        let back = if s.bg_media.is_empty() { None } else { media::show(p.ctx(), "back", &s.bg_media, s.bg_blur) };
        let w = Self::wash_rect(l);
        for (c, corner, start) in [
            (r.left_top() + vec2(round, round), r.left_top(), FRAC_PI_2 * 2.0),
            (r.right_top() + vec2(-round, round), r.right_top(), FRAC_PI_2 * 3.0),
            (r.right_bottom() + vec2(-round, -round), r.right_bottom(), 0.0),
            (r.left_bottom() + vec2(round, -round), r.left_bottom(), FRAC_PI_2),
        ] {
            let draw = |id: TextureId, uv: &dyn Fn(Pos2) -> Pos2, col: Color32| {
                let mut m = Mesh::with_texture(id);
                let n = 16;
                m.vertices.push(epaint::Vertex { pos: corner, uv: uv(corner), color: col });
                for i in 0..=n {
                    let q = c + Vec2::angled(start + FRAC_PI_2 * i as f32 / n as f32) * round;
                    m.vertices.push(epaint::Vertex { pos: q, uv: uv(q), color: col });
                }
                for i in 1..=n {
                    m.add_triangle(0, i, i + 1);
                }
                p.add(m);
            };
            draw(TextureId::default(), &|_| epaint::WHITE_UV, self.t.bg);
            for (at, size, col) in self.tints() {
                draw(radial_id(p.ctx(), at, size, 1.0, col), &|q| pos2(q.x / l.w, q.y / l.h), Color32::WHITE);
            }
            if let Some((id, _, _)) = wash {
                draw(id, &|q| pos2((q.x - w.left()) / w.width(), (q.y - w.top()) / w.height()), white(op));
            }
            if let Some((id, size)) = back {
                let full = rr(0.0, 0.0, l.w, l.h);
                let uv = media::place(full, size, "zoom").1;
                draw(id, &|q| uv.min + vec2(q.x / l.w * uv.width(), q.y / l.h * uv.height()), white(s.bg_opacity / 100.0));
            }
        }
    }

    // ---------- titlebar ----------

    pub fn titlebar(&mut self, ui: &mut Ui, l: &Lay) {
        let bar = rr(0.0, 0.0, l.w, 35.2);
        let x = ui.interact(bar, ui.scope_id().with("drag"), Sense::click_and_drag());
        if x.drag_started_by(PointerButton::Primary) {
            ui.ctx().send_viewport_cmd(ViewportCommand::StartDrag);
        }
        if x.double_clicked() {
            self.acts.push(Act::Maximize);
        }
        let c = l.w / 2.0;
        let g = line(ui.painter(), "Melodix", &st(16.625, 650, self.t.on).gap(0.4));
        let left = c - (33.0 + g.size().x) / 2.0;
        let beat = (self.flow * 1.4).sin() as f32 * 0.5 + 0.5;
        shadow_solid(ui.painter(), rr(left + 4.0, 13.0, 16.0, 9.0), 4.0, 0.0, 5.0 + 4.0 * beat, -1.0, fade(mix(NEON[1], NEON[2], beat), 0.3 + 0.1 * beat));
        mark(ui.painter(), rr(left, 5.6, 24.0, 24.0), (self.flow * 0.12) as f32);
        text(ui.painter(), pos2(left + 33.0, 17.6), Align2::LEFT_CENTER, "Melodix", st(16.625, 700, fade(self.t.on, 0.92)).gap(0.4));
        let b = |x: f32| rr(l.w - x, 3.6, 42.0, 28.0);
        let none = Color32::TRANSPARENT;
        for (x, name, act, tip) in [(208.0, "mini", Act::Mini, "Mini player"), (158.0, "min", Act::Minimize, "Minimize"), (108.0, "max", Act::Maximize, "Maximize")] {
            if self.round(ui, b(x), ("win", name), name, 14.0, none, self.t.on_var).on_hover_text(crate::tongue::say(tip)).clicked() {
                self.acts.push(act);
            }
        }
        let x = hit(ui, b(58.0), "win-close");
        let h = ui.ctx().animate_bool_with_time(x.id.with("h"), x.hovered(), 0.15);
        fill(ui.painter(), b(58.0), 14.0, fade(Color32::from_rgb(232, 60, 54), h));
        icon(ui.painter(), "close", b(58.0).center(), 14.0, mix(self.t.on_var, Color32::WHITE, h));
        if x.clicked() {
            self.acts.push(Act::Close);
        }
    }

    // ---------- search ----------

    pub fn search_bar(&mut self, ui: &mut Ui, core: &Core, l: &Lay) {
        let id = ui.scope_id().with("search-in");
        let focused = ui.memory(|m| m.has_focus(id));
        let scrolled = self.page == Page::Home && self.scroll.get("home").is_some_and(|s| s.pos > 60.0);
        let small = ui.ctx().animate_bool_with_time(Id::unique("search-small"), scrolled && !focused && !self.focus_search && self.query.is_empty(), 0.3);
        let k = ease(small);
        let f = ui.ctx().animate_bool_with_time(Id::unique("search-f"), focused, 0.18);
        let wide = 541f32.min(l.w - 260.0);
        let (w, h) = (egui::lerp(wide..=168.0, k) + 13.0 * f, egui::lerp(52.0..=35.0, k) + 2.0 * f);
        let cx = match core.lib.settings.search_pos.as_str() {
            "left" => l.main.left() + w / 2.0,
            "right" => l.w - 12.0 - w / 2.0,
            _ => l.w / 2.0,
        };
        let r = Rect::from_center_size(pos2(cx, 67.0), vec2(w, h));
        let half = h / 2.0;
        let p = ui.painter().clone();
        shadow(&p, r, half, 4.0, 18.0, -4.0, black(0.28));
        glass::panel(&p, r, half, fade(self.t.high, if focused { 0.95 } else { 0.72 }), 14.0);
        stroke(&p, r, half, 1.0 + 0.6 * f, mix(fade(self.t.on, 0.1), fade(self.t.primary, 0.9), f));
        rim(&p, r, half, self.t.veil(0.1));
        icon(&p, "search", pos2(r.left() + 22.0, r.center().y), 20.0, self.t.on_var);
        let tx = r.left() + egui::lerp(55.0..=54.0, k);
        let mut want_focus = std::mem::take(&mut self.focus_search);
        if small > 0.02 {
            text(&p, pos2(tx, r.center().y), Align2::LEFT_CENTER, "Search", st(18.0, 400, fade(self.t.on_var, 0.62 * k)));
            if hit(ui, r, "search-open").clicked() {
                want_focus = true;
            }
        }
        if small < 0.5 {
            let hint = if small > 0.02 { "" } else { "Search tracks, artists, or albums..." };
            let box_r = Rect::from_min_max(pos2(tx, r.top() + 4.0), pos2(r.right() - 80.0, r.bottom() - 4.0));
            let mut q = std::mem::take(&mut self.query);
            let x = self.field(ui, box_r, "search-in", &mut q, hint, 18.0, 500);
            self.query = q;
            if x.changed() {
                self.typed_at = self.time;
                self.suggest_open = true;
                self.suggest_sel = None;
            }
            if x.gained_focus() {
                self.suggest_open = true;
            }
            if want_focus {
                x.request_focus();
            }
            want_focus = false;
            self.search_keys(ui, core, &x);
            if self.query.is_empty() && !focused {
                let wk = line(&p, "Ctrl", &st(11.875, 600, self.t.on_var)).size().x + 12.0;
                for (kx, kw, s) in [(r.right() - 16.0 - 20.0 - 3.0 - wk, wk, "Ctrl"), (r.right() - 36.0, 20.0, "K")] {
                    let b = rr(kx, r.center().y - 9.85, kw, 19.7);
                    fill(&p, b, 6.0, fade(self.t.on, 0.1));
                    stroke(&p, b, 6.0, 1.0, fade(self.t.on, 0.12));
                    text(&p, b.center(), Align2::CENTER_CENTER, s, st(11.875, 600, self.t.on_var));
                }
            } else if !self.query.is_empty() {
                let b = Rect::from_center_size(pos2(r.right() - 25.0, r.center().y), vec2(32.0, 32.0));
                if self.round(ui, b, "search-x", "close", 16.0, fade(self.t.on, 0.08), self.t.on_var).clicked() {
                    self.query.clear();
                    x.request_focus();
                }
            }
        }
        // The small pill has no field yet, so it opens first and gets the cursor after.
        if want_focus {
            self.focus_search = true;
            ui.ctx().request_repaint();
        }
        if crate::sync::available() && self.page == Page::Home {
            let x = if core.lib.settings.search_pos == "right" { r.left() - 32.0 } else { r.right() + 32.0 };
            self.account_circle(ui, core, pos2(x, 67.0), 1.0 - k);
        }
        // Ask for suggestions once typing pauses.
        if self.suggest_open && self.asked != self.query && self.time - self.typed_at > 0.18 {
            self.asked = self.query.clone();
            let q = self.query.clone();
            self.core(move |c| c.suggest(&q));
        } else if self.suggest_open && self.asked != self.query {
            ui.ctx().request_repaint();
        }
        if focused && self.suggest_open {
            self.suggestions(ui, core, r, id);
        }
    }

    fn hints(&self, core: &Core) -> Vec<String> {
        if self.query.trim().is_empty() { core.lib.searches.iter().take(8).cloned().collect() } else { core.suggests.iter().take(8).cloned().collect() }
    }

    fn search_keys(&mut self, ui: &Ui, core: &Core, x: &Response) {
        let list = self.hints(core);
        if x.has_focus() {
            let (down, up, esc) = ui.input(|i| (i.key_pressed(Key::ArrowDown), i.key_pressed(Key::ArrowUp), i.key_pressed(Key::Escape)));
            let n = list.len();
            if n > 0 && down {
                self.suggest_sel = Some(self.suggest_sel.map(|s| (s + 1) % n).unwrap_or(0));
            }
            if n > 0 && up {
                self.suggest_sel = Some(self.suggest_sel.map(|s| (s + n - 1) % n).unwrap_or(n - 1));
            }
            if esc {
                x.surrender_focus();
            }
        }
        if x.lost_focus() && ui.input(|i| i.key_pressed(Key::Enter)) {
            let q = self.suggest_sel.and_then(|s| list.get(s).cloned()).unwrap_or_else(|| self.query.clone());
            self.go_search(q);
        }
    }

    pub fn go_search(&mut self, q: String) {
        if q.trim().is_empty() {
            return;
        }
        self.query = q.clone();
        self.asked = q.clone();
        self.suggest_open = false;
        self.suggest_sel = None;
        self.acts.push(Act::Search(q));
    }

    fn suggestions(&mut self, ui: &Ui, core: &Core, at: Rect, field: Id) {
        let list = self.hints(core);
        if list.is_empty() {
            return;
        }
        let recent = self.query.trim().is_empty();
        let head = if recent { 34.0 } else { 0.0 };
        let r = rr(at.left(), at.bottom() + 8.0, at.width(), list.len() as f32 * 42.0 + 16.0 + head);
        let pressed = layer(ui.ctx(), "suggest", Order::Foreground, r, |ui| {
            let p = ui.painter().clone();
            self.float(&p, r, 24.0);
            if recent {
                text(&p, pos2(r.left() + 22.0, r.top() + 26.0), Align2::LEFT_CENTER, "Recent searches", st(13.0, 600, self.t.on_var));
            }
            for (i, s) in list.iter().enumerate() {
                let b = rr(r.left() + 8.0, r.top() + 8.0 + head + i as f32 * 42.0, r.width() - 16.0, 42.0);
                let x = hit(ui, b, ("sug", i));
                if x.hovered() || self.suggest_sel == Some(i) {
                    fill(&p, b, 16.0, self.t.veil(0.07));
                }
                icon(&p, if recent { "clock" } else { "search" }, pos2(b.left() + 22.0, b.center().y), 17.0, self.t.on_var);
                text_dots(&p, pos2(b.left() + 46.0, b.center().y - 10.0), b.width() - 70.0, s, st(15.4, 500, self.t.on));
                if x.clicked() || x.is_pointer_button_down_on() {
                    return Some(s.clone());
                }
            }
            None
        });
        if let Some(s) = pressed {
            ui.memory_mut(|m| m.surrender_focus(field));
            self.go_search(s);
        }
    }

    // Panel used by everything that floats.
    pub fn float(&self, p: &Painter, r: Rect, round: f32) {
        shadow(p, r, round, 24.0, 60.0, 0.0, black(0.38));
        shadow(p, r, round, 4.0, 14.0, 0.0, black(0.2));
        glass::panel(p, r, round, fade(self.t.container, 0.82), 26.0);
        stroke(p, r, round, 1.0, self.t.veil(0.07));
    }

    // ---------- sidebar ----------

    pub fn sidebar(&mut self, ui: &mut Ui, core: &Core, l: &Lay) {
        let r = l.side;
        let p = ui.painter().clone();
        let s = &core.lib.settings;
        match s.sb_surface.as_str() {
            "solid" => fill(&p, r, 34.0, self.t.panel),
            "clear" => {}
            _ => glass::panel(&p, r, 34.0, fade(self.t.panel, 0.52), 26.0),
        }
        stroke(&p, r, 34.0, 1.0, fade(self.t.on, 0.09));
        let open = !s.sidebar_collapsed;
        let k = ((r.width() - 80.0) / 152.0).clamp(0.0, 1.0);
        let tog = if open { rr(r.right() - 50.0, TOP + 12.0, 34.0, 34.0) } else { rr(r.left() + 23.0, TOP + 12.0, 34.0, 34.0) };
        if self.round(ui, tog, "rail", if open { "rail" } else { "rail-shut" }, 18.0, Color32::TRANSPARENT, self.t.on_var).on_hover_text(crate::tongue::say(if open { "Collapse" } else { "Expand" })).clicked() {
            self.set(|s| s.sidebar_collapsed ^= true);
        }
        let left = r.left();
        // Home is the app logo.
        let home = rr(left + 15.0, TOP + 66.0, 50.0, 50.0);
        let x = hit(ui, if open { home.union(rr(left + 12.0, home.top(), r.width() - 24.0, 50.0)) } else { home }, "nav-home");
        let glow = if self.page == Page::Home { 0.6 } else { 0.3 };
        shadow(&p, home, 14.0, 0.0, 14.0, 0.0, fade(NEON[1], glow));
        logo(&p, &s.app_icon, Rect::from_center_size(home.center(), home.size() * press(ui, &x)), 14.0);
        if k > 0.3 {
            text(&p, pos2(home.right() + 14.0, home.center().y), Align2::LEFT_CENTER, "Home", st(15.4, 600, fade(self.t.on, k)));
        }
        if x.on_hover_text(crate::tongue::say("Home")).clicked() {
            // Already home: the logo takes you back to the top.
            if self.page == Page::Home {
                self.glide_top("home");
            } else {
                self.acts.push(Act::Open(Page::Home));
            }
        }

        let mut items = vec![(Page::Radio, "radio", "Radio"), (Page::Queue, "queue", "Queue"), (Page::Downloads, "download", "Downloads"), (Page::Liked, "heart", "Liked")];
        if s.show_local {
            items.push((Page::Local, "folder", "Library"));
        }
        items.push((Page::Albums, "disc", "Albums"));
        items.push((Page::Wrapped, "sparkle", "Wrapped"));
        // Short windows pack the list tighter.
        let step = ((r.height() - 286.0) / items.len() as f32).clamp(40.0, 54.0);
        let first = TOP + 156.0;
        let y = first + items.len() as f32 * step + 0.5;
        let b = if open { rr(left + 12.0, y + 5.0, r.width() - 24.0, 46.0) } else { rr(left + 14.0, y + 3.0, 52.0, 52.0) };
        // One drop of water runs along the whole rail.
        let wide = k > 0.5;
        let glassy = self.glassy();
        // At rest the glass is 4 bigger than its spot.
        let round = if glassy { 51.0 } else { 48.0 };
        let spot = |y: f32| if wide { rr(left + 12.0, y, r.width() - 24.0, 46.0) } else { Rect::from_center_size(pos2(left + 40.0, y + 24.0), Vec2::splat(round)) };
        let last = r.bottom() - 74.0;
        let at = match &self.page {
            Page::Settings => Some((90, spot(last))),
            Page::Playlist(_) => Some((91, if glassy && !open { Rect::from_center_size(b.center(), Vec2::splat(round)) } else { b })),
            p => items.iter().position(|i| i.0 == *p).map(|i| (i, spot(first + i as f32 * step))),
        };
        // Lifted, the lens is a circle, or a slightly bigger pill in the wide sidebar.
        let big = if wide { vec2(r.width() - 12.0, 56.0) } else { Vec2::splat(63.0) };
        let drop = if glassy {
            let mut spots: Vec<(usize, Page, Rect)> = items.iter().enumerate().map(|(i, (g, ..))| (i, g.clone(), spot(first + i as f32 * step))).collect();
            spots.push((90, Page::Settings, spot(last)));
            let (at, hand) = self.rail_hand(ui, &spots, at);
            self.lens_under(ui, at, hand, big)
        } else {
            self.water(ui, "rail", at, spot(first).union(spot(last)), Water::Tint)
        };
        for (i, (page, ic, name)) in items.iter().enumerate() {
            self.nav(ui, core, page.clone(), ic, name, pos2(left, first + i as f32 * step), r.width(), k, drop);
        }
        fill(&p, rr(r.left() + 24.0, y - 8.0, r.width() - 48.0, 1.0), 0.0, self.t.veil(0.06));
        let x = hit(ui, b, "nav-pl");
        let wet = drop.over(b);
        let h = ui.ctx().animate_bool_with_time(x.id.with("h"), x.hovered() || self.drawer, 0.15);
        fill(&p, b, b.height() / 2.0, if open { Color32::TRANSPARENT } else { fade(self.t.raised(), 1.0 - wet) });
        fill(&p, b, b.height() / 2.0, self.t.veil(0.08 * h * (1.0 - wet)));
        icon(&p, "playlists", pos2(left + 40.0, b.center().y), 24.0 * (1.0 + drop.grow * wet), mix(mix(self.t.on_var, self.t.on, h), drop.ink, wet));
        if k > 0.3 {
            text(&p, pos2(left + 66.0, b.center().y), Align2::LEFT_CENTER, "Playlists", st(15.4, 500, fade(self.t.on_var, k)));
        }
        if x.on_hover_text(crate::tongue::say("Playlists")).clicked() {
            self.drawer ^= true;
        }
        self.nav(ui, core, Page::Settings, "gear", "Settings", pos2(left, last), r.width(), k, drop);
        if glassy {
            self.lens_over(&p, big);
            // On top of the glass, which would bend the number.
            let n = core.lib.queue.len();
            if n > 0 && let Some(i) = items.iter().position(|i| i.0 == Page::Queue) {
                let y = first + i as f32 * step;
                let c = if wide { pos2(r.right() - 36.0, y + 23.0) } else { self.lens_shoulder(pos2(left + 40.0, y + 24.0), vec2(11.0, -14.5), big) };
                self.badge(&p, c, n, 10.6875);
            }
        }
    }

    // Pressing an item lifts the lens, and it can be carried along the sidebar to another page.
    fn rail_hand(&mut self, ui: &Ui, spots: &[(usize, Page, Rect)], at: Option<(usize, Rect)>) -> (Option<(usize, Rect)>, Option<Pos2>) {
        let Some(lane) = spots.iter().map(|s| s.2).reduce(|a, b| a.union(b)) else { return (at, None) };
        let x = ui.interact(lane, ui.scope_id().with("rail-hand"), Sense::drag());
        let mut l = self.lens.borrow_mut();
        let from = ui.input(|i| i.pointer.press_origin());
        let on = |q: Pos2| spots.iter().min_by(|a, b| (a.2.center().y - q.y).abs().total_cmp(&(b.2.center().y - q.y).abs()));
        if x.drag_started_by(PointerButton::Primary) {
            l.held = from.is_some_and(|q| spots.iter().any(|s| s.2.contains(q)));
            l.carried = false;
        }
        let q = x.interact_pointer_pos();
        if l.held && x.drag_stopped() {
            l.held = false;
            if l.carried
                && let Some(s) = q.and_then(on)
            {
                if s.1 != self.page {
                    self.acts.push(Act::Open(s.1.clone()));
                }
                return (Some((s.0, s.2)), None);
            }
        }
        if l.held && !x.dragged() {
            l.held = false;
        }
        let Some((q, s)) = q.filter(|_| l.held).and_then(|q| Some((q, on(q)?))) else { return (at, None) };
        l.carried |= from.is_some_and(|f| (f.y - q.y).abs() > 6.0);
        // Reduced motion only follows clicks.
        if self.calm {
            return (at, None);
        }
        let hand = l.carried.then(|| pos2(lane.center().x, q.y.clamp(lane.top() + 24.0, lane.bottom() - 24.0)));
        (Some((s.0, s.2)), hand)
    }

    fn nav(&mut self, ui: &Ui, core: &Core, page: Page, ic: &str, name: &str, at: Pos2, w: f32, k: f32, drop: Drop) {
        let on = self.page == page;
        let wide = k > 0.5;
        let r = if wide { rr(at.x + 12.0, at.y, w - 24.0, 46.0) } else { rr(at.x + 16.0, at.y, 48.0, 48.0) };
        let x = hit(ui, r, ("nav", name));
        let p = ui.painter();
        let a = drop.over(r);
        let h = ui.ctx().animate_bool_with_time(x.id.with("h"), x.hovered(), 0.15);
        let half = r.height() / 2.0;
        fill(p, r, half, self.t.veil(0.08 * h * (1.0 - a)));
        let c = mix(mix(self.t.on_var, self.t.on, h), drop.ink, a);
        icon(p, ic, pos2(at.x + 40.0, r.center().y), 24.0 * press(ui, &x) * (1.0 + drop.grow * a), c);
        if k > 0.3 {
            text(p, pos2(at.x + 66.0, r.center().y), Align2::LEFT_CENTER, name, st(15.4, if on { 600 } else { 500 }, fade(c, k)));
        }
        let n = core.lib.queue.len();
        if page == Page::Queue && n > 0 && !on && !self.glassy() {
            self.badge(p, if wide { pos2(r.right() - 24.0, r.center().y) } else { pos2(at.x + 51.0, at.y + 9.5) }, n, 10.6875);
        }
        if x.on_hover_text(crate::tongue::say(name)).clicked() {
            self.acts.push(Act::Open(page));
        }
    }

    pub fn badge(&self, p: &Painter, c: Pos2, n: usize, size: f32) {
        let s = if n > 999 { "999+".to_string() } else { n.to_string() };
        let w = line(p, &s, &st(size, 700, self.t.on)).size().x + 9.0;
        let r = Rect::from_center_size(c, vec2(w.max(15.0), 15.0));
        fill(p, r, 7.5, self.t.primary);
        text(p, r.center(), Align2::CENTER_CENTER, &s, st(size, 700, self.t.on_primary));
    }

    // ---------- song panel ----------

    pub fn right_panel(&mut self, ui: &mut Ui, core: &Core, l: &Lay) {
        let Some(r) = l.right else { return };
        let mut c = ui.new_child(UiBuilder::new().max_rect(r).id_salt("right"));
        c.set_clip_rect(r);
        let ui = &mut c;
        let p = ui.painter().clone();
        fill(&p, r, 34.0, self.t.panel);
        let s = &core.lib.settings;
        let t = core.current().cloned();
        // First the song's own banner, then the one for all songs, then the cover.
        let own = t.as_ref().and_then(|t| core.lib.banners.get(&t.key()));
        let file = own.map(|b| b.path.as_str()).filter(|p| !p.is_empty()).unwrap_or(&s.banner_media);
        let [blur, seen, deep] = own.and_then(|b| b.fx).unwrap_or([s.banner_blur, s.banner_opacity, s.banner_fade]);
        let mut shown = None;
        if s.banner_on && !file.is_empty() && t.is_some() {
            shown = media::show(p.ctx(), "banner", file, blur).map(|(id, size)| (id, size, 1.0));
        } else {
            media::clear("banner");
        }
        if s.banner_on
            && shown.is_none()
            && let Some(t) = &t
            && let Some((id, a, _)) = pic(p.ctx(), &t.thumbnail, Look::Banner((blur * 10.0) as u32))
        {
            shown = Some((id, vec2(1.0, 1.0), a));
        }
        if let Some((id, size, a)) = shown {
            let (q, uv) = media::place(r, size, &s.banner_fit);
            // Media that does not reach the corners stays square.
            let round = if q.width() > r.width() - 1.0 && q.height() > r.height() - 1.0 { 34.0 } else { 0.0 };
            tex(&p, id, q, round, uv, white(a * seen / 100.0));
            let f = deep / 100.0;
            let start = 1.0 - 0.45 * f;
            vgrad(&p, r, 34.0, &[(0.0, Color32::TRANSPARENT), (start.min(0.99), Color32::TRANSPARENT), (1.0, fade(self.t.panel, f.min(1.0)))]);
        }
        let Some(t) = t else {
            let cy = r.center().y - 5.0;
            self.panel_tools(ui, r, false, false, false, 0.0);
            p.circle_filled(pos2(r.center().x, cy), 107.0, self.t.veil(0.012));
            icon(&p, "play-ring", pos2(r.center().x, cy), 48.0, self.t.outline);
            text(&p, pos2(r.center().x, cy + 137.0), Align2::CENTER_CENTER, "No track playing", st(19.0, 500, self.t.on));
            text(&p, pos2(r.center().x, cy + 162.0), Align2::CENTER_CENTER, "Select a track to listen", st(14.25, 400, self.t.on_var));
            return;
        };
        let has = !core.lyrics.lines.is_empty();
        let words = has && s.panel_lyrics;
        let k = smooth(ui.ctx().animate_bool_with_time(Id::unique("has-lyr"), words, 0.45));
        // Without lyrics the cover takes the room.
        let big = 300f32.min(r.height() * 0.5).min(r.width() - 80.0);
        let side = egui::lerp(big..=214f32.min(r.height() * 0.34).min(r.width() - 80.0), k);
        let mid = r.center().y - 5.5;
        let cy = egui::lerp(mid..=r.top() + 77.0 + side / 2.0, k);
        let art = Rect::from_center_size(pos2(r.center().x, cy), vec2(side, side));
        shape_shadow(&p, art, &s.cover_shape, 12.0, 36.0, -4.0, black(0.35));
        self.shape_at(&p, &t.thumbnail, art, &s.cover_shape, big);
        if ui.interact(art, ui.scope_id().with("rp-art"), Sense::click()).secondary_clicked() {
            self.open_track_menu(ui.ctx().pointer_interact_pos().unwrap_or(art.center()), &t, From::Other);
        }
        let ty = art.bottom() + 31.0;
        let tw = r.width() - 48.0;
        let g = lay(&p, &t.title, &st(19.0, 500, self.t.on), tw, 2, None, Align::Center);
        let gh = g.size().y;
        p.galley(pos2(r.center().x, ty - 11.5), g, self.t.on);
        let ay = ty - 11.5 + gh + 13.0;
        let g = lay(&p, &t.artist, &st(14.25, 400, self.t.on_var), tw, 1, None, Align::Center);
        let ar = Rect::from_center_size(pos2(r.center().x, ay), vec2(g.size().x, 20.0));
        p.galley(pos2(r.center().x, ay - 9.0), g, self.t.on_var);
        if !t.is_local() && hit(ui, ar, "rp-artist").clicked() {
            self.acts.push(Act::OpenArtist(t.artist.clone(), String::new()));
        }

        if k > 0.5 {
            let b = Rect::from_min_max(pos2(r.left() + 24.0, ay + 24.0), pos2(r.right() - 24.0, r.bottom() - 24.0));
            if b.height() > 60.0 {
                let mut c = ui.new_child(UiBuilder::new().max_rect(b));
                c.multiply_opacity(k * 2.0 - 1.0);
                self.lyrics(&mut c, core, b, false);
            }
        } else if core.lyrics_busy {
            text(&p, pos2(r.center().x, r.bottom() - 40.0), Align2::CENTER_CENTER, "Looking for lyrics...", st(13.0, 400, fade(self.t.on_var, 0.7)));
        }
        self.panel_tools(ui, r, true, has, words, k);
        // The left edge changes the width.
        let e = ui.interact(rr(r.left() - 5.0, r.top() + 30.0, 12.0, r.height() - 60.0), ui.scope_id().with("edge"), Sense::drag()).on_hover_cursor(CursorIcon::ResizeHorizontal);
        if e.dragged() {
            let d = e.drag_delta().x;
            self.set(move |s| s.right_width = (s.right_width - d).clamp(300.0, 640.0));
        }
    }

    // Lyrics on or off and full screen; they only show while the mouse moves over the panel.
    fn panel_tools(&mut self, ui: &Ui, r: Rect, song: bool, has: bool, words: bool, k: f32) {
        let still = ui.input(|i| i.pointer.time_since_last_movement());
        let here = ui.rect_contains_pointer(r) && over(ui, r) && still < 2.0;
        let a = smooth(ui.ctx().animate_bool_with_time(Id::unique("rp-tools"), here, 0.25));
        if here {
            ui.ctx().request_repaint_after(std::time::Duration::from_secs_f32(2.05 - still));
        }
        if a < 0.02 {
            return;
        }
        let p = ui.painter().clone();
        if self.round(ui, rr(r.right() - 50.0, r.top() + 22.0, 28.0, 28.0), "rp-x", "close", 13.0, black(0.28 * a), white(0.85 * a)).on_hover_text(crate::tongue::say("Close")).clicked() {
            self.set(|s| s.right_panel = false);
        }
        if !song {
            return;
        }
        let w = if has { 98.0 } else { 52.0 };
        let b = rr(r.center().x - w / 2.0, r.bottom() - 68.0 + 12.0 * (1.0 - a), w, 46.0);
        shadow(&p, b, 23.0, 8.0, 24.0, 0.0, black(0.35 * a));
        glass::panel(&p, b, 23.0, black(0.42 * a), 18.0);
        stroke(&p, b, 23.0, 1.0, white(0.1 * a));
        if has {
            let q = rr(b.left() + 6.0, b.top() + 5.0, 40.0, 36.0);
            let x = hit(ui, q, "rp-words");
            fill(&p, q, 18.0, white(if x.hovered() { 0.2 } else { 0.0 } * a));
            self.words_mark(&p, q.center(), fade(white(1.0), a * (0.55 + 0.45 * k)), k);
            if x.on_hover_text(crate::tongue::say(if words { "Hide the lyrics" } else { "Show the lyrics" })).clicked() {
                self.set(|s| s.panel_lyrics ^= true);
            }
        }
        let q = rr(b.right() - 46.0, b.top() + 5.0, 40.0, 36.0);
        let x = hit(ui, q, "rp-full");
        fill(&p, q, 18.0, white(if x.hovered() { 0.2 } else { 0.0 } * a));
        icon(&p, "full", q.center(), 17.0, white(a));
        if x.on_hover_text(crate::tongue::say("Full screen")).clicked() {
            self.full = true;
        }
    }

    // Three lines that breathe with the song and fold into dots when the lyrics are hidden.
    pub fn words_mark(&self, p: &Painter, at: Pos2, c: Color32, k: f32) {
        for (i, (len, band)) in [(12.0, 4), (8.0, 14), (10.0, 28)].into_iter().enumerate() {
            let w = egui::lerp(3.0..=len + 5.0 * self.bands[band].clamp(0.0, 1.0), k);
            let y = at.y + (i as f32 - 1.0) * egui::lerp(4.5..=5.0, k);
            fill(p, rr(at.x - egui::lerp(1.5..=8.0, k), y - 1.25, w, 2.5), 1.25, c);
        }
    }

    fn spin(&self, shape: &str) -> f32 {
        if shape == "circle" || shape == "square" { 0.0 } else { (self.flow * 0.12) as f32 }
    }

    // The song cover in the shape picked in Settings.
    pub fn shape(&self, p: &Painter, url: &str, r: Rect, shape: &str) {
        self.shape_at(p, url, r, shape, r.width());
    }

    // The same with the picture loaded for another size, so it can grow without loading again.
    pub fn shape_at(&self, p: &Painter, url: &str, r: Rect, shape: &str, size: f32) {
        let got = pic(p.ctx(), url, Look::Square(px(p.ctx(), size)));
        if got.is_none_or(|g| g.1 < 1.0) {
            let (b, round) = shape_box(shape, r);
            fill(p, b, round, fade(self.t.highest, 0.75));
            icon(p, "note", r.center(), r.width() * 0.3, self.t.outline);
        }
        if let Some((id, a, _)) = got {
            shaped(p, id, r, shape, self.spin(shape), white(a));
        }
    }

    // ---------- lyrics ----------

    pub fn lyrics(&mut self, ui: &mut Ui, core: &Core, r: Rect, big: bool) {
        let ly = &core.lyrics;
        let mut c = ui.new_child(UiBuilder::new().max_rect(r).id_salt(("lyr", big)));
        c.set_clip_rect(r.intersect(ui.clip_rect()));
        let ui = &c;
        let p = ui.painter();
        let (size, weight, lh, gap) = if big {
            let z = (r.height() / 874.0).clamp(0.6, 1.15) * 47.45;
            (z, 700, z * 1.5, 67.0)
        } else {
            (21.375, 600, 31.0, 32.0)
        };
        let t = core.position();
        let active = ly.active(t);
        let on = if big { Color32::WHITE } else { self.t.on };
        let (x0, w) = if big { (r.left() + r.width() * 0.16, r.width() * 0.68) } else { (r.left() + 20.0, r.width() - 28.0) };
        let align = if big { Align::Center } else { Align::LEFT };
        let word = core.lib.settings.lyrics_mode == "word";

        // Heights first, so the sung line can sit in the middle.
        let mut tops = Vec::with_capacity(ly.lines.len() + 1);
        let mut y = 0.0;
        let tr = if core.translate_on { core.translated.as_ref() } else { None };
        let rows: Vec<_> = ly
            .lines
            .iter()
            .enumerate()
            .map(|(i, l)| {
                tops.push(y);
                let g = (!l.gap).then(|| lay(p, &l.text, &st(size, weight, on), w, 0, Some(lh), align));
                let sub = tr.and_then(|t| t.get(i)).filter(|s| !s.is_empty() && **s != l.text).map(|s| lay(p, s, &st(size * 0.62, 500, on), w, 0, None, align));
                let h = g.as_ref().map(|g| g.size().y).unwrap_or(if big { 66.0 } else { 30.0 }) + sub.as_ref().map(|s| s.size().y + 4.0).unwrap_or(0.0);
                y += h + gap;
                (g, sub, h)
            })
            .collect();
        let total = (y - gap).max(0.0);
        let mid = r.height() / 2.0;
        let goal = match active {
            Some(i) => tops[i] + rows[i].2 / 2.0 - mid,
            None if ly.synced => -mid,
            None => -r.height() * 0.14,
        };
        let key = format!("{big}-{}", core.token);
        if self.lyric_y.len() > 6 {
            self.lyric_y.clear();
        }
        // offset, time of the last wheel move, goal it eases to
        let mut s = self.lyric_y.get(&key).copied().unwrap_or((goal, -10.0, goal as f64));
        if over(ui, r) {
            let d = ui.input(|i| i.smooth_scroll_delta.y);
            if d != 0.0 {
                s.0 = (s.0 - d).clamp(-mid, (total - mid).max(-mid));
                s.1 = self.time;
            }
        }
        let free = self.time - s.1 < 3.5;
        if ly.synced && !free {
            glide(ui, &mut s.0, goal, self.dt * 0.55);
        }
        self.lyric_y.insert(key, s);

        let edge = |q: Pos2| {
            let v = (q.y - r.top()) / r.height();
            (v / 0.14).min((1.0 - v) / 0.14).clamp(0.0, 1.0)
        };
        let ax = if big { r.center().x } else { x0 };
        let mut seek = None;
        for (i, (g, sub, h)) in rows.iter().enumerate() {
            let y = r.top() + tops[i] - s.0;
            if y > r.bottom() + 20.0 || y + h < r.top() - 20.0 {
                continue;
            }
            let here = active == Some(i);
            let a = ui.ctx().animate_bool_with_time(ui.scope_id().with(("act", i, core.token)), here, 0.35);
            let Some(g) = g else {
                self.gap_mark(ui, if big { r.center().x } else { x0 + 19.0 }, y + h / 2.0, big, on, (0.25 + 0.75 * a) * edge(pos2(0.0, y + h / 2.0)));
                continue;
            };
            let at = pos2(ax, y);
            let hitbox = Rect::from_min_size(pos2(x0, y), vec2(w, *h)).intersect(r);
            let x = ui.interact(hitbox, ui.scope_id().with(("ly", i)), Sense::click());
            if ly.synced && x.hovered() {
                ui.ctx().set_cursor_icon(CursorIcon::PointingHand);
            }
            if x.clicked() && ly.synced {
                seek = Some(ly.lines[i].time);
            }
            let base = if !ly.synced { 0.9 } else { 0.38 * (if big { 0.6 } else { 0.8 } + 0.4 * a) + if x.hovered() { 0.2 } else { 0.0 } };
            let dist = active.map(|k| (i as f32 - k as f32).abs()).unwrap_or(1.0).min(3.0);
            let blur = if ly.synced && !free && !self.lite { (1.0 - a) * dist.max(1.0) * if big { 1.3 } else { 0.7 } } else { 0.0 };
            if here && ly.synced {
                let done = if word { ly.sung(i, t) } else { 1.0 };
                let ends = sweep(g, done);
                let soft = size * 0.55;
                galley_paint(p, g, at, &|q| {
                    let ry = q.y - at.y;
                    let k = ends.iter().find(|e| ry < e.1).or(ends.last()).map(|e| if e.2 >= 1.0 { 1.0 } else if e.2 <= 0.0 { 0.0 } else { ((at.x + e.0 - q.x) / soft + 0.5).clamp(0.0, 1.0) }).unwrap_or(1.0);
                    fade(on, (base + (1.0 - base) * k * a.max(0.3)) * edge(q))
                });
            } else if blur > 0.3 {
                // A few shifted copies stand in for a soft blur.
                for d in [vec2(-1.0, -0.4), vec2(1.0, 0.4), vec2(0.4, -1.0), vec2(-0.4, 1.0), vec2(0.0, 0.0)] {
                    galley_paint(p, g, at + d * blur, &|q| fade(on, base * 0.27 * edge(q)));
                }
            } else {
                galley_paint(p, g, at, &|q| fade(on, base * edge(q)));
            }
            if let Some(sub) = sub {
                galley_paint(p, sub, pos2(ax, y + g.size().y + 4.0), &|q| fade(on, (0.35 + 0.4 * a) * edge(q)));
            }
        }
        if let Some(t) = seek {
            self.lyric_y.clear();
            self.core(move |c| {
                c.seek(t + 0.02);
                if !c.playing {
                    c.toggle();
                }
            });
        }
    }

    // A note with four bars beside it while nobody sings.
    fn gap_mark(&self, ui: &Ui, cx: f32, cy: f32, big: bool, c: Color32, a: f32) {
        let z = if big { 2.17 } else { 1.0 };
        for i in 0..4 {
            let v = self.bands[[4, 14, 24, 40][i]];
            let h = (9.0 + 13.0 * v) * z;
            let x = cx + (i as f32 * 5.0 + 1.0) * z;
            fill(ui.painter(), rr(x, cy - h / 2.0, 2.6 * z, h), 1.3 * z, fade(c, 0.6 * a));
        }
        icon(ui.painter(), "note-fill", pos2(cx - 11.0 * z, cy), 15.0 * z, fade(c, a));
    }

    // ---------- play bar ----------

    pub fn visualizer(&mut self, ui: &Ui, core: &Core, l: &Lay) {
        let s = &core.lib.settings;
        if !s.viz_on || s.perf {
            return;
        }
        let hgt = s.viz_height.clamp(24.0, 120.0);
        // The liquid grows out of the play bar, the others float just above it.
        let lift = if matches!(s.viz_style.as_str(), "liquid" | "wave") { 0.0 } else { 6.0 };
        let side = egui::lerp(28.0..=0.0, l.wide);
        let r = rr(side, l.bar.top() - lift - hgt, l.w - side * 2.0, hgt);
        self.bars(ui.painter(), r, s.viz_bars as usize, s);
    }

    pub fn playbar(&mut self, ui: &mut Ui, core: &Core, l: &Lay) {
        let r = l.bar;
        let p = ui.painter().clone();
        let s = &core.lib.settings;
        let round = 32.0 * (1.0 - l.wide);
        // Eats clicks meant for nothing in particular.
        ui.interact(r, ui.scope_id().with("bar"), Sense::click());
        shadow(&p, r, round, 18.0, 40.0, -18.0, black(0.75 * (1.0 - l.wide)));
        fill(&p, r, round, self.t.bg);
        if let Some((id, a, _)) = core.current().and_then(|t| pic(p.ctx(), &t.thumbnail, Look::Wash)) {
            let v = r.height() / r.width() / 2.0 + 0.12;
            tex(&p, id, r, round, Rect::from_min_max(pos2(0.0, 0.5 - v), pos2(1.0, 0.5 + v)), white(0.32 * a));
        }
        vgrad(&p, r, round, &[(0.0, self.t.veil(0.055)), (0.48, Color32::TRANSPARENT), (1.0, Color32::TRANSPARENT)]);
        if l.wide < 1.0 {
            stroke(&p, r, round, 1.0, self.t.veil(0.055));
            rim(&p, r, round, self.t.veil(0.1));
        } else {
            fill(&p, r.with_max_y(r.top() + 1.0), 0.0, self.t.veil(0.12));
        }

        let t = core.current().cloned();
        let cy = r.top() + 48.0;
        let art = rr(r.left() + 34.0, r.top() + 12.0, 72.0, 72.0);
        self.cover_ring(ui, core, art, t.as_ref().map(|t| t.thumbnail.as_str()).unwrap_or(""));
        if hit(ui, art, "bar-art").on_hover_text(crate::tongue::say("Full screen")).clicked() && t.is_some() {
            self.full = true;
        }
        let (title, artist) = t.as_ref().map(|t| (t.title.as_str(), t.artist.as_str())).unwrap_or(("No track playing", "Select a track to listen"));
        let tw = 97.5 + ((l.w - 1483.0) * 0.3).clamp(0.0, 260.0);
        text_fade(&p, pos2(r.left() + 120.0, r.top() + 26.5), tw, 24.0, title, st(16.625, 500, self.t.on));
        let a = text_fade(&p, pos2(r.left() + 120.0, r.top() + 52.0), tw, 24.0, artist, st(14.84, 400, self.t.on_var));
        if let Some(t) = t.as_ref().filter(|t| !t.is_local())
            && hit(ui, a, "bar-artist").clicked()
        {
            self.acts.push(Act::OpenArtist(t.artist.clone(), String::new()));
        }
        let glassy = self.t.veil(0.06);
        let bx = r.left() + 120.0 + tw + 20.0;
        let small = |x: f32| rr(x, r.top() + 30.0, 36.0, 36.0);
        let center = r.center().x;
        if bx + 190.0 < center - 130.0 {
            let liked = t.as_ref().is_some_and(|t| core.lib.is_liked(t));
            let saved = t.as_ref().is_some_and(|t| core.lib.local_path(t).is_some());
            let heart = if liked { ("heart-fill", self.t.primary) } else { ("heart", self.t.on_var) };
            let save = if saved { ("check", self.t.primary) } else { ("save", self.t.on_var) };
            for (i, (name, size, col, tip)) in [(heart.0, 18.0, heart.1, "Like"), ("edit", 15.0, self.t.on_var, "Rename"), (save.0, 18.0, save.1, "Download"), ("share", 17.0, self.t.on_var, "Copy link")].into_iter().enumerate() {
                let x = self.round(ui, small(bx + i as f32 * 50.0), ("bar", i), name, size, glassy, col).on_hover_text(crate::tongue::say(tip));
                let Some(t) = t.clone().filter(|_| x.clicked()) else { continue };
                match i {
                    0 => self.core(move |c| c.like(&t)),
                    1 => self.ask(Dialog::RenameTrack(Box::new(t.clone()), t.title, t.artist)),
                    2 => self.core(move |c| c.download(&t)),
                    _ => self.share(ui.ctx(), &t),
                }
            }
        }

        // Transport.
        let play = ui.ctx().animate_bool_with_time(Id::unique("play-w"), core.playing, 0.22);
        let th = self.t;
        let col = |on: bool| if on { th.primary } else { fade(th.on_var, 0.85) };
        let tall = |x: f32| rr(x, cy - 24.0, 32.0, 48.0);
        if self.round(ui, tall(center - 123.0), "shuf", "shuffle", 18.0, glassy, col(s.shuffle)).on_hover_text(crate::tongue::say("Shuffle")).clicked() {
            self.core(|c| {
                c.lib.settings.shuffle ^= true;
                c.replan();
            });
        }
        if self.round(ui, rr(center - 79.0, cy - 20.0, 40.0, 40.0), "prev", "prev", 20.0, glassy, self.t.on).clicked() {
            self.core(|c| c.back());
        }
        self.play_button(ui, core, pos2(center, cy), egui::lerp(48.0..=70.0, ease(play)), 48.0, egui::lerp(24.0..=18.0, play), 22.0);
        if self.round(ui, rr(center + 39.0, cy - 20.0, 40.0, 40.0), "next", "next", 20.0, glassy, self.t.on).clicked() {
            self.core(|c| c.skip());
        }
        let rep = if s.repeat == 2 { "repeat-one" } else { "repeat" };
        if self.round(ui, tall(center + 91.0), "rep", rep, 18.0, glassy, col(s.repeat > 0)).on_hover_text(["Repeat: off", "Repeat: queue", "Repeat: this song"][s.repeat as usize % 3]).clicked() {
            self.core(|c| {
                c.lib.settings.repeat = (c.lib.settings.repeat + 1) % 3;
                c.replan();
            });
        }
        self.progress(ui, core, rr(center - 242.0, r.bottom() - 28.0, 484.0, 26.0));

        // Panels and volume.
        let rx = r.right();
        let on_bg = |on: bool| if on { fade(th.primary, 0.25) } else { glassy };
        if self.round(ui, small(rx - 308.0), "t-panel", "note", 18.0, on_bg(false), if s.right_panel { self.t.on } else { self.t.on_var }).on_hover_text(crate::tongue::say("Song panel")).clicked() {
            self.set(|s| s.right_panel ^= true);
        }
        let q = small(rx - 260.0);
        if self.round(ui, q, "t-queue", "up-next", 18.0, on_bg(self.popup == Float::Queue), self.t.on_var).on_hover_text(crate::tongue::say("Up next")).clicked() {
            self.popup = if self.popup == Float::Queue { Float::None } else { Float::Queue };
        }
        let left = core.lib.queue.len().saturating_sub(core.lib.queue_pos + 1);
        if left > 0 {
            self.badge(&p, pos2(q.left() + 26.5, q.top() + 8.5), left, 9.5);
        }
        if self.round(ui, small(rx - 212.0), "t-audio", "sliders", 18.0, on_bg(self.popup == Float::Audio), self.t.on_var).on_hover_text(crate::tongue::say("Audio")).clicked() {
            self.popup = if self.popup == Float::Audio { Float::None } else { Float::Audio };
        }
        let v = if s.muted { 0.0 } else { s.volume };
        let vi = if v <= 0.0 { "muted" } else if v < 0.4 { "volume-low" } else { "volume" };
        let vi = if vi == "volume-low" { "volume" } else { vi };
        if self.round(ui, small(rx - 164.0), "t-mute", vi, 18.0, glassy, self.t.on_var).on_hover_text(format!("Volume {:.0}%", v * 100.0)).clicked() {
            self.core(|c| c.mute());
        }
        if let Some(v) = self.thin_slider(ui, rr(rx - 120.0, cy - 8.0, 80.0, 16.0), "vol", v, NEON[1]) {
            self.core(move |c| c.set_volume(v));
        }
    }

    pub fn share(&mut self, ctx: &Context, t: &crate::model::Track) {
        let u = match t.video_id() {
            Some(id) => format!("https://music.youtube.com/watch?v={id}"),
            None => t.url.clone(),
        };
        if u.is_empty() {
            return self.core(|c| c.say(Tone::Warn, "This song has no link"));
        }
        ctx.copy_text(u);
        self.core(|c| c.say(Tone::Good, "Link copied"));
    }

    pub fn play_button(&mut self, ui: &Ui, core: &Core, c: Pos2, w: f32, h: f32, round: f32, ic: f32) {
        let r = Rect::from_center_size(c, vec2(w, h));
        let x = hit(ui, r, "play");
        let q = Rect::from_center_size(c, r.size() * press(ui, &x));
        let p = ui.painter();
        let hov = ui.ctx().animate_bool_with_time(x.id.with("h"), x.hovered(), 0.15);
        // The ring glows while music plays or the pointer is on it.
        let lit = ui.ctx().animate_bool_with_time(Id::unique("play-lit"), core.playing, 0.32).max(hov);
        shadow(p, q, round, 4.0, 18.0, 0.0, fade(NEON[1], 0.35 * (1.0 - lit)));
        shadow(p, q, round, 0.0, 40.0, 0.0, fade(NEON[0], 0.3 * lit));
        shadow(p, q, round, 0.0, 22.0, 0.0, fade(NEON[1], 0.5 * lit));
        fill(p, q.expand(1.0), round + 1.0, fade(mix(NEON[1], NEON[2], lit), 0.3 + 0.2 * lit));
        fill(p, q, round, mix(self.t.primary, Color32::WHITE, 0.12 * hov));
        let busy = core.loading || (core.playing && core.eng.buffering());
        if busy {
            self.spinner(ui, c, ic * 0.42, self.t.on_primary);
        } else {
            let k = ui.ctx().animate_bool_with_time(Id::unique("play-ic"), core.playing, 0.16);
            icon(p, "play", c + vec2(0.5, 0.0), ic * (1.0 - 0.3 * k), fade(self.t.on_primary, 1.0 - k));
            icon(p, "pause", c, ic * (0.7 + 0.3 * k), fade(self.t.on_primary, k));
        }
        if x.clicked() {
            self.core(|c| c.toggle());
        }
    }

    // The cover with a dotted line around its own shape that turns wavy as the song goes on.
    fn cover_ring(&self, ui: &Ui, core: &Core, r: Rect, url: &str) {
        let p = ui.painter();
        let shape = core.lib.settings.cover_shape.as_str();
        shape_shadow(p, r, shape, 4.0, 12.0, 0.0, black(0.25));
        if url.is_empty() {
            let (b, round) = shape_box(shape, r);
            fill(p, b, round, mix(self.t.bg, self.t.on_var, 0.1));
        } else {
            self.shape(p, url, r, shape);
        }
        let d = core.duration();
        let k = if d > 0.0 { (core.position() / d).clamp(0.0, 1.0) as f32 } else { 0.0 };
        let o = Outline::new(shape, self.spin(shape), r.center(), r.width() / 2.0 + 6.0);
        let dots = (o.len() / 5.5).round() as usize;
        for i in 0..dots {
            let f = i as f32 / dots as f32;
            if f > k {
                p.circle_filled(o.at(f).0, 1.0, fade(self.t.primary, 0.4));
            }
        }
        if k > 0.0 {
            let phase = if core.playing { self.flow as f32 * 2.2 } else { 0.0 };
            let waves = (o.len() / 10.15).round() * TAU;
            let n = ((280.0 * k) as usize).max(2);
            let pts = (0..=n).map(|i| {
                let f = k * i as f32 / n as f32;
                let (q, out) = o.at(f);
                q + out * (f * waves + phase).sin() * 1.5
            });
            p.add(epaint::PathShape::line(pts.collect(), Stroke::new(2.2, self.t.primary)));
        }
    }

    pub fn progress(&mut self, ui: &Ui, core: &Core, r: Rect) {
        let d = core.duration();
        let x = ui.interact(r, ui.scope_id().with("seek"), Sense::click_and_drag());
        let live = if d > 0.0 { (core.position() / d).clamp(0.0, 1.0) as f32 } else { 0.0 };
        let at = x.hover_pos().or(x.interact_pointer_pos()).map(|q| ((q.x - r.left()) / r.width()).clamp(0.0, 1.0));
        if d > 0.0 {
            x.clone().on_hover_cursor(CursorIcon::PointingHand);
            if x.dragged() {
                self.seek_drag = at;
            }
            if (x.drag_stopped() || x.clicked())
                && let Some(k) = self.seek_drag.take().or(at)
            {
                self.core(move |c| c.seek(k as f64 * d));
            }
        }
        let k = self.seek_drag.unwrap_or(live);
        let h = ui.ctx().animate_bool_with_time(x.id.with("h"), x.hovered() || x.dragged(), 0.18);
        let p = ui.painter();
        let (y, x0, x1) = (r.top() + 16.0, r.left() + 4.0, r.right() - 4.0);
        let kx = x0 + (x1 - x0) * k;
        let s = &core.lib.settings;
        let rail = |from: f32, hgt: f32| fill(p, Rect::from_min_max(pos2(from, y - hgt / 2.0), pos2(x1, y + hgt / 2.0)), hgt / 2.0, self.t.track());
        let moving = core.playing && !core.loading;
        match s.progress_style.as_str() {
            "wave" => {
                rail((kx + 6.0).min(x1), 4.0);
                let ph = if moving { self.flow as f32 * 3.0 } else { 0.0 };
                let amp = 3.0 * ui.ctx().animate_bool_with_time(Id::unique("amp"), moving, 0.3);
                let n = ((kx - x0) / 2.0) as usize;
                if n > 1 {
                    let pts = (0..=n).map(|i| {
                        let px = x0 + (kx - x0) * i as f32 / n as f32;
                        pos2(px, y + (px * 0.2 + ph).sin() * amp)
                    });
                    p.add(epaint::PathShape::line(pts.collect(), Stroke::new(4.0, self.t.primary)));
                }
                fill(p, Rect::from_center_size(pos2(kx, y), vec2(4.0, 16.0 + 4.0 * h)), 2.0, self.t.primary);
            }
            "line" => {
                rail(x0, 4.0 + h);
                fill(p, Rect::from_min_max(pos2(x0, y - 2.0 - h / 2.0), pos2(kx, y + 2.0 + h / 2.0)), 2.5, self.t.primary);
            }
            "dots" => {
                let n = 60;
                for i in 0..n {
                    let f = i as f32 / (n - 1) as f32;
                    let on = f <= k;
                    p.circle_filled(pos2(x0 + (x1 - x0) * f, y), if on { 2.6 + 0.5 * h } else { 1.7 }, if on { self.t.primary } else { self.t.track() });
                }
            }
            "pulse" => {
                rail(x0, 3.0);
                let b = if moving { 1.0 + self.bands[4] * 1.2 } else { 1.0 };
                fill(p, Rect::from_min_max(pos2(x0, y - 1.5 * b), pos2(kx, y + 1.5 * b)), 3.0, self.t.primary);
                p.circle_filled(pos2(kx, y), 9.0 * b, fade(self.t.primary, 0.2));
                p.circle_filled(pos2(kx, y), 5.0, self.t.primary);
            }
            _ => {
                rail(x0, 2.0 + h);
                if kx > x0 + 1.0 {
                    let b = Rect::from_min_max(pos2(x0, y - 1.5 - h / 2.0), pos2(kx, y + 1.5 + h / 2.0));
                    shadow(p, b, 2.0, 0.0, 10.0, 0.0, fade(NEON[1], 0.8));
                    hgrad(p, b, 2.0, &[(0.0, NEON[0]), (0.6, NEON[1]), (1.0, NEON[2])]);
                }
            }
        }
        if s.progress_knob || h > 0.01 {
            let z = if s.progress_knob { 1.0 } else { h };
            if self.glassy() {
                self.glass_knob(ui, x.id, pos2(kx, y), 0.0, self.seek_drag.is_some(), vec2(10.5, 7.0), z);
            } else {
                p.circle_filled(pos2(kx, y), 6.0 * z, Color32::WHITE);
            }
        }
        let a = if s.autohide_time { h } else { 1.0 };
        if a > 0.0 && d > 0.0 {
            let f = |s: f32| st(13.06, 400, fade(self.t.outline, s));
            text(p, pos2(r.left() - 12.0, y - 2.0), Align2::RIGHT_CENTER, &crate::model::clock(k as f64 * d), f(a));
            text(p, pos2(r.right() + 12.0, y - 2.0), Align2::LEFT_CENTER, &crate::model::clock(d), f(a));
        }
        if let Some(a) = at.filter(|_| x.hovered() && d > 0.0) {
            // It steps aside for the lifted knob.
            let up = ui.ctx().animate_bool_with_time(x.id.with("up"), self.seek_drag.is_some(), 0.14);
            let c = pos2(x0 + (x1 - x0) * a, y - 22.0 - 7.0 * up);
            let b = Rect::from_center_size(c, vec2(46.0, 22.0));
            fill(p, b, 8.0, self.t.highest);
            text(p, c, Align2::CENTER_CENTER, &crate::model::clock(a as f64 * d), st(12.0, 600, self.t.on));
        }
    }

    // ---------- messages ----------

    // Messages are cards that slide in at the bottom right, just above the player bar, newest
    // at the bottom. The top of the window belongs to the update island, so they stay apart.
    // A click sends one away; a thin line along its foot shows how long it stays.
    pub fn toasts(&mut self, ctx: &Context, core: &Core, l: &Lay) {
        let t = self.t;
        let (right, mut bottom, most) = if self.mini {
            (l.w - 10.0, l.h - 10.0, l.w - 20.0)
        } else if self.full {
            (l.w - 24.0, l.h - 24.0, 380.0)
        } else {
            (l.w - 20.0, l.bar.top() - 14.0, 380.0)
        };
        let measure = ctx.layer_painter(LayerId::background());
        for m in core.toasts.iter().rev() {
            let age = m.born.elapsed().as_secs_f32();
            let life = if m.tone == Tone::Bad { 6.0 } else { 3.5 };
            let kin = ease((age / 0.4).min(1.0));
            let kout = smooth(((life - age) / 0.3).clamp(0.0, 1.0));
            let (c, name) = match m.tone {
                Tone::Info => (t.primary, "info"),
                Tone::Good => (Color32::from_rgb(0x30, 0xD1, 0x58), "check"),
                Tone::Warn => (Color32::from_rgb(0xFF, 0xB0, 0x20), "warn"),
                Tone::Bad => (Color32::from_rgb(0xFF, 0x45, 0x3A), "close"),
            };
            let style = st(14.0, 500, t.on);
            let g = lay(&measure, &m.text, &style, most - 100.0, 3, Some(19.0), Align::LEFT);
            let w = (g.size().x + 100.0).clamp(240.0_f32.min(most), most);
            let h = (g.size().y + 30.0).max(58.0);
            // Cards below that leave let the others slide down into their place.
            let goal = bottom - h;
            let y = ctx.animate_value_with_time(Id::unique(("toast-y", m.born)), goal, 0.28);
            bottom -= (h + 10.0) * kout;
            let x = right - w + 70.0 * (1.0 - kin) + 50.0 * (1.0 - kout);
            let r = rr(x, y, w, h);
            let born = m.born;
            layer(ctx, &format!("toast-{born:?}"), Order::Tooltip, r, |ui| {
                ui.multiply_opacity(kin * kout);
                let hit = ui.interact(r, Id::unique(("toast", born)), Sense::click()).on_hover_cursor(CursorIcon::PointingHand);
                let hov = ctx.animate_bool_with_time(Id::unique(("toast-h", born)), hit.hovered(), 0.15);
                let p = ui.painter();
                shadow(p, r, 18.0, 10.0, 32.0, 0.0, black(if t.light { 0.18 } else { 0.45 }));
                fill(p, r, 18.0, t.highest);
                fill(p, r, 18.0, fade(c, 0.07 + 0.04 * hov));
                stroke(p, r, 18.0, 1.0, mix(t.line, c, 0.25 + 0.25 * hov));
                // The tone in a soft tile at the left.
                let tile = Rect::from_center_size(pos2(r.left() + 31.0, r.center().y), Vec2::splat(36.0));
                fill(p, tile, 12.0, fade(c, 0.18));
                icon(p, name, tile.center(), 18.0, c);
                p.galley(pos2(r.left() + 62.0, r.center().y - g.size().y / 2.0), g, t.on);
                icon(p, "close", pos2(r.right() - 20.0, r.center().y), 13.0, fade(t.on_var, 0.35 + 0.65 * hov));
                // Time left, as a line that shrinks toward the left.
                let f = (1.0 - age / life).clamp(0.0, 1.0);
                let track = rr(r.left() + 18.0, r.bottom() - 5.0, r.width() - 36.0, 2.5);
                fill(p, track, 1.25, fade(t.on, 0.06));
                fill(p, rr(track.left(), track.top(), track.width() * f, track.height()), 1.25, fade(c, 0.85));
                if hit.clicked() {
                    // Jump to the end of its life, so it still leaves with its animation.
                    let end = std::time::Duration::from_secs_f32((life - 0.3).max(0.0));
                    self.acts.push(Act::Core(Box::new(move |c: &mut Core| {
                        if let Some(x) = c.toasts.iter_mut().find(|x| x.born == born) {
                            x.born = std::time::Instant::now().checked_sub(end).unwrap_or(x.born);
                        }
                    })));
                }
            });
            ctx.request_repaint();
        }
    }
}

// Where the sung part ends in each row: (x, bottom, share of the row).
fn sweep(g: &Galley, done: f32) -> Vec<(f32, f32, f32)> {
    let total: usize = g.rows.iter().map(|r| r.char_count_including_newline().0).sum();
    let mut left = done * total as f32;
    g.rows
        .iter()
        .map(|r| {
            let n = r.char_count_including_newline().0.max(1) as f32;
            let k = (left / n).clamp(0.0, 1.0);
            left -= n;
            let (x0, w) = (r.pos.x, r.size.x);
            let at = k * n;
            let a = r.x_offset((at as usize).into());
            let b = r.x_offset((at as usize + 1).min(n as usize).into());
            (if w > 0.0 { x0 + a + (b - a) * at.fract() } else { x0 }, r.pos.y + r.size.y, k)
        })
        .collect()
}

// How much of the cover's colors the window shows.
fn wash_strength(s: &crate::model::Settings) -> f32 {
    if s.cover_bg_on { s.cover_bg / 100.0 } else { 0.0 }
}

pub fn smooth(t: f32) -> f32 {
    t * t * (3.0 - 2.0 * t)
}

pub fn ease(t: f32) -> f32 {
    1.0 - (1.0 - t.clamp(0.0, 1.0)).powi(3)
}
