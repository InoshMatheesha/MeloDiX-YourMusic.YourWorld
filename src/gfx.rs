// Drawing toolkit: text, icons, gradients, glass, shadows and pictures.
use crate::theme::Theme;
use crate::theme::*;
use crate::{icons, net, store, util};
use egui::epaint::{Mesh, RectShape, Vertex};
use egui::text::{LayoutJob, TextFormat, TextWrapping};
use egui::*;
use std::cell::RefCell;
use std::collections::HashMap;
use std::sync::{Arc, Condvar, Mutex, OnceLock};

pub fn rr(x: f32, y: f32, w: f32, h: f32) -> Rect {
    Rect::from_min_size(pos2(x, y), vec2(w, h))
}

const UV: Rect = Rect { min: pos2(0.0, 0.0), max: pos2(1.0, 1.0) };

#[derive(Default)]
struct Local {
    icons: HashMap<(String, u32), TextureHandle>,
    pack: String,
    grads: HashMap<String, TextureHandle>,
    font_scale: f32,
}

thread_local! {
    static L: RefCell<Local> = RefCell::new(Local { font_scale: 1.0, ..Default::default() });
}

pub fn set_font_scale(s: f32) {
    L.with(|l| l.borrow_mut().font_scale = s);
}

// Choosing another icon pack drops the drawn icons.
pub fn set_pack(pack: &str) {
    L.with(|l| {
        let mut l = l.borrow_mut();
        if l.pack != pack {
            l.pack = pack.into();
            l.icons.clear();
        }
    });
}

// ---------- fonts ----------

// The four weights of the chosen typeface; empty when it is not at hand.
fn faces(which: &str) -> Vec<Vec<u8>> {
    let list: Vec<Option<Vec<u8>>> = match which {
        "system" => {
            let dir = win_fonts();
            ["segoeui.ttf", "segoeui.ttf", "seguisb.ttf", "segoeuib.ttf"].iter().map(|f| std::fs::read(dir.join(f)).ok()).collect()
        }
        "sf" => SF.iter().map(|f| std::fs::read(store::sub_dir("fonts").join(format!("{f}.ttf"))).ok()).collect(),
        _ => return vec![],
    };
    list.into_iter().collect::<Option<Vec<_>>>().unwrap_or_default()
}

const SF: [&str; 4] = ["SFPRODISPLAYREGULAR", "SFPRODISPLAYMEDIUM", "SFPRODISPLAYBOLD", "SFPRODISPLAYBOLD"];

fn win_fonts() -> std::path::PathBuf {
    std::env::var_os("WINDIR").map(std::path::PathBuf::from).unwrap_or("C:\\Windows".into()).join("Fonts")
}

// SF Pro comes from the same font site as before, once, when it is first chosen.
pub fn fetch_sf() -> anyhow::Result<()> {
    for f in SF {
        let out = store::sub_dir("fonts").join(format!("{f}.ttf"));
        if !out.exists() {
            let b = net::client().get(format!("https://fonts.cdnfonts.com/s/59278/{f}.woff")).send()?.error_for_status()?.bytes()?;
            std::fs::write(&out, unwoff(&b).ok_or_else(|| anyhow::anyhow!("The font file is damaged"))?)?;
        }
    }
    Ok(())
}

// Unpacks a WOFF font into a plain one.
fn unwoff(b: &[u8]) -> Option<Vec<u8>> {
    use std::io::Read;
    let u32_at = |i: usize| b.get(i..i + 4).map(|x| u32::from_be_bytes(x.try_into().unwrap()));
    if b.get(..4)? != b"wOFF" {
        return None;
    }
    let n = u16::from_be_bytes(b.get(12..14)?.try_into().ok()?) as usize;
    let mut out = b.get(4..8)?.to_vec();
    let top = (n as f32).log2() as u32;
    for v in [n as u16, 16 << top, top as u16, (n as u16) * 16 - (16 << top)] {
        out.extend(v.to_be_bytes());
    }
    let (mut dir, mut body) = (vec![], vec![]);
    let start = 12 + n * 16;
    for i in 0..n {
        let e = 44 + i * 20;
        let (at, small, full) = (u32_at(e + 4)? as usize, u32_at(e + 8)? as usize, u32_at(e + 12)? as usize);
        let raw = b.get(at..at + small)?;
        dir.extend(b.get(e..e + 4)?);
        dir.extend(b.get(e + 16..e + 20)?);
        dir.extend(((start + body.len()) as u32).to_be_bytes());
        dir.extend((full as u32).to_be_bytes());
        if small < full {
            let mut t = vec![];
            flate2::read::ZlibDecoder::new(raw).take(full as u64).read_to_end(&mut t).ok().filter(|_| t.len() == full)?;
            body.extend(t);
        } else {
            body.extend(raw);
        }
        body.resize(body.len().div_ceil(4) * 4, 0);
    }
    out.extend(dir);
    out.extend(body);
    Some(out)
}

