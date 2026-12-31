// Everything that floats over the pages: queue, audio, menus, dialogs, full screen and mini player.
use crate::gfx::*;
use crate::glass;
use crate::kit::*;
use crate::liquid::*;
use crate::model::*;
use crate::player::*;
use crate::shell::*;
use crate::store;
use crate::theme::*;
use egui::*;
use std::f32::consts::{FRAC_PI_2, TAU};
use std::time::{Duration, Instant};

impl View {
    // ---------- playlists drawer ----------

    pub fn playlist_drawer(&mut self, ui: &mut Ui, core: &Core, l: &Lay) {
        let k = ease(ui.ctx().animate_bool_with_time(Id::unique("drawer"), self.drawer, 0.24));
        if k < 0.01 {
            return;
        }
        let open = l.side.right() + 8.0;
        let r = rr(open - 280.0 * (1.0 - k), TOP, 280.0, l.side.height());
        let ctx = ui.ctx().clone();
        let inside = layer(&ctx, "drawer", Order::Middle, r, |ui| {
            ui.set_clip_rect(Rect::from_min_max(pos2(open, 0.0), pos2(open + 330.0, l.h)));
            let p = ui.painter().clone();
            shadow(&p, r, 32.0, 8.0, 30.0, 0.0, black(0.28));
            p.rect_filled(r, CornerRadius { nw: 0, sw: 0, ne: 32, se: 32 }, self.t.bg);
            text(&p, pos2(r.left() + 16.0, r.top() + 36.0), Align2::LEFT_CENTER, "Playlists", st(21.4, 700, self.t.on));
            let none = Color32::TRANSPARENT;
            if self.round(ui, rr(r.left() + 180.0, r.top() + 16.0, 40.0, 40.0), "dr-new", "plus", 18.0, none, self.t.on_var).on_hover_text(crate::tongue::say("New playlist")).clicked() {
                self.ask(Dialog::NewPlaylist(String::new(), None));
            }
            if self.round(ui, rr(r.left() + 136.0, r.top() + 16.0, 40.0, 40.0), "dr-import", "link", 17.0, none, self.t.on_var).on_hover_text(crate::tongue::say("Import a playlist")).clicked() {
                self.sheet = Some(crate::sheets::Sheet::quick());
                self.drawer = false;
            }
            if self.round(ui, rr(r.left() + 224.0, r.top() + 16.0, 40.0, 40.0), "dr-x", "close", 16.0, none, self.t.on_var).clicked() {
                self.drawer = false;
            }
            let lists = &core.lib.playlists;
            if lists.is_empty() {
                text(&p, pos2(r.center().x, r.top() + 102.0), Align2::CENTER_CENTER, "No playlists yet", st(15.44, 400, self.t.on_var));
            }
            let area = Rect::from_min_max(pos2(r.left() + 8.0, r.top() + 68.0), pos2(r.right() - 8.0, r.bottom() - 12.0));
            self.scrolled(ui, area, area, "drawer", Some(r.right() - 6.0), |v, ui, y| {
                let l = Rail { key: "drawer", scroll: "drawer", n: lists.len(), step: 60.0, top: y, lock: 0, clip: area };
                for i in v.rows_of(&l) {
                    let pl = &lists[i];
                    let b = rr(area.left(), v.row_y(&l, i), area.width(), 56.0);
                    if !b.intersects(area) && v.lifted("drawer") != Some(i) {
                        continue;
                    }
                    let on = v.page == Page::Playlist(pl.id.clone());
                    let x = ui.interact(b, ui.scope_id().with(("dr", i)), Sense::click_and_drag()).on_hover_cursor(CursorIcon::PointingHand);
                    v.row_grab(ui, &l, i, &x, || pl.id.clone());
                    let h = ui.ctx().animate_bool_with_time(x.id.with("h"), x.hovered() && !v.carrying(), 0.15);
                    let p = ui.painter().clone();
                    v.lift_back(&p, b, 18.0, v.row_lift(&l, i));
                    fill(&p, b, 18.0, if on { fade(v.t.primary, 0.16) } else { v.t.veil(0.06 * h) });
                    v.collage(&p, rr(b.left() + 8.0, b.top() + 7.0, 42.0, 42.0), 10.0, &pl.tracks[..pl.tracks.len().min(1)], "");
                    text_dots(&p, pos2(b.left() + 62.0, b.top() + 9.0), b.width() - 76.0, &pl.name, st(15.4, 500, if on { v.t.primary } else { v.t.on }));
                    text(&p, pos2(b.left() + 62.0, b.top() + 39.0), Align2::LEFT_CENTER, &format!("{} tracks", pl.tracks.len()), st(13.0, 400, v.t.on_var));
                    if x.clicked() {
                        v.drawer = false;
                        v.acts.push(Act::Open(Page::Playlist(pl.id.clone())));
                    }
                }
                if let Some((a, b)) = v.rows_settle(ui, &l, |i| lists[i].id.clone()) {
                    v.core(move |c| c.move_list(a, b));
                }
                lists.len() as f32 * 60.0
            });
            ui.rect_contains_pointer(r)
        });
        let pressed = ctx.input(|i| i.pointer.any_pressed());
        if pressed && !inside && k > 0.99 && self.dialog.is_none() {
            self.drawer = false;
        }
    }

    // ---------- queue ----------

    pub fn queue_popup(&mut self, ctx: &Context, core: &Core, w: f32, h: f32) {
        let k = ease(ctx.animate_bool_with_time(Id::unique("mq"), self.popup == Float::Queue && !self.full, 0.2));
        if k < 0.01 {
            return;
        }
        let hgt = 560f32.min(h - 160.0);
        let r = rr((w - 584.0).max(12.0), h - 118.0 - hgt + 14.0 * (1.0 - k), 370.0, hgt);
        let l = &core.lib;
        let inside = layer(ctx, "mq", Order::Middle, r, |ui| {
            let p = ui.painter().clone();
            shadow(&p, r, 26.0, 24.0, 60.0, 0.0, black(0.35 * k));
            glass::panel(&p, r, 26.0, fade(self.t.container, 0.45 * k), 22.0);
            stroke(&p, r, 26.0, 1.0, fade(self.t.line, 0.6));
            rim(&p, r, 26.0, self.t.veil(0.08));
            let (x, top) = (r.left(), r.top());
            let left = l.queue.len().saturating_sub(l.queue_pos + 1);
            text(&p, pos2(x + 21.0, top + 29.5), Align2::LEFT_CENTER, "Queue", st(17.0, 700, self.t.on).gap(-0.17));
            let s = match left {
                0 => "Nothing up next".into(),
                1 => "1 song up next".into(),
                n => format!("{n} songs up next"),
            };
            text(&p, pos2(x + 21.0, top + 49.5), Align2::LEFT_CENTER, &s, st(12.0, 400, self.t.on_var));
            let c = rr(x + 260.7, top + 23.0, 56.3, 30.0);
            let q = hit(ui, c, "mq-clear");
            fill(&p, c, 15.0, self.t.veil(if q.hovered() { 0.08 } else { 0.0 }));
            stroke(&p, c, 15.0, 1.0, fade(self.t.on, 0.1));
            text(&p, c.center(), Align2::CENTER_CENTER, "Clear", st(12.0, 600, self.t.on_var));
            if q.clicked() {
                self.core(|c| c.clear_queue());
            }
            if self.round(ui, rr(x + 325.0, top + 23.0, 30.0, 30.0), "mq-x", "close", 14.0, Color32::TRANSPARENT, self.t.on_var).clicked() {
                self.popup = Float::None;
            }
            let Some(t) = core.current() else {
                text(&p, r.center(), Align2::CENTER_CENTER, "Queue is empty", st(14.0, 400, self.t.on_var));
                return ui.rect_contains_pointer(r);
            };
            let n = rr(x + 13.0, top + 67.0, 344.0, 74.0);
            fill(&p, n, 18.0, fade(self.t.primary, 0.14));
            stroke(&p, n, 18.0, 1.0, fade(self.t.primary, 0.22));
            cover(&p, &t.thumbnail, rr(n.left() + 11.0, n.top() + 11.0, 52.0, 52.0), 12.0, &self.t);
            text(&p, pos2(n.left() + 75.0, n.top() + 19.0), Align2::LEFT_CENTER, "NOW PLAYING", st(10.5, 700, self.t.primary).gap(0.84));
            text_dots(&p, pos2(n.left() + 75.0, n.top() + 26.5), 226.0, &t.title, st(14.0, 600, self.t.on));
            text_dots(&p, pos2(n.left() + 75.0, n.top() + 45.5), 226.0, &t.artist, st(12.5, 400, self.t.on_var));
            if core.playing {
                self.eq_bars(ui, pos2(n.right() - 21.0, n.center().y), 16.0, self.t.primary);
            }
            text(&p, pos2(x + 21.0, top + 161.5), Align2::LEFT_CENTER, "NEXT UP", st(11.0, 700, self.t.on_var).gap(0.88));

            let area = Rect::from_min_max(pos2(x + 1.0, top + 175.0), pos2(r.right() - 1.0, r.bottom() - 41.0));
            self.scrolled(ui, area, area, "mq", Some(r.right() - 8.0), |v, ui, y| v.queue_rows(ui, core, pos2(x + 9.0, y + 2.0), left));
            // The last rows melt into the footer.
            if self.scroll.get("mq").is_some_and(|s| s.max > s.pos + 2.0) {
                edge_fade(&p, Rect::from_min_max(pos2(area.left(), area.bottom() - 26.0), area.max), fade(mix(self.t.container, Color32::BLACK, 0.1), 0.8), false);
            }

            let f = Rect::from_min_max(pos2(r.left(), r.bottom() - 41.0), r.max);
            p.hline(f.x_range().shrink(1.0), f.top(), Stroke::new(1.0, self.t.veil(0.07)));
            let (end, rest) = queue_end(core);
            let a = text(&p, pos2(x + 21.0, f.center().y), Align2::LEFT_CENTER, "Queue ends at ", st(12.0, 400, self.t.on_var));
            let b = text(&p, pos2(a.right() + 3.0, f.center().y), Align2::LEFT_CENTER, &end, st(12.0, 700, self.t.on));
            text(&p, pos2(b.right() + 2.0, f.center().y), Align2::LEFT_CENTER, &format!(" · {rest}"), st(12.0, 400, self.t.on_var));
            ui.rect_contains_pointer(r)
        });
        // A press anywhere else closes it, except on its own button.
        let away = ctx.input(|i| i.pointer.any_pressed().then(|| i.pointer.interact_pos()).flatten());
        if let Some(q) = away
            && !inside
            && k > 0.99
            && self.track_menu.is_none()
            && q.y < h - 106.0
        {
            self.popup = Float::None;
        }
    }

