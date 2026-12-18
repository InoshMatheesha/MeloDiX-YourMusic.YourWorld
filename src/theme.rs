// Colour roles, computed the same way as the current app's generateM3Palette.
use crate::model::Settings;
use egui::{Color32, Rgba};

#[derive(Clone, Copy, PartialEq, Debug)]
pub struct Theme {
    pub light: bool,
    pub bg: Color32,
    pub panel: Color32,
    pub container: Color32,
    pub high: Color32,
    pub highest: Color32,
    pub primary: Color32,
    pub on_primary: Color32,
    pub on: Color32,
    pub on_var: Color32,
    pub outline: Color32,
    pub line: Color32,
    pub accent: Color32,
    pub error: Color32,
    // Opacity of the raised surfaces (Interface opacity).
    pub alpha: f32,
}

pub const NEON: [Color32; 3] = [Color32::from_rgb(0x1A, 0x5C, 0xF0), Color32::from_rgb(0x2E, 0x9B, 0xFF), Color32::from_rgb(0x5F, 0xD0, 0xFF)];

pub fn hex(s: &str) -> Option<Color32> {
    let s = s.trim().trim_start_matches('#');
    let n = u32::from_str_radix(s, 16).ok()?;
    match s.len() {
        6 => Some(Color32::from_rgb((n >> 16) as u8, (n >> 8) as u8, n as u8)),
        3 => Some(Color32::from_rgb(((n >> 8) & 15) as u8 * 17, ((n >> 4) & 15) as u8 * 17, (n & 15) as u8 * 17)),
        _ => None,
    }
}

pub fn to_hex(c: Color32) -> String {
    format!("#{:02x}{:02x}{:02x}", c.r(), c.g(), c.b())
}

pub fn to_hsl(c: Color32) -> (f32, f32, f32) {
    let [r, g, b] = [c.r(), c.g(), c.b()].map(|x| x as f32 / 255.0);
    let (mx, mn) = (r.max(g).max(b), r.min(g).min(b));
    let (l, d) = ((mx + mn) / 2.0, mx - mn);
    if d < 1e-5 {
        return (0.0, 0.0, l);
    }
    let h = if mx == r {
        ((g - b) / d).rem_euclid(6.0)
    } else if mx == g {
        (b - r) / d + 2.0
    } else {
        (r - g) / d + 4.0
    };
    (h * 60.0, d / (1.0 - (2.0 * l - 1.0).abs()), l)
}

pub fn hsl(h: f32, s: f32, l: f32) -> Color32 {
    let (h, s, l) = (h.rem_euclid(360.0), s.clamp(0.0, 1.0), l.clamp(0.0, 1.0));
    let a = s * l.min(1.0 - l);
    let f = |n: f32| {
        let k = (n + h / 30.0) % 12.0;
        ((l - a * (k - 3.0).min(9.0 - k).clamp(-1.0, 1.0)) * 255.0).round() as u8
    };
    Color32::from_rgb(f(0.0), f(8.0), f(4.0))
}

pub fn mix(a: Color32, b: Color32, t: f32) -> Color32 {
    let m = |x: u8, y: u8| (x as f32 + (y as f32 - x as f32) * t).round() as u8;
    Color32::from_rgba_premultiplied(m(a.r(), b.r()), m(a.g(), b.g()), m(a.b(), b.b()), m(a.a(), b.a()))
}

pub fn fade(c: Color32, a: f32) -> Color32 {
    c.gamma_multiply(a.clamp(0.0, 1.0))
}

pub fn white(a: f32) -> Color32 {
    fade(Color32::WHITE, a)
}

pub fn black(a: f32) -> Color32 {
    fade(Color32::BLACK, a)
}

pub const PALETTES: [(&str, &str); 5] = [("classic", "Classic"), ("tonal-spot", "Tonal spot"), ("expressive", "Expressive"), ("vibrant", "Vibrant"), ("neutral", "Neutral")];

// id, name, description
pub const PRESETS: [(&str, &str, &str); 7] = [
    ("classic", "Classic", "The original Melodix deep-blue night."),
    ("dark", "Dark", "Layered slate surfaces with real depth."),
    ("black", "Black", "True black, made for OLED screens."),
    ("grey", "Grey", "Soft graphite, easy on the eyes."),
    ("light", "Light", "Bright and crisp for daytime."),
    ("system", "System", "Follows Windows light or dark mode."),
    ("album", "Album", "Colors flow from the cover that is playing."),
];

