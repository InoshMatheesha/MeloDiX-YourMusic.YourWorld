// Water-like motion: the highlight that slides between items, sliders, and rows carried to a new place.
use crate::gfx::*;
use crate::kit::*;
use crate::shell::{ease, smooth};
use crate::theme::*;
use egui::*;
use std::collections::HashMap;

// A damped spring. Below z = 1 it runs a little past its goal and wobbles back.
#[derive(Clone, Copy, Default, Debug)]
pub struct Spring {
    pub at: f32,
    pub v: f32,
}

impl Spring {
    // Moves on by dt; answers false once it rests.
    pub fn go(&mut self, to: f32, w: f32, z: f32, dt: f32) -> bool {
        // Short steps stay steady on slow frames.
        let n = (dt / 0.004).ceil().max(1.0);
        let h = dt / n;
        for _ in 0..n as usize {
            self.v += (w * w * (to - self.at) - 2.0 * z * w * self.v) * h;
            self.at += self.v * h;
        }
        if (to - self.at).abs() < 0.1 && self.v.abs() < 2.0 {
            *self = Spring { at: to, v: 0.0 };
            return false;
        }
        true
    }
}

// The edge in front is quick, the one behind is slower, so a moving drop stretches.
const FRONT: (f32, f32) = (23.0, 0.72);
const BACK: (f32, f32) = (14.0, 0.62);

#[derive(Clone, Default)]
pub struct Blob {
    // Left, right, top and bottom.
    e: [Spring; 4],
    goal: Option<(usize, Rect)>,
    ahead: [bool; 2],
    pace: f32,
    show: f32,
    seen: f64,
    moved: f64,
}

// Where the drop is now and how much of it shows.
#[derive(Clone, Copy)]
pub struct Drop {
    pub r: Rect,
    pub show: f32,
    // The colour of what it covers, and how much bigger that is drawn.
    pub ink: Color32,
    pub grow: f32,
}

impl Drop {
    // Share of this item that is under water.
    pub fn over(&self, b: Rect) -> f32 {
        let i = self.r.intersect(b);
        if i.width() <= 0.0 || i.height() <= 0.0 {
            return 0.0;
        }
        (i.area() / b.area().max(1.0)).clamp(0.0, 1.0) * self.show
    }
}

fn sides(r: Rect) -> [f32; 4] {
    [r.left(), r.right(), r.top(), r.bottom()]
}

