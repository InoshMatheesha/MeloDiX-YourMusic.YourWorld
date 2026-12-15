// Custom banners and backgrounds: pictures, animated pictures and videos.
use crate::{stream, util};
use egui::*;
use image::AnimationDecoder;
use image::imageops::{FilterType, fast_blur, resize};
use std::cell::RefCell;
use std::collections::HashMap;
use std::io::{BufRead, BufReader};
use std::path::Path;
use std::process::{Command, Stdio};
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering::Relaxed};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

pub const PICTURES: [&str; 6] = ["png", "jpg", "jpeg", "webp", "gif", "bmp"];
pub const VIDEOS: [&str; 6] = ["mp4", "webm", "mkv", "mov", "m4v", "avi"];

// What one picture thread and the interface share.
#[derive(Default)]
struct Shared {
    frame: Mutex<Option<ColorImage>>,
    seen: AtomicU64,
    stop: AtomicBool,
    over: AtomicBool,
}

type Key = (String, u32);

struct Play {
    key: Key,
    sh: Arc<Shared>,
    tex: Option<TextureHandle>,
}

impl Drop for Play {
    fn drop(&mut self) {
        self.sh.stop.store(true, Relaxed);
    }
}

// One place on screen; the old media stays until the new one has a frame.
#[derive(Default)]
struct Slot {
    now: Option<Play>,
    next: Option<Play>,
    want: Key,
    since: f64,
}

thread_local! {
    static SLOTS: RefCell<HashMap<&'static str, Slot>> = RefCell::new(HashMap::new());
}

static TROUBLE: Mutex<Option<String>> = Mutex::new(None);

// A problem to tell the user, once.
pub fn trouble() -> Option<String> {
    TROUBLE.lock().unwrap().take()
}

fn millis() -> u64 {
    static T: std::sync::OnceLock<Instant> = std::sync::OnceLock::new();
    T.get_or_init(Instant::now).elapsed().as_millis() as u64
}

pub fn is_video(path: &str) -> bool {
    Path::new(path).extension().is_some_and(|e| VIDEOS.contains(&e.to_string_lossy().to_lowercase().as_str()))
}

// The current frame and its size; `blur` is in points of the window.
pub fn show(ctx: &Context, place: &'static str, path: &str, blur: f32) -> Option<(TextureId, Vec2)> {
    let now = ctx.input(|i| i.time);
    SLOTS.with(|s| {
        let mut s = s.borrow_mut();
        let s = s.entry(place).or_default();
        let key = (path.to_string(), blur.round().max(0.0) as u32);
        if s.want != key {
            s.want = key.clone();
            s.since = now;
        }
        let have = s.next.as_ref().or(s.now.as_ref()).is_some_and(|p| p.key == key);
        if !have {
            // Moving the blur slider should not start a decoder for every step.
            if s.now.is_none() || s.now.as_ref().is_some_and(|p| p.key.0 != key.0) || now - s.since > 0.25 {
                s.next = Some(start(ctx, key));
            } else {
                ctx.request_repaint_after(Duration::from_millis(120));
            }
        }
        for p in [&mut s.next, &mut s.now].into_iter().flatten() {
            // Performance mode keeps the first picture and lets the decoder sleep.
            if p.tex.is_some() && crate::gfx::lite() {
                continue;
            }
            p.sh.seen.store(millis(), Relaxed);
            // It went to sleep while the window was away.
            if p.sh.over.load(Relaxed) && p.sh.stop.load(Relaxed) {
                let tex = p.tex.take();
                *p = start(ctx, p.key.clone());
                p.tex = tex;
            }
            if let Some(img) = p.sh.frame.lock().unwrap().take() {
                match &mut p.tex {
                    Some(t) => t.set(img, TextureOptions::LINEAR),
                    None => p.tex = Some(ctx.load_texture(place, img, TextureOptions::LINEAR)),
                }
            }
        }
        if s.next.as_ref().is_some_and(|p| p.tex.is_some()) {
            s.now = s.next.take();
        }
        // Another file that never shows must not leave the old one standing.
        if s.now.as_ref().is_some_and(|p| p.key.0 != s.want.0) && s.next.as_ref().is_some_and(|p| p.sh.over.load(Relaxed)) {
            s.now = None;
        }
        let t = s.now.as_ref()?.tex.as_ref()?;
        Some((t.id(), t.size_vec2()))
    })
}

