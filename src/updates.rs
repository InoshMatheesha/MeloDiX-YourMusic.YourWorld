// Finds, checks and installs new versions, and draws the update card and island.
use crate::gfx::*;
use crate::kit::*;
use crate::model::Settings;
use crate::shell::ease;
use crate::theme::*;
use crate::{net, store, util};
use anyhow::{Result, anyhow, bail};
use egui::text::LayoutJob;
use egui::*;
use serde_json::Value;
use std::f32::consts::{FRAC_PI_2, TAU};
use std::io::{Read, Write};
use std::path::{Path, PathBuf};
use std::sync::Mutex;
use std::time::Instant;

pub const VERSION: &str = env!("CARGO_PKG_VERSION");
const REPO: &str = "InoshMatheesha/MeloDiX-YourMusic.YourWorld";
// The certificate every Melodix installer is signed with.
const SIGNER: &str = "59476EE6B9DD8A52AE39E1075E912ABE2F3956F4";
const GREEN: Color32 = Color32::from_rgb(0x30, 0xD1, 0x58);

#[derive(Clone, Default, Debug)]
pub struct Info {
    pub version: String,
    pub notes: String,
    pub at: f64,
    url: String,
    name: String,
    sha: String,
}

#[derive(Clone, PartialEq, Debug)]
pub enum Stage {
    Idle,
    Checking,
    Available,
    Loading(u8),
    Ready(PathBuf),
    Failed,
}

#[derive(Clone)]
pub struct Up {
    pub info: Option<Info>,
    pub stage: Stage,
    pub checked: Option<Instant>,
    pub error: String,
}

static UP: Mutex<Up> = Mutex::new(Up { info: None, stage: Stage::Idle, checked: None, error: String::new() });

pub fn state() -> Up {
    UP.lock().unwrap().clone()
}

fn change(ctx: &Context, f: impl FnOnce(&mut Up)) {
    f(&mut UP.lock().unwrap());
    ctx.request_repaint();
}

// ---------- finding ----------

pub fn newer(a: &str, b: &str) -> bool {
    let n = |s: &str| s.split('.').map(|p| p.chars().take_while(char::is_ascii_digit).collect::<String>().parse::<u64>().unwrap_or(0)).chain(std::iter::repeat(0)).take(4).collect::<Vec<_>>();
    n(a) > n(b)
}

// Releases with only phone files are skipped: they are not for this app.
fn newest(list: &Value) -> Option<Info> {
    let mut best: Option<Info> = None;
    for r in list.as_array()? {
        if r["draft"] == true || r["prerelease"] == true {
            continue;
        }
        let Some(a) = r["assets"].as_array().and_then(|a| a.iter().find(|a| a["name"].as_str().is_some_and(|n| n.ends_with("-setup.exe")))) else { continue };
        let s = |v: &Value| v.as_str().unwrap_or("").to_string();
        let version = s(&r["tag_name"]).trim_start_matches(|c: char| !c.is_ascii_digit()).to_string();
        if best.as_ref().is_none_or(|b| newer(&version, &b.version)) {
            best = Some(Info { version, notes: s(&r["body"]), at: util::iso_ms(&s(&r["published_at"])), url: s(&a["browser_download_url"]), name: s(&a["name"]), sha: s(&a["digest"]).trim_start_matches("sha256:").to_string() });
        }
    }
    best
}

fn feed() -> String {
    #[cfg(feature = "tour")]
    if let Ok(u) = std::env::var("MELODIX_RELEASES") {
        return u;
    }
    format!("https://api.github.com/repos/{REPO}/releases?per_page=30")
}

// `loud` shows a failure in the card; background checks stay quiet.
pub fn check(ctx: &Context, loud: bool, load: bool) {
    {
        let mut u = UP.lock().unwrap();
        if matches!(u.stage, Stage::Checking | Stage::Loading(_) | Stage::Ready(_)) {
            return;
        }
        u.stage = Stage::Checking;
    }
    let ctx = ctx.clone();
    util::go(move || {
        let r = net::client().get(feed()).send().and_then(|r| r.error_for_status()).and_then(|r| r.json::<Value>());
        match r.map_err(|e| anyhow!(e)).and_then(|v| newest(&v).ok_or_else(|| anyhow!("no Windows release found"))) {
            Ok(i) => {
                let new = newer(&i.version, VERSION);
                change(&ctx, |u| {
                    u.checked = Some(Instant::now());
                    u.stage = if new { Stage::Available } else { Stage::Idle };
                    u.info = new.then_some(i);
                });
                if new && load {
                    download(&ctx);
                }
            }
            Err(e) => {
                log::warn!("update check: {e:#}");
                change(&ctx, |u| u.stage = if u.info.is_some() { Stage::Available } else if loud { Stage::Failed } else { Stage::Idle });
            }
        }
    });
}

