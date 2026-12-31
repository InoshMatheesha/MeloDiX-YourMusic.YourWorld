// Glass: frosted panels, and lenses that bend what is already on screen.
use crate::gfx::{fill, lite};
use crate::theme::fade;
use eframe::egui_glow::CallbackFn;
use eframe::glow::{self, HasContext};
use egui::*;
use std::cell::RefCell;
use std::sync::Arc;
use std::sync::atomic::{AtomicBool, Ordering};

pub fn panel(p: &Painter, r: Rect, round: f32, tint: Color32, blur: f32) {
    if lite() {
        // A nearly solid panel in the same color stands in for the glass.
        let a = tint.a() as f32 / 255.0;
        return fill(p, r, round, fade(tint.to_opaque(), (a * 2.4).min(0.96)));
    }
    if tint.a() < 250 && r.is_positive() {
        paint(p, r, move |g, gl, info, screen| unsafe { g.draw(gl, info, r, round, blur, screen) });
    }
    fill(p, r, round, tint);
}

fn paint(p: &Painter, r: Rect, f: impl Fn(&mut Glass, &glow::Context, &PaintCallbackInfo, Option<glow::Framebuffer>) + Send + Sync + 'static) {
    let f = move |info: PaintCallbackInfo, painter: &eframe::egui_glow::Painter| {
        STATE.with(|s| {
            let mut s = s.borrow_mut();
            let gl = painter.gl();
            if s.is_none() {
                *s = Some(unsafe { Glass::new(gl) }.map_err(|e| log::warn!("glass is off: {e}")).ok());
                BROKEN.store(matches!(s.as_ref(), Some(None)), Ordering::Relaxed);
            }
            if let Some(Some(g)) = s.as_mut() {
                f(g, gl, &info, painter.intermediate_fbo());
            }
        });
    };
    p.add(PaintCallback { rect: r, callback: Arc::new(CallbackFn::new(f)) });
}

static BROKEN: AtomicBool = AtomicBool::new(false);

// False in Performance mode and where the graphics driver cannot do it: use a plain shape then.
pub fn bends() -> bool {
    #[cfg(feature = "tour")]
    if std::env::var_os("MELODIX_PLAIN").is_some() {
        return false;
    }
    !lite() && !BROKEN.load(Ordering::Relaxed)
}

#[derive(Clone, Copy, PartialEq, Debug)]
pub enum Kind {
    // Coloured glass, drawn under the things that lie on it.
    Body,
    // Clear glass over them.
    Lens,
    // The milky knob of a slider.
    Knob,
    // A panel that shows its surroundings softly, sharper and bent at the edge.
    Menu,
}

// One piece of bending glass. All sizes are in points.
#[derive(Clone, Copy, Debug)]
pub struct Piece {
    pub kind: Kind,
    pub r: Rect,
    pub round: f32,
    // 0 rests on the surface, 1 is lifted. For a menu 1 is a drop and 0 the open panel.
    pub lift: f32,
    // How much bigger things look through it.
    pub zoom: f32,
    // Where the flash of light is, 0..1; there is none at the ends.
    pub sweep: f32,
    pub show: f32,
    // Top, bottom, and the glow.
    pub tint: [Color32; 3],
    // The shadow: strength, reach and how far it falls.
    pub shade: [f32; 3],
    pub light: bool,
}

// Draws glass over everything painted so far.
pub fn piece(p: &Painter, g: Piece) {
    if g.show < 0.004 || g.r.width() < 1.0 || g.r.height() < 1.0 {
        return;
    }
    let all = g.r.expand(g.shade[1] + g.shade[2].abs());
    paint(p, all, move |s, gl, info, screen| unsafe { s.bend(gl, info, &g, all, screen) });
}

thread_local! {
    static STATE: RefCell<Option<Option<Glass>>> = const { RefCell::new(None) };
}

const VERT: &str = "#version 140
uniform vec4 box;
out vec2 at;
void main() {
    at = vec2(float(gl_VertexID & 1), float(gl_VertexID >> 1));
    gl_Position = vec4(mix(box.xy, box.zw, at), 0.0, 1.0);
}";

