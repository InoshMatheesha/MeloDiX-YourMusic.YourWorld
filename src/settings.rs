// The settings page.
use crate::gfx::*;
use crate::icons::LOGOS;
use crate::kit::*;
use crate::liquid::*;
use crate::model::*;
use crate::player::*;
use crate::shell::*;
use crate::store;
use crate::theme::Theme;
use crate::theme::*;
use crate::imports::Service;
use crate::sheets::Sheet;
use crate::account::{self, Leave};
use crate::sync::Trouble;
use crate::{audio, discord, packs, stream, tongue};
use egui::*;
use std::f32::consts::{FRAC_PI_2, PI, TAU};

// group, name, icon, description
const TABS: [(&str, &str, &str, &str); 10] = [
    ("Personalize", "Interface", "c-interface", "Language, scale, fonts and how Melodix is laid out"),
    ("", "Theme", "c-theme", "Light or dark, palette style and your accent color"),
    ("", "Banners", "c-banners", "Artwork and animated banners behind the player"),
    ("Listening", "Tracks", "note", "Playback, audio quality and how tracks behave"),
    ("Connections", "Integrations", "c-integrations", "Discord, Last.fm and playlist imports"),
    ("System", "Storage", "c-storage", "Downloads, cache and where your music lives"),
    ("", "Startup & window", "c-startup", "Launch at startup, tray and window behavior"),
    ("", "Advanced", "c-advanced", "Fine-tuning for power users"),
    ("", "About", "info", "What Melodix is, what it runs on and how far you have come"),
    ("You", "Account", "person", "Your Google account, your devices and syncing"),
];

const ABOUT: usize = 8;
const ACCOUNT: usize = 9;

// The tabs from top to bottom. The account comes first, in builds that can sign in.
fn shown() -> impl Iterator<Item = usize> {
    crate::sync::available().then_some(ACCOUNT).into_iter().chain(0..=ABOUT)
}

// Walks down the pane; with a search only matching items are drawn.
struct Form {
    x: f32,
    w: f32,
    y: f32,
    q: String,
    found: usize,
    // Number for the next control, so each gets its own id.
    n: usize,
    // The card the rows are going into.
    group: Option<Group>,
}

// A card of settings. Its background is painted when it closes, at a place kept for it
// before its rows, so it lies under them and fits them exactly.
struct Group {
    bg: egui::layers::ShapeIdx,
    top: f32,
    rows: usize,
}

impl Form {
    fn wants(&mut self, name: &str, desc: &str) -> bool {
        self.n += 1;
        let ok = self.q.is_empty() || name.to_lowercase().contains(&self.q) || desc.to_lowercase().contains(&self.q);
        self.found += ok as usize;
        ok
    }

    // Starts a card here unless one is open.
    fn open(&mut self, ui: &Ui) {
        if self.group.is_none() {
            let bg = ui.painter().add(Shape::Noop);
            self.group = Some(Group { bg, top: self.y, rows: 0 });
            self.y += 8.0;
        }
    }

    // One more row in the card: a thin line parts it from the row above.
    fn row(&mut self, v: &View, ui: &Ui) {
        self.open(ui);
        let g = self.group.as_mut().unwrap();
        if g.rows > 0 {
            let y = self.y - 3.0;
            ui.painter().line_segment([pos2(self.x + 16.0, y), pos2(self.x + self.w - 16.0, y)], Stroke::new(1.0, fade(v.t.on, 0.07)));
        }
        g.rows += 1;
    }

    // Ends the card and paints it under its rows.
    fn close(&mut self, v: &View, ui: &Ui) {
        if let Some(g) = self.group.take() {
            let r = Rect::from_min_max(pos2(self.x, g.top), pos2(self.x + self.w, self.y + 2.0));
            let round = CornerRadius::same(20);
            ui.painter().set(
                g.bg,
                Shape::Vec(vec![
                    Shape::Rect(epaint::RectShape::filled(r, round, fade(v.t.container, 0.26))),
                    Shape::Rect(epaint::RectShape::stroke(r, round, Stroke::new(1.0, fade(v.t.on, 0.07)), StrokeKind::Inside)),
                ]),
            );
            self.y += 18.0;
        }
    }

    fn back(&mut self, v: &View, ui: &Ui, h: f32) -> Rect {
        self.row(v, ui);
        let r = rr(self.x, self.y - 3.0, self.w, h + 6.0);
        // A soft light under the row the mouse is on.
        if ui.rect_contains_pointer(r) {
            fill(ui.painter(), r.shrink2(vec2(6.0, 0.0)), 14.0, v.t.veil(0.025));
        }
        rr(self.x, self.y, self.w, h)
    }

    // A new card with its name at the top.
    fn title(&mut self, v: &View, ui: &Ui, s: &str) {
        self.close(v, ui);
        if self.q.is_empty() {
            self.open(ui);
            let p = ui.painter();
            fill(p, rr(self.x + 18.0, self.y + 6.0, 3.5, 17.0), 1.75, v.t.primary);
            text(p, pos2(self.x + 31.0, self.y + 14.5), Align2::LEFT_CENTER, s, st(15.4375, 600, v.t.on).gap(0.2));
            self.y += 34.0;
        }
    }

    // A name over things that carry their own cards.
    fn heading(&mut self, v: &View, ui: &Ui, s: &str) {
        self.close(v, ui);
        if self.q.is_empty() {
            text(ui.painter(), pos2(self.x + 4.0, self.y + 12.0), Align2::LEFT_CENTER, s, st(15.4375, 600, fade(v.t.on_var, 0.85)).gap(0.2));
            self.y += 36.0;
        }
    }

    fn names(&self, v: &View, ui: &Ui, x: f32, width: f32, name: &str, desc: &str) -> f32 {
        let p = ui.painter();
        text(p, pos2(x, self.y + 19.5), Align2::LEFT_CENTER, name, st(15.4375, 400, v.t.on));
        if desc.is_empty() {
            return 39.0;
        }
        let g = lay(p, desc, &st(14.25, 400, v.t.outline), width, 3, Some(18.0), Align::LEFT);
        let h = g.size().y;
        p.galley(pos2(x, self.y + 31.0), g, v.t.outline);
        41.0 + h
    }

    fn toggle(&mut self, v: &View, ui: &Ui, name: &str, desc: &str, on: bool) -> bool {
        if !self.wants(name, desc) {
            return false;
        }
        let g = lay(ui.painter(), desc, &st(14.25, 400, v.t.outline), self.w - 98.0, 3, Some(18.0), Align::LEFT);
        let h = if desc.is_empty() { 52.0 } else { 41.0 + g.size().y };
        self.back(v, ui, h);
        if desc.is_empty() {
            text(ui.painter(), pos2(self.x + 16.0, self.y + 26.0), Align2::LEFT_CENTER, name, st(15.4375, 400, v.t.on));
        } else {
            self.names(v, ui, self.x + 16.0, self.w - 98.0, name, desc);
        }
        let hit = v.switch(ui, pos2(self.x + self.w - 68.0, self.y + h / 2.0 - 16.0), ("set", name, self.n), on);
        self.y += h + 6.0;
        hit
    }

    // Name and value, the slider, and words under it that can be clicked.
    fn slide(&mut self, v: &View, ui: &Ui, name: &str, val: f32, lo: f32, hi: f32, step: f32, unit: &str, marks: &[(f32, &str)]) -> Option<f32> {
        if !self.wants(name, "") {
            return None;
        }
        self.back(v, ui, 96.0);
        let p = ui.painter();
        self.names(v, ui, self.x + 16.0, 300.0, name, "");
        let shown = if unit == "s" && val == 0.0 { "Off".into() } else { format!("{}{unit}", (val * 10.0).round() / 10.0) };
        let k = (val - lo) / (hi - lo);
        let rest = marks.iter().find(|m| m.1 == "Default").map(|m| m.0);
        let away = rest.is_some_and(|m| (m - k).abs() * (hi - lo) > step * 0.6);
        v.value(p, pos2(self.x + self.w - 16.0, self.y + 20.5), &shown, away, v.held(ui, ("set", name, self.n)));
        let r = rr(self.x + 16.0, self.y + 36.0, self.w - 32.0, 28.0);
        let mut got = None;
        for (i, (m, s)) in marks.iter().enumerate() {
            let (at, a) = if *m <= 0.0 { (r.left(), Align2::LEFT_CENTER) } else if *m >= 1.0 { (r.right(), Align2::RIGHT_CENTER) } else { (slide_x(r, *m), Align2::CENTER_CENTER) };
            let here = (m - k).abs() * (hi - lo) < step * 0.6;
            let w = line(p, s, &st(13.0625, 500, v.t.on)).size().x;
            let b = a.anchor_rect(Rect::from_min_size(pos2(at, self.y + 77.0), vec2(w, 20.0)));
            let x = hit(ui, b.expand(4.0), ("mark", name, i, self.n));
            text(p, pos2(at, self.y + 77.0), a, s, st(13.0625, 500, if here { v.t.primary } else if x.hovered() { v.t.on } else { v.t.outline }));
            if x.clicked() {
                got = Some(*m);
            }
        }
        let dots: Vec<f32> = marks.iter().map(|m| m.0).filter(|m| *m > 0.0 && *m < 1.0).collect();
        let got = v.slider(ui, r, ("set", name, self.n), k, &Slide { marks: &dots, show: &shown, rest, ..Default::default() }).or(got);
        self.y += 102.0;
        got.map(|k| ((lo + k * (hi - lo)) / step).round() * step).filter(|n| *n != val)
    }

    // Two columns: the name at the left and a list at the right.
    fn choose(&mut self, v: &mut View, ui: &Ui, name: &str, desc: &str, items: &[&str], sel: usize) -> Option<usize> {
        if !self.wants(name, desc) {
            return None;
        }
        let h = if desc.is_empty() { 63.0 } else { 41.0 + lay(ui.painter(), desc, &st(14.25, 400, v.t.outline), self.w - 284.0, 3, Some(18.0), Align::LEFT).size().y }.max(63.0);
        self.back(v, ui, h);
        if desc.is_empty() {
            text(ui.painter(), pos2(self.x + 16.0, self.y + h / 2.0), Align2::LEFT_CENTER, name, st(15.4375, 400, v.t.on));
        } else {
            self.names(v, ui, self.x + 16.0, self.w - 284.0, name, desc);
        }
        let r = rr(self.x + self.w - 252.0, self.y + h / 2.0 - 20.5, 236.0, 41.0);
        let list: Vec<String> = items.iter().map(|s| s.to_string()).collect();
        self.y += h + 6.0;
        v.dropdown(ui, r, ("set", name, self.n), &list, sel)
    }

