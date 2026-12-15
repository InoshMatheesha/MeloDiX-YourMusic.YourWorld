// The visualizer above the play bar: eight looks and three color modes.
use crate::gfx::*;
use crate::kit::View;
use crate::model::Settings;
use crate::theme::*;
use egui::epaint::{Mesh, PathShape, RectShape};
use egui::*;
use std::f32::consts::{PI, TAU};

pub const STYLES: [(&str, &str); 8] = [("bars", "Bars"), ("liquid", "Liquid wave"), ("mirror", "Mirror"), ("peaks", "Peaks"), ("led", "LED"), ("neon", "Neon line"), ("aurora", "Aurora"), ("orbit", "Orbit")];
pub const COLORS: [(&str, &str); 3] = [("gradient", "Gradient"), ("solid", "Solid"), ("rainbow", "Rainbow")];

// What has to be remembered between frames: falling caps and the liquid's springs.
#[derive(Default)]
pub struct Memory {
    caps: Vec<(f32, f32)>,
    springs: Vec<f32>,
}

// A curve through the points, close enough to look round.
pub fn curve(pts: &[Pos2]) -> Vec<Pos2> {
    let n = pts.len();
    let mut out = Vec::with_capacity(n * 6);
    for i in 0..n - 1 {
        let (a, b, c, d) = (pts[i.saturating_sub(1)], pts[i], pts[i + 1], pts[(i + 2).min(n - 1)]);
        let (q, r) = (b + (c - a) * 0.18, c - (d - b) * 0.18);
        for k in 0..6 {
            let t = k as f32 / 6.0;
            let u = 1.0 - t;
            out.push((b.to_vec2() * u * u * u + q.to_vec2() * 3.0 * u * u * t + r.to_vec2() * 3.0 * u * t * t + c.to_vec2() * t * t * t).to_pos2());
        }
    }
    out.push(pts[n - 1]);
    out
}

// Fills from a curve down to `bottom`; `top` and `low` color both ends, the foot fades out.
fn area(p: &Painter, pts: &[Pos2], bottom: f32, foot: f32, top: &dyn Fn(f32) -> Color32, low: &dyn Fn(f32) -> Color32) {
    let mut m = Mesh::default();
    for (i, q) in pts.iter().enumerate() {
        let y = q.y.min(bottom);
        let f = (bottom - foot).max(y);
        let k = if bottom - y > 0.01 { (f - y) / (bottom - y) } else { 1.0 };
        m.colored_vertex(pos2(q.x, y), top(q.x));
        m.colored_vertex(pos2(q.x, f), mix(top(q.x), low(q.x), k));
        m.colored_vertex(pos2(q.x, bottom), if foot > 0.0 { Color32::TRANSPARENT } else { low(q.x) });
        if i + 1 < pts.len() {
            let b = i as u32 * 3;
            for (a, c) in [(b, b + 1), (b + 1, b + 2)] {
                m.add_triangle(a, c, a + 3);
                m.add_triangle(c, a + 3, c + 3);
            }
        }
    }
    p.add(m);
}

fn colored_line(p: &Painter, pts: Vec<Pos2>, w: f32, c: impl Fn(f32) -> Color32 + Send + Sync + 'static) {
    p.add(PathShape { points: pts, closed: false, fill: Color32::TRANSPARENT, stroke: epaint::PathStroke::new_uv(w, move |_, q| c(q.x)) });
}