// One direction of a gaussian blur.
const BLUR: &str = "#version 140
uniform sampler2D src;
uniform vec2 used;
uniform vec2 dir;
uniform vec2 texel;
uniform float sigma;
in vec2 at;
out vec4 c;
void main() {
    vec2 uv = at * used;
    int n = int(min(ceil(sigma * 2.4), 24.0));
    vec3 sum = vec3(0.0);
    float all = 0.0;
    for (int i = -n; i <= n; i++) {
        float w = exp(-0.5 * float(i * i) / (sigma * sigma));
        vec2 q = clamp(uv + dir * texel * float(i), texel * 0.5, used - texel * 0.5);
        sum += texture(src, q).rgb * w;
        all += w;
    }
    c = vec4(sum / all, 1.0);
}";

const SHOW: &str = "#version 140
uniform sampler2D src;
uniform vec4 part;
uniform vec2 size;
uniform float round;
in vec2 at;
out vec4 c;
void main() {
    vec3 v = texture(src, mix(part.xy, part.zw, at)).rgb;
    float g = dot(v, vec3(0.213, 0.715, 0.072));
    v = clamp(g + (v - g) * 1.5, 0.0, 1.0);
    vec2 d = abs((at - 0.5) * size) - size * 0.5 + round;
    float e = length(max(d, 0.0)) + min(max(d.x, d.y), 0.0) - round;
    float a = clamp(0.5 - e, 0.0, 1.0);
    c = vec4(v * a, a);
}";

// Bends, enlarges and tints the copy of the screen in `sharp`; `soft` is the same, blurred.
// p is counted from the middle of the piece, in pixels, down is positive.
const BEND: &str = "#version 140
uniform sampler2D sharp;
uniform sampler2D soft;
uniform vec4 quad;
uniform vec4 mid;
uniform vec4 seen;
uniform vec2 cap;
uniform vec2 used;
uniform float rad;
uniform float unit;
uniform float day;
uniform int kind;
uniform vec4 state;
uniform vec3 top;
uniform vec3 low;
uniform vec3 glow;
uniform vec3 shade;
in vec2 at;
out vec4 c;

vec2 spot(vec2 q) { return clamp(vec2(mid.x + q.x, mid.y - q.y) - seen.xy, vec2(0.5), seen.zw - 0.5); }
vec3 get(vec2 q) { return texture(sharp, spot(q) / cap).rgb; }
vec3 haze(vec2 q) { return texture(soft, spot(q) / seen.zw * used).rgb; }
vec3 frost(vec2 q, float far) {
    vec3 sum = vec3(0.0);
    float all = 0.0;
    for (int i = -3; i <= 3; i++) {
        for (int j = -3; j <= 3; j++) {
            float w = exp(-0.12 * float(i * i + j * j));
            sum += get(q + vec2(float(i), float(j)) * far) * w;
            all += w;
        }
    }
    return sum / all;
}
float edge(vec2 p) {
    vec2 q = abs(p) - (mid.zw - rad);
    return length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - rad;
}
vec2 outward(vec2 p) {
    vec2 q = abs(p) - (mid.zw - rad);
    vec2 n = max(q, 0.0) * sign(p);
    float l = length(n);
    if (l > 0.001) return n / l;
    return q.x > q.y ? vec2(sign(p.x), 0.0) : vec2(0.0, sign(p.y));
}
// How strongly the rounded edge pushes the picture inward.
float slope(float d, float band) {
    float k = clamp(1.0 + d / band, 0.0, 1.0);
    return (1.0 - sqrt(max(1.0 - k * k, 0.0))) * band;
}
// Brightness of the rim: a at the start, b along the middle, z at the end.
float rim(float t, float a, float b, float z) {
    return t < 0.3 ? mix(a, b, t / 0.3) : (t < 0.7 ? b : mix(b, z, (t - 0.7) / 0.3));
}