    fn queue_rows(&mut self, ui: &mut Ui, core: &Core, at: Pos2, n: usize) -> f32 {
        let l = &core.lib;
        let first = l.queue_pos + 1;
        let clip = ui.clip_rect();
        let rail = Rail { key: "mq", scroll: "mq", n, step: 54.0, top: at.y, lock: 0, clip };
        if let Some((y, k)) = self.row_gap(ui, &rail) {
            fill(ui.painter(), rr(at.x, y, 342.0, 54.0), 14.0, fade(self.t.primary, 0.08 * k));
        }
        for i in self.rows_of(&rail) {
            let t = &l.queue[first + i];
            let r = rr(at.x, self.row_y(&rail, i), 342.0, 54.0);
            let up = self.row_lift(&rail, i);
            if !r.intersects(clip) && up == 0.0 {
                continue;
            }
            let x = ui.interact(r, ui.scope_id().with(("mq", i)), Sense::click_and_drag());
            self.row_grab(ui, &rail, i, &x, || t.key());
            let hov = ui.rect_contains_pointer(r) && over(ui, r) && !self.carrying();
            let h = ui.ctx().animate_bool_with_time(x.id.with("h"), hov, 0.14);
            let p = ui.painter().clone();
            self.lift_back(&p, r, 14.0, up);
            fill(&p, r, 14.0, self.t.veil(0.07 * h));
            self.grip(&p, pos2(r.left() + 11.0, r.center().y), 0.7 * h.max(up));
            let art = rr(r.left() + 28.0, r.top() + 6.0, 42.0, 42.0);
            cover(&p, &t.thumbnail, art, 10.0, &self.t);
            fill(&p, art, 10.0, black(0.45 * h));
            icon(&p, "play", art.center(), 16.0, white(h));
            text_dots(&p, pos2(r.left() + 80.0, r.top() + 10.0), 218.0, &t.title, st(13.5, 500, self.t.on));
            text_dots(&p, pos2(r.left() + 80.0, r.top() + 28.5), 218.0, &t.artist, st(12.0, 400, self.t.on_var));
            if t.duration > 0.0 {
                text(&p, pos2(r.right() - 8.0, r.center().y), Align2::RIGHT_CENTER, &clock(t.duration), st(12.0, 400, fade(self.t.on_var, 1.0 - h)));
            }
            if hov {
                let b = rr(r.right() - 36.0, r.top() + 13.0, 28.0, 28.0);
                if self.round(ui, b, ("mq-del", i), "close", 12.0, fade(self.t.on, 0.07), self.t.on_var).clicked() {
                    self.core(move |c| c.remove_at(first + i));
                    continue;
                }
            }
            if x.secondary_clicked() {
                self.open_track_menu(ui.ctx().pointer_interact_pos().unwrap_or(r.center()), t, From::Queue(first + i));
            } else if x.clicked() {
                self.core(move |c| c.jump(first + i));
            }
        }
        if let Some((a, b)) = self.rows_settle(ui, &rail, |i| l.queue[first + i].key()) {
            self.core(move |c| c.move_item(first + a, first + b));
        }
        n as f32 * 54.0 + 6.0
    }

    // The card under a row that is in the hand.
    fn lift_back(&self, p: &Painter, r: Rect, round: f32, k: f32) {
        if k > 0.0 {
            shadow(p, r, round, 10.0 * k, 26.0, -4.0, black(0.5 * k));
            fill(p, r, round, fade(mix(self.t.highest, self.t.primary, 0.1), k));
            stroke(p, r, round, 1.0, fade(self.t.primary, 0.4 * k));
        }
    }

    // ---------- audio ----------

    fn sound(&mut self, f: impl FnOnce(&mut Sound) + 'static) {
        self.core(|c| {
            f(&mut c.lib.sound);
            c.eng.set_sound(&c.lib.sound);
            c.touch();
        });
    }

    pub fn audio_popup(&mut self, ctx: &Context, core: &Core, w: f32, h: f32) {
        let k = ease(ctx.animate_bool_with_time(Id::unique("audio"), self.popup == Float::Audio, 0.2));
        if k < 0.01 {
            return;
        }
        let r = rr((w - 604.0).max(12.0), h - 575.0 + 16.0 * (1.0 - k), 540.0, 460.0);
        let inside = layer(ctx, "audio", Order::Middle, r, |ui| {
            let p = ui.painter().clone();
            shadow(&p, r, 26.0, 24.0, 60.0, 0.0, black(0.4 * k));
            fill(&p, r, 26.0, self.t.container);
            stroke(&p, r, 26.0, 1.0, self.t.veil(0.06));
            icon(&p, "sliders", pos2(r.left() + 26.0, r.top() + 34.0), 20.0, self.t.on);
            text(&p, pos2(r.left() + 44.0, r.top() + 34.0), Align2::LEFT_CENTER, "Audio", st(28.5, 700, self.t.on));
            if self.round(ui, rr(r.right() - 54.0, r.top() + 14.0, 40.0, 40.0), "au-x", "close", 15.0, Color32::TRANSPARENT, self.t.on_var).clicked() {
                self.popup = Float::None;
            }
            let tab = |i: usize| rr(r.left() + 16.0, r.top() + 68.0 + i as f32 * 46.0, 155.5, 44.0);
            let drop = self.water(ui, "audio", Some((self.audio_tab, tab(self.audio_tab.min(4)))), tab(0).union(tab(4)), Water::Tint);
            for (i, (name, ic)) in [("Enhancer", "headphones"), ("Tempo & Pitch", "gauge"), ("Audio FX", "wave"), ("Equalizer", "sliders"), ("Sleep", "moon")].into_iter().enumerate() {
                let b = tab(i);
                let x = hit(ui, b, ("au", i));
                let hv = ui.ctx().animate_bool_with_time(x.id.with("h"), x.hovered(), 0.15);
                let wet = drop.over(b);
                fill(&p, b, 22.0, self.t.veil(0.06 * hv * (1.0 - wet)));
                let c = mix(mix(self.t.on_var, self.t.on, hv), self.t.primary, wet);
                icon(&p, ic, pos2(b.left() + 25.0, b.center().y), 18.0, c);
                text(&p, pos2(b.left() + 44.0, b.center().y), Align2::LEFT_CENTER, name, st(15.4375, 500, c));
                if x.clicked() {
                    self.audio_tab = i;
                    self.menu = None;
                }
            }
            let area = Rect::from_min_max(pos2(r.left() + 201.5, r.top() + 76.0), pos2(r.right() - 30.0, r.bottom() - 70.0));
            let clip = Rect::from_min_max(pos2(area.left() - 6.0, r.top() + 60.0), pos2(r.right() - 6.0, area.bottom()));
            let key = format!("au-{}", self.audio_tab);
            self.scrolled(ui, area, clip, &key, Some(r.right() - 12.0), |v, ui, y| match v.audio_tab {
                0 => v.au_enhance(ui, core, pos2(area.left(), y)),
                1 => v.au_speed(ui, core, pos2(area.left(), y)),
                2 => v.au_fx(ui, core, pos2(area.left(), y)),
                3 => v.au_eq(ui, core, pos2(area.left(), y)),
                _ => v.au_sleep(ui, core, pos2(area.left(), y)),
            });
            if self.button(ui, rr(r.right() - 223.0, r.bottom() - 60.0, 195.0, 40.0), "au-reset", "Reset audio settings", 16.625, Btn::Soft).clicked() {
                self.sound(|s| *s = Sound::default());
            }
            ui.rect_contains_pointer(r)
        });
        let away = ctx.input(|i| i.pointer.any_pressed().then(|| i.pointer.interact_pos()).flatten());
        if let Some(q) = away
            && !inside
            && k > 0.99
            && self.menu.is_none()
            && q.y < h - 106.0
        {
            self.popup = Float::None;
        }
    }