// ---------- getting ----------

pub fn download(ctx: &Context) {
    let info = {
        let mut u = UP.lock().unwrap();
        let Some(i) = u.info.clone().filter(|_| u.stage == Stage::Available) else { return };
        u.stage = Stage::Loading(0);
        u.error.clear();
        i
    };
    let ctx = ctx.clone();
    util::go(move || match fetch(&info, |p| change(&ctx, |u| u.stage = Stage::Loading(p))) {
        Ok(p) => change(&ctx, |u| u.stage = Stage::Ready(p)),
        Err(e) => {
            log::warn!("update download: {e:#}");
            change(&ctx, |u| {
                u.stage = Stage::Available;
                u.error = e.to_string();
            });
        }
    });
}

fn fetch(i: &Info, tell: impl Fn(u8)) -> Result<PathBuf> {
    if !i.name.bytes().all(|b| b.is_ascii_alphanumeric() || b"._-".contains(&b)) {
        bail!("The update has an unexpected name");
    }
    if !cfg!(feature = "tour") && !i.url.starts_with("https://github.com/InoshMatheesha/") {
        bail!("The update comes from an unexpected address");
    }
    let dir = store::sub_dir("updates");
    for f in std::fs::read_dir(&dir)?.flatten() {
        let _ = std::fs::remove_file(f.path());
    }
    let (part, done) = (dir.join("update.part"), dir.join(&i.name));
    let mut r = net::slow_client().get(&i.url).send()?.error_for_status()?;
    let total = r.content_length().unwrap_or(0);
    let mut out = std::fs::File::create(&part)?;
    let mut sha = util::Sha256::new();
    let (mut buf, mut got, mut last) = (vec![0u8; 1 << 16], 0u64, 0);
    loop {
        let n = r.read(&mut buf)?;
        if n == 0 {
            break;
        }
        out.write_all(&buf[..n])?;
        sha.update(&buf[..n]);
        got += n as u64;
        let p = (got * 100).checked_div(total).unwrap_or(0).min(100) as u8;
        if p != last {
            last = p;
            tell(p);
        }
    }
    drop(out);
    if total > 0 && got != total {
        bail!("The download stopped early");
    }
    if !i.sha.is_empty() && !sha.finish().eq_ignore_ascii_case(&i.sha) {
        bail!("The update file is damaged");
    }
    std::fs::rename(&part, &done)?;
    if let Err(e) = signed_by_us(&done) {
        let _ = std::fs::remove_file(&done);
        return Err(e);
    }
    Ok(done)
}

// The installer runs silently, so it must carry our own signature.
fn signed_by_us(p: &Path) -> Result<()> {
    let script = format!("$s = Get-AuthenticodeSignature -LiteralPath '{}'; '{{0}}|{{1}}' -f $s.Status, $s.SignerCertificate.Thumbprint", p.to_string_lossy().replace('\'', "''"));
    let exe = std::env::var_os("SystemRoot").map(PathBuf::from).unwrap_or("C:\\Windows".into()).join("System32\\WindowsPowerShell\\v1.0\\powershell.exe");
    let mut c = std::process::Command::new(exe);
    c.args(["-NoProfile", "-NonInteractive", "-Command", &script]);
    util::no_window(&mut c);
    let out = c.output()?;
    let s = String::from_utf8_lossy(&out.stdout);
    let (status, thumb) = s.trim().split_once('|').unwrap_or_default();
    // Windows does not know our own certificate, but still notices a changed file.
    if !thumb.eq_ignore_ascii_case(SIGNER) || status == "HashMismatch" || status == "NotSigned" {
        bail!("The update is not signed by Melodix");
    }
    Ok(())
}

// Starts the silent installer; it waits for this copy to close, then opens the new one.
pub fn install() -> bool {
    let Stage::Ready(p) = state().stage else { return false };
    if signed_by_us(&p).is_err() {
        return false;
    }
    std::process::Command::new(p).args(["/S", "/R"]).spawn().map_err(|e| log::warn!("installer: {e}")).is_ok()
}