void main() {
    vec2 px = mix(quad.xy, quad.zw, at);
    vec2 p = vec2(px.x - mid.x, mid.y - px.y);
    float d = edge(p);
    float cover = clamp(0.5 - d, 0.0, 1.0);
    float lift = state.x;
    float zoom = state.y;
    vec2 n = outward(p);
    vec2 f = (p / mid.zw + 1.0) * 0.5;
    float line = clamp(1.35 - abs(d + 0.8 * unit) / (0.7 * unit), 0.0, 1.0);
    vec3 g = vec3(0.0);
    float body = 1.0;
    if (cover > 0.0) {
        if (kind == 0) {
            body = mix(mix(0.52, 0.68, f.y), 0.9, day);
            g = mix(top, low, f.y) * body;
            float up = clamp(1.0 - length((p - vec2(0.0, mid.w * 0.95)) / mid.zw) / 1.15, 0.0, 1.0);
            g += glow * up * up * 0.75;
            g += 0.26 * (1.0 - smoothstep(0.0, 1.0, length((p + vec2(0.0, mid.w * 0.72)) / (mid.zw * vec2(0.78, 0.42)))));
            float k = clamp(1.0 + d / (rad * 0.36), 0.0, 1.0);
            g += 0.10 * k * k;
        } else if (kind == 1) {
            vec2 b = n * vec2(1.0, 0.8) * slope(d, rad * 0.36) * 0.88 * max(lift, 0.6);
            g = vec3(get((p - b * 0.96) / zoom).r, get((p - b) / zoom).g, get((p - b * 1.04) / zoom).b);
            g += 0.035 * lift * (1.0 - day);
            if (state.z > 0.0 && state.z < 1.0) {
                float s = (p.x * 0.75 + p.y) / (mid.z + mid.w) * 1.15 - mix(-1.5, 1.5, state.z);
                g += vec3(0.55, 0.68, 0.80) * exp(-s * s * 26.0);
            }
            float slant = clamp((f.x * 0.35 + f.y) / 1.35, 0.0, 1.0);
            g = mix(g, vec3(0.88, 0.95, 1.0), line * rim(slant, 0.85, 0.24, 0.75) * (1.0 - lift));
        } else if (kind == 2) {
            g = frost((p - n * slope(d, rad * 0.5) * 0.9 * lift) / zoom, 1.4 * unit);
            g = mix(g, vec3(0.86, 0.94, 1.0), mix(0.40, 0.20, f.y) + 0.2 * day);
            g = mix(vec3(1.0), g, lift);
        } else {
            float band = min(28.0 * unit, rad);
            float near = smoothstep(0.35, 1.0, clamp(1.0 + d / band, 0.0, 1.0));
            vec2 q = p - n * slope(d, band) * 1.9;
            g = haze(q);
            if (near > 0.0) {
                vec2 by = n * 2.3 * unit;
                vec3 s = vec3(frost(q - by, 2.0 * unit).r, frost(q, 2.0 * unit).g, frost(q + by, 2.0 * unit).b);
                g = mix(g, s, near * 0.8);
            }
            float l = dot(g, vec3(0.213, 0.715, 0.072));
            g = clamp(l + (g - l) * 1.5, 0.0, 1.0);
            // White covers would swallow white words, and dark ones dark words.
            g = day > 0.5 ? 1.0 - (1.0 - g) / (1.0 + (1.0 - l) * 1.6) : g / (1.0 + l * 0.9);
            g = mix(g, top, mix(0.50, 0.66, day) - 0.16 * near);
            g += (1.0 - day * 0.6) * mix(0.075 + 0.30 * lift, 0.10 * lift, f.y);
            g = mix(g, vec3(1.0), line * rim(f.y, 0.5, 0.13, 0.32));
        }
        if (kind == 1 || kind == 2) {
            g = mix(g, vec3(1.0), line * rim(f.y, 0.5, 0.11, 0.4) * lift);
            g = mix(g, vec3(0.35, 0.66, 1.0), line * 0.3 * lift * clamp(1.0 - f.x / 0.35, 0.0, 1.0));
            g = mix(g, vec3(1.0, 0.64, 0.35), line * 0.24 * lift * clamp((f.x - 0.65) / 0.35, 0.0, 1.0));
        }
    }
    float far = max(shade.y * unit, 0.01);
    float dark = shade.x * (1.0 - smoothstep(-far, far, edge(p - vec2(0.0, shade.z * unit)))) * (1.0 - cover);
    vec3 hue = kind == 0 ? mix(top, vec3(0.18, 0.55, 1.0), 0.25) : vec3(0.0);
    c = (vec4(g, body) * cover + vec4(hue * dark, dark)) * state.w;
}";

struct Glass {
    blur: glow::Program,
    show: glow::Program,
    bend: glow::Program,
    // A copy of the screen at full size, for the lenses.
    sharp: glow::Texture,
    sharp_fbo: glow::Framebuffer,
    sharp_cap: (i32, i32),
    vao: glow::VertexArray,
    // Two small pictures the blur goes back and forth between.
    tex: [glow::Texture; 2],
    fbo: [glow::Framebuffer; 2],
    cap: (i32, i32),
}