impl Blob {
    // `lane` is the stretch from the first to the last item; the drop flattens against its ends.
    pub fn flow(&mut self, goal: Option<(usize, Rect)>, lane: Rect, now: f64, dt: f32, calm: bool) -> (Drop, bool) {
        let fresh = now - self.seen > 0.3 || self.show < 0.02;
        self.seen = now;
        let mut busy = false;
        if let Some((i, g)) = goal {
            let to = sides(g);
            match self.goal {
                Some((was, old)) if !fresh && was == i => {
                    // The same item in another place: the page scrolled or the layout changed.
                    for (e, (a, b)) in self.e.iter_mut().zip(to.into_iter().zip(sides(old))) {
                        e.at += a - b;
                    }
                }
                Some(_) if !fresh => {
                    let here = [(self.e[0].at + self.e[1].at) / 2.0, (self.e[2].at + self.e[3].at) / 2.0];
                    let d = g.center() - pos2(here[0], here[1]);
                    self.ahead = [d.x > 0.0, d.y > 0.0];
                    // Long trips glide instead of zipping.
                    let easy = g.width().min(g.height()).max(40.0) * 3.0;
                    self.pace = (easy / d.length().max(easy)).powf(0.3).max(0.72);
                    self.moved = now;
                }
                _ => {
                    self.e = to.map(|at| Spring { at, v: 0.0 });
                    self.moved = -10.0;
                }
            }
            self.goal = goal;
            for (k, (e, to)) in self.e.iter_mut().zip(to).enumerate() {
                if calm {
                    *e = Spring { at: to, v: 0.0 };
                    continue;
                }
                let (w, z) = if (k % 2 == 1) == self.ahead[k / 2] { FRONT } else { BACK };
                busy |= e.go(to, w * self.pace.max(0.5), z, dt);
            }
        }
        let want = goal.is_some() as u8 as f32;
        self.show += (want - self.show) * if calm { 1.0 } else { 1.0 - (-dt * 16.0).exp() };
        if (want - self.show).abs() < 0.01 {
            self.show = want;
        } else {
            busy = true;
        }
        let Some((_, rest)) = self.goal else { return (Drop { r: Rect::NOTHING, show: 0.0, ink: Color32::WHITE, grow: 0.0 }, busy) };
        let [l, r, t, b] = self.e.map(|e| e.at);
        // The edges may cross while it wobbles; it is still one drop.
        let mut q = Rect::from_min_max(pos2(l.min(r), t.min(b)), pos2(l.max(r), t.max(b)));
        // A long drop is a thin drop, a squashed one is wider.
        let wide = |len: f32, rest: f32| {
            let k = (len - rest) / rest.max(1.0);
            if k > 0.0 { 1.0 - 0.22 * (k / 1.5).min(1.0) } else { 1.0 - 0.3 * k.max(-0.25) }
        };
        let (kx, ky) = (wide(q.height(), rest.height()), wide(q.width(), rest.width()));
        q = Rect::from_center_size(q.center(), vec2((q.width() * kx).max(rest.width() * 0.7), (q.height() * ky).max(rest.height() * 0.7)));
        let lane = lane.union(rest);
        q = Rect::from_min_max(q.min.max(lane.min), q.max.min(lane.max));
        (Drop { r: q, show: self.show, ink: Color32::WHITE, grow: 0.0 }, busy)
    }
}

// How a drop looks: filled with the accent, or clear.
#[derive(Clone, Copy, PartialEq)]
pub enum Water {
    Tint,
    Clear,
}

// A row on its way to another place in its list.
pub struct Carry {
    pub list: String,
    from: usize,
    to: usize,
    // The song or playlist it holds, to notice when the list changed underneath.
    mark: String,
    // Pointer below the top of the row.
    grab: f32,
    // How far each row is from its own place.
    off: Vec<f32>,
    pub held: bool,
    lift: f32,
    born: u64,
}

// Puts a list in the order it has after one item moved.
pub fn moved(n: usize, from: usize, to: usize) -> Vec<usize> {
    let mut l: Vec<usize> = (0..n).collect();
    let x = l.remove(from);
    l.insert(to, x);
    l
}

// A list whose rows can be carried.
#[derive(Clone, Copy)]
pub struct Rail<'a> {
    pub key: &'a str,
    // Name of the scroll area it lives in.
    pub scroll: &'a str,
    pub n: usize,
    pub step: f32,
    // Screen height of the first row.
    pub top: f32,
    // This many rows at the start stay where they are.
    pub lock: usize,
    pub clip: Rect,
}

impl View {
    // ---------- the highlight ----------

    // Draws the drop behind the chosen item; call it before the items themselves.
    pub fn water(&self, ui: &Ui, key: &str, goal: Option<(usize, Rect)>, lane: Rect, look: Water) -> Drop {
        let (d, busy, moved) = {
            let mut all = self.blobs.borrow_mut();
            let b = all.entry(key.to_string()).or_default();
            let (mut d, busy) = b.flow(goal, lane, self.time, self.dt, self.calm);
            d.ink = self.t.primary;
            (d, busy, b.moved)
        };
        if busy {
            ui.ctx().request_repaint();
        }
        if d.show < 0.01 {
            return d;
        }
        let p = ui.painter();
        let r = Rect::from_center_size(d.r.center(), d.r.size() * (0.6 + 0.4 * d.show));
        let k = r.width().min(r.height()) / 2.0;
        // A ring runs outward where the drop lands.
        let age = (self.time - moved - 0.16) as f32 / 0.5;
        if (0.0..1.0).contains(&age) && !self.calm {
            let g = 9.0 * ease(age);
            stroke(p, r.expand(g), k + g, 1.5, fade(self.t.primary, 0.32 * (1.0 - age) * d.show));
            ui.ctx().request_repaint();
        }
        let (body, edge) = match look {
            Water::Tint => (fade(self.t.primary, 0.2 * d.show), fade(self.t.primary, 0.26 * d.show)),
            Water::Clear => (self.t.veil(0.1 * d.show), self.t.veil(0.1 * d.show)),
        };
        fill(p, r, k, body);
        stroke(p, r, k, 1.0, edge);
        d
    }