impl View {
    pub fn bars(&self, p: &Painter, r: Rect, n: usize, s: &Settings) {
        let n = n.clamp(16, 160);
        let op = s.viz_opacity / 100.0;
        let mem = &mut *self.viz.borrow_mut();

        // Three related tones of the theme color, mirrored like the sound itself.
        let (hue, sat, li) = to_hsl(self.t.primary);
        let (c, cap, dim) = if s.viz_colors == "rainbow" {
            ([hsl(200.0, 0.85, 0.6), hsl(275.0, 0.8, 0.66), hsl(330.0, 0.85, 0.66)], Color32::WHITE, white(0.09))
        } else if sat < 0.12 {
            ([fade(self.t.on, 0.6), fade(self.t.on, 0.9), self.t.on], self.t.on, self.t.veil(0.08))
        } else {
            let (ss, ll) = (sat.max(0.55), li.clamp(0.5, 0.66));
            let c = [hsl(hue - 34.0, ss, ll - 0.06), hsl(hue, ss, ll), hsl(hue + 42.0, ss, (ll + 0.12).min(0.78))];
            (c, hsl(hue + 20.0, ss * 0.6, 0.9), fade(hsl(hue, ss * 0.4, 0.7), 0.1))
        };
        let c = if s.viz_colors == "solid" { [c[1]; 3] } else { c };
        let stops: Vec<(f32, Color32)> = if s.viz_colors == "rainbow" {
            (0..=12).map(|k| (k as f32 / 12.0, hsl(((k as f32 - 6.0).abs() / 6.0 * 300.0 + 190.0) % 360.0, 0.85, 0.64))).collect()
        } else {
            vec![(0.0, c[2]), (0.28, c[0]), (0.5, c[1]), (0.72, c[0]), (1.0, c[2])]
        };
        let across = move |x: f32| pick(&stops, ((x - r.left()) / r.width()).clamp(0.0, 1.0));

        // Bass sits in the middle and both sides mirror it.
        let val = |i: usize| {
            let d = ((i as f32 + 0.5) / n as f32 * 2.0 - 1.0).abs();
            let f = d * 88.0;
            let (a, k) = (f as usize, f.fract());
            let v = self.bands[a] * (1.0 - k) + self.bands[(a + 1).min(95)] * k;
            (v * s.viz_sens / 100.0).clamp(0.0, 1.0)
        };
        let (w, h) = (r.width(), r.height());
        let cell = w / n as f32;
        let bw = (cell * (1.0 - s.viz_gap / 100.0)).max(1.0);
        let at = |i: usize| r.left() + i as f32 * cell + (cell - bw) / 2.0;
        let tall = |i: usize| (val(i) * h).clamp(2.0, h - 1.0);
        let t = self.flow as f32;
        let frames = self.dt * 60.0;
        // The outline of the sound, used by neon and aurora.
        let outline = || {
            let mut v = vec![pos2(r.left(), r.bottom() - 1.0)];
            v.extend((0..n).map(|i| pos2(r.left() + (i + 1) as f32 * w / (n + 1) as f32, r.bottom() - tall(i))));
            v.push(pos2(r.right(), r.bottom() - 1.0));
            v
        };

        match s.viz_style.as_str() {
            "liquid" | "wave" => {
                let count = 34;
                mem.springs.resize(count, 0.0);
                let wave = t * 4.5;
                for (i, spring) in mem.springs.iter_mut().enumerate() {
                    let x = i as f32 / (count - 1) as f32;
                    let v = val(((x * (n - 1) as f32) as usize).min(n - 1));
                    let b = v.powf(0.8) * h * 1.1;
                    let swell = ((i as f32 * 0.65 + wave).sin() * 0.14 + (i as f32 * 0.35 - wave * 1.3).cos() * 0.09) * b;
                    let goal = ((b + swell) * (x * PI).sin().max(0.0).powf(0.58)).clamp(0.0, h - 1.5);
                    let k = if goal > *spring { 0.68f32 } else { 0.22 };
                    *spring += (goal - *spring) * (1.0 - (1.0 - k).powf(frames));
                }
                let mut v = vec![r.left_bottom()];
                v.extend((0..count).map(|i| {
                    let g = |j: usize| mem.springs[j.min(count - 1)];
                    let y = g(i.saturating_sub(1)) * 0.2 + g(i) * 0.6 + g(i + 1) * 0.2;
                    pos2(r.left() + (i + 1) as f32 * w / (count + 1) as f32, r.bottom() - y)
                }));
                v.push(r.right_bottom());
                let v = curve(&v);
                let col = |x: f32| fade(across(x), op);
                area(p, &v, r.bottom(), 0.0, &col, &col);
                // A lighter inner swell gives the liquid some depth.
                let inner: Vec<Pos2> = v.iter().map(|q| pos2(q.x, r.bottom() - (r.bottom() - q.y) * 0.55)).collect();
                let pale = |_: f32| fade(white(0.2), op);
                area(p, &inner, r.bottom(), 0.0, &pale, &pale);
                let a = across.clone();
                colored_line(p, v, 1.0, move |x| fade(a(x), op));
            }
            "mirror" => {
                for i in 0..n {
                    let b = tall(i) * 0.94;
                    fill(p, rr(at(i), r.center().y - b / 2.0, bw, b), (bw / 2.0).min(b / 2.0).min(6.0), fade(across(at(i)), op));
                }
            }
            "led" => {
                let rows = (h / 4.0).round().clamp(4.0, 16.0);
                let rh = h / rows;
                let ch = (rh - (rh * 0.32).max(1.0)).max(1.2);
                let hot = if sat < 0.12 && s.viz_colors != "rainbow" { self.t.on } else { Color32::from_rgb(255, 92, 120) };
                for i in 0..n {
                    let lit = (val(i) * rows).round().max(1.0);
                    for k in 0..rows as usize {
                        let k = k as f32;
                        let col = if k >= lit {
                            dim
                        } else if k >= (rows * 0.8).ceil() {
                            hot
                        } else {
                            c[(k >= (rows * 0.45).ceil()) as usize]
                        };
                        fill(p, rr(at(i), r.bottom() - (k + 1.0) * rh + (rh - ch) / 2.0, bw, ch), if ch >= 4.0 { 1.5 } else { 0.0 }, fade(col, op));
                    }
                }
            }
            "neon" => {
                let v = curve(&outline());
                area(p, &v, r.bottom(), 6.0, &|_| fade(c[1], 0.7 * op), &|_| fade(c[1], 0.0));
                let lw = (h / 16.0).clamp(1.5, 2.5);
                for (k, a) in [(14.0, 0.05), (9.0, 0.08), (5.0, 0.16)] {
                    p.add(PathShape::line(v.clone(), Stroke::new(lw + k, fade(c[1], a * op))));
                }
                let a = across.clone();
                colored_line(p, v.clone(), lw, move |x| fade(a(x), op));
                p.add(PathShape::line(v, Stroke::new(0.8, fade(cap, 0.7 * op))));
            }
            "aurora" => {
                // Three see-through curtains that drift against each other.
                let v = outline();
                for l in (0..3).rev() {
                    let lf = l as f32;
                    let big = [1.0, 0.74, 0.5][l];
                    let q: Vec<Pos2> = v.iter().enumerate().map(|(i, q)| pos2(q.x, r.bottom() - (r.bottom() - q.y) * big * (0.82 + 0.18 * (t * (1.3 + lf * 0.35) + i as f32 * 0.45 + lf * 2.1).sin()))).collect();
                    let q = curve(&q);
                    let a = [0.85, 0.7, 0.6][l];
                    let span = |y: f32| 1.0 - ((y - r.top()) / h).clamp(0.0, 1.0);
                    let top: Vec<(f32, f32)> = q.iter().map(|q| (q.x, span(q.y))).collect();
                    let col = |x: f32| {
                        let i = top.partition_point(|z| z.0 < x).min(top.len() - 1);
                        fade(c[l], a * op * top[i].1)
                    };
                    area(p, &q, r.bottom(), 6.0, &col, &|_| fade(c[l], 0.0));
                    p.add(PathShape::line(q, Stroke::new(1.3, fade(c[[1, 2, 0][l]], (0.9 - lf * 0.2) * op))));
                }
            }
            "orbit" => {
                // Rays around a flat ring; the bass side slowly travels round it.
                let o = r.center();
                let (rx, ry) = ((w / 2.0 - h * 0.36).max(4.0), (h * 0.2).max(3.0));
                let long = (h * 0.3).max(3.0);
                let round = TAU * ((rx * rx + ry * ry) / 2.0).sqrt();
                let rays = (round / 9.0).round().clamp(36.0, 140.0);
                let ring: Vec<Pos2> = (0..=120).map(|i| o + vec2((i as f32 / 120.0 * TAU).cos() * rx, (i as f32 / 120.0 * TAU).sin() * ry)).collect();
                let a = across.clone();
                colored_line(p, ring, 1.0, move |x| fade(a(x), 0.35 * op));
                let lw = (round / rays * 0.42).clamp(1.2, 3.0);
                for k in 0..rays as usize {
                    let u = k as f32 / rays;
                    let (sa, ca) = (t * 0.35 + u * TAU).sin_cos();
                    let side = 1.0 - (2.0 * u - 1.0).abs();
                    let e = val((n / 2 + (side * (n / 2 - 1) as f32) as usize).min(n - 1));
                    let d = vec2(ca / rx, sa / ry).normalized();
                    let q = o + vec2(ca * rx, sa * ry);
                    let len = 0.8 + e * long;
                    let col = fade(across(q.x), op);
                    p.line_segment([q - d * len * 0.25, q + d * len], Stroke::new(lw, col));
                }
            }
            style => {
                // Bars with round caps whose feet fade into the play bar.
                let strip = grad(p.ctx(), "viz-strip", 1, 128, |_, y| white((1.0 - y) * 128.0 / 6.0));
                let peaks = style == "peaks";
                let caps = (h * 0.06).clamp(1.5, 3.0);
                mem.caps.resize(n, (0.0, 0.0));
                for (i, m) in mem.caps.iter_mut().enumerate() {
                    let b = tall(i);
                    let q = rr(at(i), r.bottom() - b, bw, b);
                    let k = (bw / 2.0).min(b).min(6.0).round() as u8;
                    let uv = Rect::from_min_max(pos2(0.0, 1.0 - b / 128.0), pos2(1.0, 1.0));
                    p.add(RectShape::filled(q, CornerRadius { nw: k, ne: k, sw: 0, se: 0 }, fade(across(q.center().x), op * if peaks { 0.75 } else { 1.0 })).with_texture(strip, uv));
                    if peaks {
                        // Caps are knocked up by the bar, then fall back.
                        let top = b + caps + 1.0;
                        if top >= m.0 {
                            *m = (top, 0.0);
                        } else {
                            m.1 += h * 0.0011 * frames;
                            m.0 = (m.0 - m.1 * frames).max(top);
                        }
                        fill(p, rr(at(i), (r.bottom() - m.0).max(r.top()), bw, caps), 0.0, fade(cap, op));
                    }
                }
            }
        }
    }
}