pub fn clear(place: &'static str) {
    SLOTS.with(|s| s.borrow_mut().remove(place));
}

// Where a picture lands in a box, and which part of it.
pub fn place(r: Rect, size: Vec2, fit: &str) -> (Rect, Rect) {
    let all = Rect::from_min_max(pos2(0.0, 0.0), pos2(1.0, 1.0));
    let (a, b) = (r.width() / size.x.max(1.0), r.height() / size.y.max(1.0));
    match fit {
        "stretch" => (r, all),
        "fit" => (Rect::from_center_size(r.center(), size * a.min(b)), all),
        _ => (r, Rect::from_center_size(pos2(0.5, 0.5), r.size() / (size * a.max(b)))),
    }
}

fn start(ctx: &Context, key: Key) -> Play {
    let sh = Arc::new(Shared::default());
    sh.seen.store(millis(), Relaxed);
    let (s, c, k) = (sh.clone(), ctx.clone(), key.clone());
    util::go(move || {
        let r = if is_video(&k.0) { video(&k.0, k.1, &s, &c) } else { picture(&k.0, k.1, &s, &c) };
        if let Err(e) = r {
            log::warn!("media {}: {e:#}", k.0);
            *TROUBLE.lock().unwrap() = Some(e.to_string());
        }
        s.over.store(true, Relaxed);
        c.request_repaint();
    });
    Play { key, sh, tex: None }
}

impl Shared {
    // Hands a frame over; false once nobody looks any more.
    fn give(&self, ctx: &Context, img: ColorImage) -> bool {
        *self.frame.lock().unwrap() = Some(img);
        ctx.request_repaint();
        !self.done()
    }
    fn done(&self) -> bool {
        if millis().saturating_sub(self.seen.load(Relaxed)) > 2000 {
            self.stop.store(true, Relaxed);
        }
        self.stop.load(Relaxed)
    }
}

// Blurred media needs fewer pixels.
fn limit(blur: u32) -> u32 {
    if blur >= 6 { 480 } else if blur > 0 { 720 } else { 1600 }
}

fn soften(img: image::RgbaImage, blur: u32) -> ColorImage {
    let (w, h) = img.dimensions();
    let k = limit(blur) as f32 / w.max(h) as f32;
    let mut img = if k < 1.0 { resize(&img, ((w as f32 * k) as u32).max(1), ((h as f32 * k) as u32).max(1), FilterType::Triangle) } else { img };
    if blur > 0 {
        // A window is about 900 points high.
        let sigma = blur as f32 * img.height().max(img.width()) as f32 / 900.0;
        img = fast_blur(&img, sigma.max(0.3));
    }
    ColorImage::from_rgba_unmultiplied([img.width() as usize, img.height() as usize], &img)
}

fn picture(path: &str, blur: u32, s: &Shared, ctx: &Context) -> anyhow::Result<()> {
    let b = std::fs::read(path).map_err(|_| anyhow::anyhow!("The banner file is missing"))?;
    let kind = image::guess_format(&b)?;
    let moving = match kind {
        image::ImageFormat::Gif => true,
        image::ImageFormat::WebP => image::codecs::webp::WebPDecoder::new(std::io::Cursor::new(&b))?.has_animation(),
        _ => false,
    };
    if !moving {
        s.give(ctx, soften(image::load_from_memory(&b)?.to_rgba8(), blur));
        return Ok(());
    }
    loop {
        let from = std::io::Cursor::new(&b);
        let frames = if kind == image::ImageFormat::Gif { image::codecs::gif::GifDecoder::new(from)?.into_frames() } else { image::codecs::webp::WebPDecoder::new(from)?.into_frames() };
        let mut n = 0;
        for f in frames {
            let f = f?;
            let t = Instant::now();
            let (a, b) = f.delay().numer_denom_ms();
            // Very short delays mean "normal speed", as browsers read them.
            let ms = match a as f32 / b.max(1) as f32 {
                d if d < 20.0 => 100.0,
                d => d,
            };
            if !s.give(ctx, soften(f.into_buffer(), blur)) {
                return Ok(());
            }
            n += 1;
            let mut left = Duration::from_secs_f32(ms / 1000.0).saturating_sub(t.elapsed());
            while !left.is_zero() {
                let d = left.min(Duration::from_millis(200));
                std::thread::sleep(d);
                left -= d;
                if s.done() {
                    return Ok(());
                }
            }
        }
        if n < 2 {
            return Ok(());
        }
    }
}