    // ---------- sliders ----------

    // Where the knob of a slider is drawn; it springs after its value.
    fn knob(&self, ui: &Ui, id: Id, goal: f32, held: bool) -> Spring {
        let (mut s, seen) = ui.data(|d| d.get_temp::<(Spring, f64)>(id)).unwrap_or((Spring { at: goal, v: 0.0 }, -10.0));
        if self.calm || self.time - seen > 0.3 {
            s = Spring { at: goal, v: 0.0 };
        } else if s.go(goal, if held { 60.0 } else { 26.0 }, if held { 1.0 } else { 0.6 }, self.dt) {
            ui.ctx().request_repaint();
        }
        ui.data_mut(|d| d.insert_temp(id, (s, self.time)));
        s
    }

    // A thin rail with a knob like a drop. v and the answer are 0..1.
    pub fn slider(&self, ui: &Ui, r: Rect, key: impl Named, v: f32, o: &Slide) -> Option<f32> {
        #[cfg(feature = "tour")]
        crate::audit::seen(&key, r);
        let x = ui.interact(r, ui.scope_id().with(key), Sense::click_and_drag()).on_hover_cursor(CursorIcon::PointingHand);
        // A track narrower than the knob would make clamp panic (min above max).
        let (x0, x1) = (r.left() + KNOB, (r.right() - KNOB).max(r.left() + KNOB));
        let mut goal = egui::lerp(x0..=x1, v.clamp(0.0, 1.0));
        let mut out = None;
        let held = x.is_pointer_button_down_on();
        if x.double_clicked() {
            out = o.rest;
        } else if (held || x.drag_stopped())
            && let Some(q) = x.interact_pointer_pos()
        {
            goal = q.x.clamp(x0, x1);
            out = Some((goal - x0) / (x1 - x0).max(1.0));
        }
        let s = self.knob(ui, x.id.with("k"), goal - r.left(), held);
        let h = ui.ctx().animate_bool_with_time(x.id.with("h"), x.hovered() || held, 0.16);
        let d = ui.ctx().animate_bool_with_time(x.id.with("d"), held, 0.14);
        ui.data_mut(|m| m.insert_temp(x.id.with("held"), d));
        let (kx, y) = ((r.left() + s.at).clamp(x0 - 3.0, x1 + 3.0), r.center().y);
        let p = ui.painter();
        let tall = 6.0 + 2.0 * h;
        let bar = |a: f32, b: f32| Rect::from_min_max(pos2(a.min(b), y - tall / 2.0), pos2(a.max(b), y + tall / 2.0));
        fill(p, bar(r.left(), r.right()), tall / 2.0, self.t.track());
        let from = o.mid.map(|m| egui::lerp(x0..=x1, m)).unwrap_or(r.left());
        fill(p, bar(from, kx), tall / 2.0, self.t.primary);
        for m in o.marks.iter().copied().chain(o.mid) {
            let mx = egui::lerp(x0..=x1, m);
            if (mx - kx).abs() > 13.0 {
                let on = (mx - from) * (kx - mx) > 0.0;
                p.circle_filled(pos2(mx, y), 1.7, if on { fade(self.t.on_primary, 0.7) } else { fade(self.t.on, 0.5) });
            }
        }
        // Fast moves pull the drop long and thin.
        if self.glassy() {
            self.glass_knob(ui, x.id, pos2(kx, y), s.v, held, vec2(12.0, 8.5), 1.0);
            if d > 0.02 && !o.show.is_empty() {
                self.bubble(ui, pos2(kx, y - 11.0 - 8.0 * d), o.show, d);
            }
            return out;
        }
        let pull = if self.calm { 0.0 } else { (s.v.abs() / 90.0).min(12.0) };
        let size = KNOB * 2.0 + 2.0 * h;
        let k = Rect::from_center_size(pos2(kx, y), vec2(size + pull, size - pull * 0.35));
        let round = k.height() / 2.0;
        fill(p, k.expand(7.0 * h), round + 7.0 * h, fade(self.t.primary, 0.16 * h));
        shadow(p, k, round, 2.0, 8.0, 0.0, black(0.35));
        fill(p, k, round, self.t.primary);
        p.circle_filled(k.center(), 3.2 + 1.6 * d, self.t.on_primary);
        if d > 0.02 && !o.show.is_empty() {
            self.bubble(ui, pos2(kx, k.top() - 8.0), o.show, d);
        }
        out
    }