    // Name, value and a slider below; answers with the new value. `rest` is where it does nothing.
    fn au_slide(&self, ui: &Ui, at: Pos2, w: f32, name: &str, show: String, v: f32, (lo, hi, step): (f32, f32, f32), rest: f32) -> Option<f32> {
        let p = ui.painter();
        text(p, pos2(at.x, at.y + 9.5), Align2::LEFT_CENTER, name, st(15.4375, 500, self.t.on));
        self.value(p, pos2(at.x + w, at.y + 9.5), &show, v != rest, self.held(ui, ("au-s", name)));
        let k = |v: f32| (v - lo) / (hi - lo);
        let o = Slide { mid: (rest > lo).then(|| k(rest)), show: &show, rest: Some(k(rest)), ..Default::default() };
        let got = self.slider(ui, rr(at.x, at.y + 23.0, w, 28.0), ("au-s", name), k(v), &o)?;
        let n = ((lo + got * (hi - lo)) / step).round() * step;
        ((n - v).abs() > step * 0.1).then_some(n)
    }

    // The current value at the right, in the accent color once it was changed.
    pub fn value(&self, p: &Painter, right: Pos2, s: &str, strong: bool, gone: f32) {
        if gone > 0.98 {
            return;
        }
        let mut p = p.clone();
        p.multiply_opacity(1.0 - gone);
        let p = &p;
        let c = if strong { self.t.primary } else { self.t.on_var };
        let w = line(p, s, &st(13.5, 600, c)).size().x + 18.0;
        let r = Rect::from_min_size(pos2(right.x - w, right.y - 12.0), vec2(w, 24.0));
        fill(p, r, 12.0, if strong { fade(self.t.primary, 0.14) } else { self.t.veil(0.06) });
        text(p, r.center(), Align2::CENTER_CENTER, s, st(13.5, 600, c));
    }

    fn au_enhance(&mut self, ui: &Ui, core: &Core, at: Pos2) -> f32 {
        let s = &core.lib.sound;
        let (x, w) = (at.x + 16.0, 276.5);
        let mut y = at.y;
        let t = text(ui.painter(), pos2(x, y + 28.0), Align2::LEFT_CENTER, "High Quality", st(15.4375, 500, self.t.on));
        let b = rr(t.right() + 16.0, y + 19.0, 43.0, 18.0);
        fill(ui.painter(), b, 4.0, fade(self.t.primary, 0.18));
        text(ui.painter(), b.center(), Align2::CENTER_CENTER, "BETA", st(11.875, 700, self.t.primary).gap(0.5));
        if self.switch(ui, pos2(x + w - 52.0, y + 12.0), "hq", s.hq) {
            self.sound(|s| s.hq ^= true);
        }
        y += 54.0;
        if s.hq {
            text(ui.painter(), pos2(x, y + 9.0), Align2::LEFT_CENTER, "Enhancement Engine", st(14.25, 600, self.t.on_var));
            const E: [(&str, &str); 3] = [("hqmusic-3", "Harmonic Restorer"), ("glyphs-7B", "Clear Air"), ("fyro1.1", "Deep Bass")];
            let names: Vec<String> = E.iter().map(|e| e.1.to_string()).collect();
            if let Some(i) = self.dropdown(ui, rr(x, y + 24.0, w, 43.0), "hq-engine", &names, E.iter().position(|e| e.0 == s.hq_engine).unwrap_or(0)) {
                self.sound(move |s| s.hq_engine = E[i].0.into());
            }
            y += 82.0;
            for (i, (name, v)) in [("Vocal Clarity", s.hq_vocal), ("High-End Air", s.hq_air), ("Bass Depth", s.hq_bass)].into_iter().enumerate() {
                let c = rr(x, y, w, 76.0);
                fill(ui.painter(), c, 16.0, fade(self.t.high, 0.35));
                if let Some(v) = self.au_slide(ui, pos2(x + 12.0, y + 10.0), w - 24.0, name, format!("{v:+.0}%"), v, (-50.0, 50.0, 1.0), 0.0) {
                    self.sound(move |s| *[&mut s.hq_vocal, &mut s.hq_air, &mut s.hq_bass][i] = v);
                }
                y += 85.0;
            }
        }
        let top = y + 18.0;
        text(ui.painter(), pos2(x, top + 9.5), Align2::LEFT_CENTER, "Normalize volume", st(15.4375, 500, self.t.on));
        let g = lay(ui.painter(), "Keeps loudness similar between tracks (adjusts live, up to 9 dB)", &st(14.25, 400, self.t.outline), 212.0, 3, Some(18.0), Align::LEFT);
        ui.painter().galley(pos2(x, top + 20.5), g, self.t.outline);
        if self.switch(ui, pos2(x + w - 52.0, top + 13.0), "norm", s.normalize) {
            self.sound(|s| s.normalize ^= true);
        }
        top + 80.0 - at.y
    }

    fn au_speed(&mut self, ui: &Ui, core: &Core, at: Pos2) -> f32 {
        let s = &core.lib.sound;
        let (x, w) = (at.x + 16.0, 276.5);
        let mut y = at.y + 12.0;
        let x2 = |v: f32| format!("{v:.2}x");
        let rows = [
            ("Speed", "Tempo and pitch together, like a record", s.speed_pitch, x2(s.speed_pitch), (0.5, 2.0, 0.05), 1.0),
            ("Tempo", "Faster or slower, the pitch stays", s.speed, x2(s.speed), (0.5, 2.0, 0.01), 1.0),
            ("Pitch", "Higher or lower, the tempo stays", s.pitch, format!("{:+.0} st", s.pitch), (-12.0, 12.0, 1.0), 0.0),
            ("Volume gain", "", s.gain, format!("{:.0}%", s.gain * 100.0), (0.0, 2.0, 0.05), 1.0),
        ];
        for (i, (name, hint, v, show, range, rest)) in rows.into_iter().enumerate() {
            if let Some(v) = self.au_slide(ui, pos2(x, y), w, name, show, v, range, rest) {
                self.sound(move |s| *[&mut s.speed_pitch, &mut s.speed, &mut s.pitch, &mut s.gain][i] = v);
            }
            if !hint.is_empty() {
                text(ui.painter(), pos2(x, y + 62.0), Align2::LEFT_CENTER, hint, st(13.0625, 400, self.t.outline));
            }
            y += 92.0;
        }
        y - at.y
    }

    fn au_fx(&mut self, ui: &Ui, core: &Core, at: Pos2) -> f32 {
        let s = &core.lib.sound;
        for (i, (name, v)) in [("Reverb", s.reverb), ("Distortion", s.distortion), ("Echo", s.echo)].into_iter().enumerate() {
            if let Some(v) = self.au_slide(ui, pos2(at.x + 16.0, at.y + 12.0 + i as f32 * 75.0), 276.5, name, format!("{v:.0}%"), v, (0.0, 100.0, 1.0), 0.0) {
                self.sound(move |s| *[&mut s.reverb, &mut s.distortion, &mut s.echo][i] = v);
            }
        }
        230.0
    }

    fn au_eq(&mut self, ui: &Ui, core: &Core, at: Pos2) -> f32 {
        let s = &core.lib.sound;
        let x = at.x;
        for (i, name) in ["Low", "Mid", "High"].into_iter().enumerate() {
            let y = at.y + 28.0 + i as f32 * 54.0;
            text(ui.painter(), pos2(x + 16.0, y), Align2::LEFT_CENTER, name, st(15.4375, 500, self.t.on_var));
            let v = s.eq[i];
            if let Some(k) = self.slider(ui, rr(x + 72.0, y - 14.0, 152.5, 28.0), ("eq3", i), (v + 12.0) / 24.0, &Slide { mid: Some(0.5), rest: Some(0.5), ..Default::default() }) {
                let n = (k * 24.0 - 12.0).round();
                if n != v {
                    self.sound(move |s| s.eq[i] = n);
                }
            }
            text(ui.painter(), pos2(x + 292.0, y), Align2::RIGHT_CENTER, &format!("{v:.0} dB"), st(14.25, 500, self.t.primary));
        }
        let y = at.y + 178.0;
        ui.painter().hline(x..=x + 308.0, y, Stroke::new(1.0, self.t.line));
        text(ui.painter(), pos2(x, y + 33.0), Align2::LEFT_CENTER, "10-band Equalizer", st(19.0, 500, self.t.on));
        if self.button(ui, rr(x + 225.0, y + 13.0, 83.5, 40.0), "eq-reset", "Reset", 16.625, Btn::Soft).clicked() {
            self.sound(|s| s.bands = [0.0; 10]);
        }
        let top = y + 61.0;
        for (s, yy) in [("+12", 14.5), ("0", 90.0), ("-12", 165.5)] {
            text(ui.painter(), pos2(x + 23.0, top + yy), Align2::RIGHT_CENTER, s, st(13.0625, 400, self.t.on_var));
            ui.painter().hline(x + 35.5..=x + 308.5, top + yy, Stroke::new(1.0, fade(self.t.line, 0.5)));
        }
        // One curve through all bands shows the shape of the sound.
        let at10 = |i: usize| pos2(x + 46.5 + i as f32 * 27.9, egui::lerp(top + 166.0..=top + 14.0, (s.bands[i] + 12.0) / 24.0));
        let ends: Vec<Pos2> = (0..10).map(at10).collect();
        ui.painter().add(epaint::PathShape::line(crate::viz::curve(&ends), Stroke::new(1.6, fade(self.t.primary, 0.45))));
        for (i, f) in ["32", "64", "125", "250", "500", "1k", "2k", "4k", "8k", "16k"].into_iter().enumerate() {
            let cx = x + 46.5 + i as f32 * 27.9;
            let b = rr(cx - 12.0, top, 24.0, 180.0);
            let q = ui.interact(b, ui.scope_id().with(("eq10", i)), Sense::click_and_drag()).on_hover_cursor(CursorIcon::ResizeVertical);
            let v = s.bands[i];
            if q.double_clicked() {
                self.sound(move |s| s.bands[i] = 0.0);
            } else if (q.dragged() || q.clicked())
                && let Some(at) = q.interact_pointer_pos()
            {
                let n = ((1.0 - ((at.y - top - 14.0) / 152.0).clamp(0.0, 1.0)) * 24.0 - 12.0).round();
                if n != v {
                    self.sound(move |s| s.bands[i] = n);
                }
            }
            let p = ui.painter();
            let (y0, y1) = (top + 14.0, top + 166.0);
            let yv = egui::lerp(y1..=y0, (v + 12.0) / 24.0);
            let mid = (y0 + y1) / 2.0;
            let hot = ui.ctx().animate_bool_with_time(q.id.with("h"), q.hovered() || q.dragged(), 0.15);
            fill(p, Rect::from_min_max(pos2(cx - 2.0, y0), pos2(cx + 2.0, y1)), 2.0, self.t.track());
            fill(p, Rect::from_min_max(pos2(cx - 2.0, yv.min(mid)), pos2(cx + 2.0, yv.max(mid))), 2.0, self.t.primary);
            p.circle_filled(pos2(cx, yv), 7.0 + 6.0 * hot, fade(self.t.primary, 0.16 * hot));
            p.circle_filled(pos2(cx, yv), 7.0, self.t.primary);
            p.circle_filled(pos2(cx, yv), 2.4, self.t.on_primary);
            if hot > 0.5 {
                let b = rr(cx - 22.0, yv - 34.0, 44.0, 22.0);
                fill(p, b, 11.0, self.t.primary);
                text(p, b.center(), Align2::CENTER_CENTER, &format!("{v:+.0}"), st(12.0, 700, self.t.on_primary));
            }
            text(p, pos2(cx, top + 192.5), Align2::CENTER_CENTER, f, st(13.0625, 400, self.t.on_var));
        }
        448.0
    }

