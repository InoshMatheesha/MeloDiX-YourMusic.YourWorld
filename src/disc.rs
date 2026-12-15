// The full-screen record: the cover turns as a disc and the music moves around it in one of several looks.
use crate::dsp::N_BANDS;
use crate::gfx::*;
use crate::kit::View;
use crate::shell::smooth;
use crate::theme::*;
use egui::epaint::{Mesh, PathShape, Vertex};
use egui::*;
use std::f32::consts::{FRAC_PI_2, PI, TAU};

pub const STYLES: [(&str, &str); 6] = [
    ("halo", "Halo bars"),
    ("aurora", "Liquid glow"),
    ("sun", "Sunburst"),
    ("dots", "Dot rings"),
    ("ripple", "Ripples"),
    ("stardust", "Stardust"),
];

// Values kept for one half of the circle; the other half mirrors it.
const HALF: usize = 48;
// How long a ripple lives, in seconds.
const RIPPLE: f32 = 1.6;

struct Mote {
    a: f32,
    // Distance past the edge of the record.
    r: f32,
    speed: f32,
    spin: f32,
    size: f32,
    age: f32,
    life: f32,
}

// What is remembered between frames.
#[derive(Default)]
pub struct Disc {
    turn: f32,
    vals: Vec<f32>,
    peaks: Vec<f32>,
    bass: f32,
    // The slow average of the bass; a beat is a jump above it.
    avg: f32,
    cool: f32,
    ripples: Vec<(f32, f32)>,
    motes: Vec<Mote>,
    owed: f32,
    style: String,
    prev: String,
    blend: f32,
}

// Where and how to draw one look.
struct Ring {
    c: Pos2,
    rad: f32,
    room: f32,
    reach: f32,
    accent: Color32,
    glow: Color32,
    t: f32,
    k: f32,
}

impl Disc {
    fn update(&mut self, bands: &[f32; 96], sens: f32, dt: f32, playing: bool, calm: bool, style: &str) {
        if self.vals.len() != HALF {
            self.vals = vec![0.0; HALF];
            self.peaks = vec![0.0; HALF];
        }
        // Rise fast and fall gently, so the motion follows the music without jitter.
        let ease = |now: &mut f32, to: f32, up: f32, down: f32| {
            let rate = if to > *now { up } else { down };
            *now += (to - *now) * (1.0 - (-dt * rate).exp());
        };
        for j in 0..HALF {
            let f = (j as f32 / (HALF - 1) as f32).powf(1.2) * 78.0;
            let (a, k) = (f as usize, f.fract());
            let raw = ((bands[a] * (1.0 - k) + bands[(a + 1).min(N_BANDS - 1)] * k) * sens).clamp(0.0, 1.0);
            ease(&mut self.vals[j], raw, 30.0, 8.0);
            self.peaks[j] = (self.peaks[j] - dt * 0.5).max(self.vals[j]);
        }
        let raw = (bands[..6].iter().sum::<f32>() / 6.0 * sens).clamp(0.0, 1.0);
        ease(&mut self.bass, raw, 35.0, 7.0);
        self.avg += (self.bass - self.avg) * (1.0 - (-dt * 1.5).exp());

        // Beats send out ripples; without a clear beat a soft one goes out now and then,
        // like a heartbeat, so the room never stands still while music plays.
        self.cool -= dt;
        if playing && self.cool <= 0.0 && self.bass > self.avg * 1.15 + 0.03 {
            self.ripples.push((0.0, ((self.bass - self.avg) * 2.0).min(0.6) + 0.4));
            self.cool = 0.2;
        } else if playing && self.cool <= -0.9 {
            self.ripples.push((0.0, 0.35));
            self.cool = 0.2;
        }
        for r in self.ripples.iter_mut() {
            r.0 += dt;
        }
        self.ripples.retain(|r| r.0 < RIPPLE);
        if self.ripples.len() > 14 {
            self.ripples.remove(0);
        }

        if playing && !calm {
            self.turn = (self.turn + dt * TAU / 26.0) % TAU;
        }

        // A new look fades in over the old one.
        if self.style != style {
            if self.style.is_empty() {
                self.blend = 1.0;
            } else {
                self.prev = std::mem::take(&mut self.style);
                self.blend = 0.0;
            }
            self.style = style.to_string();
        }
        self.blend = (self.blend + dt / 0.45).min(1.0);

        // Dust leaves the edge, more of it when the music is loud.
        for m in self.motes.iter_mut() {
            m.age += dt;
            m.r += m.speed * dt;
            m.speed *= (-dt * 0.6).exp();
            m.a += m.spin * dt;
        }
        self.motes.retain(|m| m.age < m.life);
        let dusty = self.style == "stardust" || (self.prev == "stardust" && self.blend < 1.0);
        if dusty && playing {
            let energy = self.vals.iter().sum::<f32>() / HALF as f32;
            self.owed += dt * (30.0 + 380.0 * energy + 120.0 * self.bass);
            while self.owed >= 1.0 {
                self.owed -= 1.0;
                if self.motes.len() >= 260 {
                    continue;
                }
                let a = rand::random::<f32>() * TAU;
                let v = self.at_angle(a);
                self.motes.push(Mote {
                    a,
                    r: 0.0,
                    speed: 40.0 + 240.0 * v + 120.0 * self.bass,
                    spin: (rand::random::<f32>() - 0.5) * 0.5,
                    size: 0.8 + rand::random::<f32>() * 1.8,
                    age: 0.0,
                    life: 1.0 + rand::random::<f32>() * 1.4,
                });
            }
        } else {
            self.owed = 0.0;
        }
    }