    // How far a slider is held, from the last frame, so its value pill can step aside.
    pub fn held(&self, ui: &Ui, key: impl Named) -> f32 {
        ui.data(|m| m.get_temp(ui.scope_id().with(key).with("held")).unwrap_or(0.0))
    }

    // The value in a drop that hangs over the knob.
    fn bubble(&self, ui: &Ui, foot: Pos2, s: &str, k: f32) {
        let f = st(13.0, 700, fade(self.t.on_primary, k));
        let w = line(ui.painter(), s, &f).size().x + 20.0;
        let z = if self.calm { 1.0 } else { 0.5 + 0.5 * smooth(k) };
        let r = Rect::from_center_size(foot - vec2(0.0, 17.0 * z), vec2(w * z, 26.0 * z));
        let p = ui.painter();
        shadow(p, r, 13.0 * z, 4.0, 14.0, 0.0, black(0.35 * k));
        fill(p, r, 13.0 * z, fade(self.t.primary, k));
        p.add(Shape::convex_polygon(vec![pos2(foot.x - 5.0 * z, r.bottom() - 1.0), pos2(foot.x + 5.0 * z, r.bottom() - 1.0), pos2(foot.x, foot.y + 2.0)], fade(self.t.primary, k), Stroke::NONE));
        if k > 0.5 {
            text(p, r.center(), Align2::CENTER_CENTER, s, f);
        }
    }

    // The small one for volume; the wheel turns it too.
    pub fn thin_slider(&self, ui: &Ui, r: Rect, key: impl Named, v: f32, active: Color32) -> Option<f32> {
        let x = ui.interact(r.expand2(vec2(6.0, 6.0)), ui.scope_id().with(key), Sense::click_and_drag()).on_hover_cursor(CursorIcon::PointingHand);
        let mut v = v.clamp(0.0, 1.0);
        let mut out = None;
        let held = x.is_pointer_button_down_on();
        let (x0, x1) = (r.left() + 6.0, (r.right() - 6.0).max(r.left() + 6.0));
        if held && let Some(q) = x.interact_pointer_pos() {
            v = ((q.x - x0) / (x1 - x0).max(1.0)).clamp(0.0, 1.0);
            out = Some(v);
        } else if x.hovered() {
            let d = ui.input(|i| i.smooth_scroll_delta.y);
            if d != 0.0 {
                v = (v + d / 800.0).clamp(0.0, 1.0);
                out = Some(v);
            }
        }
        let s = self.knob(ui, x.id.with("k"), x0 + v * (x1 - x0) - r.left(), held);
        let h = ui.ctx().animate_bool_with_time(x.id.with("h"), x.hovered() || held, 0.16);
        let p = ui.painter();
        let (kx, y) = ((r.left() + s.at).clamp(x0, x1), r.center().y);
        let tall = 4.0 + 1.5 * h;
        let bar = |a: f32, b: f32| Rect::from_min_max(pos2(a, y - tall / 2.0), pos2(b, y + tall / 2.0));
        fill(p, bar(r.left(), r.right()), tall / 2.0, self.t.track());
        fill(p, bar(r.left(), kx), tall / 2.0, active);
        if self.glassy() {
            self.glass_knob(ui, x.id, pos2(kx, y), s.v, held, vec2(10.0, 7.0), 1.0);
            return out;
        }
        let pull = if self.calm { 0.0 } else { (s.v.abs() / 90.0).min(6.0) };
        let size = 10.0 + 4.0 * h;
        let k = Rect::from_center_size(pos2(kx, y), vec2(size + pull, size - pull * 0.35));
        shadow(p, k, size / 2.0, 1.0, 6.0, 0.0, black(0.4));
        fill(p, k, k.height() / 2.0, Color32::WHITE);
        out
    }