    // A name with one or two buttons; answers which was pressed.
    fn pair(&mut self, v: &View, ui: &Ui, name: &str, desc: &str, first: &str, second: &str) -> Option<usize> {
        if !self.wants(name, desc) {
            return None;
        }
        let r = self.back(v, ui, 60.0);
        let cy = r.center().y;
        let mut got = None;
        let mut right = r.right() - 16.0;
        for (i, label, kind) in [(1, second, Btn::Soft), (0, first, Btn::Primary)] {
            if label.is_empty() {
                continue;
            }
            let w = v.btn_w(ui, label, 16.625);
            if v.button(ui, rr(right - w, cy - 20.0, w, 40.0), ("pair", name, i), label, 16.625, kind).clicked() {
                got = Some(i);
            }
            right -= w + 12.0;
        }
        if desc.is_empty() {
            text(ui.painter(), pos2(r.left() + 16.0, cy), Align2::LEFT_CENTER, name, st(15.4375, 400, v.t.on));
        } else {
            text(ui.painter(), pos2(r.left() + 16.0, r.top() + 20.5), Align2::LEFT_CENTER, name, st(15.4375, 400, v.t.on));
            text_dots(ui.painter(), pos2(r.left() + 16.0, r.top() + 29.0), right - r.left() - 20.0, desc, st(14.25, 400, v.t.outline));
        }
        self.y += 66.0;
        got
    }

    // A service with its mark and one strong button.
    fn service(&mut self, v: &View, ui: &Ui, ic: &str, name: &str, label: &str) -> bool {
        if !self.wants(name, "import playlist") {
            return false;
        }
        let r = self.back(v, ui, 60.0);
        icon(ui.painter(), ic, pos2(r.left() + 28.0, r.center().y), 20.0, v.t.on);
        text(ui.painter(), pos2(r.left() + 50.0, r.center().y), Align2::LEFT_CENTER, name, st(15.4375, 500, v.t.on));
        let w = v.btn_w(ui, label, 16.625) + 8.0;
        self.y += 66.0;
        v.button(ui, rr(r.right() - 16.0 - w, r.center().y - 20.0, w, 40.0), ("svc", name), label, 16.625, Btn::Primary).clicked()
    }

    // An icon, two lines and a button.
    fn action(&mut self, v: &View, ui: &Ui, ic: &str, name: &str, desc: &str, label: &str) -> bool {
        if !self.wants(name, desc) {
            return false;
        }
        let r = self.back(v, ui, 60.0);
        let p = ui.painter();
        icon(p, ic, pos2(r.left() + 32.0, r.center().y), 20.0, v.t.on_var);
        text(p, pos2(r.left() + 60.0, r.top() + 20.5), Align2::LEFT_CENTER, name, st(15.4375, 400, v.t.on));
        text_dots(p, pos2(r.left() + 60.0, r.top() + 29.0), r.width() - 190.0, desc, st(14.25, 400, v.t.outline));
        self.y += 66.0;
        !label.is_empty() && v.button_right(ui, ("action", name), r.right() - 16.0, r.center().y, label, 14.25, Btn::Soft).0.clicked()
    }

    // Small cards in a grid; answers with the pressed one.
    fn cards(&mut self, v: &View, ui: &Ui, name: &str, n: usize, cols: usize, h: f32, on: impl Fn(usize) -> bool, draw: impl Fn(&Painter, Rect, usize, bool)) -> Option<usize> {
        let w = (self.w - 32.0 - (cols - 1) as f32 * 10.0) / cols as f32;
        let mut got = None;
        for i in 0..n {
            let r = rr(self.x + 16.0 + (i % cols) as f32 * (w + 10.0), self.y + (i / cols) as f32 * (h + 10.0), w, h);
            let x = hit(ui, r, (name, i, "card"));
            let hov = ui.ctx().animate_bool_with_time(x.id.with("h"), x.hovered(), 0.15);
            let p = ui.painter();
            let a = on(i);
            fill(p, r, 16.0, if a { fade(v.t.accent, 0.2) } else { fade(v.t.container, 0.2) });
            fill(p, r, 16.0, v.t.veil(0.04 * hov));
            stroke(p, r, 16.0, if a { 2.0 } else { 1.0 }, if a { mix(v.t.accent, v.t.primary, 0.25) } else { v.t.line });
            draw(p, r, i, a);
            if x.clicked() {
                got = Some(i);
            }
        }
        self.y += n.div_ceil(cols) as f32 * (h + 10.0) + 6.0;
        got
    }

    // Words in the middle of the card, as many lines as they need.
    fn middle(&mut self, p: &Painter, s: &str, look: crate::gfx::Style, step: f32) {
        let g = lay(p, s, &look, self.w - 48.0, 4, Some(step), Align::Center);
        let h = g.size().y;
        p.galley(pos2(self.x + self.w / 2.0, self.y), g, look.c);
        self.y += h;
    }

    fn label(&mut self, v: &View, ui: &Ui, name: &str, desc: &str) -> bool {
        if !self.wants(name, desc) {
            return false;
        }
        self.row(v, ui);
        text(ui.painter(), pos2(self.x + 16.0, self.y + 21.0), Align2::LEFT_CENTER, name, st(15.4375, 400, v.t.on));
        self.y += 40.0;
        if !desc.is_empty() {
            text(ui.painter(), pos2(self.x + 16.0, self.y), Align2::LEFT_CENTER, desc, st(14.25, 400, v.t.outline));
            self.y += 20.0;
        }
        true
    }
}

impl View {
    pub fn settings_page(&mut self, ui: &mut Ui, core: &Core, l: &Lay) {
        let r = l.main;
        // Narrow windows drop the side margins first.
        let m = ((r.width() - 830.0) / 2.0).clamp(12.0, 68.0);
        let nav = rr(r.left() + m, r.top() + 52.0, 235.0, 648.0);
        let clip = r;
        self.scrolled(ui, Rect::from_min_max(nav.min, pos2(nav.right(), r.bottom())), Rect::from_min_max(pos2(nav.left(), r.top()), pos2(nav.right(), r.bottom())), "set-nav", None, |v, ui, y| {
            v.settings_nav(ui, pos2(nav.left(), y))
        });
        let px = nav.right() + 20.0;
        let pw = r.right() - m - 5.0 - px;
        let area = Rect::from_min_max(pos2(px, r.top() + 52.0), pos2(px + pw, r.bottom()));
        let key = format!("set-{}", self.set_tab);
        self.scrolled(ui, area, Rect::from_min_max(pos2(px - 6.0, clip.top()), clip.max), &key, Some(r.right() - 5.0), |v, ui, y| {
            let q = v.set_query.trim().to_lowercase();
            // One readable column: on wide windows the controls stay near their names.
            let cw = (pw - 12.0).min(880.0);
            let mut f = Form { x: px + 6.0 + (pw - 12.0 - cw) / 2.0, w: cw, y, q, found: 0, n: 0, group: None };
            // The menu already names the page; the header says what is in it.
            let (ic, lead) = if f.q.is_empty() { (TABS[v.set_tab].2, TABS[v.set_tab].3.to_string()) } else { ("search", format!("Settings that match \"{}\"", v.set_query.trim())) };
            v.settings_lead(ui, pos2(f.x, y), f.w, ic, &lead);
            f.y += 58.0;
            if f.q.is_empty() {
                v.settings_tab(ui, core, &mut f, v.set_tab);
                f.close(v, ui);
            } else {
                for i in shown().filter(|i| *i != ABOUT) {
                    v.settings_tab(ui, core, &mut f, i);
                    f.close(v, ui);
                }
                if f.found == 0 {
                    text(ui.painter(), pos2(px + pw / 2.0, f.y + 60.0), Align2::CENTER_CENTER, "No settings found", st(15.4, 400, v.t.outline));
                }
            }
            f.y + 30.0 - y
        });
    }

    fn settings_nav(&mut self, ui: &mut Ui, at: Pos2) -> f32 {
        let p = ui.painter().clone();
        // The places come first, so the drop lies under the names.
        let tabs: Vec<usize> = shown().collect();
        let mut y = at.y + 52.0;
        let spots: Vec<Rect> = tabs
            .iter()
            .enumerate()
            .map(|(n, &i)| {
                if !TABS[i].0.is_empty() {
                    y += if n == 0 { 43.0 } else { 39.0 };
                }
                y += 48.0;
                rr(at.x + 8.0, y - 48.0, 219.0, 46.0)
            })
            .collect();
        let tall = y + 13.0 - at.y;
        fill(&p, rr(at.x, at.y, 235.0, tall), 24.0, fade(self.t.panel, 0.2));
        let s = rr(at.x + 16.0, at.y + 10.0, 203.0, 42.0);
        fill(&p, s, 21.0, self.t.raised());
        icon(&p, "search", pos2(s.left() + 25.0, s.center().y), 18.0, self.t.on_var);
        let mut q = std::mem::take(&mut self.set_query);
        self.field(ui, Rect::from_min_max(pos2(s.left() + 44.0, s.top()), pos2(s.right() - 16.0, s.bottom())), "set-find", &mut q, "Search settings...", 15.4, 400);
        self.set_query = q;
        let here = tabs.iter().position(|i| *i == self.set_tab).unwrap_or(0);
        let goal = self.set_query.is_empty().then(|| (self.set_tab, spots[here]));
        let drop = self.water(ui, "settings", goal, spots[0].union(spots[tabs.len() - 1]), Water::Tint);
        let mut y = at.y + 52.0;
        for (n, &i) in tabs.iter().enumerate() {
            let (group, name, ic, _) = TABS[i];
            if !group.is_empty() {
                y += if n == 0 { 18.0 } else { 14.0 };
                text(&p, pos2(at.x + 26.0, y + 8.5), Align2::LEFT_CENTER, &group.to_uppercase(), st(13.0625, 700, fade(self.t.on_var, 0.65)).gap(1.045));
                y += 25.0;
            }
            let b = spots[n];
            let x = hit(ui, b, ("set-nav", i));
            let h = ui.ctx().animate_bool_with_time(x.id.with("h"), x.hovered(), 0.15);
            let wet = drop.over(b);
            fill(&p, b, 23.0, fade(self.t.on, 0.06 * h * (1.0 - wet)));
            let box_r = rr(b.left() + 8.0, b.top() + 8.0, 30.0, 30.0);
            fill(&p, box_r, 10.0 + 5.0 * h.max(wet), mix(fade(self.t.primary, 0.12), self.t.primary, wet));
            icon(&p, ic, box_r.center(), 18.0, mix(self.t.primary, self.t.on_primary, wet));
            text(&p, pos2(b.left() + 50.0, b.center().y), Align2::LEFT_CENTER, name, st(16.625, 500, mix(self.t.on_var, self.t.on, h.max(wet))));
            if x.clicked() {
                self.set_tab = i;
                self.set_query.clear();
                self.to_top(&format!("set-{i}"));
            }
            y += 48.0;
        }
        tall + 6.0
    }

    // The line at the top of the pane: what this page holds, with its mark, over a
    // hairline that starts with a short stroke of the accent color.
    fn settings_lead(&self, ui: &Ui, at: Pos2, w: f32, ic: &str, lead: &str) {
        let p = ui.painter();
        let b = rr(at.x + 4.0, at.y + 4.0, 34.0, 34.0);
        fill(p, b, 11.0, fade(self.t.primary, 0.16));
        icon(p, ic, b.center(), 18.0, self.t.primary);
        text_dots(p, pos2(b.right() + 14.0, b.center().y - 10.0), w - 60.0, lead, st(16.0, 500, self.t.on_var));
        fill(p, rr(at.x + 4.0, at.y + 48.0, w - 8.0, 1.0), 0.5, fade(self.t.on, 0.07));
        fill(p, rr(at.x + 4.0, at.y + 47.5, 56.0, 2.0), 1.0, self.t.primary);
    }