unsafe fn program(gl: &glow::Context, frag: &str) -> Result<glow::Program, String> {
    unsafe {
        let p = gl.create_program()?;
        for (kind, src) in [(glow::VERTEX_SHADER, VERT), (glow::FRAGMENT_SHADER, frag)] {
            let s = gl.create_shader(kind)?;
            gl.shader_source(s, src);
            gl.compile_shader(s);
            if !gl.get_shader_compile_status(s) {
                return Err(gl.get_shader_info_log(s));
            }
            gl.attach_shader(p, s);
            gl.delete_shader(s);
        }
        gl.link_program(p);
        if gl.get_program_link_status(p) { Ok(p) } else { Err(gl.get_program_info_log(p)) }
    }
}

// An empty picture that can be drawn into.
unsafe fn picture(gl: &glow::Context, tex: glow::Texture, fbo: glow::Framebuffer, (w, h): (i32, i32)) {
    unsafe {
        gl.bind_texture(glow::TEXTURE_2D, Some(tex));
        gl.tex_image_2d(glow::TEXTURE_2D, 0, glow::RGBA8 as i32, w, h, 0, glow::RGBA, glow::UNSIGNED_BYTE, glow::PixelUnpackData::Slice(None));
        for (k, v) in [(glow::TEXTURE_MIN_FILTER, glow::LINEAR), (glow::TEXTURE_MAG_FILTER, glow::LINEAR), (glow::TEXTURE_WRAP_S, glow::CLAMP_TO_EDGE), (glow::TEXTURE_WRAP_T, glow::CLAMP_TO_EDGE)] {
            gl.tex_parameter_i32(glow::TEXTURE_2D, k, v as i32);
        }
        gl.bind_framebuffer(glow::FRAMEBUFFER, Some(fbo));
        gl.framebuffer_texture_2d(glow::FRAMEBUFFER, glow::COLOR_ATTACHMENT0, glow::TEXTURE_2D, Some(tex), 0);
    }
}

// How soft the surroundings of a menu look, in points.
const MENU_BLUR: f32 = 22.0;

impl Glass {
    unsafe fn new(gl: &glow::Context) -> Result<Glass, String> {
        unsafe {
            Ok(Glass {
                blur: program(gl, BLUR)?,
                show: program(gl, SHOW)?,
                bend: program(gl, BEND)?,
                sharp: gl.create_texture()?,
                sharp_fbo: gl.create_framebuffer()?,
                sharp_cap: (0, 0),
                vao: gl.create_vertex_array()?,
                tex: [gl.create_texture()?, gl.create_texture()?],
                fbo: [gl.create_framebuffer()?, gl.create_framebuffer()?],
                cap: (0, 0),
            })
        }
    }

    unsafe fn grow(&mut self, gl: &glow::Context, w: i32, h: i32) {
        if w <= self.cap.0 && h <= self.cap.1 {
            return;
        }
        self.cap = (w.max(self.cap.0), h.max(self.cap.1));
        unsafe {
            for i in 0..2 {
                picture(gl, self.tex[i], self.fbo[i], self.cap);
            }
        }
    }

    // Copies this part of the screen, blurred, into tex[0]; answers how much of it is used.
    unsafe fn soften(&mut self, gl: &glow::Context, [x0, y0, x1, y1]: [i32; 4], blur: f32, screen: Option<glow::Framebuffer>) -> (f32, f32) {
        let small = 4;
        let (w, h) = (((x1 - x0) / small).max(1), ((y1 - y0) / small).max(1));
        unsafe {
            self.grow(gl, w, h);
            gl.bind_framebuffer(glow::READ_FRAMEBUFFER, screen);
            gl.bind_framebuffer(glow::DRAW_FRAMEBUFFER, Some(self.fbo[0]));
            gl.blit_framebuffer(x0, y0, x1, y1, 0, 0, w, h, glow::COLOR_BUFFER_BIT, glow::LINEAR);

            gl.bind_vertex_array(Some(self.vao));
            gl.active_texture(glow::TEXTURE0);
            gl.use_program(Some(self.blur));
            let at = |n: &str| gl.get_uniform_location(self.blur, n);
            let (cw, ch) = (self.cap.0 as f32, self.cap.1 as f32);
            let used = (w as f32 / cw, h as f32 / ch);
            gl.uniform_1_i32(at("src").as_ref(), 0);
            gl.uniform_4_f32(at("box").as_ref(), -1.0, -1.0, 1.0, 1.0);
            gl.uniform_2_f32(at("used").as_ref(), used.0, used.1);
            gl.uniform_2_f32(at("texel").as_ref(), 1.0 / cw, 1.0 / ch);
            gl.uniform_1_f32(at("sigma").as_ref(), (blur / small as f32).max(0.5));
            gl.viewport(0, 0, w, h);
            for (from, to, d) in [(0, 1, (1.0, 0.0)), (1, 0, (0.0, 1.0))] {
                gl.bind_framebuffer(glow::FRAMEBUFFER, Some(self.fbo[to]));
                gl.bind_texture(glow::TEXTURE_2D, Some(self.tex[from]));
                gl.uniform_2_f32(at("dir").as_ref(), d.0, d.1);
                gl.draw_arrays(glow::TRIANGLE_STRIP, 0, 4);
            }
            used
        }
    }