    // On and off; the thumb stretches across like a drop.
    pub fn switch(&self, ui: &Ui, at: Pos2, key: impl Named, on: bool) -> bool {
        let r = Rect::from_min_size(at, vec2(52.0, 32.0));
        #[cfg(feature = "tour")]
        crate::audit::seen(&key, r);
        let x = hit(ui, r, key);
        let k = ui.ctx().animate_bool_with_time(x.id.with("on"), on, 0.2);
        let goal = if on { r.width() - 16.0 } else { 16.0 };
        let s = self.knob(ui, x.id.with("k"), goal, false);
        let p = ui.painter();
        let off = fade(self.t.highest, self.t.alpha.max(0.5));
        fill(p, r, 16.0, mix(off, self.t.primary, k));
        stroke(p, r, 16.0, 1.5, fade(self.t.outline, 0.7 * (1.0 - k)));
        let h = ui.ctx().animate_bool_with_time(x.id.with("h"), x.hovered(), 0.15);
        let size = 16.0 + 7.0 * k + 2.0 * h;
        let pull = if self.calm { 0.0 } else { (s.v.abs() / 28.0).min(12.0) };
        let b = Rect::from_center_size(pos2(r.left() + s.at.clamp(13.0, r.width() - 13.0), r.center().y), vec2(size + pull, size - pull * 0.3));
        let b = Rect::from_min_max(pos2(b.left().max(r.left() + 4.0), b.top()), pos2(b.right().min(r.right() - 4.0), b.bottom()));
        fill(p, b, b.height() / 2.0, mix(self.t.outline, self.t.on_primary, k));
        x.clicked()
    }

    // ---------- carried rows ----------

    // The row drawn last, over the others.
    pub fn lifted(&self, key: &str) -> Option<usize> {
        self.carry.as_ref().filter(|c| c.list == key).map(|c| c.from)
    }

    pub fn carrying(&self) -> bool {
        self.carry.as_ref().is_some_and(|c| c.held)
    }

    // Rows in the order they are drawn.
    pub fn rows_of(&self, l: &Rail) -> impl Iterator<Item = usize> + use<> {
        let (n, top) = (l.n, self.lifted(l.key).filter(|i| *i < l.n));
        (0..n).filter(move |i| Some(*i) != top).chain(top)
    }

    pub fn row_y(&self, l: &Rail, i: usize) -> f32 {
        let off = self.carry.as_ref().filter(|c| c.list == l.key).and_then(|c| c.off.get(i)).copied().unwrap_or(0.0);
        l.top + i as f32 * l.step + off
    }

    // 1 for a row in the hand, 0 for one that rests.
    pub fn row_lift(&self, l: &Rail, i: usize) -> f32 {
        self.carry.as_ref().filter(|c| c.list == l.key && c.from == i).map(|c| c.lift).unwrap_or(0.0)
    }

