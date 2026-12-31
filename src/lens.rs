// Liquid glass, as in the Android app: the lens on the sidebar, slider knobs, and a menu that flows out of the pointer.
use crate::glass::{self, Kind, Piece};
use crate::gfx::*;
use crate::kit::*;
use crate::liquid::{Drop, Spring};
use crate::theme::{self, *};
use egui::*;

// Springs as (speed, damping). Lift and the like count from 0 to 100, because a spring rests within 0.1.
const TRAVEL: (f32, f32) = (20.5, 0.88);
const FOLLOW: (f32, f32) = (37.4, 0.95);
const RAISE: (f32, f32) = (38.7, 0.85);
const SINK: (f32, f32) = (26.5, 1.0);
const POP: (f32, f32) = (22.8, 0.32);
// From letting go of the glass to the bounce, and how long the flash of light takes.
const LAND: f32 = 0.1;
const FLASH: f32 = 0.62;

fn go(s: &mut Spring, to: f32, (w, z): (f32, f32), dt: f32) -> bool {
    s.go(to, w, z, dt)
}

// Eases from 0 to 1 and stays there.
fn smooth(t: f32) -> f32 {
    crate::shell::smooth(t.clamp(0.0, 1.0))
}

// The highlight of a list: it rests as coloured glass, lifts, slides to another item and lands there.
#[derive(Clone, Default)]
pub struct Lens {
    at: [Spring; 2],
    size: Vec2,
    goal: Option<(usize, Rect)>,
    up: bool,
    lift: Spring,
    pop: Spring,
    // Time left until it bounces.
    land: f32,
    sweep: f32,
    show: f32,
    seen: f64,
    // The mouse button is down on the list, and it moved far enough to carry the lens along.
    pub held: bool,
    pub carried: bool,
}

// How the lens is drawn now.
#[derive(Clone, Copy, Debug)]
pub struct Bead {
    pub r: Rect,
    // Where it would be at rest, for the colour of the items.
    pub rest: Rect,
    pub lift: f32,
    pub pop: f32,
    pub sweep: f32,
    pub show: f32,
}

impl Lens {
    // `hand` is the pointer while it carries the lens.
    // Answers false once nothing moves any more.
    pub fn flow(&mut self, goal: Option<(usize, Rect)>, hand: Option<Pos2>, now: f64, dt: f32, calm: bool) -> bool {
        let fresh = now - self.seen > 0.3 || self.show < 0.02;
        self.seen = now;
        let mut busy = false;
        if let Some((i, g)) = goal {
            let here = |s: &mut Self| s.at = [g.center().x, g.center().y].map(|at| Spring { at, v: 0.0 });
            match self.goal {
                _ if fresh => {
                    here(self);
                    self.size = g.size();
                    self.lift = Spring::default();
                    self.up = false;
                    self.land = if calm { 0.0 } else { LAND };
                }
                // The same item in another place: the window or the list changed its size.
                Some((was, old)) if was == i && !self.held => {
                    let d = g.center() - old.center();
                    self.at[0].at += d.x;
                    self.at[1].at += d.y;
                }
                _ => self.up = true,
            }
            self.goal = goal;
            self.size += (g.size() - self.size) * (1.0 - (-dt * 18.0).exp());
            if (g.size() - self.size).length() < 0.3 {
                self.size = g.size();
            }
            if self.held {
                self.up = true;
                (self.land, self.sweep) = (0.0, 0.0);
            }
            let to = hand.unwrap_or(g.center());
            if calm {
                here(self);
                self.size = g.size();
                (self.up, self.land, self.sweep) = (false, 0.0, 0.0);
                (self.lift, self.pop) = Default::default();
            } else {
                let with = if hand.is_some() { FOLLOW } else { TRAVEL };
                busy |= go(&mut self.at[0], to.x, with, dt);
                busy |= go(&mut self.at[1], to.y, with, dt);
            }
            // It sinks once it is there and was really up, so a quick click shows the glass too.
            let near = (to - pos2(self.at[0].at, self.at[1].at)).length() < 4.0;
            if self.up && !self.held && near && self.lift.at > 95.0 {
                self.up = false;
                self.land = LAND;
            }
        }
        busy |= go(&mut self.lift, if self.up { 100.0 } else { 0.0 }, if self.up { RAISE } else { SINK }, dt);
        if self.land > 0.0 {
            self.land -= dt;
            busy = true;
            if self.land <= 0.0 {
                self.pop.v = 340.0;
                self.sweep = 0.001;
            }
        }
        busy |= go(&mut self.pop, 0.0, POP, dt);
        if self.sweep > 0.0 {
            self.sweep += dt / FLASH;
            busy = true;
            if self.sweep >= 1.0 {
                self.sweep = 0.0;
            }
        }
        let want = goal.is_some() as u8 as f32;
        self.show += (want - self.show) * if calm { 1.0 } else { 1.0 - (-dt * 16.0).exp() };
        if (want - self.show).abs() < 0.01 {
            self.show = want;
        }
        busy || self.up || self.show != want
    }