pub fn install_fonts(ctx: &Context, which: &str) {
    let mut f = FontDefinitions::empty();
    let mut add = |name: &str, data: FontData| f.font_data.insert(name.into(), Arc::new(data));
    add("g400", FontData::from_static(include_bytes!("../assets/fonts/GoogleSans-400.ttf")));
    add("g500", FontData::from_static(include_bytes!("../assets/fonts/GoogleSans-500.ttf")));
    add("g600", FontData::from_static(include_bytes!("../assets/fonts/GoogleSans-600.ttf")));
    add("g700", FontData::from_static(include_bytes!("../assets/fonts/GoogleSans-700.ttf")));
    let own = faces(which);
    let chosen = own.len() == 4;
    for (w, b) in [400, 500, 600, 700].iter().zip(own) {
        add(&format!("own{w}"), FontData::from_owned(b));
    }
    // Windows fonts cover Sinhala, Tamil, Hindi, CJK, Korean and emoji.
    let dir = win_fonts();
    let mut back: Vec<String> = vec![];
    let mut bold: Vec<String> = vec![];
    for (name, file, index) in [("nirmala", "Nirmala.ttc", 0), ("nirmala-old", "Nirmala.ttf", 0), ("segoe", "segoeui.ttf", 0), ("symbols", "seguisym.ttf", 0), ("msyh", "msyh.ttc", 0), ("yugoth", "YuGothM.ttc", 0), ("malgun", "malgun.ttf", 0), ("leelaw", "LeelawUI.ttf", 0), ("ebrima", "ebrima.ttf", 0), ("myanmar", "mmrtext.ttf", 0), ("emoji", "seguiemj.ttf", 0)] {
        if let Ok(b) = std::fs::read(dir.join(file)) {
            let mut d = FontData::from_owned(b);
            d.index = index;
            add(name, d);
            back.push(name.into());
        }
    }
    // The bold face sits in the same collection as the regular one.
    for (file, index) in [("NirmalaB.ttf", 0), ("Nirmala.ttc", 1)] {
        if bold.is_empty()
            && let Ok(b) = std::fs::read(dir.join(file))
        {
            let mut d = FontData::from_owned(b);
            d.index = index;
            add("nirmala-b", d);
            bold.push("nirmala-b".into());
        }
    }
    for w in [400, 500, 600, 700] {
        let name = format!("g{w}");
        let mut fam = if chosen { vec![format!("own{w}"), name.clone()] } else { vec![name.clone()] };
        if w >= 600 {
            fam.extend(bold.clone());
        }
        fam.extend(back.clone());
        f.families.insert(FontFamily::Name(name.into()), fam.clone());
        if w == 400 {
            f.families.insert(FontFamily::Proportional, fam.clone());
            f.families.insert(FontFamily::Monospace, fam);
        }
    }
    ctx.set_fonts(f);
}

pub fn font(size: f32, w: u16) -> FontId {
    let s = L.with(|l| l.borrow().font_scale);
    let name: &'static str = match w {
        0..=450 => "g400",
        451..=550 => "g500",
        551..=650 => "g600",
        _ => "g700",
    };
    FontId::new(size * s, FontFamily::Name(name.into()))
}

pub struct Style {
    pub size: f32,
    pub w: u16,
    pub c: Color32,
    pub gap: f32,
}

pub fn st(size: f32, w: u16, c: Color32) -> Style {
    Style { size, w, c, gap: 0.0 }
}

impl Style {
    pub fn gap(mut self, g: f32) -> Self {
        self.gap = g;
        self
    }
    fn format(&self) -> TextFormat {
        TextFormat { font_id: font(self.size, self.w), color: self.c, extra_letter_spacing: self.gap, ..Default::default() }
    }
}

// width: INFINITY for one line; rows: 0 for no limit, otherwise "..." ends the last row.
pub fn lay(p: &Painter, s: &str, f: &Style, width: f32, rows: usize, line: Option<f32>, align: Align) -> Arc<Galley> {
    let s = crate::tongue::say(s);
    let mut fmt = f.format();
    fmt.line_height = line;
    let mut job = LayoutJob::single_section(s.to_string(), fmt);
    job.halign = align;
    job.wrap = TextWrapping { max_width: width, max_rows: if rows == 0 { usize::MAX } else { rows }, break_anywhere: rows == 1, overflow_character: Some('\u{2026}') };
    p.layout_job(job)
}

pub fn line(p: &Painter, s: &str, f: &Style) -> Arc<Galley> {
    lay(p, s, f, f32::INFINITY, 0, None, Align::LEFT)
}

// Draws one line anchored at `at`; returns where it landed.
pub fn text(p: &Painter, at: Pos2, a: Align2, s: &str, f: Style) -> Rect {
    let g = line(p, s, &f);
    let r = a.anchor_size(at, g.size());
    p.galley(r.min, g, f.c);
    r
}

pub fn text_dots(p: &Painter, at: Pos2, width: f32, s: &str, f: Style) -> Rect {
    let g = lay(p, s, &f, width, 1, None, Align::LEFT);
    let r = Rect::from_min_size(at, g.size());
    p.galley(at, g, f.c);
    r
}

// One line that fades out at the right edge when it does not fit.
pub fn text_fade(p: &Painter, at: Pos2, width: f32, fade_w: f32, s: &str, f: Style) -> Rect {
    let g = line(p, s, &f);
    let r = Rect::from_min_size(at, vec2(g.size().x.min(width), g.size().y));
    if g.size().x <= width {
        p.galley(at, g, f.c);
        return r;
    }
    let end = at.x + width;
    let clip = p.with_clip_rect(p.clip_rect().intersect(Rect::from_min_max(pos2(at.x, at.y - 4.0), pos2(end, at.y + r.height() + 4.0))));
    galley_with(&clip, &g, at, f.c, &|q| ((end - q.x) / fade_w).clamp(0.0, 1.0));
    r
}

// Draws a laid-out text with per-position opacity; long glyph runs stay smooth.
pub fn galley_with(p: &Painter, g: &Galley, at: Pos2, color: Color32, alpha: &dyn Fn(Pos2) -> f32) {
    galley_paint(p, g, at, &|q| color.gamma_multiply(alpha(q)));
}