    unsafe fn bend(&mut self, gl: &glow::Context, info: &PaintCallbackInfo, g: &Piece, all: Rect, screen: Option<glow::Framebuffer>) {
        let k = info.pixels_per_point;
        let [sw, sh] = info.screen_size_px.map(|v| v as i32);
        // Everything below is in pixels counted from the bottom left.
        let flip = |r: Rect| [r.left() * k, sh as f32 - r.bottom() * k, r.right() * k, sh as f32 - r.top() * k];
        let (quad, own) = (flip(all), flip(g.r));
        let look = if g.kind == Kind::Menu { MENU_BLUR * k } else { 2.0 };
        let x0 = ((own[0] - look).floor() as i32).clamp(0, sw);
        let y0 = ((own[1] - look).floor() as i32).clamp(0, sh);
        let x1 = ((own[2] + look).ceil() as i32).clamp(0, sw);
        let y1 = ((own[3] + look).ceil() as i32).clamp(0, sh);
        let (w, h) = (x1 - x0, y1 - y0);
        if w < 4 || h < 4 {
            return;
        }
        unsafe {
            gl.disable(glow::SCISSOR_TEST);
            gl.disable(glow::BLEND);
            // Coloured glass is only laid over the screen; the others need to see it.
            let mut used = (1.0, 1.0);
            if g.kind != Kind::Body {
                if w > self.sharp_cap.0 || h > self.sharp_cap.1 {
                    self.sharp_cap = (w.max(self.sharp_cap.0), h.max(self.sharp_cap.1));
                    picture(gl, self.sharp, self.sharp_fbo, self.sharp_cap);
                }
                gl.bind_framebuffer(glow::READ_FRAMEBUFFER, screen);
                gl.bind_framebuffer(glow::DRAW_FRAMEBUFFER, Some(self.sharp_fbo));
                gl.blit_framebuffer(x0, y0, x1, y1, 0, 0, w, h, glow::COLOR_BUFFER_BIT, glow::NEAREST);
            }
            if g.kind == Kind::Menu {
                used = self.soften(gl, [x0, y0, x1, y1], look, screen);
            }

            gl.bind_framebuffer(glow::FRAMEBUFFER, screen);
            gl.viewport(0, 0, sw, sh);
            gl.enable(glow::SCISSOR_TEST);
            gl.enable(glow::BLEND);
            gl.bind_vertex_array(Some(self.vao));
            gl.use_program(Some(self.bend));
            gl.active_texture(glow::TEXTURE1);
            gl.bind_texture(glow::TEXTURE_2D, (g.kind == Kind::Menu).then_some(self.tex[0]));
            gl.active_texture(glow::TEXTURE0);
            gl.bind_texture(glow::TEXTURE_2D, (g.kind != Kind::Body).then_some(self.sharp));
            let at = |n: &str| gl.get_uniform_location(self.bend, n);
            let four = |n: &str, v: [f32; 4]| gl.uniform_4_f32(at(n).as_ref(), v[0], v[1], v[2], v[3]);
            let three = |n: &str, v: [f32; 3]| gl.uniform_3_f32(at(n).as_ref(), v[0], v[1], v[2]);
            let color = |c: Color32| [c.r(), c.g(), c.b()].map(|v| v as f32 / 255.0);
            let nx = |x: f32| x / sw as f32 * 2.0 - 1.0;
            let ny = |y: f32| y / sh as f32 * 2.0 - 1.0;
            let half = [(own[2] - own[0]) / 2.0, (own[3] - own[1]) / 2.0];
            gl.uniform_1_i32(at("sharp").as_ref(), 0);
            gl.uniform_1_i32(at("soft").as_ref(), 1);
            four("box", [nx(quad[0]), ny(quad[1]), nx(quad[2]), ny(quad[3])]);
            four("quad", quad);
            four("mid", [own[0] + half[0], own[1] + half[1], half[0], half[1]]);
            four("seen", [x0 as f32, y0 as f32, w as f32, h as f32]);
            gl.uniform_2_f32(at("cap").as_ref(), self.sharp_cap.0.max(1) as f32, self.sharp_cap.1.max(1) as f32);
            gl.uniform_2_f32(at("used").as_ref(), used.0, used.1);
            gl.uniform_1_f32(at("rad").as_ref(), (g.round * k).min(half[0]).min(half[1]));
            gl.uniform_1_f32(at("unit").as_ref(), k);
            gl.uniform_1_f32(at("day").as_ref(), g.light as u8 as f32);
            gl.uniform_1_i32(at("kind").as_ref(), g.kind as i32);
            four("state", [g.lift, g.zoom.max(0.1), g.sweep, g.show]);
            three("top", color(g.tint[0]));
            three("low", color(g.tint[1]));
            three("glow", color(g.tint[2]));
            three("shade", g.shade);
            gl.draw_arrays(glow::TRIANGLE_STRIP, 0, 4);
        }
    }