    pub fn bead(&self, big: Vec2) -> Option<Bead> {
        if self.goal.is_none() || self.show < 0.01 {
            return None;
        }
        let mid = pos2(self.at[0].at, self.at[1].at);
        let lift = (self.lift.at / 100.0).max(0.0);
        let pop = self.pop.at / 100.0 * (1.0 - lift.min(1.0));
        let stretch = 0.06 * (self.at[1].v.abs() / 750.0).min(1.0) * lift;
        let s = self.size + vec2(4.0, 4.0);
        // Wide pills bounce less, or they would leave the sidebar.
        let wide = (s.y / s.x.max(1.0)).min(1.0);
        let size = vec2(egui::lerp(s.x..=big.x, lift) * (1.0 - stretch / 2.0) * (1.0 + pop * wide), egui::lerp(s.y..=big.y, lift) * (1.0 + stretch) * (1.0 - pop * 0.8));
        Some(Bead {
            r: Rect::from_center_size(mid, size * (0.6 + 0.4 * self.show)),
            rest: Rect::from_center_size(mid, self.size),
            lift: lift.min(1.0),
            pop,
            sweep: self.sweep,
            show: self.show,
        })
    }
}

fn shoulder(b: &Bead, item: Pos2, corner: Vec2) -> Vec2 {
    let round = b.r.width().min(b.r.height()) / 2.0;
    let near = smooth(1.5 - (b.r.center() - item).length() / round.max(1.0)) * b.show;
    corner + (vec2(0.72, -0.72) * round - corner) * near
}

// The outline of a menu on its way out of the pointer (or back): first a drop, then a panel.
// `lead` is how far the lower edge is, `follow` the other three, both 0..1.
pub fn spill(lead: f32, follow: f32, menu: Rect, from: Pos2, round: f32) -> (Rect, f32) {
    let follow = follow.max(0.0);
    let wide = follow.powf(0.75);
    let r = Rect::from_min_max(
        pos2(egui::lerp(from.x - DROP..=menu.left(), wide), egui::lerp(from.y - DROP..=menu.top(), follow)),
        pos2(egui::lerp(from.x + DROP..=menu.right(), wide), egui::lerp(from.y + DROP..=menu.bottom(), lead.max(0.0))),
    );
    let most = r.width().min(r.height()) / 2.0;
    (r, egui::lerp(most..=round.min(most), smooth((follow - 0.35) / 0.6)))
}

const DROP: f32 = 22.0;

// A menu while it opens, and its picture while it flows back.
#[derive(Default)]
pub struct Spill {
    lead: Spring,
    follow: Spring,
    tall: Spring,
    from: Pos2,
    seen: f64,
    pub last: Option<Rows>,
}

#[derive(Clone)]
pub struct Rows {
    pub r: Rect,
    pub list: Vec<(&'static str, String)>,
    // The line between the groups comes before this one.
    pub gap: usize,
}

impl Spill {
    // Answers the outline now, its corners, and how open it is.
    pub fn flow(&mut self, open: bool, menu: Rect, from: Pos2, now: f64, dt: f32, calm: bool) -> (Rect, f32, f32, bool) {
        if open && (now - self.seen > 0.1 || self.from != from) {
            (self.lead, self.follow) = Default::default();
            self.tall = Spring { at: menu.height(), v: 0.0 };
            self.from = from;
        }
        self.seen = now;
        let to = if open { 100.0 } else { 0.0 };
        let mut busy = false;
        if calm {
            (self.lead, self.follow) = (Spring { at: to, v: 0.0 }, Spring { at: to, v: 0.0 });
            self.tall = Spring { at: menu.height(), v: 0.0 };
        } else {
            busy |= go(&mut self.lead, to, if open { (18.2, 0.78) } else { (25.5, 1.0) }, dt);
            busy |= go(&mut self.follow, to, if open { (17.0, 0.86) } else { (25.5, 1.0) }, dt);
            busy |= go(&mut self.tall, menu.height(), (24.0, 0.9), dt);
        }
        let menu = Rect::from_min_size(menu.min, vec2(menu.width(), self.tall.at));
        let f = self.follow.at / 100.0;
        let (r, round) = spill(self.lead.at / 100.0, f, menu, self.from, 24.0);
        (r, round, f, busy)
    }
}

impl View {
    pub fn glassy(&self) -> bool {
        glass::bends()
    }