pub fn galley_paint(p: &Painter, g: &Galley, at: Pos2, paint: &dyn Fn(Pos2) -> Color32) {
    let [tw, th] = p.ctx().fonts(|f| f.font_image_size());
    let k = vec2(1.0 / tw as f32, 1.0 / th as f32);
    let mut m = Mesh::with_texture(TextureId::default());
    for row in &g.rows {
        let off = at.to_vec2() + row.pos.to_vec2();
        if row.visuals.mesh.is_empty() {
            continue;
        }
        let base = m.vertices.len() as u32;
        m.indices.extend(row.visuals.mesh.indices.iter().map(|i| i + base));
        m.vertices.extend(row.visuals.mesh.vertices.iter().map(|v| {
            let pos = v.pos + off;
            Vertex { pos, uv: pos2(v.uv.x * k.x, v.uv.y * k.y), color: paint(pos) }
        }));
    }
    if !m.is_empty() {
        p.add(m);
    }
}

// ---------- shapes ----------

pub fn cr(r: f32) -> CornerRadius {
    CornerRadius::same(r.round().clamp(0.0, 255.0) as u8)
}

pub fn fill(p: &Painter, r: Rect, round: f32, c: Color32) {
    if c.a() > 0 {
        p.rect_filled(r, cr(round), c);
    }
}

pub fn stroke(p: &Painter, r: Rect, round: f32, w: f32, c: Color32) {
    // A full circle drawn as a box shows a seam at both sides.
    if (r.width() - r.height()).abs() < 0.1 && round >= r.width() / 2.0 - 0.1 {
        p.circle_stroke(r.center(), (r.width() - w) / 2.0, Stroke::new(w, c));
        return;
    }
    p.rect_stroke(r, cr(round), Stroke::new(w, c), StrokeKind::Inside);
}

// Like a CSS box-shadow: blurred, moved, and left out where the box itself is.
pub fn shadow(p: &Painter, r: Rect, round: f32, dy: f32, blur: f32, spread: f32, c: Color32) {
    blur_box(p, r, round, dy, blur, spread, c, true);
}

// The same without the hole, for boxes that do not fill their own outline.
pub fn shadow_solid(p: &Painter, r: Rect, round: f32, dy: f32, blur: f32, spread: f32, c: Color32) {
    blur_box(p, r, round, dy, blur, spread, c, false);
}

fn blur_box(p: &Painter, r: Rect, round: f32, dy: f32, blur: f32, spread: f32, c: Color32, hole: bool) {
    let inner = r.expand(spread);
    if c.a() == 0 || blur <= 0.0 || inner.width() <= 0.0 || inner.height() <= 0.0 {
        return;
    }
    let pad = blur * 1.4;
    let (w, h) = (inner.width().round(), inner.height().round());
    let rad = (round + spread).clamp(0.0, w.min(h) / 2.0).round();
    let outer = Rect::from_center_size(r.center() + vec2(0.0, dy), vec2(w, h) + Vec2::splat(pad * 2.0));
    if !outer.intersects(p.clip_rect()) {
        return;
    }
    let sigma = blur / 2.0;
    let step = (sigma / 3.0).max(0.5);
    let cells = |x: f32| ((x / step).ceil() as usize).clamp(8, 400);
    let key = format!("s{w} {h} {rad} {blur}");
    let id = grad(p.ctx(), &key, cells(outer.width()), cells(outer.height()), move |x, y| {
        let at = vec2((x - 0.5) * (w + pad * 2.0), (y - 0.5) * (h + pad * 2.0));
        white(blurred(at, vec2(w, h) / 2.0, rad, sigma))
    });
    if !hole {
        return tex(p, id, outer, 0.0, UV, c);
    }
    let mut m = Mesh::with_texture(id);
    let vert = |q: Pos2| Vertex { pos: q, uv: pos2((q.x - outer.left()) / outer.width(), (q.y - outer.top()) / outer.height()), color: c };
    let cut = r.shrink(r.width().min(r.height()).min(1.2) / 2.0);
    let k = (round - 0.6).max(0.0).min(cut.width().min(cut.height()) / 2.0);
    let n = 10;
    for (i, (sx, sy)) in [(1.0, 1.0), (-1.0, 1.0), (-1.0, -1.0), (1.0f32, -1.0f32)].into_iter().enumerate() {
        let o = cut.center() + vec2(sx * (cut.width() / 2.0 - k), sy * (cut.height() / 2.0 - k));
        for j in 0..=n {
            let a = (i as f32 + j as f32 / n as f32) * std::f32::consts::FRAC_PI_2;
            let d = vec2(a.cos(), a.sin());
            let reach = |v: f32, o: f32, lo: f32, hi: f32| if v.abs() < 1e-4 { f32::INFINITY } else { (if v > 0.0 { hi - o } else { lo - o }) / v };
            let far = reach(d.x, o.x, outer.left(), outer.right()).min(reach(d.y, o.y, outer.top(), outer.bottom()));
            m.vertices.push(vert(o + d * k));
            m.vertices.push(vert(o + d * far.max(k)));
        }
    }
    let all = m.vertices.len() as u32;
    for i in (0..all).step_by(2) {
        let b = (i + 2) % all;
        m.add_triangle(i, i + 1, b + 1);
        m.add_triangle(i, b + 1, b);
    }
    p.add(m);
}