    fn settings_tab(&mut self, ui: &Ui, core: &Core, f: &mut Form, tab: usize) {
        match tab {
            0 => self.set_interface(ui, core, f),
            1 => self.set_theme(ui, core, f),
            2 => self.set_banners(ui, core, f),
            3 => self.set_tracks(ui, core, f),
            4 => self.set_links(ui, core, f),
            5 => self.set_storage(ui, core, f),
            6 => self.set_startup(ui, core, f),
            7 => self.set_advanced(ui, core, f),
            ACCOUNT => self.set_account(ui, core, f),
            _ => self.set_about(ui, core, f),
        }
    }

    fn set_interface(&mut self, ui: &Ui, core: &Core, f: &mut Form) {
        let s = &core.lib.settings;
        f.title(self, ui, "Size");
        if let Some(v) = f.slide(self, ui, "UI scale", s.ui_scale, 70.0, 150.0, 5.0, "%", &[(0.0, "Compact"), (0.375, "Default"), (1.0, "Large")]) {
            self.set(move |s| s.ui_scale = v);
        }
        if let Some(v) = f.slide(self, ui, "Font scale", s.font_scale, 80.0, 130.0, 5.0, "%", &[(0.0, "Small"), (0.4, "Default"), (1.0, "Large")]) {
            self.set(move |s| s.font_scale = v);
        }
        let names: Vec<&str> = tongue::LANGS.iter().map(|l| l.1).collect();
        f.title(self, ui, "Language");
        if let Some(i) = f.choose(self, ui, "Interface language", "Translated online once, then kept on this computer", &names, tongue::LANGS.iter().position(|l| l.0 == s.lang).unwrap_or(0)) {
            self.set(move |s| s.lang = tongue::LANGS[i].0.into());
        }
        if let Some(i) = f.choose(self, ui, "Lyrics translation language", "The language the translate button turns lyrics into", &names, tongue::LANGS.iter().position(|l| l.0 == s.lyric_lang).unwrap_or(0)) {
            self.core(move |c| {
                c.lib.settings.lyric_lang = tongue::LANGS[i].0.into();
                c.retranslate();
                c.touch();
            });
        }
        let fonts = ["google", "sf", "system"];
        f.title(self, ui, "Look");
        if let Some(i) = f.choose(self, ui, "Interface font", "SF Pro is loaded from fonts.cdnfonts.com when selected", &["Google Sans", "SF Pro", "System"], fonts.iter().position(|p| *p == s.font).unwrap_or(0)) {
            self.set(move |s| s.font = fonts[i].into());
        }
        if let Some(i) = f.choose(self, ui, "Icon style", "Choose the icon pack used across navigation and player controls", &packs::PACKS.map(|p| p.1), packs::PACKS.iter().position(|p| p.0 == s.icon_pack).unwrap_or(0)) {
            self.set(move |s| s.icon_pack = packs::PACKS[i].0.into());
        }
        let pos = ["left", "middle", "right"];
        f.title(self, ui, "Search");
        if let Some(i) = f.choose(self, ui, "Position of searchbar", "", &["Left", "Middle", "Right"], pos.iter().position(|p| *p == s.search_pos).unwrap_or(1)) {
            self.set(move |s| s.search_pos = pos[i].into());
        }
        let eng = ["all", "youtube", "ytmusic", "soundcloud"];
        if let Some(i) = f.choose(self, ui, "Search engine", "Where songs are searched", &["All sources", "YouTube", "YouTube Music", "SoundCloud"], eng.iter().position(|p| *p == s.engine).unwrap_or(0)) {
            self.set(move |s| s.engine = eng[i].into());
        }
        f.title(self, ui, "Layout");
        if f.toggle(self, ui, "Collapse sidebar", "Show only the icons", s.sidebar_collapsed) {
            self.set(|s| s.sidebar_collapsed ^= true);
        }
        if f.toggle(self, ui, "Show song panel", "Cover and lyrics at the right side", s.right_panel) {
            self.set(|s| s.right_panel ^= true);
        }
        let sf = ["glass", "solid", "clear"];
        if let Some(i) = f.choose(self, ui, "Sidebar surface", "", &["Glass", "Solid", "Clear"], sf.iter().position(|p| *p == s.sb_surface).unwrap_or(0)) {
            self.set(move |s| s.sb_surface = sf[i].into());
        }
        if f.label(self, ui, "App icon", "") {
            let t = self.t;
            let now = s.app_icon.clone();
            if let Some(i) = f.cards(self, ui, "logo", LOGOS.len(), 7, 66.0, |i| LOGOS[i].0 == now, |p, r, i, _| {
                let _ = t;
                logo(p, LOGOS[i].0, Rect::from_center_size(r.center(), Vec2::splat(46.0)), 12.0);
            }) {
                self.set(move |s| s.app_icon = LOGOS[i].0.into());
                self.acts.push(Act::Icon);
            }
        }
    }

    fn set_theme(&mut self, ui: &Ui, core: &Core, f: &mut Form) {
        let s = &core.lib.settings;
        let p = ui.painter();
        if f.wants("Appearance", "theme light dark black grey system album classic") {
            let gw = f.w;
            let x = f.x;
            let w = (gw - 38.0 - 28.0) / 3.0;
            // Cards are as tall as their preview and longest note, so wide windows leave no empty floor.
            let desc = PRESETS.iter().map(|q| lay(p, q.2, &st(14.25, 400, self.t.on_var), w - 30.0, 3, Some(19.95), Align::LEFT).size().y).fold(0.0, f32::max);
            let ch = preview_h(w) + 11.0 + 37.5 + desc + 16.0;
            let rows = PRESETS.len().div_ceil(3) as f32;
            fill(p, rr(x, f.y - 6.0, gw, 80.0 + rows * (ch + 14.0)), 28.0, fade(self.t.container, 0.2));
            icon(p, "c-theme", pos2(x + 32.0, f.y + 24.0), 18.0, self.t.on_var);
            text(p, pos2(x + 53.0, f.y + 24.0), Align2::LEFT_CENTER, "APPEARANCE", st(15.4375, 700, self.t.on).gap(2.0));
            text(p, pos2(x + 23.0, f.y + 49.0), Align2::LEFT_CENTER, "Pick a theme. It applies straight away and is saved with your settings.", st(15.4375, 400, self.t.on_var));
            for (i, (id, name, desc)) in PRESETS.iter().enumerate() {
                let r = rr(x + 19.0 + (i % 3) as f32 * (w + 14.0), f.y + 74.0 + (i / 3) as f32 * (ch + 14.0), w, ch);
                if self.preset_card(ui, s, r, id, name, desc) {
                    self.set(move |s| s.preset = id.to_string());
                }
            }
            f.y += 80.0 + rows * (ch + 14.0);
        }
        f.title(self, ui, "Player bar");
        if f.label(self, ui, "Player bar", "A glass bar that floats over the bottom edge, or one along the whole width") {
            const B: [(&str, &str); 2] = [("float", "Floating"), ("full", "Full width")];
            let (t, now) = (self.t, s.bar.clone());
            if let Some(i) = f.cards(self, ui, "bar", 2, 2, 118.0, |i| B[i].0 == now || i == 0 && now != "full", |p, r, i, on| bar_card(p, r, i == 1, on, B[i].1, &t)) {
                self.set(move |s| s.bar = B[i].0.into());
            }
        }
        f.title(self, ui, "Color");
        if f.label(self, ui, "Palette style", "How strongly the accent colors the app") {
            let (t, now) = (self.t, s.palette.clone());
            let looks: Vec<Theme> = PALETTES.iter().map(|q| Theme::new(&Settings { palette: q.0.into(), ..s.clone() }, None, false)).collect();
            if let Some(i) = f.cards(self, ui, "palette", PALETTES.len(), 5, 78.0, |i| PALETTES[i].0 == now, |p, r, i, _| {
                let c = pos2(r.center().x, r.top() + 29.0);
                p.circle_filled(c, 17.0, looks[i].primary);
                p.circle_filled(c + vec2(11.0, 9.0), 7.0, looks[i].highest);
                text(p, pos2(c.x, r.bottom() - 16.0), Align2::CENTER_CENTER, PALETTES[i].1, st(12.0, 600, t.on));
            }) {
                self.set(move |s| s.palette = PALETTES[i].0.into());
            }
        }
        if f.label(self, ui, "Accent color", "") {
            const C: [&str; 12] = ["#3953c6", "#2e9bff", "#00b8d4", "#00bfa5", "#34c759", "#c0ca33", "#ffb300", "#ff7043", "#ef5350", "#ec407a", "#ab47bc", "#7e57c2"];
            for (i, c) in C.iter().enumerate() {
                let r = Rect::from_center_size(pos2(f.x + 36.0 + i as f32 * 43.0, f.y + 16.0), Vec2::splat(32.0));
                let x = hit(ui, r, ("accent", i));
                let col = hex(c).unwrap();
                let p = ui.painter();
                p.circle_filled(r.center(), if x.hovered() { 17.0 } else { 15.0 }, col);
                if s.accent.eq_ignore_ascii_case(c) {
                    p.circle_stroke(r.center(), 19.0, Stroke::new(2.0, self.t.on));
                    icon(p, "check", r.center(), 15.0, Color32::WHITE);
                }
                if x.clicked() {
                    self.set(move |s| s.accent = C[i].into());
                }
            }
            f.y += 46.0;
            // Any other color by hue.
            let (h, _, _) = to_hsl(hex(&s.accent).unwrap_or_default());
            let r = rr(f.x + 16.0, f.y, f.w - 32.0, 22.0);
            let stops: Vec<(f32, Color32)> = (0..=12).map(|i| (i as f32 / 12.0, hsl(i as f32 * 30.0, 0.7, 0.55))).collect();
            let x = ui.interact(r, ui.scope_id().with("hue"), Sense::click_and_drag()).on_hover_cursor(CursorIcon::PointingHand);
            let hot = ui.ctx().animate_bool_with_time(x.id.with("h"), x.hovered() || x.dragged(), 0.16);
            hgrad(ui.painter(), r.shrink2(vec2(0.0, 7.0 - hot)), 4.0 + hot, &stops);
            let k = pos2(r.left() + 8.0 + h / 360.0 * (r.width() - 16.0), r.center().y);
            ui.painter().circle_filled(k, 10.0 + 7.0 * hot, fade(hsl(h, 0.7, 0.55), 0.25 * hot));
            shadow(ui.painter(), Rect::from_center_size(k, Vec2::splat(20.0)), 10.0, 2.0, 8.0, 0.0, black(0.4));
            ui.painter().circle_filled(k, 10.0, Color32::WHITE);
            ui.painter().circle_filled(k, 7.0, hsl(h, 0.7, 0.55));
            if let Some(q) = x.interact_pointer_pos().filter(|_| x.is_pointer_button_down_on()) {
                let h = ((q.x - r.left() - 8.0) / (r.width() - 16.0)).clamp(0.0, 1.0) * 359.0;
                self.set(move |s| s.accent = to_hex(hsl(h, 0.56, 0.5)));
            }
            f.y += 36.0;
        }
        if let Some(v) = f.slide(self, ui, "Color intensity", s.intensity, 0.0, 150.0, 5.0, "%", &[(0.0, "Mono"), (0.6667, "Default"), (1.0, "Vivid")]) {
            self.set(move |s| s.intensity = v);
        }
        if let Some(v) = f.slide(self, ui, "Brightness", s.brightness, 0.0, 100.0, 5.0, "%", &[(0.0, "Darker"), (0.5, "Default"), (1.0, "Lighter")]) {
            self.set(move |s| s.brightness = v);
        }
        if f.toggle(self, ui, "Accent from cover", "Follow the colors of the song that is playing", s.accent_from_cover) {
            self.set(|s| s.accent_from_cover ^= true);
        }
        if f.toggle(self, ui, "Tint background", "Mix the accent color into the panels", s.tint_bg) {
            self.set(|s| s.tint_bg ^= true);
        }
        f.title(self, ui, "Readability");
        if f.toggle(self, ui, "High contrast text", "Brighter names and descriptions", s.contrast) {
            self.set(|s| s.contrast ^= true);
        }
    }

