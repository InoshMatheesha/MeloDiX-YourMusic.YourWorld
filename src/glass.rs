// Frosted glass: blurs what is already on screen behind a rounded panel.
use crate::gfx::{fill, lite};
use crate::theme::fade;
use eframe::egui_glow::CallbackFn;
use eframe::glow::{self, HasContext};
use egui::*;
use std::cell::RefCell;
use std::sync::Arc;

pub fn panel(p: &Painter, r: Rect, round: f32, tint: Color32, blur: f32) {
    if lite() {
        // A nearly solid panel in the same color stands in for the glass.
        let a = tint.a() as f32 / 255.0;
        return fill(p, r, round, fade(tint.to_opaque(), (a * 2.4).min(0.96)));
    }
    if tint.a() < 250 && r.is_positive() {
        let f = move |info: PaintCallbackInfo, painter: &eframe::egui_glow::Painter| {
            STATE.with(|s| {
                let mut s = s.borrow_mut();
                let gl = painter.gl();
                if s.is_none() {
                    *s = Some(unsafe { Glass::new(gl) }.map_err(|e| log::warn!("glass is off: {e}")).ok());
                }
                if let Some(Some(g)) = s.as_mut() {
                    unsafe { g.draw(gl, &info, r, round, blur, painter.intermediate_fbo()) };
                }
            });
        };
        p.add(PaintCallback { rect: r, callback: Arc::new(CallbackFn::new(f)) });
    }
    fill(p, r, round, tint);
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

struct Glass {
    blur: glow::Program,
    show: glow::Program,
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

impl Glass {
    unsafe fn new(gl: &glow::Context) -> Result<Glass, String> {
        unsafe {
            Ok(Glass {
                blur: program(gl, BLUR)?,
                show: program(gl, SHOW)?,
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
                gl.bind_texture(glow::TEXTURE_2D, Some(self.tex[i]));
                gl.tex_image_2d(glow::TEXTURE_2D, 0, glow::RGBA8 as i32, self.cap.0, self.cap.1, 0, glow::RGBA, glow::UNSIGNED_BYTE, glow::PixelUnpackData::Slice(None));
                for (k, v) in [(glow::TEXTURE_MIN_FILTER, glow::LINEAR), (glow::TEXTURE_MAG_FILTER, glow::LINEAR), (glow::TEXTURE_WRAP_S, glow::CLAMP_TO_EDGE), (glow::TEXTURE_WRAP_T, glow::CLAMP_TO_EDGE)] {
                    gl.tex_parameter_i32(glow::TEXTURE_2D, k, v as i32);
                }
                gl.bind_framebuffer(glow::FRAMEBUFFER, Some(self.fbo[i]));
                gl.framebuffer_texture_2d(glow::FRAMEBUFFER, glow::COLOR_ATTACHMENT0, glow::TEXTURE_2D, Some(self.tex[i]), 0);
            }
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
        let small = 4;
        let (w, h) = (((x1 - x0) / small).max(1), ((y1 - y0) / small).max(1));
        unsafe {
            gl.disable(glow::SCISSOR_TEST);
            gl.disable(glow::BLEND);
            self.grow(gl, w, h);
            gl.bind_framebuffer(glow::READ_FRAMEBUFFER, screen);
            gl.bind_framebuffer(glow::DRAW_FRAMEBUFFER, Some(self.fbo[0]));
            gl.blit_framebuffer(x0, y0, x1, y1, 0, 0, w, h, glow::COLOR_BUFFER_BIT, glow::LINEAR);

            gl.bind_vertex_array(Some(self.vao));
            gl.active_texture(glow::TEXTURE0);
            gl.use_program(Some(self.blur));
            let at = |p, n: &str| gl.get_uniform_location(p, n);
            let (cw, ch) = (self.cap.0 as f32, self.cap.1 as f32);
            let used = (w as f32 / cw, h as f32 / ch);
            gl.uniform_1_i32(at(self.blur, "src").as_ref(), 0);
            gl.uniform_4_f32(at(self.blur, "box").as_ref(), -1.0, -1.0, 1.0, 1.0);
            gl.uniform_2_f32(at(self.blur, "used").as_ref(), used.0, used.1);
            gl.uniform_2_f32(at(self.blur, "texel").as_ref(), 1.0 / cw, 1.0 / ch);
            gl.uniform_1_f32(at(self.blur, "sigma").as_ref(), (blur * k / small as f32).max(0.5));
            gl.viewport(0, 0, w, h);
            for (from, to, d) in [(0, 1, (1.0, 0.0)), (1, 0, (0.0, 1.0))] {
                gl.bind_framebuffer(glow::FRAMEBUFFER, Some(self.fbo[to]));
                gl.bind_texture(glow::TEXTURE_2D, Some(self.tex[from]));
                gl.uniform_2_f32(at(self.blur, "dir").as_ref(), d.0, d.1);
                gl.draw_arrays(glow::TRIANGLE_STRIP, 0, 4);
            }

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