// How much of a blurred rounded box covers a point, measured from its middle.
fn blurred(at: Vec2, half: Vec2, rad: f32, sigma: f32) -> f32 {
    let erf = |x: f32| {
        let a = x.abs();
        let d = 1.0 + (0.278393 + (0.230389 + 0.078108 * a * a) * a) * a;
        x.signum() * (1.0 - 1.0 / (d * d * d * d))
    };
    let (lo, hi) = ((-half.y).max(at.y - sigma * 3.0), half.y.min(at.y + sigma * 3.0));
    let n = 14;
    let dy = (hi - lo) / n as f32;
    if dy <= 0.0 {
        return 0.0;
    }
    let mut sum = 0.0;
    for i in 0..n {
        let y = lo + (i as f32 + 0.5) * dy;
        let over = (y.abs() - (half.y - rad)).max(0.0);
        let wide = half.x - rad + (rad * rad - over * over).max(0.0).sqrt();
        let k = 1.0 / (sigma * std::f32::consts::SQRT_2);
        let across = (erf((at.x + wide) * k) - erf((at.x - wide) * k)) / 2.0;
        let g = (-(y - at.y).powi(2) / (2.0 * sigma * sigma)).exp() / (sigma * (std::f32::consts::TAU).sqrt());
        sum += across * g * dy;
    }
    sum.clamp(0.0, 1.0)
}

pub fn tex(p: &Painter, id: TextureId, r: Rect, round: f32, uv: Rect, tint: Color32) {
    p.add(RectShape::filled(r, cr(round), tint).with_texture(id, uv));
}

// A small baked picture used for gradients; drawn inside rounded shapes.
pub fn grad(ctx: &Context, key: &str, w: usize, h: usize, f: impl Fn(f32, f32) -> Color32) -> TextureId {
    L.with(|l| {
        let mut l = l.borrow_mut();
        if l.grads.len() > 300 {
            l.grads.clear();
        }
        l.grads
            .entry(key.to_string())
            .or_insert_with(|| {
                let at = |i: usize, n: usize| if n < 2 { 0.5 } else { i as f32 / (n - 1) as f32 };
                let px = (0..h).flat_map(|y| (0..w).map(move |x| (x, y))).map(|(x, y)| f(at(x, w), at(y, h))).collect();
                ctx.load_texture("grad", ColorImage::new([w, h], px), TextureOptions::LINEAR)
            })
            .id()
    })
}

// Top to bottom through the given stops.
pub fn vgrad(p: &Painter, r: Rect, round: f32, stops: &[(f32, Color32)]) {
    let key = format!("v{stops:?}");
    let s = stops.to_vec();
    let id = grad(p.ctx(), &key, 1, 128, move |_, y| pick(&s, y));
    tex(p, id, r, round, UV, Color32::WHITE);
}

pub fn hgrad(p: &Painter, r: Rect, round: f32, stops: &[(f32, Color32)]) {
    let key = format!("h{stops:?}");
    let s = stops.to_vec();
    let id = grad(p.ctx(), &key, 128, 1, move |x, _| pick(&s, x));
    tex(p, id, r, round, UV, Color32::WHITE);
}

pub fn pick(s: &[(f32, Color32)], t: f32) -> Color32 {
    if t <= s[0].0 {
        return s[0].1;
    }
    for w in s.windows(2) {
        if t <= w[1].0 {
            return mix(w[0].1, w[1].1, (t - w[0].0) / (w[1].0 - w[0].0).max(1e-6));
        }
    }
    s[s.len() - 1].1
}

// radial-gradient(rx ry at cx cy, c 0, transparent end), all as fractions of the box.
pub fn radial(p: &Painter, r: Rect, round: f32, at: Vec2, size: Vec2, end: f32, c: Color32) {
    tex(p, radial_id(p.ctx(), at, size, end, c), r, round, UV, Color32::WHITE);
}

pub fn radial_id(ctx: &Context, at: Vec2, size: Vec2, end: f32, c: Color32) -> TextureId {
    let key = format!("r{at:?}{size:?}{end}{c:?}");
    grad(ctx, &key, 64, 64, move |x, y| {
        let d = vec2((x - at.x) / size.x, (y - at.y) / size.y).length() / end;
        fade(c, 1.0 - d)
    })
}

// The part of a circle that lies inside a rounded box.
pub fn circle_in(p: &Painter, r: Rect, round: f32, c: Pos2, rad: f32, col: Color32) {
    let n = 160;
    let (x0, x1) = (r.left().max(c.x - rad), r.right().min(c.x + rad));
    let mut m = Mesh::default();
    for i in 0..=n {
        let x = x0 + (x1 - x0) * i as f32 / n as f32;
        let half = (rad * rad - (x - c.x).powi(2)).max(0.0).sqrt();
        let in_x = (r.left() + round - x).max(x - r.right() + round).max(0.0);
        let cut = round - (round * round - in_x * in_x).max(0.0).sqrt();
        let top = (c.y - half).max(r.top() + cut);
        m.colored_vertex(pos2(x, top), col);
        m.colored_vertex(pos2(x, (c.y + half).min(r.bottom() - cut).max(top)), col);
        if i < n {
            let b = i * 2;
            m.add_triangle(b, b + 1, b + 2);
            m.add_triangle(b + 1, b + 2, b + 3);
        }
    }
    p.add(m);
}