// ---------- words ----------

fn ago(ms: f64) -> String {
    let s = (store::now_ms() - ms) / 1000.0;
    match s {
        _ if ms <= 0.0 => "New release".into(),
        s if s < 3600.0 => format!("{}m ago", (s / 60.0).max(1.0) as u64),
        s if s < 86400.0 => format!("{}h ago", (s / 3600.0) as u64),
        s if s < 2592000.0 => format!("{}d ago", (s / 86400.0) as u64),
        s => format!("{}mo ago", (s / 2592000.0) as u64),
    }
}

#[derive(PartialEq, Debug)]
enum Note {
    Head(String),
    Item(String),
    Para(String),
}

// The small part of Markdown that release notes use.
fn notes(md: &str) -> Vec<Note> {
    let mut out = vec![];
    for l in md.lines().map(str::trim) {
        // The checksum block after the line is for the download page.
        if l.len() > 2 && l.bytes().all(|b| b == b'-') {
            break;
        }
        if l.is_empty() || l.starts_with("<img") || l.starts_with("![") {
            continue;
        }
        let h = l.trim_start_matches('#');
        out.push(if h.len() < l.len() && h.starts_with(' ') {
            Note::Head(h.trim().into())
        } else if let Some(i) = l.strip_prefix("- ").or(l.strip_prefix("* ")) {
            Note::Item(i.trim().into())
        } else {
            Note::Para(l.into())
        });
    }
    if out.is_empty() {
        out.push(Note::Para("Bug fixes and improvements.".into()));
    }
    out
}

// Bold and code pieces of one line.
fn rich(s: &str, size: f32, width: f32) -> LayoutJob {
    let mut j = LayoutJob::default();
    j.wrap.max_width = width;
    for (i, part) in s.split("**").enumerate() {
        for (k, q) in part.split('`').enumerate().filter(|q| !q.1.is_empty()) {
            let mut f = TextFormat { font_id: font(size, if i % 2 == 1 { 700 } else { 400 }), color: if i % 2 == 1 { Color32::WHITE } else { white(0.86) }, line_height: Some(size * 1.5), ..Default::default() };
            if k % 2 == 1 {
                f.font_id = font(size * 0.92, 400);
                f.background = white(0.1);
                f.expand_bg = 2.0;
            }
            j.append(q, 0.0, f);
        }
    }
    j
}

// ---------- drawing ----------

// The capsule at the top: its size, and until when it stays open.
#[derive(Default)]
pub struct Isle {
    shown: f64,
    size: Vec2,
    until: f64,
    pub notes: bool,
    last: String,
}

fn ring(p: &Painter, c: Pos2, rad: f32, w: f32, from: f32, share: f32, col: Color32) {
    if share > 0.0 {
        let pts = (0..=48).map(|i| c + Vec2::angled(from + TAU * share * i as f32 / 48.0) * rad).collect();
        p.add(epaint::PathShape::line(pts, Stroke::new(w, col)));
    }
}