impl Theme {
    pub fn new(s: &Settings, cover: Option<Color32>, system_light: bool) -> Theme {
        let album = s.preset == "album";
        let accent = if album || s.accent_from_cover { cover } else { None }.or(hex(&s.accent)).unwrap_or(Color32::from_rgb(0x39, 0x53, 0xc6));
        let light = s.preset == "light" || (s.preset == "system" && system_light);
        let (h, sat, _) = to_hsl(accent);
        let h = h.round();
        let sat = if sat < 0.01 { 60.0 } else { (sat * 100.0).round() };
        let k = s.intensity / 100.0;
        let (pri, surf, cont) = match s.palette.as_str() {
            "tonal-spot" => (1.0, 0.8, 0.9),
            "expressive" => (1.25, 1.5, 1.3),
            "vibrant" => (1.4, 1.2, 1.4),
            "neutral" => (0.35, 0.2, 0.25),
            _ => (1.0, 1.0, 1.0),
        };
        let _ = cont;
        let tint = if s.tint_bg || album { (sat * k * surf * 2.4).round().clamp(if album { 14.0 } else { 0.0 }, if album { 42.0 } else { 85.0 }) } else { 0.0 };
        let mono = k < 0.08;
        let br = s.brightness / 100.0;
        let pc = |v: f32| (v.round() / 100.0).clamp(0.0, 1.0);

        if light {
            let lb = |v: f32| pc(v + (br - 0.5) * 24.0);
            let sf = |v: f32| hsl(h, if mono { 0.0 } else { tint / 100.0 }, lb(v));
            return Theme {
                light,
                bg: sf(93.0),
                panel: sf(98.0),
                container: sf(94.0),
                high: sf(92.0),
                highest: sf(88.0),
                primary: if mono { Color32::from_gray(0x11) } else { hsl(h, pc(48.0 * k * pri), 0.40) },
                on_primary: Color32::from_rgb(0xFE, 0xFB, 0xFF),
                on: Color32::from_rgb(0x1C, 0x1B, 0x1F),
                on_var: if s.contrast { Color32::from_rgb(0x2C, 0x2A, 0x31) } else { Color32::from_rgb(0x49, 0x45, 0x4F) },
                outline: Color32::from_rgb(0x79, 0x74, 0x7E),
                line: Color32::from_rgb(0xCA, 0xC4, 0xD0),
                accent,
                error: Color32::from_rgb(0xBA, 0x1A, 0x1A),
                alpha: (s.ui_alpha / 100.0).max(0.5),
            };
        }
        let fine = |v: f32| pc(v * (0.6 + br * 0.8));
        let sf = |v: f32| match s.preset.as_str() {
            "black" => {
                if v <= 8.0 {
                    Color32::BLACK
                } else {
                    hsl(h, tint.min(10.0) / 100.0, fine(v * 0.62))
                }
            }
            "grey" => hsl(h, tint.min(5.0) / 100.0, fine(v + 8.0)),
            "dark" | "system" => hsl(if tint > 0.0 { h } else { 222.0 }, tint.clamp(13.0, 30.0) / 100.0, fine(v + 5.0)),
            _ if tint > 0.0 => hsl(h, tint / 100.0, fine(v)),
            _ => hsl(224.0, 0.38, fine(v)),
        };
        Theme {
            light,
            bg: if s.preset == "black" { Color32::BLACK } else { mix(sf(13.0), sf(16.0), 0.4) },
            panel: sf(if s.preset == "black" { 8.0 } else { 10.0 }),
            container: sf(13.0),
            high: sf(16.0),
            highest: sf(20.0),
            primary: if mono { Color32::WHITE } else { hsl(h, pc(60.0 * k * pri), 0.75) },
            on_primary: if mono { Color32::from_gray(0x12) } else { hsl(h, pc(50.0 * k * pri), 0.20) },
            on: Color32::from_rgb(0xe2, 0xe2, 0xe9),
            on_var: if s.contrast { Color32::from_rgb(0xdd, 0xde, 0xe6) } else { Color32::from_rgb(0xc4, 0xc6, 0xd0) },
            outline: if s.contrast { Color32::from_rgb(0xb4, 0xb6, 0xc0) } else { Color32::from_rgb(0x8e, 0x90, 0x99) },
            line: Color32::from_rgb(0x28, 0x2a, 0x33),
            accent,
            error: Color32::from_rgb(255, 180, 171),
            alpha: s.ui_alpha / 100.0,
        }
    }
    // A light veil on dark themes, a dark one on light themes.
    pub fn veil(&self, a: f32) -> Color32 {
        if self.light { black(a) } else { white(a) }
    }
    pub fn raised(&self) -> Color32 {
        fade(self.high, self.alpha)
    }
    pub fn track(&self) -> Color32 {
        fade(self.on, 0.16)
    }
}

// Eases from one theme to the next when the cover or preset changes.
pub fn blend(a: &Theme, b: &Theme, t: f32) -> Theme {
    let m = |x: Color32, y: Color32| {
        let (p, q) = (Rgba::from(x), Rgba::from(y));
        Color32::from(p * (1.0 - t) + q * t)
    };
    Theme {
        bg: m(a.bg, b.bg),
        panel: m(a.panel, b.panel),
        container: m(a.container, b.container),
        high: m(a.high, b.high),
        highest: m(a.highest, b.highest),
        primary: m(a.primary, b.primary),
        on_primary: m(a.on_primary, b.on_primary),
        on: m(a.on, b.on),
        on_var: m(a.on_var, b.on_var),
        outline: m(a.outline, b.outline),
        line: m(a.line, b.line),
        ..*b
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn matches_the_current_app() {
        // Values measured in the running app with the dark theme.
        let t = Theme::new(&Settings { preset: "dark".into(), ..Settings::default() }, None, false);
        let near = |a: Color32, b: (u8, u8, u8)| [(a.r(), b.0), (a.g(), b.1), (a.b(), b.2)].iter().all(|(x, y)| x.abs_diff(*y) <= 2);
        assert!(near(t.primary, (178, 183, 205)), "{:?}", t.primary);
        assert!(near(t.on_primary, (42, 45, 60)), "{:?}", t.on_primary);
        assert!(near(t.panel, (33, 36, 43)), "{:?}", t.panel);
        assert!(near(t.high, (47, 51, 61)), "{:?}", t.high);
        assert!(near(t.bg, (43, 47, 55)), "{:?}", t.bg);
    }
}