// The glossy highlight that marks the active item.
pub fn pill(p: &Painter, r: Rect, t: &Theme) {
    let k = r.height() / 2.0;
    shadow(p, r, k, 5.0, 14.0, -4.0, fade(mix(t.primary, Color32::BLACK, 0.2), 0.55));
    vgrad(p, r, k, &[(0.0, mix(t.primary, Color32::WHITE, 0.14)), (1.0, t.primary)]);
    vgrad(p, r, k, &[(0.0, Color32::TRANSPARENT), (0.78, Color32::TRANSPARENT), (1.0, black(0.13))]);
    radial(p, r, k, vec2(0.28, 0.1), vec2(1.2, 0.95), 0.5, white(0.3));
    rim(p, r, k, white(0.42));
    stroke(p, r, k, 1.0, white(0.14));
}

// A clear version of the same highlight.
pub fn pill_clear(p: &Painter, r: Rect, t: &Theme) {
    let k = r.height() / 2.0;
    shadow(p, r, k, 4.0, 12.0, -6.0, black(0.5));
    vgrad(p, r, k, &[(0.0, t.veil(0.15)), (1.0, t.veil(0.06))]);
    radial(p, r, k, vec2(0.28, 0.1), vec2(1.2, 0.95), 0.5, t.veil(0.2));
    rim(p, r, k, t.veil(0.3));
    stroke(p, r, k, 1.0, t.veil(0.1));
}

// Bright line along the top edge only.
pub fn rim(p: &Painter, r: Rect, round: f32, c: Color32) {
    let clip = Rect::from_min_max(r.min, pos2(r.right(), r.top() + (round * 0.55).max(2.0)));
    let q = p.with_clip_rect(p.clip_rect().intersect(clip));
    stroke(&q, r, round, 1.0, c);
}

// Covers content with the panel colour toward one edge.
pub fn edge_fade(p: &Painter, r: Rect, c: Color32, from_top: bool) {
    let mut m = Mesh::default();
    let (a, b) = if from_top { (c, Color32::TRANSPARENT) } else { (Color32::TRANSPARENT, c) };
    m.colored_vertex(r.left_top(), a);
    m.colored_vertex(r.right_top(), a);
    m.colored_vertex(r.right_bottom(), b);
    m.colored_vertex(r.left_bottom(), b);
    m.add_triangle(0, 1, 2);
    m.add_triangle(0, 2, 3);
    p.add(m);
}

pub fn side_fade(p: &Painter, r: Rect, c: Color32) {
    let mut m = Mesh::default();
    m.colored_vertex(r.left_top(), Color32::TRANSPARENT);
    m.colored_vertex(r.right_top(), c);
    m.colored_vertex(r.right_bottom(), c);
    m.colored_vertex(r.left_bottom(), Color32::TRANSPARENT);
    m.add_triangle(0, 1, 2);
    m.add_triangle(0, 2, 3);
    p.add(m);
}

// ---------- icons ----------

fn raster(svg: &str, w: u32, h: u32) -> Option<ColorImage> {
    let tree = resvg::usvg::Tree::from_str(svg, &resvg::usvg::Options::default()).ok()?;
    let mut pm = resvg::tiny_skia::Pixmap::new(w, h)?;
    let s = tree.size();
    let k = (w as f32 / s.width()).min(h as f32 / s.height());
    let t = resvg::tiny_skia::Transform::from_scale(k, k).post_translate((w as f32 - s.width() * k) / 2.0, (h as f32 - s.height() * k) / 2.0);
    resvg::render(&tree, t, &mut pm.as_mut());
    let px = pm.pixels().iter().map(|p| Color32::from_rgba_premultiplied(p.red(), p.green(), p.blue(), p.alpha())).collect();
    Some(ColorImage::new([w as usize, h as usize], px))
}

fn svg_tex(ctx: &Context, key: &str, px: u32, svg: impl Fn() -> Option<String>) -> Option<TextureId> {
    L.with(|l| {
        let mut l = l.borrow_mut();
        let k = (key.to_string(), px);
        if let Some(t) = l.icons.get(&k) {
            return Some(t.id());
        }
        let t = ctx.load_texture(key, raster(&svg()?, px, px)?, TextureOptions::LINEAR);
        let id = t.id();
        l.icons.insert(k, t);
        Some(id)
    })
}

pub fn icon(p: &Painter, name: &str, center: Pos2, size: f32, c: Color32) {
    let ppp = p.ctx().pixels_per_point();
    let px = (size * ppp).round().max(1.0);
    let pack = L.with(|l| l.borrow().pack.clone());
    let Some(id) = svg_tex(p.ctx(), name, px as u32, || icons::markup(name, &pack)) else { return };
    // Whole pixels keep thin lines sharp.
    let s = px / ppp;
    let min = center - vec2(s, s) / 2.0;
    let min = pos2((min.x * ppp).round() / ppp, (min.y * ppp).round() / ppp);
    p.image(id, Rect::from_min_size(min, vec2(s, s)), UV, c);
}

pub fn logo(p: &Painter, name: &str, r: Rect, round: f32) {
    let px = (r.width() * p.ctx().pixels_per_point()).round() as u32;
    if let Some(id) = svg_tex(p.ctx(), &format!("logo-{name}"), px, || Some(icons::logo(name).to_string())) {
        tex(p, id, r, round, UV, Color32::WHITE);
    }
}