    // A small drawing of the app in the theme's own colors.
    fn preset_card(&self, ui: &Ui, s: &Settings, r: Rect, id: &str, name: &str, desc: &str) -> bool {
        let on = s.preset == id;
        let x = hit(ui, r, ("preset", id));
        let h = ui.ctx().animate_bool_with_time(x.id.with("h"), x.hovered(), 0.15);
        let p = ui.painter();
        let edge = self.t.accent;
        if on {
            shadow(p, r, 20.0, 10.0, 26.0, -8.0, fade(edge, 0.3));
        }
        fill(p, r, 20.0, if on { fade(mix(self.t.container, edge, 0.35), 0.35) } else { fade(self.t.container, 0.2) });
        fill(p, r, 20.0, self.t.veil(0.03 * h));
        stroke(p, r, 20.0, if on { 2.0 } else { 1.0 }, if on { edge } else { self.t.line });
        let m = rr(r.left() + 11.0, r.top() + 11.0, r.width() - 22.0, preview_h(r.width()));
        mini_app(p, m, id, edge);
        if id == "system" {
            // The light half sits behind a slanted cut.
            let step = 1.0 / p.ctx().pixels_per_point();
            for i in 0..(m.height() / step) as usize {
                let y = m.top() + i as f32 * step;
                let k = m.left() + m.width() * (0.64 - 0.26 * (y - m.top()) / m.height());
                let cut = Rect::from_min_max(pos2(k, y), pos2(m.right(), y + step)).intersect(p.clip_rect());
                if cut.is_positive() {
                    mini_app(&p.with_clip_rect(cut), m, "light", edge);
                }
            }
        }
        if on {
            let c = pos2(m.right() - 20.0, m.top() + 20.0);
            p.circle_filled(c, 12.0, edge);
            icon(p, "check", c, 13.0, Color32::WHITE);
        }
        text(p, pos2(r.left() + 15.0, m.bottom() + 23.0), Align2::LEFT_CENTER, name, st(17.8, 700, self.t.on));
        let g = lay(p, desc, &st(14.25, 400, self.t.on_var), r.width() - 30.0, 3, Some(19.95), Align::LEFT);
        p.galley(pos2(r.left() + 15.0, m.bottom() + 37.5), g, self.t.on_var);
        x.clicked()
    }

    fn set_banners(&mut self, ui: &Ui, core: &Core, f: &mut Form) {
        let s = &core.lib.settings;
        f.title(self, ui, "Song panel banner");
        if f.toggle(self, ui, "Enable banners", "Show the cover art behind the song panel", s.banner_on) {
            self.set(|s| s.banner_on ^= true);
        }
        let file = |p: &str| std::path::Path::new(p).file_name().map(|n| n.to_string_lossy().into_owned()).unwrap_or_default();
        let now = if s.banner_media.is_empty() { "Pictures, GIFs and videos work".to_string() } else { file(&s.banner_media) };
        let back = if s.banner_media.is_empty() { "" } else { "Reset to track art" };
        match f.pair(self, ui, "Banner media", &now, "Choose file", back) {
            Some(0) => self.acts.push(Act::Pick(5)),
            Some(_) => self.set(|s| s.banner_media.clear()),
            None => {}
        }
        let fits = ["fit", "zoom", "stretch"];
        if s.banner_on && let Some(i) = f.choose(self, ui, "Banner fit", "", &["Fit", "Zoom", "Stretch"], fits.iter().position(|p| *p == s.banner_fit).unwrap_or(1)) {
            self.set(move |s| s.banner_fit = fits[i].into());
        }
        if s.banner_on && let Some(v) = f.slide(self, ui, "Banner blur", s.banner_blur, 0.0, 12.0, 1.0, "px", &[(0.0, "0px"), (0.25, "3px"), (1.0, "12px")]) {
            self.set(move |s| s.banner_blur = v);
        }
        if s.banner_on && let Some(v) = f.slide(self, ui, "Banner opacity", s.banner_opacity, 20.0, 100.0, 5.0, "%", &[(0.0, "20%"), (1.0, "100%")]) {
            self.set(move |s| s.banner_opacity = v);
        }
        if s.banner_on && let Some(v) = f.slide(self, ui, "Banner fade", s.banner_fade, 0.0, 200.0, 10.0, "%", &[(0.0, "Top"), (0.5, "Default"), (1.0, "Deep")]) {
            self.set(move |s| s.banner_fade = v);
        }
        let now = if s.bg_media.is_empty() { "Shown behind the whole window".to_string() } else { file(&s.bg_media) };
        let back = if s.bg_media.is_empty() { "" } else { "Remove" };
        f.title(self, ui, "Window background");
        match f.pair(self, ui, "Background media", &now, "Choose file", back) {
            Some(0) => self.acts.push(Act::Pick(6)),
            Some(_) => self.set(|s| s.bg_media.clear()),
            None => {}
        }
        if !s.bg_media.is_empty() && let Some(v) = f.slide(self, ui, "Background opacity", s.bg_opacity, 5.0, 100.0, 5.0, "%", &[(0.0, "5%"), (1.0, "100%")]) {
            self.set(move |s| s.bg_opacity = v);
        }
        if !s.bg_media.is_empty() && let Some(v) = f.slide(self, ui, "Background blur", s.bg_blur, 0.0, 40.0, 1.0, "px", &[(0.0, "0px"), (0.5, "20px"), (1.0, "40px")]) {
            self.set(move |s| s.bg_blur = v);
        }
        if f.toggle(self, ui, "Cover background", "Uses a blurred version of the current cover as the background", s.cover_bg_on) {
            self.set(|s| s.cover_bg_on ^= true);
        }
        if s.cover_bg_on && let Some(v) = f.slide(self, ui, "Cover background brightness", s.cover_bg, 5.0, 100.0, 5.0, "%", &[(0.0, "5%"), (0.4211, "Default"), (1.0, "100%")]) {
            self.set(move |s| s.cover_bg = v);
        }
    }