    // The colours of the resting glass: Melodix blue, or the user's own accent if it is a strong one.
    fn beads(&self) -> [Color32; 3] {
        let blue = [Color32::from_rgb(51, 128, 255), Color32::from_rgb(33, 92, 245), Color32::from_rgb(76, 140, 204)];
        let (h, s, _) = to_hsl(self.t.primary);
        let k = smooth((s - 0.28) / 0.14);
        if k <= 0.0 {
            return blue;
        }
        let own = [hsl(h, 0.9, 0.58), hsl(h + 5.0, 0.8, 0.50), hsl(h - 7.0, 0.5, 0.55)];
        std::array::from_fn(|i| mix(blue[i], own[i], k))
    }

    // The part of the lens under the items; call `lens_over` once they are drawn.
    pub fn lens_under(&self, ui: &Ui, goal: Option<(usize, Rect)>, hand: Option<Pos2>, big: Vec2) -> Drop {
        let mut l = self.lens.borrow_mut();
        if l.flow(goal, hand, self.time, self.dt, self.calm) {
            ui.ctx().request_repaint();
        }
        let none = Drop { r: Rect::NOTHING, show: 0.0, ink: self.t.primary, grow: 0.0 };
        let Some(b) = l.bead(big) else { return none };
        let tint = self.beads();
        let rest = 1.0 - b.lift;
        glass::piece(ui.painter(), Piece {
            kind: Kind::Body,
            r: b.r,
            round: b.r.height() / 2.0,
            lift: b.lift,
            zoom: 1.0,
            sweep: 0.0,
            show: b.show * rest,
            tint,
            shade: [0.42 + 1.4 * b.pop.max(0.0), 13.0, 0.0],
            light: self.t.light,
        });
        let lifted = if self.t.light { tint[1] } else { mix(tint[0], Color32::WHITE, 0.45) };
        Drop { r: b.rest, show: b.show, ink: mix(Color32::WHITE, lifted, b.lift), grow: 0.1 * rest }
    }

    pub fn lens_over(&self, p: &Painter, big: Vec2) {
        let Some(b) = self.lens.borrow().bead(big) else { return };
        // A wide pill holds a whole label, so it enlarges less.
        let much = if b.r.width() > b.r.height() * 2.5 { 0.25 } else { 1.0 };
        glass::piece(p, Piece {
            kind: Kind::Lens,
            r: b.r,
            round: b.r.height() / 2.0,
            lift: b.lift,
            zoom: 1.0 + (0.15 * b.lift + (b.pop * 0.9).max(0.0)) * much,
            sweep: b.sweep,
            show: b.show,
            tint: self.beads(),
            shade: [0.32 * b.lift, 14.0, 5.0],
            light: self.t.light,
        });
    }

    // Where the number of a round item belongs: in its corner, or on the shoulder of the glass while that is over it.
    pub fn lens_shoulder(&self, item: Pos2, corner: Vec2, big: Vec2) -> Pos2 {
        let b = self.lens.borrow().bead(big);
        item + b.map_or(corner, |b| shoulder(&b, item, corner))
    }