// An app icon cut to a circle and turned.
pub fn logo_disc(p: &Painter, name: &str, c: Pos2, rad: f32, turn: f32) {
    let px = (rad * 2.0 * p.ctx().pixels_per_point()).round() as u32;
    let Some(id) = svg_tex(p.ctx(), &format!("logo-{name}"), px, || Some(icons::logo(name).to_string())) else { return };
    let mut m = Mesh::with_texture(id);
    m.vertices.push(Vertex { pos: c, uv: pos2(0.5, 0.5), color: Color32::WHITE });
    let n = 64;
    for i in 0..=n {
        let a = i as f32 / n as f32 * std::f32::consts::TAU;
        let d = Vec2::angled(a) * 0.5;
        m.vertices.push(Vertex { pos: c + Vec2::angled(a + turn) * rad, uv: pos2(0.5 + d.x, 0.5 + d.y), color: Color32::WHITE });
        if i > 0 {
            m.add_triangle(0, i, i + 1);
        }
    }
    p.add(m);
}

// The titlebar mark: its shape filled with the moving blue gradient.
pub fn mark(p: &Painter, r: Rect, phase: f32) {
    let px = (r.width() * p.ctx().pixels_per_point()).round() as u32;
    let white = || Some(icons::MARK.replace("currentColor", "#fff"));
    let Some(id) = svg_tex(p.ctx(), "mark", px, white) else { return };
    let mut m = Mesh::with_texture(id);
    let c = |x: f32| {
        let t = (x + phase).rem_euclid(1.0);
        pick(&[(0.0, NEON[2]), (0.25, NEON[1]), (0.5, NEON[0]), (0.75, NEON[1]), (1.0, NEON[2])], t)
    };
    let n = 12;
    for i in 0..=n {
        let x = i as f32 / n as f32;
        let k = c(x * 0.6);
        m.vertices.push(Vertex { pos: pos2(r.left() + r.width() * x, r.top()), uv: pos2(x, 0.0), color: k });
        m.vertices.push(Vertex { pos: pos2(r.left() + r.width() * x, r.bottom()), uv: pos2(x, 1.0), color: k });
        if i < n {
            let b = i * 2;
            m.add_triangle(b, b + 1, b + 2);
            m.add_triangle(b + 1, b + 2, b + 3);
        }
    }
    p.add(m);
}

pub fn window_icon() -> Option<IconData> {
    logo_icon("13-blueprint.svg")
}

pub fn logo_icon(name: &str) -> Option<IconData> {
    let img = raster(icons::logo(name), 256, 256)?;
    Some(IconData { rgba: img.pixels.iter().flat_map(|c| c.to_srgba_unmultiplied()).collect(), width: 256, height: 256 })
}

// ---------- pictures ----------

#[derive(Clone, Copy, PartialEq, Eq, Hash, Debug)]
pub enum Look {
    // Centre-cropped square of this many pixels.
    Square(u32),
    Wide(u32, u32),
    // Softly blurred cover, value is the blur in tenths of a pixel at 272 px.
    Banner(u32),
    // Very blurred wash of colour for the window.
    Wash,
    // Deeper, richer wash for the full-screen view.
    Ambient,
}

pub struct Pic {
    tex: TextureHandle,
    pub accent: Color32,
    born: f64,
    used: u64,
}

enum Slot {
    Wait,
    Bad(f64),
    Ready(Pic),
}

type Job = (String, Look);
type Done = (String, Look, Option<(ColorImage, Color32)>);

#[derive(Default)]
struct Loader {
    todo: Mutex<Vec<Job>>,
    cv: Condvar,
    done: Mutex<Vec<Done>>,
}

fn loader() -> &'static Loader {
    static S: OnceLock<Loader> = OnceLock::new();
    S.get_or_init(Default::default)
}

thread_local! {
    static PICS: RefCell<(HashMap<Job, Slot>, u64)> = RefCell::new(Default::default());
}

pub fn start_loader(ctx: &Context) {
    for _ in 0..6 {
        let ctx = ctx.clone();
        util::go(move || {
            loop {
                let l = loader();
                let job = {
                    let mut q = l.todo.lock().unwrap();
                    loop {
                        // Newest first: that is what is on screen now.
                        if let Some(j) = q.pop() {
                            break j;
                        }
                        q = l.cv.wait(q).unwrap();
                    }
                };
                let made = load_pic(&job.0, job.1);
                l.done.lock().unwrap().push((job.0, job.1, made));
                ctx.request_repaint();
            }
        });
    }
}

pub fn fetch_bytes(u: &str) -> Option<Vec<u8>> {
    if let Some(p) = u.strip_prefix("file-art:") {
        use lofty::prelude::*;
        let f = lofty::read_from_path(p).ok()?;
        return f.primary_tag().or(f.first_tag())?.pictures().first().map(|x| x.data().to_vec());
    }
    if !u.starts_with("http") {
        return std::fs::read(u).ok();
    }
    let file = store::sub_dir("pictures").join(&util::sha1_hex(u.as_bytes())[..24]);
    if let Ok(b) = std::fs::read(&file) {
        return Some(b);
    }
    let b = net::client().get(u).send().ok()?.error_for_status().ok()?.bytes().ok()?.to_vec();
    let _ = std::fs::write(&file, &b);
    Some(b)
}