    // The value at bar `i` of `n` around the circle: bass at the top, both sides alike.
    fn sample(arr: &[f32], i: f32, n: usize) -> f32 {
        let f = ((i + 0.5) / n as f32).rem_euclid(1.0);
        let x = f.min(1.0 - f) * 2.0 * (HALF - 1) as f32;
        let (a, k) = (x as usize, x.fract());
        arr[a.min(HALF - 1)] * (1.0 - k) + arr[(a + 1).min(HALF - 1)] * k
    }

    fn at(&self, i: usize, n: usize) -> f32 {
        Self::sample(&self.vals, i as f32, n)
    }

    fn at_angle(&self, a: f32) -> f32 {
        let n = HALF * 2;
        Self::sample(&self.vals, ((a + FRAC_PI_2) / TAU).rem_euclid(1.0) * n as f32 - 0.5, n)
    }

    fn angle(i: usize, n: usize) -> f32 {
        (i as f32 + 0.5) / n as f32 * TAU - FRAC_PI_2
    }

    fn draw(&self, p: &Painter, style: &str, g: &Ring) {
        if g.k < 0.01 {
            return;
        }
        let a = |c: Color32, x: f32| fade(c, (x * g.k).clamp(0.0, 1.0));
        let c = g.c;
        match style {
            "aurora" => {
                // Liquid glow: a soft shape that swells with the music and breathes when it is
                // quiet. Two layers turn against each other; the inner one is lighter.
                let (h, s, _) = to_hsl(g.accent);
                let n = 180;
                // A wide, gentle average, so the edge stays round instead of jagged.
                let calm = |i: usize| -> f32 {
                    let (mut sum, mut wt) = (0.0, 0.0);
                    for o in -8i32..=8 {
                        let k = 9.0 - o.abs() as f32;
                        sum += self.at((i as i32 + o).rem_euclid(n as i32) as usize, n) * k;
                        wt += k;
                    }
                    sum / wt
                };
                let vals: Vec<f32> = (0..n).map(calm).collect();
                for l in 0..2 {
                    let lf = l as f32;
                    let col = hsl(h - 22.0 + 44.0 * lf, s.max(0.5), 0.6 + 0.12 * lf);
                    let rot = g.t * if l == 0 { 0.05 } else { -0.08 };
                    let scale = [1.0, 0.58][l];
                    let mut m = Mesh::default();
                    let mut edge = Vec::with_capacity(n);
                    for i in 0..n {
                        let ang = Self::angle(i, n);
                        let breathe = 3.0 * (g.t * 1.4 + ang * 3.0 + lf * 2.0).sin();
                        let d = Vec2::angled(ang + rot);
                        let out = c + d * (g.rad + 6.0 + breathe + g.reach * scale * vals[i]);
                        m.colored_vertex(c + d * (g.rad - 2.0), a(col, 0.5));
                        m.colored_vertex(out, a(col, 0.14));
                        edge.push(out);
                        let (i0, i1) = (i as u32 * 2, ((i + 1) % n) as u32 * 2);
                        m.add_triangle(i0, i0 + 1, i1 + 1);
                        m.add_triangle(i0, i1 + 1, i1);
                    }
                    p.add(m);
                    p.add(PathShape::closed_line(edge.clone(), Stroke::new(9.0, a(col, 0.1))));
                    p.add(PathShape::closed_line(edge, Stroke::new(2.0, a(mix(col, Color32::WHITE, 0.35), 0.9))));
                }
            }
            "sun" => {
                let n = 90;
                let rot = -self.turn * 0.5 + g.t * 0.02;
                let w = TAU / n as f32 * 0.32;
                let mut m = Mesh::default();
                for i in 0..n {
                    let v = self.at(i, n);
                    let long = if i % 2 == 0 { 1.0 } else { 0.62 };
                    let ang = Self::angle(i, n) + rot;
                    let base = g.rad + 6.0;
                    let tip = base + 6.0 + g.reach * 1.1 * v * long;
                    let at = m.vertices.len() as u32;
                    m.colored_vertex(c + Vec2::angled(ang - w) * base, a(g.glow, 0.5 + 0.45 * v));
                    m.colored_vertex(c + Vec2::angled(ang + w) * base, a(g.glow, 0.5 + 0.45 * v));
                    m.colored_vertex(c + Vec2::angled(ang) * tip, a(mix(g.glow, Color32::WHITE, 0.6), 0.0));
                    m.add_triangle(at, at + 1, at + 2);
                }
                p.add(m);
                p.circle_stroke(c, g.rad + 6.0, Stroke::new(1.5, a(g.glow, 0.5 + 0.4 * self.bass)));
            }
            "dots" => {
                let (n, rows) = (60, 7);
                let gap = g.reach * 1.1 / rows as f32;
                let rot = self.turn * 0.25;
                for i in 0..n {
                    let lit = self.at(i, n) * rows as f32;
                    let d = Vec2::angled(Self::angle(i, n) + rot);
                    for r in 0..rows {
                        let on = (lit - r as f32).clamp(0.0, 1.0);
                        let col = mix(white(0.07), mix(g.glow, Color32::WHITE, r as f32 / rows as f32 * 0.6), on);
                        p.circle_filled(c + d * (g.rad + 12.0 + r as f32 * gap), 1.6 + 1.1 * on, a(col, 1.0));
                    }
                }
            }
            "ripple" => {
                // Each beat sends a bright ring out over the room; it widens, thins and fades.
                let far = g.room * 1.25;
                for &(age, power) in &self.ripples {
                    let q = age / RIPPLE;
                    let r = g.rad + 8.0 + (far - g.rad) * (1.0 - (1.0 - q).powi(3));
                    let life = (1.0 - q).powf(1.6) * power;
                    p.circle_stroke(c, r, Stroke::new(10.0 * (1.0 - q) + 2.0, a(g.glow, 0.12 * life)));
                    p.circle_stroke(c, r, Stroke::new(1.5 + 2.5 * (1.0 - q), a(mix(g.glow, Color32::WHITE, 0.4), 0.9 * life)));
                }
                // The ring the beats leave from: it thickens and brightens with the bass.
                let w = 2.0 + 7.0 * self.bass;
                p.circle_stroke(c, g.rad + 8.0, Stroke::new(w + 10.0, a(g.glow, 0.1 + 0.15 * self.bass)));
                p.circle_stroke(c, g.rad + 8.0, Stroke::new(w, a(mix(g.glow, Color32::WHITE, 0.3), 0.55 + 0.4 * self.bass)));
            }
            "stardust" => {
                let col = mix(g.glow, Color32::WHITE, 0.45);
                for m in &self.motes {
                    let life = (1.0 - m.age / m.life) * (m.age * 6.0).min(1.0);
                    let d = Vec2::angled(m.a);
                    let at = c + d * (g.rad + 4.0 + m.r);
                    p.line_segment([at, at - d * (m.speed * 0.05).min(30.0)], Stroke::new(m.size, a(col, 0.35 * life)));
                    p.circle_filled(at, m.size, a(col, 0.9 * life));
                }
                p.circle_stroke(c, g.rad + 5.0, Stroke::new(2.0, a(g.glow, 0.3 + 0.5 * self.bass)));
            }
            _ => {
                // Halo bars: bars from the edge with peaks that hang, and a liquid line through them.
                let n = HALF * 2;
                let mut tips = Vec::with_capacity(n);
                for i in 0..n {
                    let v = self.at(i, n);
                    let side = (((i as f32 + 0.5) / n as f32).min(1.0 - (i as f32 + 0.5) / n as f32)) * 2.0;
                    let d = Vec2::angled(Self::angle(i, n));
                    let from = g.rad + 9.0;
                    let len = 3.0 + g.reach * v;
                    let col = a(mix(g.glow, Color32::WHITE, 1.0 - side), 0.45 + 0.55 * v);
                    p.line_segment([c + d * from, c + d * (from + len)], Stroke::new(3.0, col));
                    p.circle_filled(c + d * (from + len), 1.5, col);
                    tips.push(c + d * (from + len * 0.55 + 4.0));
                    let pk = Self::sample(&self.peaks, i as f32, n);
                    if pk > 0.08 {
                        p.circle_filled(c + d * (from + 9.0 + g.reach * pk), 1.6, a(Color32::WHITE, 0.25 + 0.55 * pk));
                    }
                }
                p.add(PathShape::closed_line(tips, Stroke::new(1.5, a(g.glow, 0.35 + 0.3 * self.bass))));
            }
        }
    }
}