    fn au_sleep(&mut self, ui: &Ui, core: &Core, at: Pos2) -> f32 {
        let (x, y) = (at.x + 16.0, at.y + 12.0);
        text(ui.painter(), pos2(x, y + 9.5), Align2::LEFT_CENTER, "Sleep timer", st(15.4375, 500, self.t.on));
        let state = match core.sleep {
            Sleep::Off => "Off".into(),
            Sleep::At(end, _) => clock(end.saturating_duration_since(Instant::now()).as_secs_f64()),
            Sleep::TrackEnd => "End of track".into(),
        };
        if core.sleep != Sleep::Off {
            ui.ctx().request_repaint_after(Duration::from_millis(500));
        }
        text(ui.painter(), pos2(x + 276.5, y + 9.5), Align2::RIGHT_CENTER, &state, st(15.4375, 500, self.t.on));
        let on = |m: u32| matches!(core.sleep, Sleep::At(_, n) if n == m);
        for (i, (label, cx, cy, w)) in [("15 min", 0.0, 0.0, 89.0), ("30 min", 97.0, 0.0, 92.3), ("45 min", 0.0, 48.0, 91.7), ("60 min", 99.6, 48.0, 92.5), ("End of track", 0.0, 96.0, 132.8), ("Turn off", 140.7, 96.0, 99.2)].into_iter().enumerate() {
            let active = match i {
                0..=3 => on((i as u32 + 1) * 15),
                4 => core.sleep == Sleep::TrackEnd,
                _ => false,
            };
            let r = rr(x + cx, y + 37.0 + cy, w, 40.0);
            if self.button(ui, r, ("sleep", i), label, 16.625, if active { Btn::Primary } else { Btn::Soft }).clicked() {
                self.core(move |c| {
                    let m = (i as u32 + 1) * 15;
                    c.set_sleep(match i {
                        0..=3 => Sleep::At(Instant::now() + Duration::from_secs(m as u64 * 60), m),
                        4 => Sleep::TrackEnd,
                        _ => Sleep::Off,
                    });
                });
            }
        }
        let g = lay(ui.painter(), "Fades out and pauses when the timer runs out.", &st(14.25, 400, self.t.outline), 276.5, 2, Some(18.0), Align::LEFT);
        ui.painter().galley(pos2(x, y + 189.0), g, self.t.outline);
        250.0
    }

    // ---------- menus ----------

    // The open list of a dropdown.
    pub fn drop_list(&mut self, ctx: &Context, h: f32) {
        let Some(m) = &self.menu else { return };
        let (id, at, sel, items) = (m.id, m.at, m.sel, m.items.clone());
        let hgt = (items.len() as f32 * 40.0 + 12.0).min(332.0);
        let below = at.bottom() + 6.0 + hgt < h - 10.0;
        let r = rr(at.left(), if below { at.bottom() + 6.0 } else { (at.top() - 6.0 - hgt).max(10.0) }, at.width(), hgt);
        let mut picked = None;
        let inside = layer(ctx, "drop", if self.sheet.is_some() { Order::Tooltip } else { Order::Foreground }, r, |ui| {
            let p = ui.painter().clone();
            self.float(&p, r, 18.0);
            let area = r.shrink(6.0);
            self.scrolled(ui, area, area, "drop", None, |v, ui, y| {
                for (i, s) in items.iter().enumerate() {
                    let b = rr(area.left(), y + i as f32 * 40.0, area.width(), 40.0);
                    let x = hit(ui, b, ("drop", i));
                    if x.hovered() || i == sel {
                        fill(ui.painter(), b, 13.0, if i == sel { fade(v.t.primary, 0.16) } else { v.t.veil(0.07) });
                    }
                    text_dots(ui.painter(), pos2(b.left() + 12.0, b.top() + 10.0), b.width() - 40.0, s, st(15.4, 500, if i == sel { v.t.primary } else { v.t.on }));
                    if i == sel {
                        icon(ui.painter(), "check", pos2(b.right() - 18.0, b.center().y), 15.0, v.t.primary);
                    }
                    if x.clicked() {
                        picked = Some(i);
                    }
                }
                items.len() as f32 * 40.0
            });
            ui.rect_contains_pointer(r)
        });
        if let Some(i) = picked {
            self.picked = Some((id, i));
            self.menu = None;
            ctx.request_repaint();
        } else if !inside && ctx.input(|i| i.pointer.any_pressed()) && ctx.pointer_interact_pos().is_none_or(|q| !at.contains(q)) {
            self.menu = None;
        }
    }