fn load_pic(u: &str, look: Look) -> Option<(ColorImage, Color32)> {
    use image::imageops::{FilterType, crop_imm, resize};
    let img = image::load_from_memory(&fetch_bytes(u)?).ok()?.to_rgb8();
    let (w, h) = img.dimensions();
    let (tw, th) = match look {
        Look::Square(n) => (n, n),
        Look::Wide(a, b) => (a, b),
        Look::Banner(_) => (272, 272),
        Look::Wash | Look::Ambient => (96, 96),
    };
    let k = (w as f32 / tw as f32).min(h as f32 / th as f32);
    let (cw, chh) = (((tw as f32 * k) as u32).clamp(1, w), ((th as f32 * k) as u32).clamp(1, h));
    let cut = crop_imm(&img, (w - cw) / 2, (h - chh) / 2, cw, chh).to_image();
    let accent = accent_of(&resize(&cut, 48, 48, FilterType::Triangle));
    let mut out = if (cw, chh) == (tw, th) { cut } else { resize(&cut, tw, th, if k > 1.0 { FilterType::Lanczos3 } else { FilterType::CatmullRom }) };
    let mut grade = (1.0f32, 1.0f32, 1.0f32);
    match look {
        Look::Banner(s) if s > 0 => out = image::imageops::blur(&out, s as f32 / 10.0),
        Look::Wash => {
            out = image::imageops::blur(&out, 4.6);
            grade = (1.3, 1.0, 1.0);
        }
        Look::Ambient => {
            out = image::imageops::blur(&out, 7.0);
            grade = (1.95, 1.12, 0.62);
        }
        _ => {}
    }
    let (sat, con, bri) = grade;
    let px = out
        .pixels()
        .map(|p| {
            let c = p.0.map(|x| x as f32);
            if grade == (1.0, 1.0, 1.0) {
                return Color32::from_rgb(p.0[0], p.0[1], p.0[2]);
            }
            let g = c[0] * 0.213 + c[1] * 0.715 + c[2] * 0.072;
            let f = |x: f32| ((((g + (x - g) * sat) - 127.5) * con + 127.5) * bri).clamp(0.0, 255.0) as u8;
            Color32::from_rgb(f(c[0]), f(c[1]), f(c[2]))
        })
        .collect();
    Some((ColorImage::new([tw as usize, th as usize], px), accent))
}

// Strongest hue of a cover, from 24 hue bins weighted by saturation.
fn accent_of(img: &image::RgbImage) -> Color32 {
    let mut bins = [[0f32; 5]; 24];
    let mut avg = [0f32; 3];
    for p in img.pixels() {
        let c = Color32::from_rgb(p.0[0], p.0[1], p.0[2]);
        for i in 0..3 {
            avg[i] += p.0[i] as f32;
        }
        let (h, s, l) = to_hsl(c);
        if s >= 0.15 && (0.1..=0.9).contains(&l) {
            let b = &mut bins[(h / 15.0) as usize % 24];
            b[0] += s;
            for i in 0..3 {
                b[i + 1] += p.0[i] as f32;
            }
            b[4] += 1.0;
        }
    }
    let n = (img.width() * img.height()) as f32;
    let top = bins.iter().max_by(|a, b| a[0].total_cmp(&b[0])).unwrap();
    let (r, g, b, n) = if top[4] > n * 0.02 { (top[1], top[2], top[3], top[4]) } else { (avg[0], avg[1], avg[2], n) };
    Color32::from_rgb((r / n) as u8, (g / n) as u8, (b / n) as u8)
}

// Takes finished pictures in and drops ones not seen for a while.
pub fn pump_pics(ctx: &Context) {
    let now = ctx.input(|i| i.time);
    let done = std::mem::take(&mut *loader().done.lock().unwrap());
    PICS.with(|p| {
        let (map, frame) = &mut *p.borrow_mut();
        *frame += 1;
        for (u, look, made) in done {
            let slot = match made {
                Some((img, accent)) => {
                    Slot::Ready(Pic { tex: ctx.load_texture("pic", img, TextureOptions::LINEAR), accent, born: now, used: *frame })
                }
                None => Slot::Bad(now),
            };
            map.insert((u, look), slot);
        }
        let f = *frame;
        if map.len() > 420 && f.is_multiple_of(60) {
            map.retain(|_, s| !matches!(s, Slot::Ready(p) if f - p.used > 600));
        }
    });
}

// The picture if it is ready (texture, fade-in 0..1, accent); starts loading it if not.
pub fn pic(ctx: &Context, u: &str, look: Look) -> Option<(TextureId, f32, Color32)> {
    if u.is_empty() {
        return None;
    }
    let now = ctx.input(|i| i.time);
    PICS.with(|p| {
        let (map, frame) = &mut *p.borrow_mut();
        let key = (u.to_string(), look);
        match map.get_mut(&key) {
            Some(Slot::Ready(x)) => {
                x.used = *frame;
                let a = ((now - x.born) / 0.22).clamp(0.0, 1.0) as f32;
                if a < 1.0 {
                    ctx.request_repaint();
                }
                return Some((x.tex.id(), a, x.accent));
            }
            Some(Slot::Wait) => return None,
            Some(Slot::Bad(t)) if now - *t < 30.0 => return None,
            _ => {}
        }
        map.insert(key.clone(), Slot::Wait);
        let l = loader();
        l.todo.lock().unwrap().push(key);
        l.cv.notify_one();
        None
    })
}

// Picks one of a few sizes so scrolling does not load each picture many times.
pub fn px(ctx: &Context, side: f32) -> u32 {
    let n = (side * ctx.pixels_per_point()).ceil() as u32;
    n.div_ceil(8) * 8
}

pub fn cover(p: &Painter, url: &str, r: Rect, round: f32, t: &Theme) -> bool {
    let got = pic(p.ctx(), url, Look::Square(px(p.ctx(), r.width().max(r.height()))));
    if got.is_none_or(|g| g.1 < 1.0) {
        fill(p, r, round, fade(t.highest, 0.75));
        if got.is_none() {
            icon(p, "note", r.center(), (r.width() * 0.34).clamp(12.0, 64.0), fade(t.outline, 0.8));
        }
    }
    if let Some((id, a, _)) = got {
        tex(p, id, r, round, UV, white(a));
        return true;
    }
    false
}