    fn set_tracks(&mut self, ui: &Ui, core: &Core, f: &mut Form) {
        let s = &core.lib.settings;
        f.title(self, ui, "Playback");
        if f.toggle(self, ui, "Song only", "Skip story intros, skits and talking in music videos, so you only hear the song", s.song_only) {
            self.set(|s| s.song_only ^= true);
        }
        if f.toggle(self, ui, "Autoplay similar songs", "Keep playing when the queue ends", s.autoplay) {
            self.core(|c| {
                c.lib.settings.autoplay ^= true;
                c.replan();
                c.touch();
            });
        }
        f.title(self, ui, "Search & library");
        if f.toggle(self, ui, "Show artists in search", "The best matching artist on top of the results", s.search_artists) {
            self.set(|s| s.search_artists ^= true);
        }
        if f.toggle(self, ui, "Show Library in the sidebar", "Music files from this computer", s.show_local) {
            self.set(|s| s.show_local ^= true);
        }
        if f.toggle(self, ui, "Allow explicit songs", "Off: songs marked E are hidden and skipped", s.explicit) {
            self.set(|s| s.explicit ^= true);
        }
        if f.label(self, ui, "Blocked artists & tracks", "Blocked items are hidden from recommendations and auto-skipped") {
            self.blocked(ui, core, f);
        }
        f.title(self, ui, "Sound");
        if f.toggle(self, ui, "Save sound settings", "Automatically save High Quality, effects and the equalizer", s.persist_sound) {
            self.set(|s| s.persist_sound ^= true);
        }
        if let Some(v) = f.slide(self, ui, "Crossfade", s.crossfade, 0.0, 12.0, 1.0, "s", &[(0.0, "Off"), (0.5, "6s"), (1.0, "12s")]) {
            self.core(move |c| {
                c.lib.settings.crossfade = v;
                c.eng.set_crossfade(v);
                c.touch();
            });
        }
        if self.devices.is_empty() {
            self.devices = std::iter::once("System default".to_string()).chain(audio::output_devices()).collect();
        }
        let list: Vec<String> = self.devices.clone();
        let names: Vec<&str> = list.iter().map(String::as_str).collect();
        let sel = list.iter().position(|d| *d == s.output).unwrap_or(0);
        if let Some(i) = f.choose(self, ui, "Output device", "Where the music plays", &names, sel) {
            let d = if i == 0 { String::new() } else { list[i].clone() };
            self.core(move |c| {
                c.eng.set_device(&d);
                c.lib.settings.output = d;
                c.touch();
            });
        }
        f.title(self, ui, "Lyrics & player");
        if let Some(i) = f.choose(self, ui, "Lyrics highlight", "Color the sung part word by word or by line", &["Word by word", "Line by line"], (s.lyrics_mode != "word") as usize) {
            self.set(move |s| s.lyrics_mode = ["word", "line"][i].into());
        }

        let (t, time) = (self.t, self.flow as f32);
        if f.label(self, ui, "Progress bar style", "How the timeline in the player bar looks") {
            const P: [(&str, &str); 5] = [("wave", "Wave"), ("line", "Line"), ("neon", "Neon"), ("dots", "Dots"), ("pulse", "Pulse")];
            let now = s.progress_style.clone();
            if let Some(i) = f.cards(self, ui, "progress", P.len(), 3, 73.0, |i| P[i].0 == now, |p, r, i, _| {
                let (a, b, y) = (r.left() + 20.0, r.right() - 20.0, r.top() + 28.0);
                let m = egui::lerp(a..=b, 0.6);
                let rail = |h: f32| fill(p, Rect::from_min_max(pos2(a, y - h / 2.0), pos2(b, y + h / 2.0)), h / 2.0, t.track());
                match i {
                    0 => {
                        let pts = (0..=40).map(|k| pos2(egui::lerp(a..=m, k as f32 / 40.0), y + (k as f32 * 0.55 + time * 2.0).sin() * 3.0)).collect();
                        p.add(epaint::PathShape::line(pts, Stroke::new(3.0, t.primary)));
                        fill(p, Rect::from_min_max(pos2(m + 5.0, y - 1.5), pos2(b, y + 1.5)), 1.5, t.track());
                    }
                    2 => {
                        rail(3.0);
                        let q = Rect::from_min_max(pos2(a, y - 1.5), pos2(m, y + 1.5));
                        shadow(p, q, 2.0, 0.0, 10.0, 0.0, fade(NEON[1], 0.8));
                        hgrad(p, q, 1.5, &[(0.0, NEON[0]), (0.6, NEON[1]), (1.0, NEON[2])]);
                    }
                    3 => {
                        for k in 0..14 {
                            let x = egui::lerp(a..=b, k as f32 / 13.0);
                            p.circle_filled(pos2(x, y), if x <= m { 2.6 } else { 1.7 }, if x <= m { t.primary } else { t.track() });
                        }
                    }
                    _ => {
                        rail(4.0);
                        fill(p, Rect::from_min_max(pos2(a, y - 2.0), pos2(m, y + 2.0)), 2.0, t.primary);
                        if i == 4 {
                            p.circle_filled(pos2(m, y), 8.0 + (time * 4.0).sin() * 1.5, fade(t.primary, 0.25));
                            p.circle_filled(pos2(m, y), 4.5, t.primary);
                        }
                    }
                }
                text(p, pos2(r.center().x, r.bottom() - 18.0), Align2::CENTER_CENTER, P[i].1, st(12.0, 600, t.on));
            }) {
                self.set(move |s| s.progress_style = P[i].0.into());
            }
        }
        if f.toggle(self, ui, "Always show the knob", "Off: it shows when the mouse is on the timeline", s.progress_knob) {
            self.set(|s| s.progress_knob ^= true);
        }
        if f.label(self, ui, "Cover shape", "") {
            const C: [(&str, &str); 7] = [("circle", "Circle"), ("square", "Square"), ("clover", "Clover"), ("cookie4", "Cookie 4"), ("cookie7", "Cookie 7"), ("cookie9", "Cookie 9"), ("cookie12", "Cookie 12")];
            let now = s.cover_shape.clone();
            let url = core.current().map(|t| t.thumbnail.clone()).unwrap_or_default();
            let v: &View = self;
            if let Some(i) = f.cards(v, ui, "shape", C.len(), 7, 88.0, |i| C[i].0 == now, |p, r, i, _| {
                v.shape(p, &url, Rect::from_center_size(pos2(r.center().x, r.top() + 38.0), Vec2::splat(50.0)), C[i].0);
                text(p, pos2(r.center().x, r.bottom() - 15.0), Align2::CENTER_CENTER, C[i].1, st(12.0, 600, t.on));
            }) {
                self.set(move |s| s.cover_shape = C[i].0.into());
            }
        }

        f.title(self, ui, "Visualizer");
        if f.toggle(self, ui, "Show visualizer", "Moving bars above the player bar", s.viz_on) {
            self.set(|s| s.viz_on ^= true);
        }
        use crate::viz::{COLORS as K, STYLES as V};
        let on = s.viz_on;
        if on && let Some(i) = f.choose(self, ui, "Visualizer style", "", &V.map(|v| v.1), V.iter().position(|v| v.0 == s.viz_style).unwrap_or(0)) {
            self.set(move |s| s.viz_style = V[i].0.into());
        }
        if on && let Some(i) = f.choose(self, ui, "Visualizer colors", "", &K.map(|v| v.1), K.iter().position(|v| v.0 == s.viz_colors).unwrap_or(0)) {
            self.set(move |s| s.viz_colors = K[i].0.into());
        }
        if on && let Some(v) = f.slide(self, ui, "Visualizer height", s.viz_height, 24.0, 120.0, 4.0, "px", &[(0.0, "24px"), (0.4167, "Default"), (1.0, "120px")]) {
            self.set(move |s| s.viz_height = v);
        }
        if on && let Some(v) = f.slide(self, ui, "Number of bars", s.viz_bars, 24.0, 160.0, 8.0, "", &[(0.0, "24"), (0.5294, "Default"), (1.0, "160")]) {
            self.set(move |s| s.viz_bars = v);
        }
        if on && let Some(v) = f.slide(self, ui, "Gap between bars", s.viz_gap, 0.0, 70.0, 5.0, "%", &[(0.0, "None"), (0.357, "Default"), (1.0, "Wide")]) {
            self.set(move |s| s.viz_gap = v);
        }
        if on && let Some(v) = f.slide(self, ui, "Sensitivity", s.viz_sens, 40.0, 200.0, 10.0, "%", &[(0.0, "Calm"), (0.375, "Default"), (1.0, "Wild")]) {
            self.set(move |s| s.viz_sens = v);
        }
        if let Some(v) = f.slide(self, ui, "Smoothness", s.viz_smooth, 0.0, 100.0, 5.0, "%", &[(0.0, "Sharp"), (0.6, "Default"), (1.0, "Soft")]) {
            self.set(move |s| s.viz_smooth = v);
        }
        if on && let Some(v) = f.slide(self, ui, "Visualizer opacity", s.viz_opacity, 10.0, 100.0, 5.0, "%", &[(0.0, "10%"), (0.8333, "Default"), (1.0, "100%")]) {
            self.set(move |s| s.viz_opacity = v);
        }
        f.title(self, ui, "Full screen");
        if f.toggle(self, ui, "Visualizer in full screen", "The cover turns like a record with the music moving around it", s.kara_viz) {
            self.set(|s| s.kara_viz ^= true);
        }
        use crate::disc::STYLES as D;
        if s.kara_viz && let Some(i) = f.choose(self, ui, "Full screen style", "How the music moves around the record", &D.map(|v| v.1), D.iter().position(|v| v.0 == s.disc_style).unwrap_or(0)) {
            self.set(move |s| s.disc_style = D[i].0.into());
        }
        if f.toggle(self, ui, "Lyrics in full screen", "A click on the cover hides and shows them too", s.full_lyrics) {
            self.set(|s| s.full_lyrics ^= true);
        }
    }

    fn blocked(&mut self, ui: &Ui, core: &Core, f: &mut Form) {
        let l = &core.lib;
        let mut items: Vec<(String, Result<Track, String>)> = l.blocked_artists.iter().map(|a| (format!("{a} (Artist)"), Err(a.clone()))).collect();
        items.extend(l.blocked_tracks.iter().map(|t| (format!("{} · {} (Track)", t.title, t.artist), Ok(t.clone()))));
        if items.is_empty() {
            text(ui.painter(), pos2(f.x + 16.0, f.y + 12.0), Align2::LEFT_CENTER, "Nothing is blocked", st(13.0, 400, fade(self.t.outline, 0.8)));
            f.y += 36.0;
            return;
        }
        let (mut x, mut y) = (f.x + 16.0, f.y + 2.0);
        for (i, (s, what)) in items.into_iter().enumerate() {
            let w = line(ui.painter(), &s, &st(12.0, 500, self.t.on)).size().x.min(f.w - 70.0);
            if x + w + 40.0 > f.x + f.w - 16.0 {
                (x, y) = (f.x + 16.0, y + 36.0);
            }
            let r = rr(x, y, w + 40.0, 30.0);
            let q = hit(ui, r, ("blocked", i));
            fill(ui.painter(), r, 15.0, self.t.raised());
            fill(ui.painter(), r, 15.0, self.t.veil(if q.hovered() { 0.07 } else { 0.02 }));
            text_dots(ui.painter(), pos2(x + 12.0, y + 7.0), w + 2.0, &s, st(12.0, 500, self.t.on));
            icon(ui.painter(), "close", pos2(r.right() - 15.0, r.center().y), 11.0, self.t.on_var);
            if q.on_hover_text(crate::tongue::say("Unblock")).clicked() {
                self.core(move |c| match what {
                    Err(a) => c.block_artist(&a),
                    Ok(t) => {
                        c.lib.blocked_tracks.retain(|b| !b.same(&t));
                        c.touch();
                    }
                });
            }
            x += w + 48.0;
        }
        f.y = y + 42.0;
    }

    // The Account tab, from anywhere.
    pub fn open_account(&mut self) {
        self.set_tab = ACCOUNT;
        self.set_query.clear();
        self.acts.push(Act::Open(Page::Settings));
    }

    // Who is signed in, the devices that stay the same, and the ways out.
    fn set_account(&mut self, ui: &Ui, core: &Core, f: &mut Form) {
        if !f.q.is_empty() {
            if f.action(self, ui, "person", "Account", "Google sign-in, devices, syncing and signing out", "Open") {
                self.open_account();
            }
            return;
        }
        let c = &core.cloud;
        let Some(me) = &c.state.account else { return self.set_guest(ui, core, f) };
        let p = ui.painter().clone();
        f.row(self, ui);
        let r = rr(f.x, f.y, f.w, 96.0);
        self.portrait(&p, pos2(r.left() + 56.0, r.center().y), 36.0, me, 1.0);
        let mut right = r.right() - 16.0;
        // Without room beside the name, the button goes under it.
        let under = f.w < 440.0;
        if under {
            let b = rr(r.left() + 16.0, r.bottom() + 6.0, r.width() - 32.0, 42.0);
            if c.busy {
                self.spinner(ui, b.center(), 10.0, self.t.primary);
            } else if self.button(ui, b, "sync-now", "Sync now", 15.4375, Btn::Primary).clicked() {
                self.core(|c| c.cloud_sync());
            }
        } else if c.busy {
            self.spinner(ui, pos2(right - 20.0, r.center().y), 10.0, self.t.primary);
            right -= 40.0;
        } else {
            let (x, end) = self.button_right(ui, "sync-now", right, r.center().y, "Sync now", 15.4375, Btn::Primary);
            if x.clicked() {
                self.core(|c| c.cloud_sync());
            }
            right = end;
        }
        let left = r.left() + 110.0;
        let w = right - left - 16.0;
        text_dots(&p, pos2(left, r.top() + 9.0), w, &me.name, st(22.0, 700, self.t.on));
        text_dots(&p, pos2(left, r.top() + 40.0), w, &me.email, st(14.25, 400, self.t.on_var));
        let trouble = c.trouble.as_ref().filter(|_| !c.busy);
        let (dot, state) = match trouble {
            _ if c.busy => (self.t.primary, "Syncing...".to_string()),
            Some(Trouble::Offline) => (self.t.outline, "Offline".into()),
            Some(_) => (account::RED, "Syncing is paused".into()),
            None if c.state.last_sync == 0 => (self.t.outline, "Not synced yet".into()),
            None => (Color32::from_rgb(0x4c, 0xc3, 0x8a), format!("Synced {}", account::ago(c.state.last_sync))),
        };
        p.circle_filled(pos2(left + 4.0, r.top() + 76.0), 4.0, dot);
        text_dots(&p, pos2(left + 16.0, r.top() + 66.0), w - 16.0, &state, st(14.25, 500, self.t.on_var));
        f.y += if under { 160.0 } else { 102.0 };
        if let Some(t) = trouble {
            f.row(self, ui);
            let again = matches!(t, Trouble::SignInAgain | Trouble::NotAllowed);
            let g = lay(&p, account::problem(t), &st(14.25, 400, self.t.on_var), f.w - 32.0, 3, Some(20.0), Align::LEFT);
            let h = g.size().y;
            p.galley(pos2(f.x + 16.0, f.y + 10.0), g, self.t.on_var);
            f.y += h + 20.0;
            if again {
                if self.google_button(ui, rr(f.x + 16.0, f.y, 260.0_f32.min(f.w - 32.0), 44.0), c.signing) {
                    self.sign_in_sheet(account::Form::again());
                }
                f.y += 58.0;
            }
        }

        let l = core.cloud_devices();
        f.title(self, ui, "Your devices");
        f.row(self, ui);
        let all: f64 = l.iter().map(|d| d.3).sum();
        text(&p, pos2(f.x + 16.0, f.y + 16.0), Align2::LEFT_CENTER, "Heard this year", st(14.25, 500, self.t.on_var));
        text(&p, pos2(f.x + f.w - 16.0, f.y + 16.0), Align2::RIGHT_CENTER, &human_time(all), st(19.0, 700, self.t.on));
        self.year_bar(&p, rr(f.x + 16.0, f.y + 38.0, f.w - 32.0, 10.0), &l);
        f.y += 66.0;
        for (i, (name, kind, at, secs)) in l.iter().enumerate() {
            f.row(self, ui);
            let r = rr(f.x + 16.0, f.y, f.w - 32.0, 54.0);
            let c = r.left_center() + vec2(20.0, 0.0);
            p.circle_filled(c, 20.0, fade(account::tint(kind), 0.16));
            icon(&p, if kind == "phone" { "phone" } else { "pc" }, c, 18.0, if self.t.light { self.t.on } else { account::tint(kind) });
            let time = text(&p, r.right_center(), Align2::RIGHT_CENTER, &human_time(*secs), st(14.25, 600, self.t.on_var));
            text_dots(&p, r.left_top() + vec2(54.0, 6.0), time.left() - r.left() - 66.0, name, st(15.4375, 500, self.t.on));
            let seen = if i == 0 { "This device".to_string() } else { format!("Synced {}", account::ago(*at)) };
            text(&p, r.left_top() + vec2(54.0, 38.0), Align2::LEFT_CENTER, &seen, st(14.25, 400, self.t.outline));
            f.y += 60.0;
        }

        f.title(self, ui, "Manage");
        if f.action(self, ui, "link", "Google Account", "See or remove what Melodix may use", "Open") {
            let _ = open::that_detached("https://myaccount.google.com/connections");
        }
        if f.action(self, ui, "leave", "Sign out", "Your music stays on this computer", "Sign out") {
            self.sheet = Some(Sheet::Account(account::Form::sure(Leave::SignOut)));
        }
        if f.action(self, ui, "trash", "Delete synced data", "Empties the hidden folder in your Google Drive", "Delete") {
            self.sheet = Some(Sheet::Account(account::Form::sure(Leave::Delete)));
        }
    }