fn video(path: &str, blur: u32, s: &Shared, ctx: &Context) -> anyhow::Result<()> {
    if !Path::new(path).is_file() {
        anyhow::bail!("The banner file is missing");
    }
    let ff = stream::tool("ffmpeg").ok_or_else(|| anyhow::anyhow!("Video banners need ffmpeg, which was not found on this computer"))?;
    let max = limit(blur).min(1280);
    let mut filter = format!("scale=w='min({max},iw)':h='min({max},ih)':force_original_aspect_ratio=decrease:force_divisible_by=2,fps=30");
    if blur > 0 {
        filter.push_str(&format!(",gblur=sigma={:.1}", (blur as f32 * max as f32 / 900.0).max(0.5)));
    }
    let mut c = Command::new(ff);
    c.args(["-hide_banner", "-loglevel", "error", "-nostdin", "-stream_loop", "-1", "-re", "-i"]).arg(path).args(["-an", "-vf", &filter, "-f", "image2pipe", "-c:v", "ppm", "pipe:1"]);
    c.stdin(Stdio::null()).stdout(Stdio::piped()).stderr(Stdio::null());
    util::no_window(&mut c);
    let mut child = c.spawn()?;
    let mut out = BufReader::with_capacity(1 << 20, child.stdout.take().unwrap());
    let mut n = 0;
    // Each frame carries its own size.
    while let Some(img) = ppm(&mut out) {
        n += 1;
        if !s.give(ctx, img) {
            break;
        }
    }
    let _ = child.kill();
    let _ = child.wait();
    if n == 0 {
        anyhow::bail!("This video could not be read");
    }
    Ok(())
}

// Reads one binary PPM picture.
fn ppm(r: &mut impl BufRead) -> Option<ColorImage> {
    let mut word = || -> Option<String> {
        let mut s = vec![];
        loop {
            let mut b = [0u8; 1];
            r.read_exact(&mut b).ok()?;
            match b[0] {
                c if c.is_ascii_whitespace() && s.is_empty() => {}
                c if c.is_ascii_whitespace() => return String::from_utf8(s).ok(),
                c => s.push(c),
            }
        }
    };
    if word()? != "P6" {
        return None;
    }
    let (w, h): (usize, usize) = (word()?.parse().ok()?, word()?.parse().ok()?);
    word()?;
    let mut b = vec![0u8; w * h * 3];
    r.read_exact(&mut b).ok()?;
    Some(ColorImage::from_rgb([w, h], &b))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn frames_are_read_one_after_another() {
        let mut b: Vec<u8> = b"P6\n2 1\n255\n".to_vec();
        b.extend([1, 2, 3, 4, 5, 6]);
        b.extend(b.clone());
        let mut r = BufReader::new(std::io::Cursor::new(b));
        for _ in 0..2 {
            let i = ppm(&mut r).unwrap();
            assert_eq!((i.size, i.pixels[1]), ([2, 1], Color32::from_rgb(4, 5, 6)));
        }
        assert!(ppm(&mut r).is_none());
    }

    #[test]
    fn fits_fill_or_keep_the_shape() {
        let r = Rect::from_min_size(pos2(0.0, 0.0), vec2(100.0, 200.0));
        assert_eq!(place(r, vec2(200.0, 200.0), "fit").0.size(), vec2(100.0, 100.0));
        let uv = place(r, vec2(200.0, 200.0), "zoom").1;
        assert_eq!((uv.width(), uv.height()), (0.5, 1.0));
    }
}