// Radius of a cover shape at an angle, 1.0 is the edge of its circle.
pub fn shape_radius(shape: &str, a: f32) -> f32 {
    let lobes = |n: f32, d: f32| 1.0 - d + d * (a * n).cos();
    match shape {
        "cookie4" => lobes(4.0, 0.09),
        "cookie7" => lobes(7.0, 0.045),
        "cookie9" | "morph" => lobes(9.0, 0.04),
        "cookie12" => lobes(12.0, 0.03),
        "clover" => 0.8 + 0.2 * (a * 4.0 + std::f32::consts::PI).cos().abs().powf(0.8),
        "square" => {
            let k = 7.0f32;
            let (c, s) = (a.cos().abs(), a.sin().abs());
            (c.powf(k) + s.powf(k)).powf(-1.0 / k) * 0.94
        }
        _ => 1.0,
    }
}

// The rounded box that fits a cover shape best.
pub fn shape_box(shape: &str, r: Rect) -> (Rect, f32) {
    let w = r.width();
    match shape {
        "square" => (r.shrink(w * 0.03), w * 0.15),
        "circle" => (r, w / 2.0),
        _ => (r.shrink(w * 0.03), w * 0.47),
    }
}

pub fn shape_shadow(p: &Painter, r: Rect, shape: &str, dy: f32, blur: f32, spread: f32, c: Color32) {
    let (b, round) = shape_box(shape, r);
    shadow_solid(p, b, round, dy, blur, spread, c);
}

// The edge of a cover shape, walked clockwise from the top at an even pace.
pub struct Outline {
    pts: Vec<Pos2>,
    way: Vec<f32>,
}

impl Outline {
    pub fn new(shape: &str, spin: f32, c: Pos2, half: f32) -> Outline {
        let n = 360;
        let pts: Vec<Pos2> = (0..=n)
            .map(|i| {
                let a = i as f32 / n as f32 * std::f32::consts::TAU - std::f32::consts::FRAC_PI_2;
                c + Vec2::angled(a) * shape_radius(shape, a - spin) * half
            })
            .collect();
        let mut way = vec![0.0];
        for w in pts.windows(2) {
            way.push(way[way.len() - 1] + w[0].distance(w[1]));
        }
        Outline { pts, way }
    }

    pub fn len(&self) -> f32 {
        self.way[self.way.len() - 1]
    }

    // The point at a share of the way, and the direction that leads outward.
    pub fn at(&self, f: f32) -> (Pos2, Vec2) {
        let s = f.clamp(0.0, 1.0) * self.len();
        let i = self.way.partition_point(|w| *w <= s).clamp(1, self.pts.len() - 1);
        let (a, b) = (self.pts[i - 1], self.pts[i]);
        let k = (s - self.way[i - 1]) / (self.way[i] - self.way[i - 1]).max(1e-6);
        let d = (b - a).normalized();
        (a + (b - a) * k, vec2(d.y, -d.x))
    }
}

// A picture cut to any round-ish outline, with a soft one-pixel edge.
pub fn shaped(p: &Painter, id: TextureId, r: Rect, shape: &str, spin: f32, tint: Color32) {
    // Rounded boxes stop at a radius of 255.
    if shape == "circle" && r.width() <= 500.0 {
        return tex(p, id, r, r.width() / 2.0, UV, tint);
    }
    let n = 180;
    let (c, half) = (r.center(), r.width() / 2.0);
    let edge = 0.6 / p.ctx().pixels_per_point();
    let mut m = Mesh::with_texture(id);
    let vert = |q: Pos2, color| Vertex { pos: q, uv: pos2((q.x - r.left()) / r.width(), (q.y - r.top()) / r.height()), color };
    m.vertices.push(vert(c, tint));
    for i in 0..n {
        let a = i as f32 / n as f32 * std::f32::consts::TAU;
        let k = shape_radius(shape, a - spin) * half;
        let d = vec2(a.cos(), a.sin());
        m.vertices.push(vert(c + d * (k - edge), tint));
        m.vertices.push(vert(c + d * (k + edge), Color32::TRANSPARENT));
    }
    for i in 0..n as u32 {
        let (a, b) = (1 + i * 2, 1 + (i + 1) % n as u32 * 2);
        m.add_triangle(0, a, b);
        m.add_triangle(a, a + 1, b + 1);
        m.add_triangle(a, b + 1, b);
    }
    p.add(m);
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn the_ring_follows_every_cover_shape() {
        for shape in ["circle", "square", "cookie4", "cookie7", "cookie9", "cookie12", "clover"] {
            let o = Outline::new(shape, 0.3, pos2(50.0, 50.0), 42.0);
            let step = o.len() / 60.0;
            for i in 0..60 {
                let (a, out) = o.at(i as f32 / 60.0);
                let (b, _) = o.at((i + 1) as f32 / 60.0);
                let d = a - pos2(50.0, 50.0);
                // Always outside the cover itself.
                assert!(d.length() > shape_radius(shape, d.angle() - 0.3) * 36.0 + 3.0, "{shape}");
                assert!(out.dot(d) > 0.0, "{shape}");
                assert!(a.distance(b) < step * 1.02, "{shape}");
            }
            assert!(o.at(0.0).0.distance(o.at(1.0).0) < 0.01, "{shape}");
        }
    }
}