    // Google's page opens in the browser; the sheet waits for it and shows the first sync.
    pub fn sign_in_sheet(&mut self, f: account::Form) {
        self.sheet = Some(Sheet::Account(f));
        self.core(|c| c.cloud_sign_in());
    }

    // The same tab before signing in.
    fn set_guest(&mut self, ui: &Ui, core: &Core, f: &mut Form) {
        let c = &core.cloud;
        let p = ui.painter().clone();
        f.row(self, ui);
        let mid = f.x + f.w / 2.0;
        for (x, tint) in [(24.0, account::PC), (-24.0, account::PHONE)] {
            account::disc(&p, pos2(mid + x, f.y + 58.0), 40.0, tint, 0.0);
        }
        f.y += 118.0;
        f.middle(&p, "Your music, on every device", st(24.0, 700, self.t.on), 30.0);
        f.y += 6.0;
        f.middle(&p, if c.gone { "The synced data was deleted from another device, so syncing stopped here. Your music is still on this computer." } else { "Sign in to keep your phone and PC the same" }, st(15.4375, 400, self.t.on_var), 21.0);
        if let Some(t) = &c.trouble {
            f.middle(&p, account::problem(t), st(14.25, 500, account::RED), 20.0);
        }
        f.y += 18.0;
        let w = 300.0_f32.min(f.w - 48.0);
        if self.google_button(ui, rr(mid - w / 2.0, f.y, w, 48.0), c.signing) {
            self.sign_in_sheet(Default::default());
        }
        f.y += 64.0;
        f.middle(&p, "It is kept in a hidden folder in your own Google Drive. Melodix can't see your other files.", st(14.25, 400, self.t.outline), 19.0);
        f.y += 16.0;

        f.title(self, ui, "What stays the same");
        for (ic, s, on) in [("heart", "Liked songs and playlists", true), ("clock", "History and Wrapped", true), ("download", "Downloads stay on each device", false)] {
            f.row(self, ui);
            let cy = f.y + 22.0;
            let ink = if on { self.t.on } else { self.t.outline };
            icon(&p, ic, pos2(f.x + 32.0, cy), 20.0, if on { self.t.primary } else { ink });
            text(&p, pos2(f.x + 60.0, cy), Align2::LEFT_CENTER, s, st(15.4375, 400, ink));
            if on {
                icon(&p, "check", pos2(f.x + f.w - 28.0, cy), 16.0, self.t.primary);
            }
            f.y += 50.0;
        }
    }

    fn set_links(&mut self, ui: &Ui, core: &Core, f: &mut Form) {
        let s = &core.lib.settings;
        let state = if !s.discord { "Off" } else if discord::connected() { "Connected" } else { "Waiting for Discord to open" };
        f.title(self, ui, "Discord");
        if f.toggle(self, ui, "Discord Rich Presence", state, s.discord) {
            self.core(|c| {
                c.lib.settings.discord ^= true;
                discord::set_enabled(c.lib.settings.discord);
                c.touch();
            });
        }
        if s.discord && f.action(self, ui, "discord", "Reconnect Discord", "Use this when the status does not show up", "Reconnect") {
            discord::reconnect();
        }
        if s.discord && f.toggle(self, ui, "Show artist in Discord status", "Display \"Listening to Artist\" instead of \"Listening to Melodix\"", s.discord_artist) {
            self.set(|s| s.discord_artist ^= true);
        }
        let fm = &s.lastfm;
        let label = if fm.session.is_empty() { "Connect" } else { "Configure" };
        f.title(self, ui, "Last.fm");
        if f.action(self, ui, "lastfm", "Last.fm Scrobbling", &core.fm_state(), label) {
            self.sheet = Some(Sheet::fm(fm));
        }
        if !fm.session.is_empty() && f.toggle(self, ui, "Scrobble to Last.fm", "Send the songs you play to your Last.fm profile", fm.on) {
            self.set(|s| s.lastfm.on ^= true);
        }
        f.title(self, ui, "Import playlists");
        for (svc, ic) in [(Service::Spotify, "spotify"), (Service::YouTube, "youtube"), (Service::YtMusic, "yt-music"), (Service::SoundCloud, "soundcloud"), (Service::Apple, "apple"), (Service::Yandex, "yandex")] {
            if f.service(self, ui, ic, svc.name(), "Import") {
                self.sheet = Some(Sheet::import(svc));
            }
        }
    }

    fn set_storage(&mut self, ui: &Ui, core: &Core, f: &mut Form) {
        let s = &core.lib.settings;
        let size = |b: u64| match b {
            b if b >= 1 << 30 => format!("{:.2} GB", b as f64 / (1u64 << 30) as f64),
            b if b >= 1 << 20 => format!("{:.1} MB", b as f64 / (1u64 << 20) as f64),
            b => format!("{} KB", b / 1024),
        };
        f.title(self, ui, "Cache");
        if f.action(self, ui, "brush", "Clear cache", &format!("Streamed songs, covers and lyrics - {}", size(core.sizes.0)), "Clear") {
            self.ask(Dialog::ClearCache);
        }
        if let Some(v) = f.slide(self, ui, "Cache limit", s.cache_mb, 256.0, 8192.0, 256.0, " MB", &[(0.0, "256 MB"), (1.0, "8 GB")]) {
            self.core(move |c| c.limit_cache(v));
        }
        let part = stream::TOOLS.load(std::sync::atomic::Ordering::Relaxed);
        let (tools, label) = match (stream::tool("yt-dlp").is_some(), stream::tool("ffmpeg").is_some()) {
            _ if part != 255 => (format!("Downloading yt-dlp and ffmpeg - {part}%"), "Please wait"),
            (true, true) => ("yt-dlp and ffmpeg. Update if songs stop playing".into(), "Update"),
            (true, false) => ("ffmpeg is missing: downloads stay M4A and video banners do not play".into(), "Install"),
            _ => ("yt-dlp plays songs, ffmpeg converts downloads".into(), "Install"),
        };
        f.title(self, ui, "Tools");
        if f.action(self, ui, "tool", "Required tools", &tools, label) && part == 255 {
            let ctx = ui.ctx().clone();
            self.core(|c| {
                c.work(move |tx| {
                    let r = stream::get_tools(|| ctx.request_repaint());
                    let _ = tx.send(match r {
                        Ok(()) => Msg::Say(Tone::Good, "yt-dlp and ffmpeg are ready".into()),
                        Err(e) => Msg::Say(Tone::Bad, format!("The tools could not be installed: {e}")),
                    });
                })
            });
        }
        f.title(self, ui, "Downloads");
        if f.action(self, ui, "tray-down", "Offline library", &format!("{} tracks ({})", core.lib.downloads.len(), size(core.sizes.1)), "Open") {
            self.acts.push(Act::Open(Page::Downloads));
        }
        if f.action(self, ui, "folder", "Download folder", &core.download_dir().to_string_lossy(), "Change") {
            self.acts.push(Act::Pick(2));
        }
        const D: [&str; 4] = ["mp3", "m4a", "flac", "opus"];
        if let Some(i) = f.choose(self, ui, "Download format", "", &["MP3", "M4A", "FLAC", "Opus"], D.iter().position(|d| *d == s.download_format).unwrap_or(0)) {
            self.set(move |s| s.download_format = D[i].into());
        }
        f.title(self, ui, "Music on this computer");
        if f.toggle(self, ui, "Show music from this device", "Add the audio files in these folders to the Library", s.scan_on) {
            self.core(|c| {
                c.lib.settings.scan_on ^= true;
                c.touch();
                if c.lib.settings.scan_on {
                    c.scan(true);
                }
            });
        }
        if f.wants("Music folders", "scan add folder") {
            for (i, d) in s.scan_folders.iter().enumerate() {
                text_dots(ui.painter(), pos2(f.x + 16.0, f.y + 11.0), f.w - 130.0, d, st(14.25, 400, self.t.outline));
                if self.button_right(ui, ("remove-folder", i), f.x + f.w - 16.0, f.y + 20.0, "Remove", 14.25, Btn::Soft).0.clicked() {
                    self.core(move |c| {
                        c.lib.settings.scan_folders.remove(i);
                        c.touch();
                    });
                }
                f.y += 44.0;
            }
            let w = self.btn_w(ui, "Add folder", 14.25);
            if self.button(ui, rr(f.x + 16.0, f.y + 8.0, w, 40.0), "scan-add", "Add folder", 14.25, Btn::Soft).clicked() {
                self.acts.push(Act::Pick(1));
            }
            let w2 = self.btn_w(ui, "Scan now", 14.25);
            if self.button(ui, rr(f.x + 24.0 + w, f.y + 8.0, w2, 40.0), "scan-now", "Scan now", 14.25, Btn::Soft).clicked() {
                self.core(|c| c.scan(true));
            }
            f.y += 64.0;
        }
        f.title(self, ui, "Backup");
        if f.action(self, ui, "tray-up", "Export all playlists (JSON)", "Backup all playlists to a JSON file", "Export") {
            self.acts.push(Act::Pick(3));
        }
        if f.action(self, ui, "tray-down", "Import playlists (JSON)", "Restore playlists from a JSON backup", "Import") {
            self.acts.push(Act::Pick(4));
        }
    }