    unsafe fn draw(&mut self, gl: &glow::Context, info: &PaintCallbackInfo, r: Rect, round: f32, blur: f32, screen: Option<glow::Framebuffer>) {
        let k = info.pixels_per_point;
        let [sw, sh] = info.screen_size_px.map(|v| v as i32);
        // Everything below is in pixels counted from the bottom left.
        let full = [r.left() * k, sh as f32 - r.bottom() * k, r.right() * k, sh as f32 - r.top() * k];
        let pad = blur * k * 1.5;
        let x0 = ((full[0] - pad) as i32).clamp(0, sw);
        let y0 = ((full[1] - pad) as i32).clamp(0, sh);
        let x1 = ((full[2] + pad) as i32).clamp(0, sw);
        let y1 = ((full[3] + pad) as i32).clamp(0, sh);
        if x1 - x0 < 4 || y1 - y0 < 4 {
            return;
        }
        unsafe {
            gl.disable(glow::SCISSOR_TEST);
            gl.disable(glow::BLEND);
            let used = self.soften(gl, [x0, y0, x1, y1], blur * k, screen);
            let at = |p, n: &str| gl.get_uniform_location(p, n);

            gl.bind_framebuffer(glow::FRAMEBUFFER, screen);
            gl.viewport(0, 0, sw, sh);
            gl.enable(glow::SCISSOR_TEST);
            gl.enable(glow::BLEND);
            gl.use_program(Some(self.show));
            gl.bind_texture(glow::TEXTURE_2D, Some(self.tex[0]));
            let nx = |x: f32| x / sw as f32 * 2.0 - 1.0;
            let ny = |y: f32| y / sh as f32 * 2.0 - 1.0;
            let u = |x: f32| (x - x0 as f32) / (x1 - x0) as f32 * used.0;
            let v = |y: f32| (y - y0 as f32) / (y1 - y0) as f32 * used.1;
            gl.uniform_1_i32(at(self.show, "src").as_ref(), 0);
            gl.uniform_4_f32(at(self.show, "box").as_ref(), nx(full[0]), ny(full[1]), nx(full[2]), ny(full[3]));
            gl.uniform_4_f32(at(self.show, "part").as_ref(), u(full[0]), v(full[1]), u(full[2]), v(full[3]));
            gl.uniform_2_f32(at(self.show, "size").as_ref(), full[2] - full[0], full[3] - full[1]);
            gl.uniform_1_f32(at(self.show, "round").as_ref(), (round * k).min((full[3] - full[1]) / 2.0).min((full[2] - full[0]) / 2.0));
            gl.draw_arrays(glow::TRIANGLE_STRIP, 0, 4);
        }
    }
}