impl View {
    // The card in Settings; answers with its height.
    pub fn update_card(&mut self, ui: &Ui, at: Pos2, w: f32) -> f32 {
        let u = state();
        let t = self.t;
        let ver = u.info.as_ref().map(|i| format!("v{}", i.version)).unwrap_or_default();
        let (title, sub, label) = match &u.stage {
            Stage::Idle => (
                "Melodix is up to date",
                match u.checked.map(|c| c.elapsed().as_secs()) {
                    None => format!("You are on v{VERSION}"),
                    Some(s) if s < 60 => format!("v{VERSION} - Checked just now"),
                    Some(s) if s < 3600 => format!("v{VERSION} - Checked {}m ago", s / 60),
                    Some(s) => format!("v{VERSION} - Checked {}h ago", s / 3600),
                },
                "Check for updates",
            ),
            Stage::Checking => ("Looking for updates", "Asking GitHub for the newest release".into(), "Checking..."),
            Stage::Available => ("A new version is here", if u.error.is_empty() { "Fresh fixes and features are ready to download".into() } else { u.error.clone() }, "Update now"),
            Stage::Loading(p) => ("Downloading update", format!("{ver} - {p}%"), "Downloading..."),
            Stage::Ready(_) => ("Update ready to install", "Restart Melodix to finish - it only takes a moment".into(), "Restart & update"),
            Stage::Failed => ("Could not check for updates", "Check your connection and try again".into(), "Try again"),
        };
        let c = match u.stage {
            Stage::Ready(_) => GREEN,
            Stage::Failed => t.error,
            _ => t.primary,
        };
        let with_notes = matches!(u.stage, Stage::Available | Stage::Loading(_) | Stage::Ready(_));
        let p = ui.painter();
        let bw = self.btn_w(ui, label, 15.4375).max(60.0);
        let nw = if with_notes { self.btn_w(ui, "What's new", 15.4375) + 8.0 } else { 0.0 };
        let iw = w - 103.0 - 18.0 - bw - nw - 21.0;
        let a = lay(p, title, &st(19.0, 700, t.on), iw, 2, None, Align::LEFT);
        let b = lay(p, &sub, &st(14.84, 400, t.on_var), iw, 3, Some(18.0), Align::LEFT);
        let ih = a.size().y + 3.0 + b.size().y + if with_notes { 30.0 } else { 0.0 };
        let h = ih.max(64.0) + 38.0;
        let r = Rect::from_min_size(at, vec2(w, h));
        if with_notes {
            shadow(p, r, 24.0, 0.0, 30.0, 0.0, fade(c, 0.16));
        }
        fill(p, r, 24.0, fade(t.container, 0.2));
        radial(p, r, 24.0, vec2(0.0, 0.5), vec2(0.8, 1.4), 0.6, fade(c, 0.16));
        stroke(p, r, 24.0, 1.0, if with_notes { fade(c, 0.5) } else { t.line });

        // Ring, then a mark that tells the state.
        let o = pos2(r.left() + 53.0, r.center().y);
        p.circle_filled(o, 23.0, fade(c, 0.14));
        p.circle_stroke(o, 28.0, Stroke::new(3.5, fade(c, 0.18)));
        let now = self.time as f32;
        match u.stage {
            Stage::Idle => ring(p, o, 28.0, 3.5, 0.0, 1.0, fade(c, 0.45)),
            Stage::Checking => ring(p, o, 28.0, 3.5, now * TAU, 0.32, c),
            Stage::Loading(n) => ring(p, o, 28.0, 3.5, -FRAC_PI_2, n as f32 / 100.0, c),
            Stage::Ready(_) => ring(p, o, 28.0, 3.5, 0.0, 1.0, c),
            _ => {}
        }
        if let Stage::Loading(n) = u.stage {
            text(p, o, Align2::CENTER_CENTER, &format!("{n}%"), st(15.4375, 700, c));
        } else {
            let name = match u.stage {
                Stage::Idle => "check",
                Stage::Checking => "refresh",
                Stage::Ready(_) => "h-star",
                Stage::Failed => "warn",
                _ => "download",
            };
            icon(p, name, o, 22.0, c);
        }
        if matches!(u.stage, Stage::Checking | Stage::Loading(_)) {
            ui.ctx().request_repaint();
        }

        let x = r.left() + 103.0;
        let mut y = r.center().y - ih / 2.0;
        let ah = a.size().y;
        p.galley(pos2(x, y), a, t.on);
        y += ah + 3.0;
        let bh = b.size().y;
        p.galley(pos2(x, y), b, t.on_var);
        y += bh + 9.0;
        if with_notes {
            let chip = |x: f32, s: &str, bg: Color32, fg: Color32| {
                let g = line(p, s, &st(13.656, 600, fg));
                let q = rr(x, y, g.size().x + 18.0, 21.0);
                fill(p, q, 10.5, bg);
                p.galley(q.center() - g.size() / 2.0, g, fg);
                q.right()
            };
            let e = chip(x, &format!("v{VERSION}"), fade(t.highest, 0.2), t.on_var);
            icon(p, "arrow", pos2(e + 15.0, y + 10.5), 14.0, t.on_var);
            chip(e + 30.0, &ver, fade(c, 0.22), c);
        }

        let mr = rr(r.right() - 21.0 - bw, r.center().y - 18.0, bw, 36.0);
        let idle = !matches!(u.stage, Stage::Checking | Stage::Loading(_));
        let pressed = if matches!(u.stage, Stage::Ready(_)) {
            let x = hit(ui, mr, "upd-main");
            shadow(p, mr, 18.0, 4.0, 18.0, 0.0, fade(GREEN, 0.35));
            fill(p, mr, 18.0, if x.hovered() { mix(GREEN, Color32::WHITE, 0.12) } else { GREEN });
            text(p, mr.center(), Align2::CENTER_CENTER, label, st(15.4375, 500, Color32::from_rgb(4, 0x21, 0x0d)));
            x.clicked()
        } else if idle {
            self.button(ui, mr, "upd-main", label, 15.4375, Btn::Primary).clicked()
        } else {
            fill(p, mr, 18.0, fade(t.primary, 0.45));
            text(p, mr.center(), Align2::CENTER_CENTER, label, st(15.4375, 500, fade(t.on_primary, 0.8)));
            false
        };
        if pressed {
            self.press_update(ui.ctx(), &u.stage);
        }
        if with_notes && self.button(ui, rr(mr.left() - nw, mr.top(), nw - 8.0, 36.0), "upd-notes", "What's new", 15.4375, Btn::Soft).clicked() {
            self.isle.notes = true;
        }
        h
    }