    // The knob of a slider: a white pill that lifts into milky glass while it is held.
    // `show` hides it until the slider is pointed at. Draw the track first.
    pub fn glass_knob(&self, ui: &Ui, id: Id, at: Pos2, speed: f32, held: bool, half: Vec2, show: f32) {
        let id = id.with("glass");
        let (mut s, mut up, seen) = ui.data(|d| d.get_temp::<(Spring, bool, f64)>(id)).unwrap_or((Spring::default(), false, -10.0));
        if self.calm || self.time - seen > 0.3 {
            (s, up) = (Spring::default(), false);
        }
        if !self.calm {
            // Also a quick click gets to see the glass.
            up = held || (up && s.at < 95.0);
            if go(&mut s, if up { 100.0 } else { 0.0 }, if up { (33.2, 0.75) } else { SINK }, self.dt) || up {
                ui.ctx().request_repaint();
            }
        }
        ui.data_mut(|d| d.insert_temp(id, (s, up, self.time)));
        let lift = (s.at / 100.0).max(0.0);
        let show = show.max(lift.min(1.0));
        if show < 0.01 {
            return;
        }
        let grown = 1.0 + 0.8 * lift;
        let pull = if self.calm { 0.0 } else { (speed.abs() / 1500.0).min(1.0) * 0.12 };
        let size = vec2(half.x * (1.0 + pull), half.y * (1.0 - pull / 2.0)) * 2.0 * grown;
        let r = Rect::from_center_size(at, size);
        let p = ui.painter();
        if lift < 0.004 {
            shadow(p, r, r.height() / 2.0, 1.5, 6.0, 0.0, black(0.36 * show));
            return fill(p, r, r.height() / 2.0, white(show));
        }
        glass::piece(p, Piece {
            kind: Kind::Knob,
            r,
            round: r.height() / 2.0,
            lift: lift.min(1.0),
            zoom: 1.0 + 0.5 * lift.min(1.0),
            sweep: 0.0,
            show,
            tint: self.beads(),
            shade: [0.34, 6.0 + 4.0 * lift, 1.5 + 1.5 * lift],
            light: self.t.light,
        });
    }

    // The panel of a flowing menu.
    pub fn spill_glass(&self, p: &Painter, r: Rect, round: f32, open: f32) {
        let tint = mix(self.t.panel, Color32::BLACK, if self.t.light { 0.0 } else { 0.18 });
        glass::piece(p, Piece {
            kind: Kind::Menu,
            r,
            round,
            lift: (1.0 - open).clamp(0.0, 1.0),
            zoom: 1.0,
            sweep: 0.0,
            show: (open * 9.0).clamp(0.0, 1.0),
            tint: [tint; 3],
            shade: [0.45, 28.0, 12.0],
            light: self.t.light,
        });
    }

    // A menu that was just closed flows back to where it came from. It cannot be clicked.
    pub fn spill_back(&mut self, ctx: &Context) {
        let Some(rows) = self.spill.last.clone() else { return };
        let from = self.spill.from;
        let (r, round, open, _) = self.spill.flow(false, rows.r, from, self.time, self.dt, self.calm);
        if open < 0.02 || !self.glassy() {
            self.spill.last = None;
            return;
        }
        ctx.request_repaint();
        let layer = LayerId::new(Order::Foreground, Id::unique("ctx-back"));
        let mut p = ctx.layer_painter(layer);
        self.spill_glass(&p, r, round, open);
        p.set_opacity(spill_ink(open));
        let start = ctx.graphics_mut(|g| g.entry(layer).next_idx());
        let fit = spill_fit(r, rows.r, open);
        p.set_clip_rect(fit.inverse() * r);
        let mut y = rows.r.top() + 8.0;
        for (i, (ic, s)) in rows.list.iter().enumerate() {
            if i == rows.gap {
                y += 11.0;
            }
            menu_row(&p, &self.t, rr(rows.r.left() + 8.0, y, rows.r.width() - 16.0, 41.0), ic, s, 0.0);
            y += 43.0;
        }
        ctx.graphics_mut(|g| {
            let l = g.entry(layer);
            let end = l.next_idx();
            l.transform_range(start, end, fit);
        });
    }
}

// How visible the words of a menu are when it is this far open.
pub fn spill_ink(open: f32) -> f32 {
    smooth((open - 0.18) / 0.45)
}

// The words grow with the glass and hang on its upper left corner.
pub fn spill_fit(now: Rect, menu: Rect, open: f32) -> emath::TSTransform {
    let k = egui::lerp(0.72..=1.0, open.clamp(0.0, 1.0));
    emath::TSTransform::new(now.min.to_vec2() - menu.min.to_vec2() * k, k)
}

pub fn menu_row(p: &Painter, t: &theme::Theme, b: Rect, ic: &str, s: &str, h: f32) {
    fill(p, b, 13.0, t.veil(0.08 * h));
    icon(p, ic, pos2(b.left() + 24.0, b.center().y), 20.0, t.on_var);
    text_dots(p, pos2(b.left() + 47.0, b.center().y - 10.5), b.width() - 54.0, s, st(16.625, 500, t.on));
}

#[cfg(test)]
mod tests {
    use super::*;

    const DT: f32 = 1.0 / 60.0;
    const BIG: Vec2 = vec2(63.0, 63.0);