    pub fn song_menu(&mut self, ctx: &Context, core: &Core, w: f32, h: f32) {
        let Some(m) = self.track_menu.clone() else { return self.spill_back(ctx) };
        let t = m.t.clone();
        let blocked = core.lib.is_blocked(&t);
        let by = core.lib.blocked_artists.iter().any(|b| b.eq_ignore_ascii_case(t.artist.trim()));
        let mut items: Vec<(&str, String, u8)> = vec![];
        if m.sub {
            items.push(("back", "Back".into(), 20));
            items.push(("plus", "New playlist".into(), 21));
        } else {
            let liked = core.lib.is_liked(&t);
            items.push((if liked { "heart-fill" } else { "heart" }, if liked { "Unfavorite" } else { "Favorite" }.into(), 0));
            items.push(("plus", "Add to playlist".into(), 1));
            if !t.is_local() {
                items.push(("radio", "Start radio".into(), 13));
            }
            items.push(("play-next", "Play next".into(), 2));
            items.push(("add-queue", "Add to queue".into(), 3));
            if !t.is_local() {
                items.push(("share", "Share link".into(), 4));
                items.push(("tray-down", "Download".into(), 5));
            }
            items.push(("edit", "Rename track".into(), 6));
            items.push(("c-banners", "Change banner".into(), 10));
            if core.current().is_some_and(|c| c.same(&t)) {
                items.push(("note", "Edit lyrics".into(), 11));
                if !core.lyrics.lines.is_empty() {
                    items.push(("translate", if core.translate_on { "Stop translating" } else { "Translate lyrics" }.into(), 12));
                }
            }
            match &m.from {
                From::Queue(_) | From::Playlist(_) | From::Local => items.push(("close", "Remove from list".into(), 9)),
                From::Downloads => items.push(("trash", "Delete file".into(), 9)),
                From::Other => {}
            }
            items.push(("block", if blocked && !by { "Unblock track" } else { "Block track" }.into(), 7));
            items.push(("block-user", if by { "Unblock artist" } else { "Block artist" }.into(), 8));
        }
        let lists = if m.sub { core.lib.playlists.len() } else { 0 };
        let gap_at = if m.sub { 2 } else { items.len() - 2 };
        let hgt = (items.len() + lists.min(7)) as f32 * 43.0 + 14.0 + 11.0;
        let mw = 216.0;
        let x = m.at.x.min(w - mw - 10.0).max(10.0);
        let y = if m.at.y + hgt < h - 10.0 { m.at.y } else { (h - hgt - 10.0).max(10.0) };
        let k = ease(ctx.animate_bool_with_time(Id::unique("ctx-menu"), true, 0.14));
        let r = rr(x, y, mw, hgt);
        let mut did = None;
        let mut into = None;
        let glassy = self.glassy();
        let (now, round, open, busy) = if glassy { self.spill.flow(true, r, m.at, self.time, self.dt, self.calm) } else { (r, 20.0, 1.0, false) };
        if glassy {
            let mut list: Vec<(&'static str, String)> = items.iter().map(|(ic, s, _)| (*ic, s.clone())).collect();
            list.extend(core.lib.playlists.iter().take(lists.min(7)).map(|p| ("playlists", p.name.clone())));
            self.spill.last = Some(crate::lens::Rows { r, list, gap: gap_at });
        }
        if busy {
            ctx.request_repaint();
        }
        let fit = crate::lens::spill_fit(now, r, open);
        let inside = layer(ctx, "ctx", Order::Foreground, r, |ui| {
            let p = ui.painter().clone();
            if glassy {
                self.spill_glass(&p, now, round, open);
                ui.set_opacity(crate::lens::spill_ink(open));
                ui.set_clip_rect(fit.inverse() * now);
            } else {
                shadow(&p, r, 20.0, 18.0, 50.0, 0.0, black(0.45 * k));
                glass::panel(&p, r, 20.0, fade(mix(self.t.panel, Color32::BLACK, if self.t.light { 0.0 } else { 0.18 }), 0.78), 22.0);
                stroke(&p, r, 20.0, 1.0, self.t.veil(0.06));
            }
            let p = ui.painter().clone();
            let words = ctx.graphics_mut(|g| g.entry(ui.layer_id()).next_idx());
            let mut y = r.top() + 8.0;
            for (i, (ic, s, act)) in items.iter().enumerate() {
                if i == gap_at {
                    fill(&p, rr(r.left() + 16.0, y + 4.0, mw - 32.0, 1.0), 0.0, self.t.veil(0.06));
                    y += 11.0;
                }
                if self.menu_item(ui, rr(r.left() + 8.0, y, mw - 16.0, 41.0), i, ic, s) {
                    did = Some(*act);
                }
                y += 43.0;
            }
            if m.sub {
                let area = Rect::from_min_max(pos2(r.left() + 8.0, y + 8.0), pos2(r.right() - 8.0, r.bottom() - 6.0));
                self.scrolled(ui, area, area, "ctx-lists", None, |v, ui, y| {
                    for (i, pl) in core.lib.playlists.iter().enumerate() {
                        if v.menu_item(ui, rr(area.left(), y + i as f32 * 43.0, area.width(), 41.0), 100 + i, "playlists", &pl.name) {
                            into = Some(pl.id.clone());
                        }
                    }
                    lists as f32 * 43.0
                });
            }
            if glassy {
                ctx.graphics_mut(|g| {
                    let l = g.entry(ui.layer_id());
                    let end = l.next_idx();
                    l.transform_range(words, end, fit);
                });
            }
            ui.ctx().pointer_latest_pos().is_some_and(|q| r.contains(q))
        });
        if let Some(id) = into {
            self.core(move |c| c.add_to(&id, &t));
            self.track_menu = None;
            return;
        }
        let Some(a) = did else {
            if !inside && ctx.input(|i| i.pointer.any_pressed() || i.smooth_scroll_delta.y != 0.0) {
                self.track_menu = None;
            }
            return;
        };
        self.track_menu = None;
        match a {
            0 => self.core(move |c| c.like(&t)),
            1 | 20 => self.track_menu = Some(TrackMenu { sub: a == 1, ..m }),
            2 => self.core(move |c| c.play_next(t)),
            3 => self.core(move |c| c.add_queue(vec![t])),
            4 => self.share(ctx, &t),
            5 => self.core(move |c| c.download(&t)),
            6 => self.ask(Dialog::RenameTrack(Box::new(t.clone()), t.title, t.artist)),
            7 if blocked && !by => self.core(move |c| {
                c.lib.blocked_tracks.retain(|b| !b.same(&t));
                c.touch();
            }),
            7 => self.core(move |c| c.block_track(&t)),
            8 => self.core(move |c| c.block_artist(&t.artist)),
            10 => self.sheet = Some(crate::sheets::Sheet::Banner(Box::new(t))),
            11 => self.core(|c| c.edit_lyrics()),
            12 => self.core(|c| c.toggle_translation()),
            13 => self.acts.push(Act::Tune(crate::model::Station::song(&t))),
            21 => self.ask(Dialog::NewPlaylist(String::new(), Some(t))),
            _ => match m.from {
                From::Queue(i) => self.core(move |c| c.remove_at(i)),
                From::Playlist(id) => self.core(move |c| {
                    if let Some(p) = c.lib.playlists.iter_mut().find(|p| p.id == id) {
                        p.tracks.retain(|x| !x.same(&t));
                        c.touch();
                    }
                }),
                From::Local => self.core(move |c| {
                    c.lib.local.retain(|x| x.path != t.path);
                    c.touch();
                }),
                _ => self.ask(Dialog::DeleteFile(Box::new(t))),
            },
        }
    }

    fn menu_item(&self, ui: &Ui, b: Rect, i: usize, ic: &str, s: &str) -> bool {
        let x = hit(ui, b, ("ctx", i));
        let h = ui.ctx().animate_bool_with_time(x.id.with("h"), x.hovered(), 0.1);
        crate::lens::menu_row(ui.painter(), &self.t, b, ic, s, h);
        x.clicked()
    }

    // ---------- dialogs ----------

    pub fn dialogs(&mut self, ctx: &Context, core: &Core, w: f32, h: f32) {
        let Some(mut d) = self.dialog.take() else { return };
        let (title, sub, yes) = match &d {
            Dialog::NewPlaylist(..) => ("New playlist", "", "Create"),
            Dialog::RenamePlaylist(..) => ("Rename playlist", "", "Save"),
            Dialog::DeletePlaylist(_) => ("Delete playlist?", "The songs stay in your library, only the list is removed.", "Delete"),
            Dialog::RenameTrack(..) => ("Rename track", "Changes how this song is shown in Melodix.", "Save"),
            Dialog::Lyrics(_) => ("Edit lyrics", "Lines may start with a time such as [00:12.50]. Leave empty to use the found lyrics again.", "Save"),
            Dialog::ClearCache => ("Clear cache?", "Streamed songs, covers and lyrics are loaded again when needed. Downloads are kept.", "Clear"),
            Dialog::ResetStats if core.cloud.signed_in() => ("Reset stats?", "All play counts and listening time are removed, on your other devices too. This cannot be undone.", "Reset"),
            Dialog::ResetStats => ("Reset stats?", "All play counts and listening time are removed. This cannot be undone.", "Reset"),
            Dialog::DeleteFile(_) => ("Delete download?", "The file is removed from this computer.", "Delete"),
        };
        let big = matches!(d, Dialog::Lyrics(_));
        let fields = match d {
            Dialog::NewPlaylist(..) | Dialog::RenamePlaylist(..) => 1,
            Dialog::RenameTrack(..) => 2,
            _ => 0,
        };
        let dw = if big { 620f32.min(w - 60.0) } else { 420.0 };
        let sub_h = if sub.is_empty() { 0.0 } else { lay(&ctx.layer_painter(LayerId::background()), sub, &st(14.25, 400, self.t.on_var), dw - 56.0, 4, Some(20.0), Align::LEFT).size().y + 12.0 };
        let dh = if big { (h - 120.0).min(640.0) } else { 74.0 + sub_h + fields as f32 * 60.0 + 76.0 };
        let r = Rect::from_center_size(pos2(w / 2.0, h / 2.0), vec2(dw, dh));
        let fresh = std::mem::take(&mut self.fresh_dialog);
        let mut done: Option<bool> = None;
        layer(ctx, "dialog", Order::Foreground, rr(0.0, 0.0, w, h), |ui| {
            let p = ui.painter().clone();
            p.rect_filled(rr(0.0, 0.0, w, h), 0.0, black(0.5));
            if ui.interact(rr(0.0, 0.0, w, h), ui.scope_id().with("scrim"), Sense::click()).clicked() && !ui.rect_contains_pointer(r) {
                done = Some(false);
            }
            ui.interact(r, ui.scope_id().with("body"), Sense::click());
            shadow(&p, r, 28.0, 24.0, 70.0, 0.0, black(0.5));
            fill(&p, r, 28.0, self.t.container);
            stroke(&p, r, 28.0, 1.0, self.t.veil(0.07));
            text(&p, pos2(r.left() + 28.0, r.top() + 42.0), Align2::LEFT_CENTER, title, st(22.0, 700, self.t.on));
            if !sub.is_empty() {
                let g = lay(&p, sub, &st(14.25, 400, self.t.on_var), dw - 56.0, 4, Some(20.0), Align::LEFT);
                p.galley(pos2(r.left() + 28.0, r.top() + 66.0), g, self.t.on_var);
            }
            let mut y = r.top() + 70.0 + sub_h;
            let mut line_field = |v: &View, ui: &mut Ui, key: &str, s: &mut String, hint: &str, first: bool| {
                let b = rr(r.left() + 28.0, y, dw - 56.0, 48.0);
                fill(ui.painter(), b, 16.0, v.t.veil(0.05));
                stroke(ui.painter(), b, 16.0, 1.0, v.t.veil(0.1));
                let x = v.field(ui, b.shrink2(vec2(16.0, 2.0)), key, s, hint, 16.0, 500);
                if first && fresh {
                    x.request_focus();
                }
                if x.lost_focus() && ui.input(|i| i.key_pressed(Key::Enter)) {
                    done = Some(true);
                }
                y += 60.0;
            };
            match &mut d {
                Dialog::NewPlaylist(s, _) | Dialog::RenamePlaylist(_, s) => line_field(self, ui, "dlg-name", s, "Playlist name", true),
                Dialog::RenameTrack(_, a, b) => {
                    line_field(self, ui, "dlg-title", a, "Title", true);
                    line_field(self, ui, "dlg-artist", b, "Artist", false);
                }
                Dialog::Lyrics(s) => {
                    let b = Rect::from_min_max(pos2(r.left() + 28.0, y), pos2(r.right() - 28.0, r.bottom() - 82.0));
                    fill(ui.painter(), b, 18.0, self.t.veil(0.04));
                    let mut c = ui.new_child(UiBuilder::new().max_rect(b.shrink(14.0)));
                    ScrollArea::vertical().auto_shrink(false).show(&mut c, |ui| {
                        let e = TextEdit::multiline(s).frame(Frame::NONE).font(font(15.0, 500)).text_color(self.t.on).desired_width(f32::INFINITY).desired_rows(20);
                        let x = ui.add(e);
                        crate::kit::edit_menu(&x, s, false, false);
                        if fresh {
                            x.request_focus();
                        }
                    });
                }
                _ => {}
            }
            let yw = self.btn_w(ui, yes, 16.625) + 8.0;
            let yb = rr(r.right() - 24.0 - yw, r.bottom() - 62.0, yw, 40.0);
            if self.button(ui, yb, "dlg-yes", yes, 16.625, Btn::Primary).clicked() {
                done = Some(true);
            }
            let nw = self.btn_w(ui, "Cancel", 16.625);
            if self.button(ui, rr(yb.left() - 8.0 - nw, yb.top(), nw, 40.0), "dlg-no", "Cancel", 16.625, Btn::Soft).clicked() {
                done = Some(false);
            }
            if ui.input(|i| i.key_pressed(Key::Escape)) {
                done = Some(false);
            }
        });
        match done {
            None => self.dialog = Some(d),
            Some(false) => {}
            Some(true) => self.finish(d),
        }
    }

    fn finish(&mut self, d: Dialog) {
        match d {
            Dialog::NewPlaylist(s, t) => {
                let s = if s.trim().is_empty() { "New playlist".to_string() } else { s.trim().to_string() };
                self.core(move |c| {
                    c.new_playlist(&s, t);
                    c.say(Tone::Good, format!("Playlist created: {s}"));
                });
            }
            Dialog::RenamePlaylist(id, s) if !s.trim().is_empty() => self.core(move |c| {
                if let Some(p) = c.lib.playlists.iter_mut().find(|p| p.id == id) {
                    p.name = s.trim().into();
                    c.touch();
                }
            }),
            Dialog::DeletePlaylist(id) => {
                self.core(move |c| {
                    c.lib.playlists.retain(|p| p.id != id);
                    c.touch();
                });
                self.acts.push(Act::Open(Page::Home));
            }
            Dialog::RenameTrack(t, a, b) if !a.trim().is_empty() => self.core(move |c| c.rename(&t, a.trim(), b.trim())),
            Dialog::Lyrics(s) => self.core(move |c| c.save_lyrics(&s)),
            Dialog::ClearCache => self.core(|c| c.clear_cache()),
            Dialog::ResetStats => self.core(|c| {
                c.reset_stats();
                c.say(Tone::Good, "Stats reset");
            }),
            Dialog::DeleteFile(t) => self.core(move |c| c.drop_download(&t, true)),
            _ => {}
        }
    }

    // ---------- full screen ----------

    // Hides or shows the lyrics; with the queue on stage it brings them back.
    pub fn flip_lyrics(&mut self, has: bool) {
        if !has {
            return;
        }
        let queue = self.popup == Float::Queue;
        if queue {
            self.popup = Float::None;
        }
        self.set(move |s| s.full_lyrics = queue || !s.full_lyrics);
    }

    // Songs that come next ride on an arc around the cover.
    fn orbit(&mut self, ui: &mut Ui, core: &Core, hub: Pos2, w: f32, h: f32, k: f32) {
        let l = &core.lib;
        let first = l.queue_pos + 1;
        let n = l.queue.len().saturating_sub(first);
        let area = Rect::from_min_max(pos2(hub.x, 132.0), pos2(w * 0.93, h - 92.0));
        let (mid, rad, x0, step) = (area.center().y, h * 0.9, w * 0.45, 74.0);
        let arc = move |y: f32| x0 - (rad - (rad * rad - (y - mid).powi(2)).max(0.0).sqrt());
        let soft = move |y: f32| ((y - area.top()).min(area.bottom() - y) / 34.0).clamp(0.0, 1.0);

        let mut p = ui.painter().clone();
        p.multiply_opacity(k);
        let hx = arc(area.top()) - 16.0 - 60.0 * (1.0 - k);
        text(&p, pos2(hx, 78.0), Align2::LEFT_CENTER, "Up next", st(34.0, 700, Color32::WHITE).gap(-0.5));
        let s = match n {
            0 => "This is the last song".into(),
            n => {
                let (end, rest) = queue_end(core);
                format!("{n} {} · {rest} · ends at {end}", if n == 1 { "song" } else { "songs" })
            }
        };
        text(&p, pos2(hx, 108.0), Align2::LEFT_CENTER, &s, st(14.0, 500, white(0.6)));
        if n == 0 {
            text(&p, pos2(x0, mid), Align2::LEFT_CENTER, "Nothing up next", st(24.0, 600, white(0.75)));
            text(&p, pos2(x0, mid + 30.0), Align2::LEFT_CENTER, "Play a song or add some to the queue", st(15.0, 400, white(0.5)));
            return;
        }
        let c = rr(area.right() - 74.0, 90.0, 74.0, 34.0);
        let x = hit(ui, c, "fq-clear");
        fill(&p, c, 17.0, white(if x.hovered() { 0.24 } else { 0.12 }));
        text(&p, c.center(), Align2::CENTER_CENTER, "Clear", st(13.0, 600, Color32::WHITE));
        if x.clicked() {
            self.core(|c| c.clear_queue());
        }

        // The track the songs ride on.
        let bits = 48;
        for i in 0..bits {
            let y = |j: usize| area.top() + area.height() * j as f32 / bits as f32;
            let (a, b) = (y(i), y(i + 1));
            p.line_segment([pos2(arc(a) - 22.0, a), pos2(arc(b) - 22.0, b)], Stroke::new(1.5, white(0.22 * soft((a + b) / 2.0))));
        }
        let pad = ((area.height() - n as f32 * step) / 2.0).max(0.0);
        self.scrolled(ui, area, area, "fq", None, |v, ui, top| {
            let rail = Rail { key: "fq", scroll: "fq", n, step, top: top + pad, lock: 0, clip: area };
            // Rows come out one after the other, counted from the first one in view.
            let seen0 = ((area.top() - top - pad) / step).floor().max(0.0);
            for i in v.rows_of(&rail) {
                let t = &l.queue[first + i];
                let up = v.row_lift(&rail, i);
                let held = up > 0.0;
                let y = v.row_y(&rail, i);
                let cy = y + step / 2.0;
                if (cy < area.top() - step || cy > area.bottom() + step) && !held {
                    continue;
                }
                // Each one slides out from behind the cover a moment after the one before.
                let go = smooth((k * 1.8 - (i as f32 - seen0).max(0.0) * 0.09).clamp(0.0, 1.0));
                let x = arc(cy) - 150.0 * (1.0 - go);
                let r = Rect::from_min_max(pos2(x, y + 3.0), pos2((x + 680.0).min(area.right()), y + step - 3.0));
                let a = go * soft(cy) * (1.0 - 0.25 * ((cy - mid).abs() / area.height() * 2.0).min(1.0));
                let q = ui.interact(r.intersect(area), ui.scope_id().with(("fq", i)), Sense::click_and_drag());
                v.row_grab(ui, &rail, i, &q, || t.key());
                let hov = ui.rect_contains_pointer(r) && over(ui, r) && !v.carrying();
                let lit = ui.ctx().animate_bool_with_time(q.id.with("h"), hov, 0.16);
                let mut p = ui.painter().clone();
                p.multiply_opacity(egui::lerp(a..=go, lit.max(up)));
                let node = pos2(arc(cy) - 22.0, cy);
                if i == 0 {
                    let beat = v.bands[6].clamp(0.0, 1.0);
                    p.circle_filled(node, 8.0 + 5.0 * beat, fade(v.t.primary, 0.3));
                    p.circle_filled(node, 5.0, v.t.primary);
                } else {
                    p.circle_filled(node, 3.0 + 2.0 * lit, white(0.55 + 0.45 * lit));
                }
                shadow(&p, r, 18.0, 10.0, 30.0, -4.0, black(0.5 * up));
                fill(&p, r, 18.0, fade(mix(Color32::from_rgb(38, 40, 50), v.t.primary, 0.14), up));
                fill(&p, r, 18.0, white(0.1 * lit));
                let art = rr(r.left() + 7.0, cy - 27.0, 54.0, 54.0);
                cover(&p, &t.thumbnail, art, 13.0, &v.t);
                fill(&p, art, 13.0, black(0.45 * lit));
                icon(&p, "play", art.center(), 20.0, white(lit));
                let tw = r.width() - 160.0;
                text_dots(&p, pos2(r.left() + 76.0, cy - 22.0), tw, &t.title, st(18.0, 600, Color32::WHITE));
                text_dots(&p, pos2(r.left() + 76.0, cy + 3.0), tw, &t.artist, st(14.0, 400, white(0.62)));
                if t.duration > 0.0 {
                    text(&p, pos2(r.right() - 18.0, cy), Align2::RIGHT_CENTER, &clock(t.duration), st(14.0, 500, white(0.6 * (1.0 - lit))));
                }
                if hov && !held {
                    let b = rr(r.right() - 46.0, cy - 17.0, 34.0, 34.0);
                    if v.round(ui, b, ("fq-del", i), "close", 14.0, white(0.14), Color32::WHITE).clicked() {
                        v.core(move |c| c.remove_at(first + i));
                        continue;
                    }
                }
                if q.secondary_clicked() {
                    v.open_track_menu(ui.ctx().pointer_interact_pos().unwrap_or(r.center()), t, From::Queue(first + i));
                } else if q.clicked() {
                    v.core(move |c| c.jump(first + i));
                }
            }
            if let Some((a, b)) = v.rows_settle(ui, &rail, |i| l.queue[first + i].key()) {
                v.core(move |c| c.move_item(first + a, first + b));
            }
            n as f32 * step
        });
    }

    // A pill that says what is on stage; answers when pressed.
    fn stage_pill(&self, ui: &Ui, r: Rect, key: &str, label: &str, on: f32, able: bool, mark: impl Fn(&Painter, Pos2, Color32)) -> Response {
        let x = hit(ui, r, key);
        let mut p = ui.painter().clone();
        if !able {
            p.multiply_opacity(0.45);
        }
        fill(&p, r, r.height() / 2.0, white(egui::lerp(if x.hovered() && able { 0.26 } else { 0.16 }..=0.94, on)));
        let c = mix(Color32::WHITE, Color32::from_rgb(20, 22, 28), on);
        mark(&p, pos2(r.left() + 20.0, r.center().y), c);
        text(&p, pos2(r.left() + 36.0, r.center().y), Align2::LEFT_CENTER, label, st(13.0, 600, c));
        x
    }

    pub fn full_screen(&mut self, ctx: &Context, core: &Core, w: f32, h: f32) {
        let k = ease(ctx.animate_bool_with_time(Id::unique("full"), self.full, 0.3));
        if k < 0.01 {
            return;
        }
        let Some(t) = core.current().cloned() else {
            self.full = false;
            return;
        };
        let all = rr(0.0, 0.0, w, h);
        layer(ctx, "full", Order::Middle, all, |ui| {
            let p = ui.painter().clone();
            p.rect_filled(all, 0.0, fade(Color32::from_rgb(13, 13, 18), k));
            if let Some((id, a, _)) = pic(ctx, &t.thumbnail, Look::Ambient) {
                // Slow drift keeps the background alive.
                let d = self.flow as f32;
                let o = vec2((d * 0.05).sin(), (d * 0.037).cos()) * 60.0;
                tex(&p, id, all.expand(90.0).translate(o), 0.0, Rect::from_min_max(pos2(0.0, 0.0), pos2(1.0, 1.0)), white(a * k));
            }
            if k < 0.6 {
                return;
            }
            // Dragging the empty top moves the window.
            let top = ui.interact(rr(0.0, 0.0, w, 40.0), ui.scope_id().with("top"), Sense::click_and_drag());
            if top.drag_started_by(PointerButton::Primary) {
                ctx.send_viewport_cmd(ViewportCommand::StartDrag);
            }
            // The stage at the right holds the lyrics or the queue; with neither the cover takes it all.
            let has = !core.lyrics.lines.is_empty();
            let queue = self.popup == Float::Queue;
            let words = has && core.lib.settings.full_lyrics && !queue;
            let slow = |id: &str, on: bool| smooth(ctx.animate_bool_with_time(Id::unique(id), on, 0.5));
            let (ks, kl, kq) = (slow("f-side", words || queue), slow("f-words", words), slow("f-orbit", queue));
            let big = (w * 0.34).min(h * 0.47).min(h - 365.0).clamp(160.0, 640.0);
            let side = egui::lerp(big..=(w * 0.28).min(h * 0.435).clamp(160.0, 560.0), ks);
            let cx = egui::lerp(w / 2.0..=w * 0.2, ks);
            let y = (h - side - 345.0) / 2.0 - 22.0 * (1.0 - ks);
            let art = rr(cx - side / 2.0, y, side, side);
            if kl > 0.01 {
                // Hidden lyrics shrink into the cover and come back out of it.
                let z = egui::lerp(0.3..=1.0, kl);
                let b = Rect::from_min_max(pos2(w * 0.3885, 40.0), pos2(w * 0.94, h - 40.0));
                ui.with_visual_transform(emath::TSTransform::new(art.center().to_vec2() * (1.0 - z), z), |ui| {
                    ui.multiply_opacity(kl * kl);
                    self.lyrics(ui, core, b, true);
                });
            }
            if kq > 0.01 {
                self.orbit(ui, core, art.center(), w, h, kq);
            }
            let shape = core.lib.settings.cover_shape.as_str();
            let halo = core.lib.settings.kara_viz && !core.lib.settings.perf;
            if halo {
                let d = core.duration();
                let done = if d > 0.0 { (core.position() / d).clamp(0.0, 1.0) as f32 } else { 0.0 };
                let s = &core.lib.settings;
                self.halo_disc(&p, &t.thumbnail, art, big, core.playing, done, &s.disc_style, s.viz_sens / 100.0);
            } else {
                shape_shadow(&p, art, shape, 20.0, 60.0, 0.0, black(0.35));
                self.shape_at(&p, &t.thumbnail, art, shape, big);
            }
            let x = ui.interact(art, ui.scope_id().with("f-art"), Sense::click());
            if x.secondary_clicked() {
                self.open_track_menu(ctx.pointer_interact_pos().unwrap_or(art.center()), &t, From::Other);
            }
            if has && x.on_hover_cursor(CursorIcon::PointingHand).on_hover_text(crate::tongue::say(if words { "Hide the lyrics" } else { "Show the lyrics" })).clicked() {
                self.flip_lyrics(has);
            }
            let tw = (side + 60.0).min(cx * 2.0 - 20.0);
            let g = lay(&p, &t.title, &st(30.0, 700, white(0.62)), tw, 1, None, Align::Center);
            p.galley(pos2(cx, art.bottom() + 29.0), g, white(0.62));
            let g = lay(&p, &t.artist, &st(18.0, 400, white(0.48)), tw, 1, None, Align::Center);
            p.galley(pos2(cx, art.bottom() + 76.0), g, white(0.48));
            let out = if core.lib.settings.output.is_empty() { "Default output" } else { &core.lib.settings.output };
            let ow = line(&p, out, &st(13.0, 400, self.t.on_var)).size().x.min(220.0);
            let oy = art.bottom() + 132.0;
            icon(&p, "headphones", pos2(cx - ow / 2.0 - 4.0, oy), 18.0, white(0.75));
            text_dots(&p, pos2(cx - ow / 2.0 + 13.0, oy - 8.5), 222.0, out, st(13.0, 400, white(0.75)));
            let cy = art.bottom() + 191.0;
            if self.round(ui, rr(cx - 95.0, cy - 22.0, 44.0, 44.0), "f-prev", "prev", 20.0, white(0.16), Color32::WHITE).clicked() {
                self.core(|c| c.back());
            }
            self.play_button(ui, core, pos2(cx, cy), 78.0, 56.0, 20.0, 26.0);
            if self.round(ui, rr(cx + 51.0, cy - 22.0, 44.0, 44.0), "f-next", "next", 20.0, white(0.16), Color32::WHITE).clicked() {
                self.core(|c| c.skip());
            }
            self.white_progress(ui, core, {
                let pw = egui::lerp(big.max(383.0)..=383.0, ks);
                rr(cx - pw / 2.0, cy + 67.0, pw, 9.0)
            });

            let vy = cy + 136.0;
            let s = &core.lib.settings;
            let vol = if s.muted { 0.0 } else { s.volume };
            let wide = |s: &str| line(&p, s, &st(13.0, 600, Color32::WHITE)).size().x + 52.0;
            let (lw, qw) = (wide("Lyrics"), wide("Queue"));
            // Hovering the volume opens it into a pill with a slider; the pills beside it make room.
            let open_id = Id::unique("f-vol-open");
            let was = ctx.data(|d| d.get_temp::<f32>(open_id)).unwrap_or(0.0);
            let grow = 170.0;
            // The icon stays under the pointer; the pill opens to the right.
            let left = cx - (71.0 + lw + 8.0 + qw) / 2.0;
            let pill = rr(left, vy - 19.0, 38.0 + grow * was, 38.0);
            let inside = ctx.pointer_hover_pos().is_some_and(|q| pill.expand(8.0).contains(q));
            let held = was > 0.5 && ui.input(|i| i.pointer.primary_down());
            let ko = ease(ctx.animate_bool_with_time(Id::unique("f-vol-k"), inside || held, 0.22));
            ctx.data_mut(|d| d.insert_temp(open_id, ko));
            let e = grow * ko;
            if ko > 0.01 {
                fill(&p, rr(left, vy - 19.0, 38.0 + e, 38.0), 19.0, white(0.1 * ko));
                let mut c = ui.new_child(UiBuilder::new().max_rect(all).id_salt("f-vol-pill"));
                c.multiply_opacity(ko);
                if e > 100.0 {
                    if let Some(v) = self.thin_slider(&c, rr(left + 46.0, vy - 8.0, e - 60.0, 16.0), "f-vol-slide", vol, Color32::WHITE) {
                        self.core(move |c| c.set_volume(v));
                    }
                    text(c.painter(), pos2(left + 38.0 + e - 12.0, vy), Align2::RIGHT_CENTER, &format!("{:.0}%", vol * 100.0), st(12.0, 600, white(0.85)));
                }
            }
            let vc = pos2(left + 19.0, vy);
            let x = self.round(ui, Rect::from_center_size(vc, Vec2::splat(34.0)), "f-vol", if vol > 0.0 { "volume" } else { "muted" }, 18.0, white(0.16), Color32::WHITE);
            p.circle_stroke(vc, 19.0, Stroke::new(1.5, white(0.14)));
            let pts = (0..=30).map(|i| vc + Vec2::angled(-FRAC_PI_2 + TAU * vol * i as f32 / 30.0) * 19.0).collect();
            p.add(epaint::PathShape::line(pts, Stroke::new(2.0, Color32::WHITE)));
            if x.hovered() {
                let d = ui.input(|i| i.smooth_scroll_delta.y);
                if d != 0.0 {
                    let v = (vol + d / 800.0).clamp(0.0, 1.0);
                    self.core(move |c| c.set_volume(v));
                }
            }
            if x.on_hover_text(crate::tongue::say("Scroll to change the volume")).clicked() {
                self.core(|c| c.mute());
            }
            fill(&p, rr(left + 54.0 + e, vy - 9.0, 1.0, 18.0), 0.0, white(0.22));
            let x = self.stage_pill(ui, rr(left + 71.0 + e, vy - 17.0, lw, 34.0), "f-lyrics", "Lyrics", kl, has, |p, at, c| {
                self.words_mark(p, at, c, kl);
            });
            let tip = if !has { "No lyrics for this song" } else if words { "Hide the lyrics" } else { "Show the lyrics" };
            if x.on_hover_text(crate::tongue::say(tip)).clicked() {
                self.flip_lyrics(has);
            }
            let x = self.stage_pill(ui, rr(left + 79.0 + e + lw, vy - 17.0, qw, 34.0), "f-queue", "Queue", kq, true, |p, at, c| icon(p, "up-next", at, 18.0, c));
            if x.clicked() {
                self.popup = if queue { Float::None } else { Float::Queue };
            }

            // The close button shows while the mouse moves.
            let still = ui.input(|i| i.pointer.time_since_last_movement());
            let a = ctx.animate_bool_with_time(Id::unique("f-x"), still < 2.5, 0.3);
            if a > 0.0 {
                let b = rr(w - 72.0, 28.0, 44.0, 44.0);
                if self.round(ui, b, "f-close", "close", 22.0, white(0.1 * a), white(a)).clicked() {
                    self.full = false;
                    self.popup = Float::None;
                }
                if words && self.round(ui, rr(w - 124.0, 28.0, 44.0, 44.0), "f-tr", "translate", 20.0, white(if core.translate_on { 0.3 } else { 0.1 } * a), white(a)).on_hover_text(crate::tongue::say("Translate the lyrics")).clicked() {
                    self.core(|c| c.toggle_translation());
                }
            }
        });
    }

    fn white_progress(&mut self, ui: &Ui, core: &Core, r: Rect) {
        let d = core.duration();
        let x = ui.interact(r.expand2(vec2(0.0, 12.0)), ui.scope_id().with("f-seek"), Sense::click_and_drag()).on_hover_cursor(CursorIcon::PointingHand);
        let at = x.interact_pointer_pos().map(|q| ((q.x - r.left()) / r.width()).clamp(0.0, 1.0));
        if x.dragged() {
            self.seek_drag = at;
        }
        if (x.drag_stopped() || x.clicked())
            && let Some(k) = self.seek_drag.take().or(at)
        {
            self.core(move |c| c.seek(k as f64 * d));
        }
        let live = if d > 0.0 { (core.position() / d).clamp(0.0, 1.0) as f32 } else { 0.0 };
        let k = self.seek_drag.unwrap_or(live);
        let p = ui.painter();
        fill(p, r, 4.5, white(0.38));
        fill(p, Rect::from_min_size(r.min, vec2((r.width() * k).max(9.0), 9.0)), 4.5, Color32::WHITE);
        if x.hovered() || x.dragged() {
            text(p, pos2(r.left(), r.bottom() + 14.0), Align2::LEFT_CENTER, &clock(k as f64 * d), st(12.0, 500, white(0.7)));
            text(p, pos2(r.right(), r.bottom() + 14.0), Align2::RIGHT_CENTER, &clock(d), st(12.0, 500, white(0.7)));
        }
    }

    // ---------- mini player ----------

    pub fn mini_player(&mut self, ui: &mut Ui, core: &Core, w: f32, h: f32) {
        let p = ui.painter().clone();
        p.rect_filled(rr(0.0, 0.0, w, h), 0.0, self.t.container);
        if let Some((id, a, _)) = core.current().and_then(|t| pic(p.ctx(), &t.thumbnail, Look::Wash)) {
            tex(&p, id, rr(0.0, 0.0, w, h), 0.0, Rect::from_min_max(pos2(0.0, 0.3), pos2(1.0, 0.7)), white(0.3 * a));
        }
        let x = ui.interact(rr(0.0, 0.0, w, h), ui.scope_id().with("mini-drag"), Sense::click_and_drag());
        if x.drag_started_by(PointerButton::Primary) {
            ui.ctx().send_viewport_cmd(ViewportCommand::StartDrag);
        }
        if x.double_clicked() {
            self.acts.push(Act::Mini);
        }
        mark(&p, rr(12.0, 6.0, 16.0, 16.0), (self.flow * 0.12) as f32);
        text(&p, pos2(34.0, 14.0), Align2::LEFT_CENTER, "Melodix", st(12.0, 700, fade(self.t.on, 0.9)));
        let lyr = h >= 240.0;
        let none = Color32::TRANSPARENT;
        let b = |i: f32| rr(w - 32.0 - i * 26.0, 2.0, 24.0, 24.0);
        if self.round(ui, b(0.0), "m-x", "close", 12.0, none, self.t.on_var).clicked() {
            self.acts.push(Act::Close);
        }
        if self.round(ui, b(1.0), "m-max", "mini", 12.0, none, self.t.on_var).on_hover_text(crate::tongue::say("Back to the full window")).clicked() {
            self.acts.push(Act::Mini);
        }
        if self.round(ui, b(2.0), "m-lyr", "note", 12.0, none, if lyr { self.t.primary } else { self.t.on_var }).on_hover_text(crate::tongue::say("Lyrics")).clicked() {
            self.acts.push(Act::MiniLyrics(!lyr));
        }
        let m = w.min(h);
        let side = (m * 0.24).clamp(48.0, 136.0).max(if lyr { 48.0 } else { 56.0 });
        let bar_y = h - 26.0;
        let cy = if lyr { 34.0 + side / 2.0 } else { (28.0 + bar_y) / 2.0 };
        let art = rr(16.0, cy - side / 2.0, side, side);
        let t = core.current().cloned();
        cover(&p, t.as_ref().map(|t| t.thumbnail.as_str()).unwrap_or(""), art, 12.0, &self.t);
        let (title, artist) = t.as_ref().map(|t| (t.title.as_str(), t.artist.as_str())).unwrap_or(("No track playing", "Select a track to listen"));
        let play = w - 16.0 - 32.0 - 6.0 - 20.0;
        let tw = play - 20.0 - 6.0 - 32.0 - 12.0 - (art.right() + 12.0);
        text_dots(&p, pos2(art.right() + 12.0, cy - 19.0), tw, title, st(14.0, 600, self.t.on));
        text_dots(&p, pos2(art.right() + 12.0, cy + 2.0), tw, artist, st(12.0, 400, fade(self.t.on, 0.7)));
        let g = self.t.veil(0.06);
        if self.round(ui, rr(play - 20.0 - 38.0, cy - 16.0, 32.0, 32.0), "m-prev", "prev", 16.0, g, self.t.on).clicked() {
            self.core(|c| c.back());
        }
        self.play_button(ui, core, pos2(play, cy), 40.0, 40.0, 14.0, 18.0);
        if self.round(ui, rr(play + 26.0, cy - 16.0, 32.0, 32.0), "m-next", "next", 16.0, g, self.t.on).clicked() {
            self.core(|c| c.skip());
        }
        self.progress(ui, core, rr(14.0, bar_y - 8.0, w - 28.0, 26.0));
        if lyr {
            let b = Rect::from_min_max(pos2(16.0, art.bottom() + 10.0), pos2(w - 16.0, bar_y - 12.0));
            if core.lyrics.lines.is_empty() {
                text(&p, b.center(), Align2::CENTER_CENTER, if core.lyrics_busy { "Looking for lyrics..." } else { "No lyrics for this song" }, st(13.0, 500, fade(self.t.outline, 0.8)));
            } else {
                self.lyrics(ui, core, b, false);
            }
        }
    }
}

// The clock time the queue ends at, and how long that still takes.
fn queue_end(core: &Core) -> (String, String) {
    let l = &core.lib;
    let rest: f64 = l.queue.iter().skip(l.queue_pos + 1).map(|t| t.duration).sum::<f64>() + (core.duration() - core.position()).max(0.0);
    let m = (rest / 60.0).round() as u64;
    let (_, _, _, hh, mm) = store::local_date();
    let end = (hh * 60 + mm) as u64 + m;
    let (eh, em) = (end / 60 % 24, end % 60);
    let left = if m >= 60 { format!("{} hr {} min left", m / 60, m % 60) } else { format!("{m} min left") };
    (format!("{}:{em:02} {}", (eh + 11) % 12 + 1, if eh < 12 { "AM" } else { "PM" }), left)
}