    fn press_update(&mut self, ctx: &Context, s: &Stage) {
        match s {
            Stage::Idle | Stage::Failed => check(ctx, true, false),
            Stage::Available => download(ctx),
            Stage::Ready(_) => self.acts.push(Act::Restart),
            _ => {}
        }
    }

    // True while the island is on screen, so messages move below it.
    pub fn island_on(&self) -> bool {
        self.isle.size.x > 0.0
    }

    pub fn island(&mut self, ctx: &Context, s: &Settings, w: f32, h: f32) {
        let u = state();
        let news = matches!(u.stage, Stage::Available | Stage::Loading(_) | Stage::Ready(_));
        let Some(info) = u.info.clone().filter(|_| news && (s.update_home || self.isle.notes)) else {
            self.isle = Isle::default();
            return;
        };
        let t = self.t;
        let now = self.time;
        let ver = format!("v{}", info.version);
        let (c, kind) = match u.stage {
            Stage::Ready(_) => (GREEN, "ready"),
            Stage::Loading(_) => (t.primary, "loading"),
            _ => (t.primary, "new"),
        };
        if self.isle.size.x == 0.0 {
            self.isle.shown = now;
        }
        // It opens by itself whenever something changes.
        if self.isle.last != kind {
            self.isle.last = kind.into();
            self.isle.until = now + if kind == "ready" { 10.0 } else { 6.0 };
        }
        let (label, sub, act) = match u.stage {
            Stage::Loading(p) => (format!("Downloading {p}%"), format!("{ver} \u{b7} restart when it is ready"), ""),
            Stage::Ready(_) => ("Update ready".into(), format!("{ver} \u{b7} restart to install"), "Restart"),
            _ => ("Update available".to_string(), ver.clone(), "Update"),
        };
        let full = self.isle.notes;
        let open = full || now < self.isle.until || kind == "loading";
        let p0 = ctx.layer_painter(LayerId::background());
        let g = line(&p0, &label, &st(if open { 16.03 } else { 14.84 }, 600, Color32::WHITE));
        let g2 = line(&p0, &sub, &st(13.0625, 400, white(0.62)));
        let nb = line(&p0, "What's new", &st(14.84, 600, Color32::WHITE)).size().x + 28.0;
        let ab = if act.is_empty() { 0.0 } else { line(&p0, act, &st(14.84, 600, Color32::BLACK)).size().x + 28.0 };
        let goal = if full {
            vec2(480f32.min(w - 32.0), 0.0)
        } else if open {
            vec2(6.0 + 30.0 + 8.0 + g.size().x.max(g2.size().x) + 8.0 + 12.0 + nb + if ab > 0.0 { 6.0 + ab } else { 0.0 } + 5.0, 42.9)
        } else {
            vec2(3.0 + 24.0 + 8.0 + g.size().x + 8.0 + 10.0, 30.0)
        };
        // Notes are laid out first: they decide the height.
        let mut body: Vec<(f32, std::sync::Arc<Galley>, bool)> = vec![];
        let mut tall = 0.0;
        if full {
            for n in notes(&info.notes) {
                let (j, dx, before, after) = match &n {
                    Note::Head(s) => {
                        let mut j = rich(s, 16.03, goal.x - 32.0);
                        j.sections.iter_mut().for_each(|x| {
                            x.format.color = c;
                            x.format.font_id = font(16.03, 700);
                        });
                        (j, 0.0, 10.0, 4.0)
                    }
                    Note::Item(s) => (rich(s, 15.4375, goal.x - 50.0), 18.0, 1.5, 1.5),
                    Note::Para(s) => (rich(s, 15.4375, goal.x - 32.0), 0.0, 4.0, 4.0),
                };
                let g = p0.layout_job(j);
                tall += before;
                body.push((tall, g.clone(), dx > 0.0));
                tall += g.size().y + after;
            }
        }
        let view = tall.min(310f32.min(h * 0.6 - 50.0));
        let goal = if full { vec2(goal.x, 13.0 + 34.9 + 42.0 + view + 10.0) } else { goal };
        let k = 1.0 - (-self.dt * 11.0).exp();
        if self.isle.size.x == 0.0 || s.reduce_motion {
            self.isle.size = goal;
        } else {
            let d = goal - self.isle.size;
            self.isle.size += d * k;
            if d.length() > 0.3 {
                ctx.request_repaint();
            } else {
                self.isle.size = goal;
            }
        }
        // A drop from the top edge with a small overshoot.
        let a = ((now - self.isle.shown) / 0.55).clamp(0.0, 1.0) as f32;
        if a < 1.0 {
            ctx.request_repaint();
        }
        let drop = if s.reduce_motion { 0.0 } else { (1.0 - ease(a)) * -46.0 + (a * std::f32::consts::PI).sin() * 5.0 * a };
        let size = self.isle.size;
        let r = rr(w / 2.0 - size.x / 2.0, 5.0 + drop, size.x, size.y);
        let round = if full { 26.0 } else { 22.0f32.min(r.height() / 2.0) };
        let mut go = false;
        layer(ctx, "island", Order::Tooltip, r, |ui| {
            let p = ui.painter().with_clip_rect(ctx.content_rect());
            shadow(&p, r, round, 14.0, 36.0, 0.0, black(0.5 * a));
            if open {
                shadow(&p, r, round, 0.0, 24.0, 0.0, fade(c, 0.22 * a));
            }
            fill(&p, r, round, Color32::from_rgb(14, 15, 20).gamma_multiply(a));
            radial(&p, r, round, vec2(0.28, 0.0), vec2(1.2, 1.5), 0.55, white(0.1 * a));
            stroke(&p, r, round, 0.7, white(0.12 * a));
            let p = ui.painter().with_clip_rect(r);
            let (pad, od) = if open { (if full { 10.0 } else { 6.0 }, 30.0) } else { (3.0, 24.0) };
            let cy = if full { r.top() + 8.0 + 17.45 } else { r.center().y };
            let o = pos2(r.left() + pad + od / 2.0, cy);
            shadow(&p, Rect::from_center_size(o, Vec2::splat(od)), od / 2.0, 0.0, 14.0, 0.0, fade(c, 0.32 * a));
            p.circle_filled(o, od / 2.0, fade(c, 0.2 * a));
            if let Stage::Loading(n) = u.stage {
                p.circle_stroke(o, od * 0.41, Stroke::new(2.4, white(0.14)));
                ring(&p, o, od * 0.41, 2.4, -FRAC_PI_2, n as f32 / 100.0, c);
            }
            let dy = if kind == "new" && now - self.isle.shown < 7.2 { (1.0 - (now as f32 * TAU / 2.4).cos()) * 1.0 } else { 0.0 };
            icon(&p, if kind == "ready" { "check" } else { "arrow-down" }, o + vec2(0.0, dy), 13.0, fade(c, a));
            let tx = o.x + od / 2.0 + 8.0;
            if open {
                p.galley(pos2(tx, cy - 17.45), g, white(a));
                p.galley(pos2(tx, cy + 1.75), g2, white(0.62 * a));
            } else {
                p.galley(pos2(tx, cy - g.size().y / 2.0), g, white(a));
            }
            let main = hit(ui, r, "isle-main");
            if open {
                let mut x = r.right() - if full { 8.0 } else { 5.0 };
                let mut b = |w: f32, s: &str, prime: bool| {
                    x -= w;
                    let b = rr(x, cy - 14.0, w, 28.0);
                    x -= 6.0;
                    let q = hit(ui, b, ("isle", prime));
                    let hov = q.hovered() as u8 as f32;
                    fill(&p, b, 14.0, if prime { mix(c, Color32::WHITE, 0.14 * hov) } else { white(0.1 + 0.06 * hov) });
                    text(&p, b.center(), Align2::CENTER_CENTER, s, st(14.84, 600, if prime { Color32::BLACK } else { Color32::WHITE }));
                    q.clicked()
                };
                if !act.is_empty() && b(ab, act, true) {
                    go = true;
                }
                if b(nb, "What's new", false) {
                    self.isle.notes = !full;
                    self.isle.until = now + 2.5;
                }
            }
            if main.clicked() {
                if open {
                    self.isle.notes = !full;
                }
                self.isle.until = now + 8.0;
            }
            if ui.rect_contains_pointer(r) && open && !full {
                self.isle.until = self.isle.until.max(now + 2.5);
            }
            if full {
                let top = r.top() + 8.0 + 34.9 + 4.0;
                p.hline(r.left() + 10.0..=r.right() - 8.0, top, Stroke::new(1.0, white(0.08)));
                text(&p, pos2(r.left() + 16.0, top + 22.0), Align2::LEFT_CENTER, &format!("What's new in {ver}"), st(16.625, 700, Color32::WHITE));
                text(&p, pos2(r.right() - 14.0, top + 22.0), Align2::RIGHT_CENTER, &ago(info.at), st(13.656, 400, white(0.55)));
                let area = Rect::from_min_max(pos2(r.left() + 16.0, top + 38.0), pos2(r.right() - 16.0, r.bottom() - 8.0));
                self.scrolled(ui, area, area.expand2(vec2(4.0, 0.0)), "isle-notes", None, |_, ui, y| {
                    for (dy, g, dot) in &body {
                        let x = area.left() + if *dot { 18.0 } else { 0.0 };
                        if *dot {
                            ui.painter().circle_filled(pos2(area.left() + 8.0, y + dy + 11.6), 2.4, white(0.86));
                        }
                        ui.painter().galley(pos2(x, y + dy), g.clone(), Color32::WHITE);
                    }
                    tall
                });
            }
        });
        if go {
            self.press_update(ctx, &u.stage);
        }
        // A click elsewhere or Escape folds the notes away.
        if full && now > self.isle.shown + 0.1 {
            let away = ctx.input(|i| i.key_pressed(Key::Escape) || i.pointer.any_pressed() && i.pointer.interact_pos().is_some_and(|q| !r.contains(q)));
            if away {
                self.isle.notes = false;
                self.isle.until = now + 2.5;
            }
        }
        if open && !full {
            ctx.request_repaint_after(std::time::Duration::from_millis(250));
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    #[test]
    fn versions_compare_by_number() {
        assert!(newer("3.0.10", "3.0.9") && newer("3.1", "3.0.9"));
        assert!(!newer("3.0.2", "3.0.2") && !newer("2.1.14", "3.0.1"));
    }

    #[test]
    fn phone_releases_are_skipped() {
        let a = |n: &str| json!([{ "name": n, "browser_download_url": "u", "digest": "sha256:ab" }]);
        let l = json!([
            { "tag_name": "android-v9.0.0", "assets": a("Melodix-9.0.0-universal.apk") },
            { "tag_name": "v3.0.2", "assets": a("Melodix_3.0.2_x64-setup.exe"), "published_at": "2026-12-14T10:00:00Z" },
            { "tag_name": "v2.1.14", "assets": a("Melodix_2.1.14_x64-setup.exe") },
            { "tag_name": "v4.0.0", "prerelease": true, "assets": a("Melodix_4.0.0_x64-setup.exe") }
        ]);
        let i = newest(&l).unwrap();
        assert_eq!((i.version.as_str(), i.sha.as_str()), ("3.0.2", "ab"));
        assert!(i.at > 1.7e12);
    }

    #[test]
    fn notes_stop_at_the_line() {
        let n = notes("## New\r\n- **Fast** start\n\nText\n---\nSHA-256");
        assert_eq!(n, vec![Note::Head("New".into()), Note::Item("**Fast** start".into()), Note::Para("Text".into())]);
    }

    // Reads the real release list.
    #[test]
    #[ignore]
    fn live_newest_release() {
        let v: Value = net::client().get(feed()).send().unwrap().json().unwrap();
        let i = newest(&v).unwrap();
        println!("{} {} {}", i.version, i.name, i.sha);
        assert_eq!(i.sha.len(), 64);
    }

    #[test]
    #[ignore]
    fn live_fetch_is_signed() {
        let v: Value = net::client().get(feed()).send().unwrap().json().unwrap();
        println!("{:?}", fetch(&newest(&v).unwrap(), |p| print!("{p} ")).unwrap());
    }
}