    fn item(i: usize) -> Rect {
        rr(14.5, i as f32 * 54.0, 51.0, 51.0)
    }

    struct Run(Lens, f64);
    impl Run {
        fn go(&mut self, frames: usize, i: usize, hand: Option<Pos2>) -> bool {
            let mut busy = false;
            for _ in 0..frames {
                self.1 += DT as f64;
                busy = self.0.flow(Some((i, item(i))), hand, self.1, DT, false);
            }
            busy
        }
        fn bead(&self) -> Bead {
            self.0.bead(BIG).unwrap()
        }
    }

    #[test]
    fn the_lens_lifts_travels_lands_and_then_rests() {
        let mut l = Run(Lens::default(), 1.0);
        assert!(!l.go(180, 0, None), "it must stop asking for frames");
        let (mut high, mut wide, mut flash) = (0f32, 0f32, false);
        for _ in 0..180 {
            l.go(1, 5, None);
            high = high.max(l.bead().lift);
            wide = wide.max(l.bead().r.width());
            flash |= l.bead().sweep > 0.3;
        }
        assert!(high > 0.95 && wide > 60.0 && flash, "{high} {wide} {flash}");
        assert!(!l.go(1, 5, None));
        let b = l.bead();
        assert!((b.r.center() - item(5).center()).length() < 0.2, "{b:?}");
        assert_eq!((b.lift, b.pop, b.sweep), (0.0, 0.0, 0.0));
        assert_eq!(b.r.size(), vec2(55.0, 55.0));
    }

    #[test]
    fn a_carried_lens_stays_under_the_pointer() {
        let mut l = Run(Lens::default(), 1.0);
        l.go(60, 0, None);
        l.0.held = true;
        let hand = pos2(40.0, 130.0);
        assert!(l.go(40, 2, Some(hand)));
        assert!((l.bead().r.center() - hand).length() < 1.0 && l.bead().lift > 0.95);
        l.0.held = false;
        l.go(180, 2, None);
        assert!((l.bead().r.center() - item(2).center()).length() < 0.2 && l.bead().lift == 0.0);
    }

    #[test]
    fn a_moved_list_takes_the_lens_along_at_once() {
        let mut l = Run(Lens::default(), 1.0);
        l.go(180, 3, None);
        let there = item(3).translate(vec2(0.0, -80.0));
        l.0.flow(Some((3, there)), None, l.1 + 0.016, DT, false);
        assert!((l.bead().r.center() - there.center()).length() < 0.5 && l.bead().lift < 0.01);
    }

    #[test]
    fn a_number_sits_on_the_shoulder_of_the_glass() {
        let corner = vec2(11.0, -14.5);
        let mut l = Run(Lens::default(), 1.0);
        l.go(180, 1, None);
        let at = |i| shoulder(&l.bead(), item(i).center(), corner);
        assert!((at(1) - vec2(19.8, -19.8)).length() < 0.01, "{:?}", at(1));
        assert_eq!((at(0), at(2)), (corner, corner));
    }

    #[test]
    fn reduced_motion_jumps() {
        let mut l = Lens::default();
        l.flow(Some((0, item(0))), None, 1.0, DT, true);
        assert!(!l.flow(Some((6, item(6))), None, 1.02, DT, true));
        let b = l.bead(BIG).unwrap();
        assert_eq!((b.r.center(), b.lift, b.sweep), (item(6).center(), 0.0, 0.0));
    }

    #[test]
    fn a_menu_starts_as_a_drop_and_ends_as_the_panel() {
        let menu = rr(300.0, 200.0, 216.0, 400.0);
        let from = pos2(304.0, 206.0);
        let (r, round) = spill(0.0, 0.0, menu, from, 24.0);
        assert_eq!((r.center(), r.size(), round), (from, Vec2::splat(DROP * 2.0), DROP));
        let (r, round) = spill(1.0, 1.0, menu, from, 24.0);
        assert!((r.min - menu.min).length() < 0.01 && (r.max - menu.max).length() < 0.01 && round == 24.0);
        let mut s = Spill::default();
        let mut now = 5.0;
        for open in [true, false] {
            let mut busy = true;
            for _ in 0..120 {
                now += DT as f64;
                busy = s.flow(open, menu, from, now, DT, false).3;
            }
            assert!(!busy);
            assert_eq!(s.follow.at, if open { 100.0 } else { 0.0 });
        }
    }
}