impl View {
    // The cover as a record that turns while the song plays: the bass makes it breathe, the
    // music moves around it in the chosen look, and a thin arc shows how far in we are.
    pub fn halo_disc(&mut self, p: &Painter, url: &str, art: Rect, big: f32, playing: bool, done: f32, style: &str, sens: f32) {
        let ctx = p.ctx().clone();
        let dt = self.dt.min(0.05);
        let mut d = std::mem::take(&mut self.disc);
        d.update(&self.bands, sens, dt, playing, self.calm, style);

        let c = art.center();
        let room = art.width() / 2.0;
        let rad = room * 0.76 * (1.0 + 0.025 * d.bass);
        let got = pic(&ctx, url, Look::Square(px(&ctx, big)));
        let accent = got.map(|g| g.2).unwrap_or(NEON[1]);
        let glow = mix(accent, Color32::WHITE, 0.35);

        // A soft light behind the record that swells on the beat.
        let disc = Rect::from_center_size(c, Vec2::splat(rad * 2.0));
        shadow_solid(p, disc, rad, 0.0, 70.0 + 50.0 * d.bass, 6.0, fade(accent, 0.28 + 0.35 * d.bass));
        shadow_solid(p, disc, rad, 18.0, 50.0, 0.0, black(0.4));

        let mut g = Ring { c, rad, room, reach: room - rad + room * 0.02, accent, glow, t: self.flow as f32, k: 1.0 };
        let b = smooth(d.blend);
        if b < 1.0 {
            g.k = 1.0 - b;
            d.draw(p, &d.prev, &g);
        }
        g.k = b;
        d.draw(p, &d.style, &g);

        // How far into the song: a thin arc just outside the record.
        let ring = rad + 4.0;
        p.circle_stroke(c, ring, Stroke::new(1.5, white(0.1)));
        if done > 0.0 {
            let steps = ((done * 180.0) as usize).max(2);
            let pts: Vec<Pos2> = (0..=steps).map(|i| c + Vec2::angled(-FRAC_PI_2 + TAU * done * i as f32 / steps as f32) * ring).collect();
            let end = *pts.last().unwrap();
            p.add(PathShape::line(pts, Stroke::new(2.0, white(0.85))));
            p.circle_filled(end, 3.0, Color32::WHITE);
        }

        // The cover itself, turning.
        match got {
            Some((id, a, _)) => {
                let edge = 0.6 / ctx.pixels_per_point();
                let mut m = Mesh::with_texture(id);
                let tint = white(a);
                m.vertices.push(Vertex { pos: c, uv: pos2(0.5, 0.5), color: tint });
                let k = 160;
                for i in 0..k {
                    let a = i as f32 / k as f32 * TAU;
                    let uv = pos2(0.5, 0.5) + Vec2::angled(a) * 0.5;
                    let dir = Vec2::angled(a + d.turn);
                    m.vertices.push(Vertex { pos: c + dir * (rad - edge), uv, color: tint });
                    m.vertices.push(Vertex { pos: c + dir * (rad + edge), uv, color: Color32::TRANSPARENT });
                }
                for i in 0..k as u32 {
                    let (a, b) = (1 + i * 2, 1 + (i + 1) % k as u32 * 2);
                    m.add_triangle(0, a, b);
                    m.add_triangle(a, a + 1, b + 1);
                    m.add_triangle(a, b + 1, b);
                }
                p.add(m);
            }
            None => {
                p.circle_filled(c, rad, fade(self.t.highest, 0.75));
                icon(p, "note", c, rad * 0.6, self.t.outline);
            }
        }
        // Grooves, and a light that stays still while the record turns beneath it.
        for i in 0..5 {
            p.circle_stroke(c, rad * (0.55 + i as f32 * 0.1), Stroke::new(1.0, white(0.05)));
        }
        for a in [-0.7f32, -0.7 + PI] {
            let mut m = Mesh::default();
            m.colored_vertex(c, white(0.0));
            for i in 0..=16 {
                let k = i as f32 / 16.0;
                m.colored_vertex(c + Vec2::angled(a + (k - 0.5) * 0.9) * (rad - 1.0), white(0.1 * (k * PI).sin()));
            }
            for i in 1..=16 {
                m.add_triangle(0, i, i + 1);
            }
            p.add(m);
        }
        p.circle_stroke(c, rad, Stroke::new(1.0, white(0.12)));
        // The hole in the middle.
        p.circle_filled(c, rad * 0.07, black(0.55));
        p.circle_stroke(c, rad * 0.07, Stroke::new(1.0, white(0.2)));

        if playing || d.blend < 1.0 || !d.motes.is_empty() || !d.ripples.is_empty() {
            ctx.request_repaint();
        }
        self.disc = d;
    }
}