    fn set_startup(&mut self, ui: &Ui, core: &Core, f: &mut Form) {
        let s = &core.lib.settings;
        f.title(self, ui, "Startup");
        if f.toggle(self, ui, "Launch at startup", "Open Melodix automatically when you sign in to Windows", s.launch) {
            let on = !s.launch;
            self.acts.push(Act::Launch(on));
        }
        if s.launch && f.toggle(self, ui, "Start minimized", "When Melodix opens at startup, wait quietly in the tray", s.start_min) {
            self.set(|s| s.start_min ^= true);
        }
        f.title(self, ui, "Window & tray");
        if f.toggle(self, ui, "Minimize to tray on close", "The close button keeps music playing from the tray. Quit from the tray icon", s.tray_close) {
            self.set(|s| s.tray_close ^= true);
        }
        if f.toggle(self, ui, "Hide to tray on minimize", "The minimize button tucks Melodix into the tray instead", s.tray_min) {
            self.set(|s| s.tray_min ^= true);
        }
        if f.toggle(self, ui, "Remember window size and position", "Reopen exactly where you left the window last time", s.remember_window) {
            self.set(|s| s.remember_window ^= true);
        }
        if f.toggle(self, ui, "Allow multiple instances", "Off: opening Melodix again just brings the running window forward. Applies after restart", s.multi) {
            self.set(|s| s.multi ^= true);
        }
        f.heading(self, ui, "Updates");
        if f.wants("Updates", "check for a new version") {
            f.y += self.update_card(ui, pos2(f.x, f.y), f.w) + 18.0;
        }
        f.title(self, ui, "Automatic updates");
        if f.toggle(self, ui, "Check for updates automatically", "Look for a new version shortly after launch and every few hours", s.update_auto) {
            self.set(|s| s.update_auto ^= true);
        }
        if s.update_auto && f.toggle(self, ui, "Download updates in the background", "Have the new version ready, so updating is a single restart", s.update_load) {
            self.set(|s| s.update_load ^= true);
        }
        if s.update_auto && f.toggle(self, ui, "Notify me when minimized", "A Windows notification when a new version is out and Melodix is minimized or in the tray", s.update_notify) {
            self.set(|s| s.update_notify ^= true);
        }
        if s.update_auto && f.toggle(self, ui, "Show update button on Home", "A small button at the top when a new version is waiting", s.update_home) {
            self.set(|s| s.update_home ^= true);
        }
    }

    fn set_advanced(&mut self, ui: &Ui, core: &Core, f: &mut Form) {
        let s = &core.lib.settings;
        f.title(self, ui, "Speed & motion");
        if f.toggle(self, ui, "Performance mode", "For slower computers: no glass, visualizer, blur or moving banners, and 30 frames a second", s.perf) {
            self.set(|s| s.perf ^= true);
        }
        if !s.perf && f.toggle(self, ui, "Reduce motion", "The highlight, sliders and covers change without moving", s.reduce_motion) {
            self.set(|s| s.reduce_motion ^= true);
        }
        f.title(self, ui, "Player bar");
        if f.toggle(self, ui, "Auto-hide timeline timestamps", "Fade out current time and duration on the player bar", s.autohide_time) {
            self.set(|s| s.autohide_time ^= true);
        }
        if let Some(v) = f.slide(self, ui, "Interface opacity", s.ui_alpha, 20.0, 100.0, 5.0, "%", &[(0.0, "Default"), (1.0, "100%")]) {
            self.set(move |s| s.ui_alpha = v);
        }
        f.title(self, ui, "Reset");
        if f.action(self, ui, "refresh", "Reset interface", "Put scale, theme and layout back to how they started", "Reset") {
            self.set(|s| {
                let d = Settings::default();
                *s = Settings {
                    discord: s.discord,
                    discord_artist: s.discord_artist,
                    lastfm: s.lastfm.clone(),
                    multi: s.multi,
                    remember_window: s.remember_window,
                    update_auto: s.update_auto,
                    update_load: s.update_load,
                    update_notify: s.update_notify,
                    notified: s.notified.clone(),
                    download_dir: s.download_dir.clone(),
                    download_format: s.download_format.clone(),
                    scan_on: s.scan_on,
                    scan_folders: s.scan_folders.clone(),
                    cache_mb: s.cache_mb,
                    launch: s.launch,
                    start_min: s.start_min,
                    tray_close: s.tray_close,
                    tray_min: s.tray_min,
                    output: s.output.clone(),
                    crossfade: s.crossfade,
                    volume: s.volume,
                    muted: s.muted,
                    shuffle: s.shuffle,
                    repeat: s.repeat,
                    window: s.window,
                    song_only: s.song_only,
                    explicit: s.explicit,
                    autoplay: s.autoplay,
                    ..d
                }
            });
        }
    }

    fn set_about(&mut self, ui: &Ui, core: &Core, f: &mut Form) {
        let p = ui.painter().clone();
        let live = core.playing;
        if f.q.is_empty() {
            self.about_record(&p, rr(f.x, f.y, f.w, 232.0), live);
            f.y += 256.0;
            f.heading(self, ui, "Signal path");
            self.about_signal(&p, core, rr(f.x, f.y, f.w, 132.0));
            f.y += 156.0;

            f.heading(self, ui, "Your world so far");
            let rows = core.top_rows("all");
            let plays: u64 = rows.iter().map(|r| r.1).sum();
            let secs: f64 = rows.iter().map(|r| r.2).sum();
            let cw = (f.w - 36.0) / 4.0;
            for (i, (v, s)) in [(plays.to_string(), "Tracks played"), (human_time(secs), "Time listened"), (core.top_artists("all", usize::MAX).len().to_string(), "Unique artists"), (core.lib.liked.len().to_string(), "Liked songs")].iter().enumerate() {
                let b = rr(f.x + i as f32 * (cw + 12.0), f.y, cw, 86.0);
                fill(&p, b, 18.0, fade(self.t.container, 0.2));
                fill(&p, rr(b.left() + 18.0, b.top() + 16.0, 18.0, 3.0), 1.5, self.t.primary);
                text(&p, pos2(b.left() + 18.0, b.top() + 38.0), Align2::LEFT_CENTER, v, st(24.0, 700, self.t.on).gap(-0.4));
                text_dots(&p, pos2(b.left() + 18.0, b.top() + 54.0), cw - 26.0, s, st(13.06, 500, self.t.outline));
            }
            f.y += 110.0;

            f.heading(self, ui, "Built on");
            let parts = [
                ("Rust", "The language of the whole app", "https://www.rust-lang.org"),
                ("egui", "Draws every pixel you see", "https://github.com/emilk/egui"),
                ("rodio", "Carries sound to your speakers", "https://github.com/RustAudio/rodio"),
                ("Symphonia", "Decodes AAC, MP3, FLAC and more", "https://github.com/pdeljanov/Symphonia"),
                ("yt-dlp", "Finds the streams", "https://github.com/yt-dlp/yt-dlp"),
                ("LRCLIB", "Synced lyrics by the community", "https://lrclib.net"),
            ];
            let cw = (f.w - 24.0) / 3.0;
            for (i, (name, what, url)) in parts.iter().enumerate() {
                let b = rr(f.x + (i % 3) as f32 * (cw + 12.0), f.y + (i / 3) as f32 * 78.0, cw, 66.0);
                let x = hit(ui, b, ("about", i));
                let h = ui.ctx().animate_bool_with_time(x.id.with("h"), x.hovered(), 0.15);
                fill(&p, b, 18.0, fade(self.t.container, 0.2));
                fill(&p, b, 18.0, fade(self.t.primary, 0.1 * h));
                stroke(&p, b, 18.0, 1.0, fade(self.t.primary, 0.4 * h));
                text(&p, pos2(b.left() + 18.0, b.top() + 22.0), Align2::LEFT_CENTER, name, st(16.0, 600, self.t.on));
                text_dots(&p, pos2(b.left() + 18.0, b.top() + 35.0), cw - 30.0, what, st(13.06, 400, self.t.outline));
                icon(&p, "link", pos2(b.right() - 20.0, b.top() + 21.0), 14.0, fade(self.t.primary, h));
                if x.clicked() {
                    let _ = open::that_detached(url);
                }
            }
            f.y += 168.0;
        }
        const REPO: &str = "https://github.com/InoshMatheesha/MeloDiX-YourMusic.YourWorld";
        f.title(self, ui, "Links");
        if f.action(self, ui, "h-globe", "Website", "getmelodix.vercel.app", "Open") {
            let _ = open::that_detached("https://getmelodix.vercel.app");
        }
        if f.action(self, ui, "json", "Source code", "Free and open under the MIT license", "Open") {
            let _ = open::that_detached(REPO);
        }
        if f.action(self, ui, "sparkle", "What is new", "Notes for every version", "Read") {
            let _ = open::that_detached(format!("{REPO}/releases"));
        }
        if f.action(self, ui, "folder", "Data folder", &store::data_dir().to_string_lossy(), "Open") {
            let _ = open::that_detached(store::data_dir());
        }
        if f.q.is_empty() {
            f.y += 10.0;
            text(&p, pos2(f.x + f.w / 2.0, f.y + 12.0), Align2::CENTER_CENTER, "Made by MoOdY69", st(13.0625, 500, self.t.outline));
            f.y += 40.0;
        }
    }