    // The free place a carried row would land in.
    pub fn row_gap(&self, ui: &Ui, l: &Rail) -> Option<(f32, f32)> {
        let c = self.carry.as_ref().filter(|c| c.list == l.key && c.held)?;
        let y = ui.ctx().animate_value_with_time(Id::unique(("gap", c.born)), c.to as f32 * l.step, if self.calm { 0.0 } else { 0.14 });
        Some((l.top + y, c.lift))
    }

    // Starts carrying when this row is dragged.
    pub fn row_grab(&mut self, ui: &Ui, l: &Rail, i: usize, x: &Response, mark: impl FnOnce() -> String) {
        if i < l.lock || l.n < l.lock + 2 || !x.drag_started_by(PointerButton::Primary) {
            return;
        }
        let Some(q) = ui.input(|i| i.pointer.press_origin()) else { return };
        self.carry = Some(Carry { list: l.key.into(), from: i, to: i, mark: mark(), grab: q.y - self.row_y(l, i), off: vec![0.0; l.n], held: true, lift: 0.0, born: self.time.to_bits() });
    }

    // Moves every row on; answers (from, to) when one was put down somewhere else.
    pub fn rows_settle(&mut self, ui: &Ui, l: &Rail, mark: impl Fn(usize) -> String) -> Option<(usize, usize)> {
        let mut c = self.carry.take_if(|c| c.list == l.key)?;
        let (calm, dt) = (self.calm, self.dt);
        let near = |rate: f32| if calm { 1.0 } else { 1.0 - (-dt * rate).exp() };
        let mut done = None;
        ui.ctx().request_repaint();
        if c.held {
            // The list changed while the row was in the hand.
            if c.from >= l.n || mark(c.from) != c.mark {
                return None;
            }
            c.off.resize(l.n, 0.0);
            if let Some(q) = ui.ctx().pointer_latest_pos() {
                self.row_scroll(l, q.y);
                let home = l.top + c.from as f32 * l.step;
                let (lo, hi) = (l.top + l.lock as f32 * l.step, l.top + (l.n - 1) as f32 * l.step);
                let y = (q.y - c.grab).clamp(lo - 10.0, hi + 10.0).clamp(l.clip.top() + 2.0, (l.clip.bottom() - l.step - 14.0).max(l.clip.top() + 2.0));
                c.off[c.from] += (y - home - c.off[c.from]) * near(38.0);
                c.to = (c.from as f32 + c.off[c.from] / l.step).round().clamp(l.lock as f32, (l.n - 1) as f32) as usize;
            }
            for (i, o) in c.off.iter_mut().enumerate() {
                let goal = match i {
                    _ if i == c.from => continue,
                    _ if i > c.from && i <= c.to => -l.step,
                    _ if i < c.from && i >= c.to => l.step,
                    _ => 0.0,
                };
                *o += (goal - *o) * near(17.0);
            }
            c.lift += (1.0 - c.lift) * near(20.0);
            ui.ctx().set_cursor_icon(CursorIcon::Grabbing);
            if ui.input(|i| i.key_pressed(Key::Escape)) {
                c.held = false;
            } else if !ui.input(|i| i.pointer.primary_down()) {
                // Each row keeps the place it is drawn at and glides from there.
                let l2 = moved(l.n, c.from, c.to);
                c.off = l2.iter().enumerate().map(|(j, i)| (*i as f32 - j as f32) * l.step + c.off[*i]).collect();
                done = (c.from != c.to).then_some((c.from, c.to));
                c.from = c.to;
                c.held = false;
            }
        } else {
            c.off.iter_mut().for_each(|o| *o -= *o * near(15.0));
            c.lift -= c.lift * near(13.0);
            if c.lift < 0.02 && c.off.iter().all(|o| o.abs() < 0.4) {
                return None;
            }
        }
        self.carry = Some(c);
        done
    }