    // A record that turns with the music, with the spectrum around its edge.
    fn about_record(&self, p: &Painter, r: Rect, live: bool) {
        fill(p, r, 28.0, fade(self.t.container, 0.2));
        radial(p, r, 28.0, vec2(0.16, 0.5), vec2(0.7, 1.3), 0.8, fade(self.t.primary, 0.22));
        stroke(p, r, 28.0, 1.0, self.t.veil(0.06));
        let c = pos2(r.left() + 126.0, r.center().y);
        let rad = 78.0;
        let n = 72;
        for i in 0..n {
            let a = i as f32 / n as f32 * TAU - FRAC_PI_2;
            // Mirrored, so both halves dance the same.
            let m = (i.min(n - i) * 2).min(95);
            let v = self.bands[m].clamp(0.0, 1.0);
            let d = Vec2::angled(a);
            p.line_segment([c + d * (rad + 7.0), c + d * (rad + 9.0 + 19.0 * v)], Stroke::new(2.4, fade(self.t.primary, 0.35 + 0.65 * v)));
        }
        shadow_solid(p, Rect::from_center_size(c, Vec2::splat(rad * 2.0)), rad, 10.0, 34.0, 0.0, black(0.45));
        p.circle_filled(c, rad, Color32::from_rgb(14, 15, 19));
        for i in 0..9 {
            p.circle_stroke(c, 40.0 + i as f32 * 4.2, Stroke::new(1.0, white(if i % 3 == 0 { 0.1 } else { 0.05 })));
        }
        // Light stays in place while the record turns under it.
        for a in [-0.7f32, -0.7 + PI] {
            let mut m = Mesh::default();
            m.colored_vertex(c, white(0.0));
            for i in 0..=16 {
                let k = i as f32 / 16.0;
                m.colored_vertex(c + Vec2::angled(a + (k - 0.5) * 0.9) * (rad - 1.0), white(0.13 * (k * PI).sin()));
            }
            for i in 1..=16 {
                m.add_triangle(0, i, i + 1);
            }
            p.add(m);
        }
        let turn = if live { self.flow as f32 * 0.9 } else { 0.0 };
        logo_disc(p, "13-blueprint.svg", c, 34.0, turn);
        p.circle_filled(c, 3.5, Color32::from_rgb(14, 15, 19));
        p.circle_stroke(c, 34.0, Stroke::new(1.5, white(0.16)));

        let x = r.left() + 262.0;
        text(p, pos2(x, r.top() + 66.0), Align2::LEFT_CENTER, "Melodix", st(44.0, 700, self.t.on).gap(-0.8));
        text(p, pos2(x, r.top() + 106.0), Align2::LEFT_CENTER, "Your Music. Your World.", st(17.0, 400, self.t.on_var));
        text_dots(p, pos2(x, r.top() + 126.0), r.right() - x - 20.0, "One native app, no browser inside. It starts fast and stays light.", st(14.0, 400, self.t.outline));
        let mut at = x;
        for (i, s) in [concat!("v", env!("CARGO_PKG_VERSION")), "Native Rust", "Windows 64-bit", "MIT license"].iter().enumerate() {
            let w = line(p, s, &st(13.06, 600, self.t.on)).size().x + 24.0;
            if at + w > r.right() - 16.0 {
                break;
            }
            let b = rr(at, r.top() + 164.0, w, 28.0);
            fill(p, b, 14.0, if i == 0 { self.t.primary } else { self.t.veil(0.07) });
            text(p, b.center(), Align2::CENTER_CENTER, s, st(13.06, 600, if i == 0 { self.t.on_primary } else { self.t.on_var }));
            at += w + 8.0;
        }
    }

    // What happens to the song on its way to the speakers, right now.
    fn about_signal(&self, p: &Painter, core: &Core, r: Rect) {
        fill(p, r, 24.0, fade(self.t.container, 0.2));
        let s = &core.lib.sound;
        let from = match core.current() {
            None => "Nothing playing",
            Some(t) if t.is_local() => "This computer",
            Some(t) if t.platform == "soundcloud" => "SoundCloud",
            Some(_) => "YouTube Music",
        };
        let eq = s.bands.iter().chain(&s.eq).any(|b| *b != 0.0);
        let fx = s.reverb > 0.0 || s.echo > 0.0 || s.distortion > 0.0 || s.speed != 1.0 || s.speed_pitch != 1.0 || s.pitch != 0.0;
        let tone = match (s.hq, eq, fx) {
            (true, ..) => "HQ engine",
            (_, true, true) => "Equalizer and effects",
            (_, true, _) => "Equalizer",
            (_, _, true) => "Effects",
            _ => "Untouched",
        };
        let out = &core.lib.settings.output;
        let rate = format!("{} kHz", (core.eng.rate() / 100.0).round() / 10.0);
        let stops = [("h-globe", "Source", from), ("disc", "Decoder", "Symphonia"), ("sliders", "Sound", tone), ("wave", "Engine", rate.as_str()), ("headphones", "Output", if out.is_empty() { "Default output" } else { out })];
        let cell = r.width() / stops.len() as f32;
        let y = r.top() + 46.0;
        let (x0, x1) = (r.left() + cell / 2.0, r.right() - cell / 2.0);
        // The real waveform runs along the wire.
        let wave = if core.playing { core.eng.samples(1024) } else { vec![] };
        let n = 220;
        let pts = (0..=n).map(|i| {
            let k = i as f32 / n as f32;
            let v = wave.get(i * wave.len().saturating_sub(1) / n).copied().unwrap_or(0.0);
            pos2(egui::lerp(x0..=x1, k), y + v.clamp(-1.0, 1.0) * 20.0)
        });
        p.add(epaint::PathShape::line(pts.collect(), Stroke::new(2.0, fade(self.t.primary, 0.6))));
        for (i, (ic, name, what)) in stops.iter().enumerate() {
            let c = pos2(x0 + i as f32 * cell, y);
            p.circle_filled(c, 23.0, mix(self.t.panel, self.t.primary, 0.2));
            p.circle_stroke(c, 23.0, Stroke::new(1.5, fade(self.t.primary, 0.55)));
            icon(p, ic, c, 19.0, self.t.primary);
            let g = lay(p, name, &st(14.25, 600, self.t.on), cell - 12.0, 1, None, Align::Center);
            p.galley(pos2(c.x, y + 34.0), g, self.t.on);
            let g = lay(p, what, &st(12.5, 400, self.t.outline), cell - 12.0, 1, None, Align::Center);
            p.galley(pos2(c.x, y + 54.0), g, self.t.outline);
        }
    }
}

// The window in small with the play bar floating or along the edge.
fn bar_card(p: &Painter, r: Rect, full: bool, on: bool, name: &str, t: &Theme) {
    let m = rr(r.left() + 14.0, r.top() + 12.0, r.width() - 28.0, 66.0);
    fill(p, m, 10.0, t.bg);
    stroke(p, m, 10.0, 1.0, t.veil(0.08));
    fill(p, rr(m.left() + 7.0, m.top() + 7.0, 12.0, 36.0), 6.0, t.veil(0.1));
    fill(p, Rect::from_min_max(m.min + vec2(25.0, 7.0), pos2(m.right() - 7.0, m.top() + 43.0)), 6.0, t.veil(0.06));
    let c = if on { t.primary } else { t.on_var };
    let b = if full { Rect::from_min_max(pos2(m.left(), m.bottom() - 17.0), m.max) } else { Rect::from_min_max(pos2(m.left() + 7.0, m.bottom() - 20.0), m.max - vec2(7.0, 6.0)) };
    if full {
        p.rect_filled(b, CornerRadius { nw: 0, ne: 0, sw: 10, se: 10 }, fade(c, 0.35));
    } else {
        fill(p, b, 7.0, fade(c, 0.35));
    }
    p.circle_filled(b.center(), 4.0, c);
    fill(p, rr(b.left() + 8.0, b.center().y - 1.5, 24.0, 3.0), 1.5, fade(c, 0.8));
    text(p, pos2(r.center().x, r.bottom() - 20.0), Align2::CENTER_CENTER, name, st(13.5, 600, t.on));
}

// The theme preview's height for a card this wide: it grows with the card but stays a wide strip.
fn preview_h(card_w: f32) -> f32 {
    ((card_w - 22.0) * 0.4).clamp(92.0, 140.0)
}

// Drawn on a 92-high grid, scaled the same both ways so it never stretches; the tiles fill what width is left.
fn mini_app(p: &Painter, r: Rect, id: &str, accent: Color32) {
    let k = r.height() / 92.0;
    let at = |x: f32, y: f32, w: f32, h: f32| rr(r.left() + x * k, r.top() + y * k, w * k, h * k);
    let tw = ((r.width() / k - 48.0 - 8.7) - 2.0 * 4.5) / 3.0;
    let c = |n: u32| Color32::from_rgb((n >> 16) as u8, (n >> 8) as u8, n as u8);
    let light = id == "light";
    let [bg, side, tile, tile2] = match id {
        "classic" => [c(0x0b1328), c(0x070d1d), c(0x18213c), c(0x10182e)],
        "black" => [c(0), c(0), c(0x141414), c(0x0a0a0a)],
        "grey" => [c(0x2b2c30), c(0x232427), c(0x3b3c41), c(0x323337)],
        "light" => [c(0xf5f6f9), c(0xeceef3), c(0xe4e7ee), c(0xffffff)],
        "album" => [c(0x1a1030), black(0.35), white(0.16), white(0.07)],
        _ => [c(0x1c212b), c(0x151920), c(0x2a3242), c(0x212835)],
    };
    let (ink, dim, edge) = if light { (c(0x2a2d35), black(0.1), black(0.06)) } else { (white(0.82), white(0.16), white(if id == "black" { 0.08 } else { 0.06 })) };
    fill(p, r, 12.0, bg);
    if id == "album" {
        radial(p, r, 12.0, vec2(0.15, 0.1), vec2(0.9, 1.2), 0.6, mix(accent, c(0xff3d8b), 0.15));
        radial(p, r, 12.0, vec2(0.9, 0.9), vec2(0.9, 1.2), 0.6, mix(accent, c(0xffb020), 0.6));
    }
    p.rect_filled(at(0.0, 0.0, 39.0, 92.0), CornerRadius { nw: 12, sw: 12, ne: 0, se: 0 }, side);
    fill(p, at(39.0, 0.0, 1.0, 92.0), 0.0, edge);
    hgrad(p, at(9.0, 13.0, 15.0, 6.0), 3.0, &[(0.0, accent), (1.0, mix(accent, c(0xa78bfa), 0.4))]);
    for i in 0..4 {
        fill(p, at(9.0, 25.0 + i as f32 * 9.0, 21.0, 3.6), 1.8, if i == 0 { fade(accent, 0.7) } else { dim });
    }
    fill(p, at(48.0, 14.0, 39.0, 4.5), 2.2, ink);
    let chips = if light {
        [(c(0xdff6e5), c(0xa8e2b8)), (c(0xfff1d1), c(0xf3d38b)), (c(0xebe6ff), c(0xc9bdfc)), (c(0xffe2e0), c(0xf6b5af))]
    } else {
        [(48, 209, 88), (255, 196, 0), (140, 130, 255), (255, 90, 90)].map(|(r, g, b)| Color32::from_rgb(r, g, b)).map(|x| (fade(x, 0.15), fade(x, 0.41)))
    };
    for (i, (inner, line)) in chips.into_iter().enumerate() {
        let b = at(48.0 + i as f32 * 24.0, 25.0, 19.0, 10.0);
        fill(p, b, 3.0, inner);
        stroke(p, b, 3.0, 1.0, line);
    }
    for i in 0..3 {
        let b = at(48.0 + i as f32 * (tw + 4.5), 41.0, tw, 43.0);
        fill(p, b, 4.0, tile2);
        p.rect_filled(Rect::from_min_size(b.min, vec2(b.width(), 23.0 * k)), CornerRadius { nw: 4, ne: 4, sw: 0, se: 0 }, tile);
        stroke(p, b, 4.0, 1.0, edge);
    }
}