    // The list runs along when the hand is near its top or bottom.
    fn row_scroll(&mut self, l: &Rail, y: f32) {
        let zone = 64f32.min(l.clip.height() / 4.0);
        let (up, down) = ((l.clip.top() + zone - y) / zone, (y - l.clip.bottom() + zone) / zone);
        let k = down.clamp(0.0, 1.5).powi(2) - up.clamp(0.0, 1.5).powi(2);
        if k != 0.0
            && let Some(s) = self.scroll.get_mut(l.scroll)
        {
            s.pos = (s.pos + k * 900.0 * self.dt).clamp(0.0, s.max);
            s.goal = s.pos;
        }
    }

    // Six dots that say a row can be dragged.
    pub fn grip(&self, p: &Painter, c: Pos2, a: f32) {
        for k in 0..6 {
            p.circle_filled(c + vec2((k % 2) as f32 * 5.0 - 2.5, (k / 2) as f32 * 5.0 - 5.0), 1.3, fade(self.t.on_var, a));
        }
    }
}

// Half the width of a slider's knob.
const KNOB: f32 = 9.0;

#[derive(Default)]
pub struct Slide<'a> {
    // Dots on the rail.
    pub marks: &'a [f32],
    // Filled from here instead of from the left.
    pub mid: Option<f32>,
    // Shown over the knob while it is held.
    pub show: &'a str,
    // Where a double click puts it.
    pub rest: Option<f32>,
}

// Maps a share of the slider to the middle of its knob.
pub fn slide_x(r: Rect, k: f32) -> f32 {
    egui::lerp(r.left() + KNOB..=r.right() - KNOB, k)
}

pub type Blobs = std::cell::RefCell<HashMap<String, Blob>>;

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_spring_lands_on_its_goal() {
        for dt in [0.004, 0.016, 0.05] {
            let mut s = Spring::default();
            let mut top = 0f32;
            let mut t = 0.0;
            while s.go(100.0, FRONT.0, FRONT.1, dt) {
                top = top.max(s.at);
                t += dt;
                assert!(t < 2.0, "never rests at dt {dt}");
            }
            assert_eq!(s.at, 100.0);
            assert!(top > 100.5 && top < 112.0, "{top}");
        }
    }

    #[test]
    fn a_drop_stretches_stays_on_its_lane_and_lands() {
        let item = |i: usize| rr(0.0, i as f32 * 48.0, 200.0, 46.0);
        let lane = item(0).union(item(8));
        let mut b = Blob::default();
        let mut now = 0.0;
        for _ in 0..40 {
            now += 0.016;
            b.flow(Some((0, item(0))), lane, now, 0.016, false);
        }
        let mut long = 0f32;
        let mut last = Rect::NOTHING;
        for _ in 0..120 {
            now += 0.016;
            let (d, _) = b.flow(Some((6, item(6))), lane, now, 0.016, false);
            assert!(d.r.top() >= lane.top() - 0.01 && d.r.bottom() <= lane.bottom() + 0.01);
            long = long.max(d.r.height());
            last = d.r;
        }
        assert!(long > 90.0, "no stretch: {long}");
        assert!((last.min - item(6).min).length() < 0.5 && (last.max - item(6).max).length() < 0.5, "{last:?}");
        // Scrolling moves it at once, without a wobble.
        let up = item(6).translate(vec2(0.0, -30.0));
        let (d, _) = b.flow(Some((6, up)), lane, now + 0.016, 0.016, false);
        assert!((d.r.min - up.min).length() < 0.5);
    }

    #[test]
    fn moved_matches_remove_and_insert() {
        assert_eq!(moved(5, 1, 3), [0, 2, 3, 1, 4]);
        assert_eq!(moved(5, 4, 0), [4, 0, 1, 2, 3]);
        assert_eq!(moved(3, 1, 1), [0, 1, 2]);
    }
}
